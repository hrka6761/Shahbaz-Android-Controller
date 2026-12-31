package com.shahbaz.controller.mavlink

import com.divpundir.mavlink.api.MavMessage
import com.divpundir.mavlink.connection.MavRawFrame
import com.divpundir.mavlink.definitions.common.CommonDialect
import java.io.IOException

/**
 * Bounded MAVLink 2 framing and CRC validation using the generated common
 * dialect metadata; no local CRC-extra table or handwritten serializer.
 *
 * The link is already authenticated by DTLS. This codec accepts only unsigned
 * MAVLink 2 frames and rejects all incompatibility flags (including signing).
 */
class MavlinkV2Codec(
    private val systemId: UByte = 255u,
    private val componentId: UByte = 190u,
) {
    data class Frame(
        val sequence: UByte,
        val systemId: UByte,
        val componentId: UByte,
        val messageId: UInt,
        val message: MavMessage<*>,
    )

    data class EncodedPacket(val sequence: UByte, val bytes: ByteArray)

    private var nextSequence: Int = 0

    @Synchronized
    fun encode(message: MavMessage<*>): ByteArray = encodeWithSequence(message).bytes

    @Synchronized
    fun encodeWithSequence(message: MavMessage<*>): EncodedPacket {
        val sequence = nextSequence.toUByte()
        val companion = message.instanceCompanion
        val frame = MavRawFrame.createUnsignedV2(
            sequence,
            systemId,
            componentId,
            companion.id,
            message.serializeV2(),
            companion.crcExtra,
        )
        nextSequence = (nextSequence + 1) and 0xff
        return EncodedPacket(sequence, frame.rawBytes)
    }

    @Throws(IOException::class)
    fun decodeDatagram(datagram: ByteArray): List<Frame> {
        if (datagram.isEmpty() || datagram.size > MAX_DATAGRAM_BYTES) {
            throw IOException("Invalid MAVLink datagram length")
        }
        val result = ArrayList<Frame>(4)
        var offset = 0
        while (offset < datagram.size) {
            val remaining = datagram.size - offset
            if (remaining < MAVLINK_V2_HEADER_AND_CRC_BYTES) {
                throw IOException("Truncated MAVLink 2 header")
            }
            if ((datagram[offset].toInt() and 0xff) != MAVLINK_V2_STX) {
                throw IOException("MAVLink 2 start marker mismatch")
            }
            val payloadLength = datagram[offset + 1].toInt() and 0xff
            val incompatFlags = datagram[offset + 2].toInt() and 0xff
            if (incompatFlags != 0) {
                throw IOException("Signed/unknown MAVLink incompatibility flags are not accepted")
            }
            val frameLength = MAVLINK_V2_HEADER_BYTES + payloadLength + MAVLINK_CRC_BYTES
            if (frameLength > remaining || frameLength > MAX_FRAME_BYTES) {
                throw IOException("Truncated or oversized MAVLink 2 frame")
            }

            val rawBytes = datagram.copyOfRange(offset, offset + frameLength)
            val raw = try {
                MavRawFrame.fromV2Bytes(rawBytes)
            } catch (error: Exception) {
                throw IOException("Malformed MAVLink 2 frame", error)
            }
            val companion = CommonDialect.resolveCompanionOrNull(raw.messageId)
                ?: throw IOException("Unsupported MAVLink message id ${raw.messageId}")
            if (!raw.validateCrc(companion.crcExtra)) {
                throw IOException("MAVLink CRC validation failed")
            }
            val message = try {
                companion.deserialize(raw.payload)
            } catch (error: Exception) {
                throw IOException("MAVLink payload decode failed", error)
            }
            result += Frame(raw.seq, raw.systemId, raw.componentId, raw.messageId, message)
            offset += frameLength
            if (result.size > MAX_FRAMES_PER_DATAGRAM) {
                throw IOException("Too many MAVLink frames in one datagram")
            }
        }
        return result
    }

    companion object {
        const val MAX_DATAGRAM_BYTES = 1200
        const val MAX_FRAMES_PER_DATAGRAM = 8
        private const val MAVLINK_V2_STX = 0xfd
        private const val MAVLINK_V2_HEADER_BYTES = 10
        private const val MAVLINK_V2_HEADER_AND_CRC_BYTES = 12
        private const val MAVLINK_CRC_BYTES = 2
        private const val MAX_FRAME_BYTES = 280
    }
}
