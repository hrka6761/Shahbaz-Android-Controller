package com.shahbaz.controller.domain

/**
 * A reading is either fresh, explicitly invalid, or unavailable.
 * Invalid and unavailable values intentionally carry no previous numeric value.
 */
sealed interface TelemetrySample<out T> {
    data class Fresh<T>(
        val value: T,
        val sampleTimeElapsedMs: Long,
        val maxAgeMs: Long,
    ) : TelemetrySample<T>
    data class Invalid(val reason: String) : TelemetrySample<Nothing>
    data object Unavailable : TelemetrySample<Nothing>
}
enum class SignalQuality { GOOD, WEAK, CRITICAL, UNKNOWN }
enum class ControlAccess { OWNER, OBSERVER, NOT_GRANTED }
data class SensorReading(
    val name: String,
    val sample: TelemetrySample<Double>,
    val unit: String,
)
data class ControllerSnapshot(
    val connected: Boolean,
    val heartbeatValid: Boolean,
    val signalQuality: SignalQuality,
    val rssiDbm: Int?,
    val controlAccess: ControlAccess,
    val isArmed: Boolean?,
    val relativeAltitudeMeters: TelemetrySample<Double>,
    val flightTimeMs: Long?,
    val sensors: List<SensorReading>,
) {
    companion object {
        val Disconnected = ControllerSnapshot(
            connected = false,
            heartbeatValid = false,
            signalQuality = SignalQuality.UNKNOWN,
            rssiDbm = null,
            controlAccess = ControlAccess.NOT_GRANTED,
            isArmed = null,
            relativeAltitudeMeters = TelemetrySample.Unavailable,
            flightTimeMs = null,
            sensors = emptyList(),
        )
    }
}
