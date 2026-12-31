package com.shahbaz.controller.mavlink

import com.divpundir.mavlink.api.MavBitmaskValue
import com.divpundir.mavlink.api.MavEnumValue
import com.divpundir.mavlink.definitions.minimal.Heartbeat
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

class MavlinkV2CodecTest {
    private val codec = MavlinkV2Codec()

    private fun heartbeat() = Heartbeat(
        type = MavEnumValue.fromValue(6u),
        autopilot = MavEnumValue.fromValue(8u),
        baseMode = MavBitmaskValue.fromValue(0u),
        customMode = 0u,
        systemStatus = MavEnumValue.fromValue(3u),
        mavlinkVersion = 3u,
    )

    @Test
    fun unsignedHeartbeatRoundTripsThroughGeneratedCommonDialect() {
        val wire = codec.encode(heartbeat())
        val decoded = codec.decodeDatagram(wire)
        assertEquals(1, decoded.size)
        assertTrue(decoded.single().message is Heartbeat)
        assertEquals(255, decoded.single().systemId.toInt())
        assertEquals(190, decoded.single().componentId.toInt())
    }

    @Test
    fun concatenatedFramesAreDecodedIndividually() {
        val first = codec.encode(heartbeat())
        val second = codec.encode(heartbeat())
        val decoded = codec.decodeDatagram(first + second)
        assertEquals(2, decoded.size)
        assertEquals(decoded[0].sequence.toInt() + 1, decoded[1].sequence.toInt())
    }

    @Test
    fun crcCorruptionIsRejected() {
        val wire = codec.encode(heartbeat())
        wire[wire.lastIndex] = (wire.last().toInt() xor 0x01).toByte()
        assertThrows(IOException::class.java) { codec.decodeDatagram(wire) }
    }

    @Test
    fun signedOrUnknownIncompatibilityFlagsAreRejected() {
        val wire = codec.encode(heartbeat())
        wire[2] = 0x01
        assertThrows(IOException::class.java) { codec.decodeDatagram(wire) }
    }

    @Test
    fun malformedAndOversizedDatagramsAreRejected() {
        assertThrows(IOException::class.java) { codec.decodeDatagram(byteArrayOf(0xfd.toByte())) }
        assertThrows(IOException::class.java) {
            codec.decodeDatagram(ByteArray(MavlinkV2Codec.MAX_DATAGRAM_BYTES + 1))
        }
        assertThrows(IOException::class.java) { codec.decodeDatagram(ByteArray(12)) }
    }
}
