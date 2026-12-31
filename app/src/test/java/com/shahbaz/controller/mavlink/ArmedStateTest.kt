package com.shahbaz.controller.mavlink

import com.divpundir.mavlink.api.MavBitmaskValue
import com.divpundir.mavlink.api.MavEnumValue
import com.divpundir.mavlink.definitions.minimal.Heartbeat
import org.junit.Assert.assertEquals
import org.junit.Test

class ArmedStateTest {
    @Test
    fun readsArmedBitFromAuthenticatedFcHeartbeat() {
        val reducer = ControllerTelemetryReducer()
        fun frame(baseMode: UInt) = MavlinkV2Codec.Frame(
            sequence = 1u,
            systemId = 1u,
            componentId = 1u,
            messageId = 0u,
            message = Heartbeat(
                type = MavEnumValue.fromValue(2u),
                autopilot = MavEnumValue.fromValue(3u),
                baseMode = MavBitmaskValue.fromValue(baseMode),
                systemStatus = MavEnumValue.fromValue(3u),
                mavlinkVersion = 3u,
            ),
        )
        assertEquals(false, reducer.onFrame(frame(0u), 1000L)?.isArmed)
        assertEquals(true, reducer.onFrame(frame(128u), 1100L)?.isArmed)
    }
}
