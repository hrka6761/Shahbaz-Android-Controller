package com.shahbaz.controller.transport

import org.bouncycastle.tls.CipherSuite
import org.bouncycastle.tls.DTLSClientProtocol
import org.bouncycastle.tls.DTLSTransport
import org.bouncycastle.tls.PSKTlsClient
import org.bouncycastle.tls.ProtocolVersion
import org.bouncycastle.tls.TlsPSKIdentity
import org.bouncycastle.tls.TlsDHGroupVerifier
import org.bouncycastle.tls.crypto.DHStandardGroups
import org.bouncycastle.tls.crypto.impl.bc.BcTlsCrypto
import com.shahbaz.controller.network.WifiCredentials
import java.io.Closeable
import java.io.IOException
import java.security.SecureRandom
import java.util.concurrent.atomic.AtomicBoolean

/**
 * DTLS 1.2 client pinned to the only cipher suite configured by the firmware:
 * DHE-PSK / AES-128-GCM / SHA-256. It does not offer TLS or plaintext fallback.
 */
object ShahbazDtlsClient {
    private const val MAX_DTLS_DATAGRAM_BYTES = 1200

    @Throws(IOException::class)
    fun connect(
        credentials: WifiCredentials,
        socketTransport: SocketDatagramTransport,
    ): Session {
        credentials.validate().getOrElse {
            credentials.wipe()
            throw IOException(it.message, it)
        }

        val identityBytes = ("shahbaz:" + credentials.deviceId).toByteArray(Charsets.US_ASCII)
        val pskBytes = ByteArray(credentials.passphrase.size) { credentials.passphrase[it].code.toByte() }
        val identity = EphemeralPskIdentity(identityBytes, pskBytes)
        try {
            val crypto = BcTlsCrypto(SecureRandom())
            val tlsClient = object : PSKTlsClient(crypto, identity) {
                override fun getSupportedVersions(): Array<ProtocolVersion> =
                    arrayOf(ProtocolVersion.DTLSv12)

                override fun getSupportedCipherSuites(): IntArray =
                    intArrayOf(CipherSuite.TLS_DHE_PSK_WITH_AES_128_GCM_SHA256)

                // The firmware configures RFC 3526 MODP group 14 (2048-bit)
                // for DHE. Reject every other server-supplied DH group.
                override fun getDHGroupVerifier(): TlsDHGroupVerifier =
                    TlsDHGroupVerifier { group ->
                        group.p == DHStandardGroups.rfc3526_2048.p &&
                            group.g == DHStandardGroups.rfc3526_2048.g
                    }
            }

            val transport = DTLSClientProtocol().connect(tlsClient, socketTransport)
            return Session(transport, socketTransport)
        } catch (error: Exception) {
            try { socketTransport.close() } catch (_: Exception) { }
            if (error is IOException) throw error
            throw IOException("DTLS 1.2 PSK handshake failed", error)
        } finally {
            identity.clear()
            identityBytes.fill(0)
            pskBytes.fill(0)
            credentials.wipe()
        }
    }

    class Session internal constructor(
        private val dtls: DTLSTransport,
        private val socketTransport: SocketDatagramTransport,
    ) : Closeable {
        private val closed = AtomicBoolean(false)

        @Throws(IOException::class)
        fun send(datagram: ByteArray) {
            check(!closed.get()) { "DTLS session is closed" }
            require(datagram.isNotEmpty() && datagram.size <= MAX_DTLS_DATAGRAM_BYTES)
            dtls.send(datagram, 0, datagram.size)
        }

        @Throws(IOException::class)
        fun receive(waitMillis: Int): ByteArray? {
            check(!closed.get()) { "DTLS session is closed" }
            val buffer = ByteArray(MAX_DTLS_DATAGRAM_BYTES)
            val length = dtls.receive(buffer, 0, buffer.size, waitMillis)
            return if (length <= 0) null else buffer.copyOf(length)
        }

        override fun close() {
            if (closed.compareAndSet(false, true)) {
                try { dtls.close() } catch (_: Exception) { }
                try { socketTransport.close() } catch (_: Exception) { }
            }
        }
    }

    private class EphemeralPskIdentity(
        identity: ByteArray,
        psk: ByteArray,
    ) : TlsPSKIdentity {
        private val identityBytes = identity.copyOf()
        private val pskBytes = psk.copyOf()

        override fun skipIdentityHint() = Unit
        override fun notifyIdentityHint(psk_identity_hint: ByteArray?) = Unit
        override fun getPSKIdentity(): ByteArray = identityBytes.copyOf()
        override fun getPSK(): ByteArray = pskBytes.copyOf()

        fun clear() {
            identityBytes.fill(0)
            pskBytes.fill(0)
        }
    }
}
