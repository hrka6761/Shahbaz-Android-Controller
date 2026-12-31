package com.shahbaz.controller.service

import org.junit.Assert.assertEquals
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
    fun missingClockCalibrationStaysBlankInsteadOfBeingInvented() {
        assertEquals(
            "B,258,123456999,,",
            ManualControlEvidenceLogger.formatRow("B", 258L, 123456999L, null, null),
        )
    }
}
