package com.shahbaz.controller.network

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.wifi.WifiNetworkSpecifier
import java.io.Closeable
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.util.concurrent.atomic.AtomicBoolean

/** Requests a WPA2 SoftAP and binds UDP to that exact Android Network. */
class WifiSoftApNetwork(context: Context, private val listener: Listener) : Closeable {
    interface Listener {
        fun onSocketReady(socket: DatagramSocket)
        fun onUnavailable(reason: String)
        fun onLost()
    }

    private val connectivity =
        context.applicationContext.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
    private val closed = AtomicBoolean(false)
    private val requestStarted = AtomicBoolean(false)
    @Volatile private var callback: ConnectivityManager.NetworkCallback? = null
    @Volatile private var socket: DatagramSocket? = null

    fun request(credentials: WifiCredentials, host: String = DEFAULT_CONTROLLER_ADDRESS, port: Int = DEFAULT_CONTROLLER_PORT) {
        check(!closed.get()) { "Network request is closed" }
        check(requestStarted.compareAndSet(false, true)) { "Wi-Fi network request already started" }
        credentials.validate().getOrElse {
            requestStarted.set(false)
            throw it
        }
        require(port in 1..65535)
        val address = InetAddress.getByName(host)
        require(address is java.net.Inet4Address) { "Controller address must be IPv4" }

        // WifiNetworkSpecifier takes a String; this value is transient and never persisted/logged.
        val passphrase = credentials.passphrase.concatToString()
        val specifier = WifiNetworkSpecifier.Builder()
            .setSsid(credentials.ssid)
            .setWpa2Passphrase(passphrase)
            .build()
        val request = NetworkRequest.Builder()
            .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
            .setNetworkSpecifier(specifier)
            .removeCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            .build()

        val networkCallback = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                if (closed.get() || socket != null) return
                val udp = DatagramSocket(null)
                try {
                    udp.bind(InetSocketAddress(0))
                    // Bind before connect: the UDP socket cannot fall back to cellular/default routing.
                    network.bindSocket(udp)
                    udp.connect(InetSocketAddress(address, port))
                    synchronized(this@WifiSoftApNetwork) {
                        if (closed.get() || socket != null) {
                            udp.close()
                            return
                        }
                        socket = udp
                    }
                    listener.onSocketReady(udp)
                } catch (error: Exception) {
                    udp.close()
                    if (!closed.get()) {
                        listener.onUnavailable("Could not bind UDP to selected Wi-Fi: ${error.message}")
                    }
                }
            }

            override fun onUnavailable() {
                if (!closed.get()) listener.onUnavailable("Selected controller Wi-Fi network is unavailable")
            }

            override fun onLost(network: Network) {
                synchronized(this@WifiSoftApNetwork) {
                    socket?.close()
                    socket = null
                }
                if (!closed.get()) listener.onLost()
            }
        }
        callback = networkCallback
        try {
            connectivity.requestNetwork(request, networkCallback, NETWORK_REQUEST_TIMEOUT_MS)
        } catch (error: Exception) {
            callback = null
            throw error
        }
    }

    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        synchronized(this) {
            socket?.close()
            socket = null
        }
        callback?.let { try { connectivity.unregisterNetworkCallback(it) } catch (_: Exception) { } }
        callback = null
    }

    companion object {
        const val DEFAULT_CONTROLLER_ADDRESS = "192.168.4.1"
        const val DEFAULT_CONTROLLER_PORT = 14550
        private const val NETWORK_REQUEST_TIMEOUT_MS = 30_000
    }
}
