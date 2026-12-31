package com.shahbaz.controller.mavlink

import com.divpundir.mavlink.api.MavBitmaskValue
import com.divpundir.mavlink.api.MavEnumValue
import com.divpundir.mavlink.definitions.common.Altitude
import com.divpundir.mavlink.definitions.common.CommandAck
import com.divpundir.mavlink.definitions.common.NamedValueFloat
import com.divpundir.mavlink.definitions.common.NamedValueInt
import com.divpundir.mavlink.definitions.minimal.Heartbeat
import com.shahbaz.controller.domain.ControlAccess
import com.shahbaz.controller.domain.SignalQuality
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ControllerTelemetryReducerTest {
    private val reducer = ControllerTelemetryReducer()
    private fun frame(message: com.divpundir.mavlink.api.MavMessage<*>) =
        MavlinkV2Codec.Frame(1u, 1u, 1u, message.instanceCompanion.id, message)

    @Test
    fun heartbeatEstablishesObserverConnection() {
        val result = reducer.onFrame(frame(Heartbeat(
            type = MavEnumValue.fromValue(2u),
            autopilot = MavEnumValue.fromValue(3u),
            baseMode = MavBitmaskValue.fromValue(0u),
            systemStatus = MavEnumValue.fromValue(3u),
            mavlinkVersion = 3u,
        )), 1000L)!!
        assertTrue(result.connected)
        assertTrue(result.heartbeatValid)
        assertEquals(ControlAccess.OBSERVER, result.controlAccess)
    }

    @Test
    fun unrelatedSourceCannotUpdateControllerState() {
        assertEquals(null, reducer.onFrame(frame(Heartbeat()).copy(systemId = 42u), 1000L))
        assertFalse(reducer.current().connected)
    }

    @Test
    fun altitudeRejectsNonFiniteValues() {
        reducer.onFrame(frame(Heartbeat()), 900L)
        assertTrue(reducer.onFrame(frame(Altitude(altitudeRelative = 12.5f)), 1000L)!!
            .relativeAltitudeMeters is com.shahbaz.controller.domain.TelemetrySample.Fresh)
        assertTrue(reducer.onFrame(frame(Altitude(altitudeRelative = Float.NaN)), 1100L)!!
            .relativeAltitudeMeters is com.shahbaz.controller.domain.TelemetrySample.Invalid)
    }

    @Test
    fun parsesFlightTimeSignalQualityAndRssi() {
        reducer.onFrame(frame(Heartbeat()), 900L)
        reducer.onFrame(frame(NamedValueInt(name = "FLIGHT_MS", value = 65_000)), 1000L)
        reducer.onFrame(frame(NamedValueInt(name = "WIFI_QUAL", value = 3)), 1000L)
        val result = reducer.onFrame(frame(NamedValueFloat(name = "WIFI_RSSI", value = -74f)), 1000L)!!
        assertEquals(65_000L, result.flightTimeMs)
        assertEquals(SignalQuality.CRITICAL, result.signalQuality)
        assertEquals(-74, result.rssiDbm)
    }

    @Test
    fun controlClaimAckGrantsOwnershipOnlyWhenAddressedToThisGcs() {
        reducer.onFrame(frame(Heartbeat()), 1000L)
        val wrongTarget = CommandAck(
            command = MavEnumValue.fromValue(ControllerTelemetryReducer.CONTROL_CLAIM_COMMAND),
            result = MavEnumValue.fromValue(ControllerTelemetryReducer.MAV_RESULT_ACCEPTED),
            targetSystem = 42u,
            targetComponent = 190u,
        )
        val ignored = reducer.onFrame(frame(wrongTarget), 1100L)!!
        assertEquals(ControlAccess.OBSERVER, ignored.controlAccess)

        val correctTarget = wrongTarget.copy(
            targetSystem = ControllerTelemetryReducer.GCS_SYSTEM_ID,
            targetComponent = ControllerTelemetryReducer.GCS_COMPONENT_ID,
        )
        val accepted = reducer.onFrame(frame(correctTarget), 1200L)!!
        assertEquals(ControlAccess.OWNER, accepted.controlAccess)
    }

    @Test
    fun deniedControlClaimKeepsThePhoneAsObserver() {
        reducer.onFrame(frame(Heartbeat()), 1000L)
        val denied = CommandAck(
            command = MavEnumValue.fromValue(ControllerTelemetryReducer.CONTROL_CLAIM_COMMAND),
            result = MavEnumValue.fromValue(1u),
            targetSystem = ControllerTelemetryReducer.GCS_SYSTEM_ID,
            targetComponent = ControllerTelemetryReducer.GCS_COMPONENT_ID,
        )
        val result = reducer.onFrame(frame(denied), 1100L)!!
        assertEquals(ControlAccess.OBSERVER, result.controlAccess)
    }

    @Test
    fun reconnectStartsAsObserverAndRequiresANewControlClaim() {
        reducer.onFrame(frame(Heartbeat()), 1000L)
        val granted = CommandAck(
            command = MavEnumValue.fromValue(ControllerTelemetryReducer.CONTROL_CLAIM_COMMAND),
            result = MavEnumValue.fromValue(ControllerTelemetryReducer.MAV_RESULT_ACCEPTED),
            targetSystem = ControllerTelemetryReducer.GCS_SYSTEM_ID,
            targetComponent = ControllerTelemetryReducer.GCS_COMPONENT_ID,
        )
        assertEquals(ControlAccess.OWNER, reducer.onFrame(frame(granted), 1100L)!!.controlAccess)

        reducer.reset()
        assertFalse(ManualControlSafetyPolicy.canTransmit(reducer.current()))

        val afterReconnect = reducer.onFrame(frame(Heartbeat()), 2000L)!!
        assertEquals(ControlAccess.OBSERVER, afterReconnect.controlAccess)
        assertFalse(ManualControlSafetyPolicy.canTransmit(afterReconnect))

        assertEquals(ControlAccess.OWNER, reducer.onFrame(frame(granted), 2100L)!!.controlAccess)
        assertTrue(ManualControlSafetyPolicy.canTransmit(reducer.current()))
    }

    @Test
    fun staleHeartbeatClearsOwnerAndConnection() {
        reducer.onFrame(frame(Heartbeat()), 1000L)
        val result = reducer.tick(ControllerTelemetryReducer.HEARTBEAT_TIMEOUT_MS + 1001L)
        assertFalse(result.connected)
        assertEquals(ControlAccess.NOT_GRANTED, result.controlAccess)
        assertEquals(null, result.isArmed)
    } 
    @Test
    fun telemetryCannotEstablishConnectionWithoutFreshHeartbeat() {
        val altitude = Altitude(altitudeRelative = 9.0f)
        assertEquals(null, reducer.onFrame(frame(altitude), 1000L))
        assertEquals(null, reducer.onFrame(frame(NamedValueInt(name = "WIFI_QUAL", value = 3)), 1000L))
        assertFalse(reducer.current().connected)
        assertEquals(SignalQuality.UNKNOWN, reducer.current().signalQuality)
    }

    @Test
    fun telemetryAfterHeartbeatExpiryIsIgnoredUntilNextHeartbeat() {
        reducer.onFrame(frame(Heartbeat()), 1000L)
        val expiredAt = 1000L + ControllerTelemetryReducer.HEARTBEAT_TIMEOUT_MS + 1L
        reducer.tick(expiredAt)
        assertEquals(null, reducer.onFrame(frame(Altitude(altitudeRelative = 99f)), expiredAt))
        assertFalse(reducer.current().connected)
    }

    @Test
    fun staleLinkMetricsAreClearedEvenWhileHeartbeatRemainsFresh() {
        reducer.onFrame(frame(Heartbeat()), 1000L)
        reducer.onFrame(frame(NamedValueInt(name = "WIFI_QUAL", value = 1)), 1100L)
        reducer.onFrame(frame(NamedValueFloat(name = "WIFI_RSSI", value = -62f)), 1100L)
        reducer.onFrame(frame(Heartbeat()), 3000L)
        val staleAt = 1100L + ControllerTelemetryReducer.HEARTBEAT_TIMEOUT_MS + 1L
        val result = reducer.tick(staleAt)
        assertEquals(SignalQuality.UNKNOWN, result.signalQuality)
        assertEquals(null, result.rssiDbm)
    }

    @Test
    fun staleHeartbeatClearsStaleFlightTime() {
        reducer.onFrame(frame(Heartbeat()), 1000L)
        reducer.onFrame(frame(NamedValueInt(name = "FLIGHT_MS", value = 5000)), 1100L)
        val result = reducer.tick(1000L + ControllerTelemetryReducer.HEARTBEAT_TIMEOUT_MS + 1L)
        assertEquals(null, result.flightTimeMs)
    }

}
