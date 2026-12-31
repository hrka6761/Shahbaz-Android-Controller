package com.shahbaz.controller.mavlink

import java.util.concurrent.ConcurrentHashMap
import kotlin.math.ceil

/**
 * Estimates FC monotonic time minus app monotonic time using MAVLink TIMESYNC.
 * The uncertainty is half the measured request/response RTT; raw samples are
 * retained so the HIL analyzer can make the same offset convention explicit.
 */
class TimesyncEstimator(
    private val maxPendingSamples: Int = 16,
) {
    data class Estimate(
        val fcMinusAppOffsetUs: Long,
        val clockUncertaintyUs: Long,
        val roundTripUs: Long,
        val sampleTimeNs: Long,
    )

    private val pending = ConcurrentHashMap<Long, Long>()

    fun registerRequest(appSendTimeNs: Long): Boolean {
        if (appSendTimeNs <= 0L) return false
        if (pending.size >= maxPendingSamples) {
            pending.keys.minOrNull()?.let { pending.remove(it) }
        }
        return pending.putIfAbsent(appSendTimeNs, appSendTimeNs) == null
    }

    fun observeResponse(
        echoedAppTimeNs: Long,
        flightControllerReceiveTimeNs: Long,
        appReceiveTimeNs: Long,
    ): Estimate? {
        if (echoedAppTimeNs <= 0L || flightControllerReceiveTimeNs <= 0L ||
            appReceiveTimeNs < echoedAppTimeNs) return null
        val appSendTimeNs = pending.remove(echoedAppTimeNs) ?: return null
        if (appReceiveTimeNs < appSendTimeNs) return null
        val rttNs = appReceiveTimeNs - appSendTimeNs
        // Both timestamps are monotonic; divide before adding to avoid overflow.
        val appMidpointNs = appSendTimeNs / 2L + appReceiveTimeNs / 2L +
            ((appSendTimeNs and 1L) + (appReceiveTimeNs and 1L)) / 2L
        val offsetNs = flightControllerReceiveTimeNs - appMidpointNs
        return Estimate(
            fcMinusAppOffsetUs = offsetNs / 1000L,
            clockUncertaintyUs = ceil(rttNs / 2.0 / 1000.0).toLong(),
            roundTripUs = rttNs / 1000L,
            sampleTimeNs = appReceiveTimeNs,
        )
    }

    fun pendingCount(): Int = pending.size

    fun clear() = pending.clear()
}
