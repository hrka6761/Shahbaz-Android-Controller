package com.shahbaz.controller.mavlink

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class FlightCommandFactoryTest {
    @Test
    fun armAndDisarmUseStandardMavlinkCommand() {
        val arm = FlightCommandFactory.arm()
        val disarm = FlightCommandFactory.disarm()
        assertEquals(400, arm.command.value.toInt())
        assertEquals(1f, arm.param1)
        assertEquals(400, disarm.command.value.toInt())
        assertEquals(0f, disarm.param1)
        assertEquals(1, arm.targetSystem.toInt())
        assertEquals(1, arm.targetComponent.toInt())
    }

    @Test
    fun takeoffUsesValidatedRelativeAltitudeInParamSeven() {
        val takeoff = FlightCommandFactory.takeoff(2f)
        assertEquals(22, takeoff.command.value.toInt())
        assertEquals(2f, takeoff.param7)
        assertThrows(IllegalArgumentException::class.java) { FlightCommandFactory.takeoff(0.9f) }
        assertThrows(IllegalArgumentException::class.java) { FlightCommandFactory.takeoff(3.1f) }
        assertThrows(IllegalArgumentException::class.java) { FlightCommandFactory.takeoff(Float.NaN) }
    }

    @Test
    fun landUsesStandardMavlinkCommandWithoutParameters() {
        val land = FlightCommandFactory.land()
        assertEquals(21, land.command.value.toInt())
        assertEquals(0f, land.param1)
        assertEquals(0f, land.param7)
    }
}
