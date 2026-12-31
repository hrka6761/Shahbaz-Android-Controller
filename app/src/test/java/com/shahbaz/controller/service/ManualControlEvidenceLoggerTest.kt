package com.shahbaz.controller.service

import org.junit.Assert.assertEquals
import com.shahbaz.controller.mavlink.TimesyncEstimator
import org.junit.Test

class ManualControlEvidenceLoggerTest {
    @Test
    fun csvRowMatchesT92AnalyzerSchema() {
        assertEquals(
            "A,257,123456789,4200,1800",
            ManualControlEvidenceLogger.formatRow("A", 257L, 123456789L, 4200L, 1800L),
        )
    }

    @Test
    fun freshClockEstimateIsWrittenToCsv() {
        val estimate = TimesyncEstimator.Estimate(
            fcMinusAppOffsetUs = 4200L,
            clockUncertaintyUs = 1800L,
            roundTripUs = 3600L,
            sampleTimeNs = 100_000_000_000L,
        )
        val clock = ManualControlEvidenceLogger.clockFieldsForTx(estimate, 100_100_000L)
        assertEquals(4200L, clock.first)
        assertEquals(1800L, clock.second)
    }

    @Test
    fun staleOrFutureClockEstimateStaysBlank() {
        val stale = TimesyncEstimator.Estimate(4200L, 1800L, 3600L, 90_000_000_000L)
        val future = stale.copy(sampleTimeNs = 101_000_000_000L)
        assertEquals(null to null, ManualControlEvidenceLogger.clockFieldsForTx(stale, 100_000_000L))
        assertEquals(null to null, ManualControlEvidenceLogger.clockFieldsForTx(future, 100_000_000L))
    }

    @Test
    fun missingClockCalibrationStaysBlankInsteadOfBeingInvented() {
        assertEquals(
            "B,258,123456999,,",
            ManualControlEvidenceLogger.formatRow("B", 258L, 123456999L, null, null),
        )
    }
}
