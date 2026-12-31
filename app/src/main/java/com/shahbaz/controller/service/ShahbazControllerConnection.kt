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
import com.shahbaz.controller.mavlink.MavlinkV2Codec
import com.shahbaz.controller.mavlink.MavlinkTxSequenceExtender
import com.shahbaz.controller.mavlink.ManualControlAxes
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
        var nextManualControlNs = 0L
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

            val datagram = secure.receive(RECEIVE_TIMEOUT_MS)
            if (datagram != null) {
                val frames = try { codec.decodeDatagram(datagram) } catch (_: Exception) { emptyList() }
                val receiveNs = SystemClock.elapsedRealtimeNanos()
                val receiveMs = receiveNs / 1_000_000L
                for (frame in frames) {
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

            if (manualControlEnabled.get() && nowNs >= nextManualControlNs) {
                if (!current.connected || !current.heartbeatValid ||
                    current.controlAccess != com.shahbaz.controller.domain.ControlAccess.OWNER) {
                    manualControlEnabled.set(false)
                    listener.onManualControlState(false, "مالکیت یا Heartbeat معتبر از دست رفت")
                } else {
                    sendManualControl(secure, manualControlAxes.get())
                    nextManualControlNs = nowNs + MANUAL_CONTROL_INTERVAL_NS
                }
            }
        }
        manualControlEnabled.set(false)
        manualControlRequest.set(0)
        secure.close()
        if (session === secure) session = null
    }

    private fun processManualControlRequests(
        secure: ShahbazDtlsClient.Session,
        current: ControllerSnapshot,
    ) {
        when (manualControlRequest.getAndSet(0)) {
            MANUAL_REQUEST_ENABLE -> {
                if (current.connected && current.heartbeatValid &&
                    current.controlAccess == com.shahbaz.controller.domain.ControlAccess.OWNER) {
                    manualControlAxes.set(ManualControlAxes.NeutralAltitudeHold)
                    manualControlEnabled.set(true)
                    listener.onManualControlState(true, null)
                } else {
                    manualControlEnabled.set(false)
                    listener.onManualControlState(false, "برای کنترل دستی، اتصال و مالکیت معتبر لازم است")
                }
            }
            MANUAL_REQUEST_DISABLE -> {
                val wasEnabled = manualControlEnabled.getAndSet(false)
                if (wasEnabled && current.connected && current.heartbeatValid &&
                    current.controlAccess == com.shahbaz.controller.domain.ControlAccess.OWNER) {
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
