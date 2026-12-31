package com.shahbaz.controller.domain

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ControllerPresentationTest {
    @Test
    fun connectedRequiresFreshHeartbeat() {
        val initial = ControllerSnapshot.Disconnected
        assertEquals("قطع ارتباط", connectionLabel(initial))
        assertEquals("Heartbeat نامعتبر", connectionLabel(initial.copy(connected = true)))
        assertEquals(
            "متصل",
            connectionLabel(initial.copy(connected = true, heartbeatValid = true)),
        )
    }

    @Test
    fun allSignalQualitiesHaveExplicitLabels() {
        assertEquals("خوب", signalQualityLabel(SignalQuality.GOOD))
        assertEquals("ضعیف", signalQualityLabel(SignalQuality.WEAK))
        assertEquals("بحرانی", signalQualityLabel(SignalQuality.CRITICAL))
        assertEquals("نامشخص", signalQualityLabel(SignalQuality.UNKNOWN))
    }

    @Test
    fun criticalSignalIsWarningOnly() {
        assertTrue(shouldShowCriticalSignalWarning(SignalQuality.CRITICAL))
        assertFalse(shouldShowCriticalSignalWarning(SignalQuality.WEAK))
        assertFalse(shouldShowCriticalSignalWarning(SignalQuality.UNKNOWN))
    }

    @Test
    fun staleReadingNeverDisplaysOldNumericValue() {
        val sample = TelemetrySample.Fresh(12.5, 100L, 50L)
        val result = presentSample(sample, 151L) { "$it m" }
        assertEquals("داده کهنه یا زمان نامعتبر", result.text)
        assertFalse(result.isLive)
    }

    @Test
    fun freshReadingDisplaysOnlyWithinAgeLimit() {
        val sample = TelemetrySample.Fresh(1.25, 100L, 50L)
        val result = presentSample(sample, 150L) { "$it m" }
        assertEquals("1.25 m", result.text)
        assertTrue(result.isLive)
    }

    @Test
    fun invalidAndUnavailableReadingsDoNotRenderAsLive() {
        val invalid = presentSample(TelemetrySample.Invalid("timeout"), 500L) { it.toString() }
        val unavailable = presentSample(TelemetrySample.Unavailable, 500L) { it.toString() }
        assertEquals("نامعتبر", invalid.text)
        assertEquals("داده موجود نیست", unavailable.text)
        assertFalse(invalid.isLive)
        assertFalse(unavailable.isLive)
    }

    @Test
    fun futureTimestampAndInvalidAgeAreRejected() {
        val future = TelemetrySample.Fresh(9, 101L, 20L)
        val noAgeLimit = TelemetrySample.Fresh(9, 90L, 0L)
        assertFalse(presentSample(future, 100L) { it.toString() }.isLive)
        assertFalse(presentSample(noAgeLimit, 100L) { it.toString() }.isLive)
    }

    @Test
    fun durationFormattingIsPredictable() {
        assertEquals("00:00:00", formatFlightTime(0L))
        assertEquals("00:01:01", formatFlightTime(61_000L))
        assertEquals("01:01:01", formatFlightTime(3_661_000L))
        assertEquals("ناموجود", formatFlightTime(null))
        assertEquals("ناموجود", formatFlightTime(-1L))
    }

    @Test
    fun altitudeRejectsNanAndInfinity() {
        assertEquals("نامعتبر", formatAltitude(Double.NaN))
        assertEquals("نامعتبر", formatAltitude(Double.POSITIVE_INFINITY))
    }

    @Test
    fun accessStateDistinguishesOwnerFromObserver() {
        assertEquals("کنترل در اختیار این گوشی", controlAccessLabel(ControlAccess.OWNER))
        assertEquals("فقط مشاهده؛ کنترل در اختیار گوشی دیگر", controlAccessLabel(ControlAccess.OBSERVER))
        assertEquals("مجوز کنترل دریافت نشده", controlAccessLabel(ControlAccess.NOT_GRANTED))
    }
}
