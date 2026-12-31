package com.shahbaz.controller.mavlink

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TimesyncEstimatorTest {
    @Test
    fun calculatesFcMinusAppOffsetAndHalfRttUncertainty() {
        val estimator = TimesyncEstimator()
        val sentNs = 1_000_000_000L
        assertTrue(estimator.registerRequest(sentNs))

        val estimate = estimator.observeResponse(
            echoedAppTimeNs = sentNs,
            flightControllerReceiveTimeNs = 1_012_000_000L,
            appReceiveTimeNs = 1_004_000_000L,
        )

        // App midpoint = 1.002 s; FC receive = 1.012 s -> +10 ms.
        assertEquals(10_000L, estimate?.fcMinusAppOffsetUs)
        assertEquals(2_000L, estimate?.clockUncertaintyUs)
        assertEquals(4_000L, estimate?.roundTripUs)
        assertEquals(1_004_000_000L, estimate?.sampleTimeNs)
        assertEquals(0, estimator.pendingCount())
    }

    @Test
    fun ignoresUnmatchedOrInvalidResponses() {
        val estimator = TimesyncEstimator()
        assertNull(estimator.observeResponse(100L, 200L, 300L))
        assertFalse(estimator.registerRequest(0L))
        assertNull(estimator.observeResponse(-1L, 200L, 300L))
    }

    @Test
    fun boundsPendingTimesyncRequests() {
        val estimator = TimesyncEstimator(maxPendingSamples = 2)
        assertTrue(estimator.registerRequest(10L))
        assertTrue(estimator.registerRequest(20L))
        assertTrue(estimator.registerRequest(30L))
        assertEquals(2, estimator.pendingCount())
        assertNull(estimator.observeResponse(10L, 100L, 110L))
    }
}
