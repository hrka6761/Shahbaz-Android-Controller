package com.shahbaz.controller.service

import android.content.Context
import android.os.SystemClock
import com.divpundir.mavlink.api.MavBitmaskValue
import com.divpundir.mavlink.api.MavEnumValue
import com.divpundir.mavlink.definitions.common.CommandLong
import com.divpundir.mavlink.definitions.common.MavCmd
import com.divpundir.mavlink.definitions.common.Timesync
import com.divpundir.mavlink.definitions.minimal.Heartbeat
import com.shahbaz.controller.domain.ControllerSnapshot
import com.shahbaz.controller.mavlink.ControllerTelemetryReducer
import com.shahbaz.controller.mavlink.MavlinkV2Codec
import com.shahbaz.controller.mavlink.TimesyncEstimator
import com.shahbaz.controller.network.WifiCredentials
import com.shahbaz.controller.network.WifiSoftApNetwork
import com.shahbaz.controller.transport.ShahbazDtlsClient
import com.shahbaz.controller.transport.SocketDatagramTransport
import java.io.Closeable
import java.net.DatagramSocket
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/** A serialized DTLS/MAVLink executor. The client starts in observer mode. */
class ShahbazControllerConnection(context: Context, private val listener: Listener) : Closeable {
    interface Listener {
        fun onSnapshot(snapshot: ControllerSnapshot)
        fun onConnecting()
        fun onConnected()
        fun onDisconnected(reason: String?)
        fun onClockEstimate(estimate: TimesyncEstimator.Estimate)
    }

    private val appContext = context.applicationContext
    private val executor = Executors.newSingleThreadExecutor()
    private val running = AtomicBoolean(false)
    private val closed = AtomicBoolean(false)
    private val codec = MavlinkV2Codec()
    private val reducer = ControllerTelemetryReducer()
    private val timesync = TimesyncEstimator()
    private val claimRequested = AtomicBoolean(false)
    @Volatile private var session: ShahbazDtlsClient.Session? = null
    @Volatile private var network: WifiSoftApNetwork? = null
    @Volatile private var credentials: WifiCredentials? = null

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
        while (running.get() && !Thread.currentThread().isInterrupted) {
            val nowNs = SystemClock.elapsedRealtimeNanos()
            if (nowNs >= nextHeartbeatNs) {
                secure.send(codec.encode(gcsHeartbeat()))
                nextHeartbeatNs = nowNs + HEARTBEAT_INTERVAL_NS
            }
            if (nowNs >= nextTimesyncNs) {
                if (timesync.registerRequest(nowNs)) {
                    secure.send(codec.encode(Timesync(tc1 = 0L, ts1 = nowNs, targetSystem = 1u, targetComponent = 1u)))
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
                secure.send(codec.encode(claim))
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
                    if (estimate != null) listener.onClockEstimate(estimate)
                    reducer.onFrame(frame, receiveMs)?.let(listener::onSnapshot)
                }
            }
            listener.onSnapshot(reducer.tick(SystemClock.elapsedRealtime()))
        }
        secure.close()
        if (session === secure) session = null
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
        session?.close()
        session = null
        network?.close()
        network = null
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
        timesync.clear()
        executor.shutdownNow()
        listener.onDisconnected(null)
        listener.onSnapshot(reducer.reset())
    }

    companion object {
        private const val HEARTBEAT_INTERVAL_NS = 1_000_000_000L
        private const val TIMESYNC_INTERVAL_NS = 1_000_000_000L
        private const val RECEIVE_TIMEOUT_MS = 100
    }
}
