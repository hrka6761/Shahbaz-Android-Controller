package com.shahbaz.controller.mavlink

import com.divpundir.mavlink.definitions.common.Altitude
import com.divpundir.mavlink.definitions.common.CommandAck
import com.divpundir.mavlink.definitions.common.DistanceSensor
import com.divpundir.mavlink.definitions.common.HighresImu
import com.divpundir.mavlink.definitions.common.HygrometerSensor
import com.divpundir.mavlink.definitions.common.NamedValueFloat
import com.divpundir.mavlink.definitions.common.NamedValueInt
import com.divpundir.mavlink.definitions.common.ScaledPressure
import com.divpundir.mavlink.definitions.minimal.Heartbeat
import com.shahbaz.controller.domain.ControlAccess
import com.shahbaz.controller.domain.ControllerSnapshot
import com.shahbaz.controller.domain.SensorReading
import com.shahbaz.controller.domain.SignalQuality
import com.shahbaz.controller.domain.TelemetrySample

/** Reduces only messages from the configured FC identity; freshness uses local monotonic arrival time. */
class ControllerTelemetryReducer(
    private val targetSystemId: UByte = 1u,
    private val targetComponentId: UByte = 1u,
    private val freshnessMs: Long = 2_000L,
) {
    private var snapshot = ControllerSnapshot.Disconnected
    private var lastHeartbeatElapsedMs = 0L
    private var lastLinkMetricsElapsedMs = 0L
    private val sensors = linkedMapOf<String, SensorReading>()

    fun onFrame(frame: MavlinkV2Codec.Frame, nowElapsedMs: Long): ControllerSnapshot? {
        if (frame.systemId != targetSystemId || frame.componentId != targetComponentId) return null

        // Except for HEARTBEAT itself, no frame may establish or refresh live
        // state before a fresh FC heartbeat has authenticated the peer identity.
        if (frame.message !is Heartbeat &&
            (lastHeartbeatElapsedMs == 0L ||
                nowElapsedMs < lastHeartbeatElapsedMs ||
                nowElapsedMs - lastHeartbeatElapsedMs > HEARTBEAT_TIMEOUT_MS)) {
            return null
        }

        when (val message = frame.message) {
            is Heartbeat -> {
                lastHeartbeatElapsedMs = nowElapsedMs
                snapshot = snapshot.copy(
                    connected = true,
                    heartbeatValid = true,
                    isArmed = (message.baseMode.value.toInt() and MAV_MODE_FLAG_SAFETY_ARMED) != 0,
                    controlAccess = if (snapshot.controlAccess == ControlAccess.OWNER)
                        ControlAccess.OWNER else ControlAccess.OBSERVER,
                )
            }
            is CommandAck -> {
                // The firmware sends command acknowledgements to the MAVLink
                // source IDs of the requesting GCS. Never grant ownership from
                // an ACK addressed to another system/component or a broadcast.
                if (message.command.value == CONTROL_CLAIM_COMMAND &&
                    message.targetSystem.toInt() == GCS_SYSTEM_ID.toInt() &&
                    message.targetComponent.toInt() == GCS_COMPONENT_ID.toInt()) {
                    snapshot = snapshot.copy(
                        controlAccess = if (message.result.value == MAV_RESULT_ACCEPTED)
                            ControlAccess.OWNER else ControlAccess.OBSERVER,
                    )
                }
            }
            is Altitude -> snapshot = snapshot.copy(
                relativeAltitudeMeters = message.altitudeRelative.toDouble().fresh(nowElapsedMs),
            )
            is NamedValueInt -> when (message.name.trimEnd('\u0000')) {
                "FLIGHT_MS" -> if (message.value >= 0)
                    snapshot = snapshot.copy(flightTimeMs = message.value.toLong())
                "WIFI_QUAL" -> {
                    lastLinkMetricsElapsedMs = nowElapsedMs
                    snapshot = snapshot.copy(signalQuality = when (message.value) {
                        1 -> SignalQuality.GOOD
                        2 -> SignalQuality.WEAK
                        3 -> SignalQuality.CRITICAL
                        else -> SignalQuality.UNKNOWN
                    })
                }
            }
            is NamedValueFloat -> if (message.name.trimEnd('\u0000') == "WIFI_RSSI") {
                lastLinkMetricsElapsedMs = nowElapsedMs
                snapshot = snapshot.copy(rssiDbm = message.value.takeIf {
                    it.isFinite() && it in -127.0f..0.0f
                }?.toInt())
            }
            is HighresImu -> {
                addSensor("شتاب X", message.xacc.toDouble(), "m/s²", nowElapsedMs)
                addSensor("شتاب Y", message.yacc.toDouble(), "m/s²", nowElapsedMs)
                addSensor("شتاب Z", message.zacc.toDouble(), "m/s²", nowElapsedMs)
                addSensor("ژیروسکوپ X", message.xgyro.toDouble(), "rad/s", nowElapsedMs)
                addSensor("ژیروسکوپ Y", message.ygyro.toDouble(), "rad/s", nowElapsedMs)
                addSensor("ژیروسکوپ Z", message.zgyro.toDouble(), "rad/s", nowElapsedMs)
                snapshot = snapshot.copy(sensors = sensors.values.toList())
            }
            is ScaledPressure -> {
                addSensor("فشار", message.pressAbs.toDouble(), "hPa", nowElapsedMs)
                addSensor("دمای فشارسنج", message.temperature.toDouble() / 100.0, "°C", nowElapsedMs)
                snapshot = snapshot.copy(sensors = sensors.values.toList())
            }
            is DistanceSensor -> {
                if (message.currentDistance.toInt() != 0xffff)
                    addSensor("فاصله", message.currentDistance.toDouble() / 100.0, "m", nowElapsedMs)
                else invalidateSensor("فاصله", "سنسور فاصله مقدار نامعتبر گزارش کرد")
                snapshot = snapshot.copy(sensors = sensors.values.toList())
            }
            is HygrometerSensor -> {
                addSensor("دمای محیط", message.temperature.toDouble() / 100.0, "°C", nowElapsedMs)
                addSensor("رطوبت", message.humidity.toDouble() / 100.0, "%", nowElapsedMs)
                snapshot = snapshot.copy(sensors = sensors.values.toList())
            }
        }
        return snapshot
    }

    fun tick(nowElapsedMs: Long): ControllerSnapshot {
        if (lastHeartbeatElapsedMs == 0L || nowElapsedMs < lastHeartbeatElapsedMs ||
            nowElapsedMs - lastHeartbeatElapsedMs > HEARTBEAT_TIMEOUT_MS) {
            snapshot = snapshot.copy(
                connected = false,
                heartbeatValid = false,
                signalQuality = SignalQuality.UNKNOWN,
                rssiDbm = null,
                flightTimeMs = null,
                controlAccess = ControlAccess.NOT_GRANTED,
                isArmed = null,
            )
        } else if (lastLinkMetricsElapsedMs == 0L ||
            nowElapsedMs < lastLinkMetricsElapsedMs ||
            nowElapsedMs - lastLinkMetricsElapsedMs > HEARTBEAT_TIMEOUT_MS) {
            snapshot = snapshot.copy(
                signalQuality = SignalQuality.UNKNOWN,
                rssiDbm = null,
            )
        }
        return snapshot
    }

    fun current(): ControllerSnapshot = snapshot

    fun reset(): ControllerSnapshot {
        snapshot = ControllerSnapshot.Disconnected
        lastHeartbeatElapsedMs = 0L
        lastLinkMetricsElapsedMs = 0L
        sensors.clear()
        return snapshot
    }

    private fun addSensor(name: String, value: Double, unit: String, nowElapsedMs: Long) {
        sensors[name] = if (value.isFinite()) {
            SensorReading(name, TelemetrySample.Fresh(value, nowElapsedMs, freshnessMs), unit)
        } else {
            SensorReading(name, TelemetrySample.Invalid("non-finite telemetry"), unit)
        }
    }

    private fun invalidateSensor(name: String, reason: String) {
        val unit = sensors[name]?.unit ?: ""
        sensors[name] = SensorReading(name, TelemetrySample.Invalid(reason), unit)
    }

    private fun Double.fresh(nowElapsedMs: Long): TelemetrySample<Double> =
        if (isFinite()) TelemetrySample.Fresh(this, nowElapsedMs, freshnessMs)
        else TelemetrySample.Invalid("non-finite altitude")

    companion object {
        const val CONTROL_CLAIM_COMMAND: UInt = 31_000u
        const val MAV_RESULT_ACCEPTED: UInt = 0u
        const val GCS_SYSTEM_ID: UByte = 255u
        const val GCS_COMPONENT_ID: UByte = 190u
        const val MAV_MODE_FLAG_SAFETY_ARMED: Int = 128
        const val HEARTBEAT_TIMEOUT_MS = 3_000L
    }
}
