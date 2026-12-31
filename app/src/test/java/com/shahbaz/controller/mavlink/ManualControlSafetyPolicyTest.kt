package com.shahbaz.controller.mavlink

import com.shahbaz.controller.domain.ControlAccess
import com.shahbaz.controller.domain.ControllerSnapshot
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ManualControlSafetyPolicyTest {
    @Test
    fun onlyConnectedHeartbeatFreshOwnerMaySend() {
        val owner = ControllerSnapshot.Disconnected.copy(
            connected = true,
            heartbeatValid = true,
            controlAccess = ControlAccess.OWNER,
        )
        assertTrue(ManualControlSafetyPolicy.canTransmit(owner))
        assertFalse(ManualControlSafetyPolicy.canTransmit(owner.copy(controlAccess = ControlAccess.OBSERVER)))
        assertFalse(ManualControlSafetyPolicy.canTransmit(owner.copy(heartbeatValid = false)))
        assertFalse(ManualControlSafetyPolicy.canTransmit(owner.copy(connected = false)))
        assertFalse(ManualControlSafetyPolicy.canTransmit(ControllerSnapshot.Disconnected))
    }

    @Test
    fun sendsAt20HzWithoutCatchUpBursts() {
        val gate = ManualControlRateGate()
        assertTrue(gate.isDue(1_000_000_000L))
        assertFalse(gate.isDue(1_049_999_999L))
        assertTrue(gate.isDue(1_050_000_000L))

        // A delayed worker emits one packet and moves the deadline forward.
        assertTrue(gate.isDue(2_000_000_000L))
        assertFalse(gate.isDue(2_000_000_001L))
        assertTrue(gate.isDue(2_050_000_000L))
    }

    @Test
    fun resetAllowsFirstPacketImmediatelyAfterExplicitReenable() {
        val gate = ManualControlRateGate()
        assertTrue(gate.isDue(100L))
        assertFalse(gate.isDue(101L))
        gate.reset()
        assertTrue(gate.isDue(101L))
    }
}
