package com.shahbaz.controller.mavlink

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class ManualControlAxesTest {
    @Test
    fun mapsNormalizedAxesToFirmwareMavlinkAxisConvention() {
        val message = ManualControlAxes(
            roll = 0.25f,
            pitch = -0.5f,
            yaw = 1f,
            throttle = 0.75f,
        ).toMavlink()
        assertEquals(1, message.target.toInt())
        assertEquals(-500, message.x.toInt())
        assertEquals(250, message.y.toInt())
        assertEquals(750, message.z.toInt())
        assertEquals(1000, message.r.toInt())
        assertEquals(0, message.buttons.toInt())

        val decoded = MavlinkV2Codec().decodeDatagram(MavlinkV2Codec().encode(message))
            .single().message as com.divpundir.mavlink.definitions.common.ManualControl
        assertEquals(-500, decoded.x.toInt())
        assertEquals(250, decoded.y.toInt())
        assertEquals(750, decoded.z.toInt())
        assertEquals(1000, decoded.r.toInt())
    }

    @Test
    fun defaultNeutralCommandIsAltitudeHold() {
        val message = ManualControlAxes.NeutralAltitudeHold.toMavlink()
        assertEquals(0, message.x.toInt())
        assertEquals(0, message.y.toInt())
        assertEquals(0, message.r.toInt())
        assertEquals(500, message.z.toInt())
    }

    @Test
    fun invalidAxesAreRejectedInsteadOfSilentlyClamped() {
        assertThrows(IllegalArgumentException::class.java) { ManualControlAxes(roll = 1.01f) }
        assertThrows(IllegalArgumentException::class.java) { ManualControlAxes(throttle = -0.01f) }
        assertThrows(IllegalArgumentException::class.java) { ManualControlAxes(pitch = Float.NaN) }
    }

    @Test
    fun sequenceExtenderTracksFirmwareModuloWindow() {
        val tracker = MavlinkTxSequenceExtender()
        assertEquals(254L, tracker.observe(254u))
        assertEquals(255L, tracker.observe(255u))
        assertEquals(256L, tracker.observe(0u))
        assertEquals(257L, tracker.observe(1u))
        assertThrows(IllegalArgumentException::class.java) { tracker.observe(1u) }
    }
}
