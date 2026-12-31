package com.shahbaz.controller.mavlink

import com.shahbaz.controller.domain.ControlAccess
import com.shahbaz.controller.domain.ControllerSnapshot

/** Centralized authorization gate for outbound manual-control packets. */
object ManualControlSafetyPolicy {
    fun canTransmit(snapshot: ControllerSnapshot): Boolean =
        snapshot.connected &&
            snapshot.heartbeatValid &&
            snapshot.controlAccess == ControlAccess.OWNER
}

/**
 * No catch-up/burst behavior: after a delayed loop, send at most one packet and
 * schedule the next packet one interval after the actual send opportunity.
 */
class ManualControlRateGate(
    private val intervalNs: Long = 50_000_000L,
) {
    private var nextDeadlineNs = 0L

    init {
        require(intervalNs > 0L)
    }

    @Synchronized
    fun isDue(nowNs: Long): Boolean {
        require(nowNs >= 0L)
        if (nowNs < nextDeadlineNs) return false
        nextDeadlineNs = nowNs + intervalNs
        return true
    }

    @Synchronized
    fun reset() {
        nextDeadlineNs = 0L
    }
}
