package com.shahbaz.controller.transport

import com.shahbaz.controller.network.WifiCredentials
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.io.IOException
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.util.concurrent.TimeUnit

/**
 * Cross-library integration check: Bouncy Castle client -> pinned Mbed TLS
 * DTLS server, using the exact RFC3526 group-14 DHE-PSK AES-128-GCM profile.
 *
 * CI builds the Mbed TLS 3.6.4 ssl_server2 reference server from its release
 * tag and passes its executable/parameters through environment variables.
 */
class ShahbazDtlsInteropTest {
    private val validPassphrase = "0123456789abcdef0123456789abcdef"
    private val validDeviceId = "test-device"

    @Test
    fun completesPinnedDtls12HandshakeAndExchangesEncryptedData() {
        val server = startServer()
        try {
            val socket = connectedSocket(server.port)
            val credentials = WifiCredentials(
                ssid = "SHAHBAZ_TEST",
                passphrase = validPassphrase.toCharArray(),
                deviceId = validDeviceId,
            )

            val session = ShahbazDtlsClient.connect(
                credentials,
                SocketDatagramTransport(socket),
            )
            try {
                val request = "SHAHBAZ-DTLS-INTEROP-PING\n".toByteArray(Charsets.US_ASCII)
                session.send(request)
                val response = session.receive(5_000)
                assertNotNull("Mbed TLS server did not return encrypted application data", response)
                val text = response!!.toString(Charsets.US_ASCII)
                assertTrue(
                    "The negotiated cipher suite was not the firmware DHE-PSK profile: $text",
                    text.contains("TLS-DHE-PSK-WITH-AES-128-GCM-SHA256"),
                )

                val serverLog = server.log.readText()
                assertTrue(
                    "Mbed TLS did not confirm a DTLS 1.2 session: $serverLog",
                    serverLog.contains("DTLSv1.2"),
                )
                assertTrue(
                    "Mbed TLS did not confirm RFC 3526 group-14 DH parameters: $serverLog",
                    serverLog.contains("DHE-PSK-WITH-AES-128-GCM-SHA256"),
                )
            } finally {
                session.close()
            }
        } finally {
            server.close()
        }
    }

    @Test
    fun rejectsWrongPskWithoutFallback() {
        val server = startServer()
        try {
            val socket = connectedSocket(server.port)
            val badCredentials = WifiCredentials(
                ssid = "SHAHBAZ_TEST",
                passphrase = "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa".toCharArray(),
                deviceId = validDeviceId,
            )

            val error = runCatching {
                ShahbazDtlsClient.connect(
                    badCredentials,
                    SocketDatagramTransport(socket),
                )
            }.exceptionOrNull()

            assertTrue(
                "A wrong PSK must fail the DTLS handshake; result was $error",
                error is IOException,
            )
            assertTrue(badCredentials.passphrase.all { it == '\u0000' })
        } finally {
            server.close()
        }
    }

    @Test
    fun rejectsUnknownPskIdentityWithoutFallback() {
        val server = startServer()
        try {
            val socket = connectedSocket(server.port)
            val badIdentity = WifiCredentials(
                ssid = "SHAHBAZ_TEST",
                passphrase = validPassphrase.toCharArray(),
                deviceId = "other-device",
            )

            val error = runCatching {
                ShahbazDtlsClient.connect(
                    badIdentity,
                    SocketDatagramTransport(socket),
                )
            }.exceptionOrNull()

            assertTrue(
                "An unknown PSK identity must fail the DTLS handshake; result was $error",
                error is IOException,
            )
            assertTrue(badIdentity.passphrase.all { it == '\u0000' })
        } finally {
            server.close()
        }
    }

    private fun connectedSocket(port: Int): DatagramSocket =
        DatagramSocket().apply {
            connect(InetSocketAddress(InetAddress.getByName("127.0.0.1"), port))
        }

    private fun startServer(): TestServer {
        val binaryPath = System.getenv("SHAHBAZ_MBEDTLS_SERVER")
        val dhParamsPath = System.getenv("SHAHBAZ_MBEDTLS_DH_PARAMS")
        assumeTrue("Pinned Mbed TLS interop server is configured only in CI", !binaryPath.isNullOrBlank())
        assumeTrue("RFC3526 DH parameters are configured only in CI", !dhParamsPath.isNullOrBlank())
        val binary = File(binaryPath!!)
        val dhParams = File(dhParamsPath!!)
        assumeTrue("Mbed TLS ssl_server2 binary is missing", binary.canExecute())
        assumeTrue("RFC3526 parameter file is missing", dhParams.isFile)

        val port = DatagramSocket(0).use { it.localPort }
        val log = File.createTempFile("shahbaz-mbedtls-dtls-", ".log")
        val pskHex = validPassphrase.toByteArray(Charsets.US_ASCII)
            .joinToString("") { byte -> "%02x".format(byte.toInt() and 0xff) }

        val process = ProcessBuilder(
            binary.absolutePath,
            "server_addr=127.0.0.1",
            "server_port=$port",
            "force_version=dtls12",
            "force_ciphersuite=TLS-DHE-PSK-WITH-AES-128-GCM-SHA256",
            "psk=$pskHex",
            "psk_identity=shahbaz:$validDeviceId",
            "dhm_file=${dhParams.absolutePath}",
            "cookies=1",
            "exchanges=1",
            "dtls_mtu=1200",
        ).redirectErrorStream(true).redirectOutput(log).start()

        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10)
        while (System.nanoTime() < deadline) {
            val output = log.takeIf { it.isFile }?.readText().orEmpty()
            if (output.contains("Waiting for a remote connection")) {
                return TestServer(process, port, log)
            }
            if (!process.isAlive) {
                System.err.println("Mbed TLS ssl_server2 exited before bind. Full server log:\\n$output")
                throw IOException("Mbed TLS test server exited before bind: $output")
            }
            Thread.sleep(25)
        }
        process.destroyForcibly()
        throw IOException("Mbed TLS test server did not become ready: ${log.readText()}")
    }

    private data class TestServer(
        val process: Process,
        val port: Int,
        val log: File,
    ) : AutoCloseable {
        override fun close() {
            if (process.isAlive) {
                process.destroy()
                if (!process.waitFor(2, TimeUnit.SECONDS)) {
                    process.destroyForcibly()
                    process.waitFor(2, TimeUnit.SECONDS)
                }
            }
            log.delete()
        }
    }
}
