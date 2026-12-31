package com.shahbaz.controller.transport

import org.bouncycastle.tls.DatagramTransport
import java.io.IOException
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.SocketTimeoutException

/**
 * DTLS datagram adapter for the connected UDP socket already bound to the
 * Android Network selected for the controller's WPA2 SoftAP.
 */
class SocketDatagramTransport(
    private val socket: DatagramSocket,
    private val datagramLimit: Int = 1200,
) : DatagramTransport {
    init {
        require(datagramLimit in 256..1200)
        require(socket.isConnected) { "UDP socket must be connected before DTLS" }
    }

    override fun getReceiveLimit(): Int = datagramLimit

    override fun getSendLimit(): Int = datagramLimit

    @Throws(IOException::class)
    override fun receive(buffer: ByteArray, offset: Int, length: Int, waitMillis: Int): Int {
        require(offset >= 0 && length >= 0 && offset + length <= buffer.size)
        if (length == 0) return 0
        if (waitMillis < 0) throw IllegalArgumentException("waitMillis must not be negative")

        socket.soTimeout = waitMillis
        val temporary = ByteArray(minOf(length, datagramLimit))
        val packet = DatagramPacket(temporary, temporary.size)
        return try {
            socket.receive(packet)
            if (packet.length > length) throw IOException("DTLS datagram exceeds receive buffer")
            System.arraycopy(packet.data, packet.offset, buffer, offset, packet.length)
            packet.length
        } catch (_: SocketTimeoutException) {
            -1
        }
    }

    @Throws(IOException::class)
    override fun send(buffer: ByteArray, offset: Int, length: Int) {
        require(offset >= 0 && length >= 0 && offset + length <= buffer.size)
        if (length == 0) return
        if (length > datagramLimit) throw IOException("DTLS datagram exceeds configured path MTU")
        socket.send(DatagramPacket(buffer, offset, length))
    }

    @Throws(IOException::class)
    override fun close() {
        socket.close()
    }
}
