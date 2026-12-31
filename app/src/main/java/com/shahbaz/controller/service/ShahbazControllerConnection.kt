package com.shahbaz.controller.service

import android.content.Context
import android.os.SystemClock
import com.divpundir.mavlink.api.MavBitmaskValue
import com.divpundir.mavlink.api.MavEnumValue
import com.divpundir.mavlink.definitions.common.CommandLong
import com.divpundir.mavlink.definitions.common.ManualControl
import com.divpundir.mavlink.definitions.common.MavCmd
import com.divpundir.mavlink.definitions.common.Timesync
import com.divpundir.mavlink.definitions.minimal.Heartbeat
import com.shahbaz.controller.domain.ControllerSnapshot
import com.shahbaz.controller.mavlink.ControllerTelemetryReducer
import com.shahbaz.controller.mavlink.FlightCommandFactory
import com.shahbaz.controller.mavlink.MavlinkV2Codec
import com.shahbaz.controller.mavlink.MavlinkTxSequenceExtender
import com.shahbaz.controller.mavlink.ManualControlAxes
import com.shahbaz.controller.mavlink.ManualControlRateGate
import com.shahbaz.controller.mavlink.ManualControlSafetyPolicy
import com.shahbaz.controller.mavlink.TimesyncEstimator
import com.shahbaz.controller.network.WifiCredentials
import com.shahbaz.controller.network.WifiSoftApNetwork
import com.shahbaz.controller.transport.ShahbazDtlsClient
import com.shahbaz.controller.transport.SocketDatagramTransport
import java.io.Closeable
import java.net.DatagramSocket
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

