package com.shahbaz.controller.mavlink

import com.divpundir.mavlink.api.MavBitmaskValue
import com.divpundir.mavlink.api.MavEnumValue
import com.divpundir.mavlink.definitions.common.Altitude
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
        assertTrue(reducer.onFrame(frame(Altitude(altitudeRelative = 12.5f)), 1000L)!!
            .relativeAltitudeMeters is com.shahbaz.controller.domain.TelemetrySample.Fresh)
        assertTrue(reducer.onFrame(frame(Altitude(altitudeRelative = Float.NaN)), 1100L)!!
            .relativeAltitudeMeters is com.shahbaz.controller.domain.TelemetrySample.Invalid)
    }

    @Test
    fun parsesFlightTimeSignalQualityAndRssi() {
        reducer.onFrame(frame(NamedValueInt(name = "FLIGHT_MS", value = 65_000)), 1000L)
        reducer.onFrame(frame(NamedValueInt(name = "WIFI_QUAL", value = 3)), 1000L)
        val result = reducer.onFrame(frame(NamedValueFloat(name = "WIFI_RSSI", value = -74f)), 1000L)!!
        assertEquals(65_000L, result.flightTimeMs)
        assertEquals(SignalQuality.CRITICAL, result.signalQuality)
        assertEquals(-74, result.rssiDbm)
    }

    @Test
    fun staleHeartbeatClearsOwnerAndConnection() {
        reducer.onFrame(frame(Heartbeat()), 1000L)
        val result = reducer.tick(ControllerTelemetryReducer.HEARTBEAT_TIMEOUT_MS + 1001L)
        assertFalse(result.connected)
        assertEquals(ControlAccess.NOT_GRANTED, result.controlAccess)
    }
    @Test
    fun staleLinkMetricsAreNotRetainedAsLiveSignalValues() {
        reducer.onFrame(frame(NamedValueInt(name = "WIFI_QUAL", value = 1)), 1000L)
        reducer.onFrame(frame(NamedValueFloat(name = "WIFI_RSSI", value = -62f)), 1000L)
        val stale = reducer.tick(ControllerTelemetryReducer.HEARTBEAT_TIMEOUT_MS + 1001L)
        assertEquals(SignalQuality.UNKNOWN, stale.signalQuality)
        assertEquals(null, stale.rssiDbm)
    }

}
