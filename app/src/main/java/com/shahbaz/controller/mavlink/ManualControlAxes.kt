package com.shahbaz.controller.mavlink

import com.divpundir.mavlink.definitions.common.ManualControl
import kotlin.math.roundToInt

/**
 * Normalized manual axes. Values use the firmware ManualControl gate contract;
 * this type does not represent ARM, takeoff, or landing commands.
 */
data class ManualControlAxes(
    val roll: Float = 0f,
    val pitch: Float = 0f,
    val yaw: Float = 0f,
    val throttle: Float = 0.5f,
) {
    init {
        require(roll.isFinite() && roll in -1f..1f)
        require(pitch.isFinite() && pitch in -1f..1f)
        require(yaw.isFinite() && yaw in -1f..1f)
        require(throttle.isFinite() && throttle in 0f..1f)
    }

    fun toMavlink(targetSystem: UByte = 1u): ManualControl = ManualControl(
        target = targetSystem,
        x = (pitch * 1000f).roundToInt().toShort(),
        y = (roll * 1000f).roundToInt().toShort(),
        z = (throttle * 1000f).roundToInt().toShort(),
        r = (yaw * 1000f).roundToInt().toShort(),
        buttons = 0u,
        buttons2 = 0u,
        enabledExtensions = 0u,
    )

    companion object {
        val NeutralAltitudeHold = ManualControlAxes()
    }
}

/** Extends the MAVLink 8-bit packet sequence like the firmware peer tracker. */
class MavlinkTxSequenceExtender {
    private var initialized = false
    private var previous = 0
    private var extended = 0L

    @Synchronized
    fun observe(sequence: UByte): Long {
        val current = sequence.toInt()
        if (!initialized) {
            initialized = true
            previous = current
            extended = current.toLong()
            return extended
        }
        val delta = (current - previous + 256) and 0xff
        require(delta in 1..127) { "MAVLink TX sequence repeated or moved backwards" }
        previous = current
        extended += delta
        return extended
    }

    @Synchronized
    fun reset() {
        initialized = false
        previous = 0
        extended = 0L
    }
}