/** A serialized DTLS/MAVLink executor. The client starts in observer mode. */
class ShahbazControllerConnection(
    context: Context,
    private val listener: Listener,
    private val phoneId: String = "A",
) : Closeable {
    interface Listener {
        fun onSnapshot(snapshot: ControllerSnapshot)
        fun onConnecting()
        fun onConnected()
        fun onDisconnected(reason: String?)
        fun onClockEstimate(estimate: TimesyncEstimator.Estimate)
        fun onManualControlState(enabled: Boolean, reason: String?)
        fun onManualControlSent(probeId: Long, appTxUs: Long)
        fun onVehicleCommandStatus(commandId: Int, accepted: Boolean, detail: String)
    }

    private val appContext = context.applicationContext
    private val executor = Executors.newSingleThreadExecutor()
    private val running = AtomicBoolean(false)
    private val closed = AtomicBoolean(false)
    private val codec = MavlinkV2Codec()
    private val reducer = ControllerTelemetryReducer()
    private val timesync = TimesyncEstimator()
    private val claimRequested = AtomicBoolean(false)
    private val txSequenceExtender = MavlinkTxSequenceExtender()
    private val manualControlRequest = AtomicInteger(0)
    private val manualControlEnabled = AtomicBoolean(false)
    private val manualControlAxes = AtomicReference(ManualControlAxes.NeutralAltitudeHold)
    private val manualControlRateGate = ManualControlRateGate()
    private val pendingFlightCommand = AtomicReference<CommandLong?>(null)
    @Volatile private var session: ShahbazDtlsClient.Session? = null
    @Volatile private var network: WifiSoftApNetwork? = null
    @Volatile private var credentials: WifiCredentials? = null
    @Volatile private var evidenceLogger: ManualControlEvidenceLogger? = null
    @Volatile private var latestClockEstimate: TimesyncEstimator.Estimate? = null

    fun connect(
        wifiCredentials: WifiCredentials,
        controllerAddress: String = WifiSoftApNetwork.DEFAULT_CONTROLLER_ADDRESS,
        port: Int = WifiSoftApNetwork.DEFAULT_CONTROLLER_PORT,
    ) {
        check(!closed.get()) { "Connection is closed" }
        check(running.compareAndSet(false, true)) { "Connection is already active" }
        wifiCredentials.validate().getOrElse {
            running.set(false)
            throw it
        }
        credentials = wifiCredentials
        evidenceLogger?.close()
        evidenceLogger = ManualControlEvidenceLogger(appContext, phoneId)
        listener.onConnecting()
        val provider = WifiSoftApNetwork(appContext, object : WifiSoftApNetwork.Listener {
            override fun onSocketReady(socket: DatagramSocket) {
                executor.execute { establishDtls(socket) }
            }
            override fun onUnavailable(reason: String) = stopWithError(reason)
            override fun onLost() = stopWithError("Controller Wi-Fi network lost")
        })
        network = provider
        try {
            provider.request(wifiCredentials, controllerAddress, port)
        } catch (error: Exception) {
            stopWithError(error.message ?: "Wi-Fi network request failed")
            throw error
        }
    }

    /** Explicit user action only: requests MAV_CMD_USER_1 with param1=1. */
    fun requestControl() {
        if (running.get() && session != null) claimRequested.set(true)
    }

    /** Manual packets are not sent until a separate, explicit enable action. */
    fun setManualControlEnabled(enabled: Boolean) {
        if (running.get()) {
            manualControlRequest.set(if (enabled) MANUAL_REQUEST_ENABLE else MANUAL_REQUEST_DISABLE)
        }
    }

    /** Update normalized axes; the single I/O loop samples them at 20 Hz. */
    fun updateManualControl(axes: ManualControlAxes) {
        manualControlAxes.set(axes)
    }

    /** Queues an explicitly user-requested flight command; owner is rechecked on the I/O thread. */
    fun requestFlightCommand(command: CommandLong): Boolean {
        if (!running.get() || session == null) return false
        return pendingFlightCommand.compareAndSet(null, command)
    }

    fun requestArm(): Boolean = requestFlightCommand(FlightCommandFactory.arm())
    fun requestDisarm(): Boolean = requestFlightCommand(FlightCommandFactory.disarm())
    fun requestTakeoff(relativeAltitudeMeters: Float): Boolean =
        requestFlightCommand(FlightCommandFactory.takeoff(relativeAltitudeMeters))
    fun requestLand(): Boolean = requestFlightCommand(FlightCommandFactory.land())

    private fun establishDtls(socket: DatagramSocket) {
        if (!running.get()) {
            socket.close()
            return
        }
        val activeCredentials = credentials
        if (activeCredentials == null) {
            socket.close()
            stopWithError("Credentials are unavailable")
            return
        }
        try {
            val secure = ShahbazDtlsClient.connect(activeCredentials, SocketDatagramTransport(socket))
            activeCredentials.wipe()
            credentials = null
            txSequenceExtender.reset()
            latestClockEstimate = null
            manualControlEnabled.set(false)
            manualControlRequest.set(0)
            session = secure
            listener.onConnected()
            communicationLoop(secure)
        } catch (error: Exception) {
            activeCredentials.wipe()
            credentials = null
            stopWithError(error.message ?: "Secure DTLS handshake failed")
        }
    }

    private fun communicationLoop(secure: ShahbazDtlsClient.Session) {
        var nextHeartbeatNs = 0L
        var nextTimesyncNs = 0L
        var nextSnapshotCallbackNs = 0L
        while (running.get() && !Thread.currentThread().isInterrupted) {
            val nowNs = SystemClock.elapsedRealtimeNanos()
            if (nowNs >= nextHeartbeatNs) {
                sendMessage(secure, gcsHeartbeat())
                nextHeartbeatNs = nowNs + HEARTBEAT_INTERVAL_NS
            }
            if (nowNs >= nextTimesyncNs) {
                if (timesync.registerRequest(nowNs)) {
                    sendMessage(
                        secure,
                        Timesync(tc1 = 0L, ts1 = nowNs, targetSystem = 1u, targetComponent = 1u),
                    )
                }
                nextTimesyncNs = nowNs + TIMESYNC_INTERVAL_NS
            }

            if (claimRequested.compareAndSet(true, false)) {
                val claim = CommandLong(
                    targetSystem = 1u,
                    targetComponent = 1u,
                    command = MavEnumValue.fromValue<MavCmd>(ControllerTelemetryReducer.CONTROL_CLAIM_COMMAND),
                    confirmation = 0u,
                    param1 = 1.0f,
                )
                sendMessage(secure, claim)
            }

            val requestedCommand = pendingFlightCommand.getAndSet(null)
            if (requestedCommand != null) {
                val current = reducer.tick(SystemClock.elapsedRealtime())
                if (ManualControlSafetyPolicy.canTransmit(current)) {
                    sendMessage(secure, requestedCommand)
                    listener.onVehicleCommandStatus(
                        requestedCommand.command.value.toInt(),
                        accepted = false,
                        detail = "درخواست ارسال شد؛ منتظر COMMAND_ACK کنترلر",
                    )
                } else {
                    listener.onVehicleCommandStatus(
                        requestedCommand.command.value.toInt(),
                        accepted = false,
                        detail = "فرمان ارسال نشد: مالکیت یا Heartbeat معتبر نیست",
                    )
                }
            }

            val datagram = secure.receive(RECEIVE_TIMEOUT_MS)
            if (datagram != null) {
                val frames = try { codec.decodeDatagram(datagram) } catch (_: Exception) { emptyList() }
                val receiveNs = SystemClock.elapsedRealtimeNanos()
                val receiveMs = receiveNs / 1_000_000L
                for (frame in frames) {
                    val ack = frame.message as? com.divpundir.mavlink.definitions.common.CommandAck
                    if (frame.systemId == 1u.toUByte() && frame.componentId == 1u.toUByte() &&
                        ack != null &&
                        ack.targetSystem == ControllerTelemetryReducer.GCS_SYSTEM_ID &&
                        ack.targetComponent == ControllerTelemetryReducer.GCS_COMPONENT_ID) {
                        val commandId = ack.command.value.toInt()
                        if (commandId == FlightCommandFactory.ARM_COMMAND.toInt() ||
                            commandId == FlightCommandFactory.TAKEOFF_COMMAND.toInt() ||
                            commandId == FlightCommandFactory.LAND_COMMAND.toInt()) {
                            listener.onVehicleCommandStatus(
                                commandId,
                                accepted = ack.result.value.toInt() == 0,
                                detail = if (ack.result.value.toInt() == 0) {
                                    "کنترلر درخواست فرمان را پذیرفت"
                                } else {
                                    "کنترلر فرمان را رد کرد (result=${ack.result.value})"
                                },
                            )
                        }
                    }
                    val estimate = (frame.message as? Timesync)?.takeIf { it.tc1 != 0L }?.let {
                        timesync.observeResponse(it.ts1, it.tc1, receiveNs)
                    }
                    if (estimate != null) {
                        latestClockEstimate = estimate
                        listener.onClockEstimate(estimate)
                    }
                    reducer.onFrame(frame, receiveMs)
                }
            }
            val current = reducer.tick(SystemClock.elapsedRealtime())
            if (nowNs >= nextSnapshotCallbackNs) {
                listener.onSnapshot(current)
                nextSnapshotCallbackNs = nowNs + SNAPSHOT_CALLBACK_INTERVAL_NS
            }
            processManualControlRequests(secure, current)

            if (manualControlEnabled.get() && manualControlRateGate.isDue(nowNs)) {
                if (!ManualControlSafetyPolicy.canTransmit(current)) {
                    manualControlEnabled.set(false)
                    manualControlRateGate.reset()
                    listener.onManualControlState(false, "مالکیت یا Heartbeat معتبر از دست رفت")
                } else {
                    sendManualControl(secure, manualControlAxes.get())
                }
            }
        }
        manualControlEnabled.set(false)
        manualControlRequest.set(0)
        pendingFlightCommand.set(null)
        secure.close()
        if (session === secure) session = null
    }

    private fun processManualControlRequests(
        secure: ShahbazDtlsClient.Session,
        current: ControllerSnapshot,
    ) {
        when (manualControlRequest.getAndSet(0)) {
            MANUAL_REQUEST_ENABLE -> {
                if (ManualControlSafetyPolicy.canTransmit(current)) {
                    manualControlAxes.set(ManualControlAxes.NeutralAltitudeHold)
                    manualControlRateGate.reset()
                    manualControlEnabled.set(true)
                    listener.onManualControlState(true, null)
                } else {
                    manualControlEnabled.set(false)
                    listener.onManualControlState(false, "برای کنترل دستی، اتصال و مالکیت معتبر لازم است")
                }
            }
            MANUAL_REQUEST_DISABLE -> {
                val wasEnabled = manualControlEnabled.getAndSet(false)
                manualControlRateGate.reset()
                if (wasEnabled && ManualControlSafetyPolicy.canTransmit(current)) {
                    // Neutral axes plus mid-throttle captures the current altitude;
                    // no further periodic packets are sent after this one.
                    sendManualControl(secure, ManualControlAxes.NeutralAltitudeHold)
                }
                listener.onManualControlState(false, null)
            }
        }
    }

    private fun sendManualControl(
        secure: ShahbazDtlsClient.Session,
        axes: ManualControlAxes,
    ) {
        val encoded = codec.encodeWithSequence(axes.toMavlink())
        val extendedSequence = txSequenceExtender.observe(encoded.sequence)
        val appTxUs = SystemClock.elapsedRealtimeNanos() / 1000L
        secure.send(encoded.bytes)
        evidenceLogger?.record(extendedSequence, appTxUs, latestClockEstimate)
        listener.onManualControlSent(extendedSequence, appTxUs)
    }

    private fun sendMessage(
        secure: ShahbazDtlsClient.Session,
        message: com.divpundir.mavlink.api.MavMessage<*>,
    ) {
        val encoded = codec.encodeWithSequence(message)
        txSequenceExtender.observe(encoded.sequence)
        secure.send(encoded.bytes)
    }

    private fun gcsHeartbeat() = Heartbeat(
        type = MavEnumValue.fromValue(6u),
        autopilot = MavEnumValue.fromValue(8u),
        baseMode = MavBitmaskValue.fromValue(0u),
        customMode = 0u,
        systemStatus = MavEnumValue.fromValue(3u),
        mavlinkVersion = 3u,
    )

    private fun stopWithError(reason: String) {
        if (!running.compareAndSet(true, false)) return
        credentials?.wipe()
        credentials = null
        timesync.clear()
        manualControlEnabled.set(false)
        manualControlRequest.set(0)
        pendingFlightCommand.set(null)
        session?.close()
        session = null
        network?.close()
        network = null
        evidenceLogger?.close()
        evidenceLogger = null
        listener.onDisconnected(reason)
        listener.onSnapshot(reducer.reset())
    }

    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        running.set(false)
        credentials?.wipe()
        credentials = null
        session?.close()
        session = null
        network?.close()
        network = null
        evidenceLogger?.close()
        evidenceLogger = null
        timesync.clear()
        manualControlEnabled.set(false)
        manualControlRequest.set(0)
        executor.shutdownNow()
        listener.onDisconnected(null)
        listener.onSnapshot(reducer.reset())
    }

    companion object {
        private const val HEARTBEAT_INTERVAL_NS = 1_000_000_000L
        private const val TIMESYNC_INTERVAL_NS = 1_000_000_000L
        private const val MANUAL_CONTROL_INTERVAL_NS = 50_000_000L
        private const val SNAPSHOT_CALLBACK_INTERVAL_NS = 100_000_000L
        private const val MANUAL_REQUEST_ENABLE = 1
        private const val MANUAL_REQUEST_DISABLE = 2
        private const val RECEIVE_TIMEOUT_MS = 10
    }
}
