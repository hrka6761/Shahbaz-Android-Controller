package com.shahbaz.controller.mavlink

import com.divpundir.mavlink.api.MavEnumValue
import com.divpundir.mavlink.definitions.common.CommandLong
import com.divpundir.mavlink.definitions.common.MavCmd

/** Explicit v1 flight commands supported by the firmware message mapper. */
object FlightCommandFactory {
    const val ARM_COMMAND: UInt = 400u
    const val TAKEOFF_COMMAND: UInt = 22u
    const val LAND_COMMAND: UInt = 21u

    fun arm(): CommandLong = create(ARM_COMMAND, param1 = 1f)
    fun disarm(): CommandLong = create(ARM_COMMAND, param1 = 0f)

    fun takeoff(relativeAltitudeMeters: Float): CommandLong {
        require(relativeAltitudeMeters.isFinite() && relativeAltitudeMeters in 1f..3f) {
            "Takeoff altitude must be between 1 and 3 metres"
        }
        return create(TAKEOFF_COMMAND, param7 = relativeAltitudeMeters)
    }

    fun land(): CommandLong = create(LAND_COMMAND)

    private fun create(commandId: UInt, param1: Float = 0f, param7: Float = 0f) =
        CommandLong(
            targetSystem = 1u,
            targetComponent = 1u,
            command = MavEnumValue.fromValue<MavCmd>(commandId),
            confirmation = 0u,
            param1 = param1,
            param7 = param7,
        )
}
