package com.shahbaz.controller.domain

import java.util.Locale

data class ReadingPresentation(val text: String, val isLive: Boolean)

/**
 * Do not render stale, invalid, future-dated, or unavailable data as live.
 * Timestamps are Android elapsed-realtime milliseconds, not wall-clock time.
 */
fun <T> presentSample(
    sample: TelemetrySample<T>,
    nowElapsedMs: Long,
    formatter: (T) -> String,
): ReadingPresentation = when (sample) {
    is TelemetrySample.Fresh -> {
        val timestampValid = sample.sampleTimeElapsedMs >= 0L &&
            nowElapsedMs >= sample.sampleTimeElapsedMs
        val ageValid = sample.maxAgeMs > 0L &&
            timestampValid &&
            nowElapsedMs - sample.sampleTimeElapsedMs <= sample.maxAgeMs
        if (ageValid) ReadingPresentation(formatter(sample.value), true)
        else ReadingPresentation("داده کهنه یا زمان نامعتبر", false)
    }
    is TelemetrySample.Invalid -> ReadingPresentation("نامعتبر", false)
    TelemetrySample.Unavailable -> ReadingPresentation("داده موجود نیست", false)
}

fun connectionLabel(snapshot: ControllerSnapshot): String = when {
    snapshot.connected && snapshot.heartbeatValid -> "متصل"
    snapshot.connected -> "Heartbeat نامعتبر"
    else -> "قطع ارتباط"
}
fun signalQualityLabel(quality: SignalQuality): String = when (quality) {
    SignalQuality.GOOD -> "خوب"
    SignalQuality.WEAK -> "ضعیف"
    SignalQuality.CRITICAL -> "بحرانی"
    SignalQuality.UNKNOWN -> "نامشخص"
}
/** Critical RSSI is an operator warning only; this layer has no LAND command path. */
fun shouldShowCriticalSignalWarning(quality: SignalQuality): Boolean =
    quality == SignalQuality.CRITICAL

fun controlAccessLabel(access: ControlAccess): String = when (access) {
    ControlAccess.OWNER -> "کنترل در اختیار این گوشی"
    ControlAccess.OBSERVER -> "فقط مشاهده؛ کنترل در اختیار گوشی دیگر"
    ControlAccess.NOT_GRANTED -> "مجوز کنترل دریافت نشده"
}
fun formatAltitude(valueMeters: Double): String =
    if (valueMeters.isFinite()) String.format(Locale.ROOT, "%.2f m", valueMeters)
    else "نامعتبر"

fun formatFlightTime(durationMs: Long?): String {
    if (durationMs == null || durationMs < 0L) return "ناموجود"
    val totalSeconds = durationMs / 1_000L
    val hours = totalSeconds / 3_600L
    val minutes = (totalSeconds % 3_600L) / 60L
    val seconds = totalSeconds % 60L
    return String.format(Locale.ROOT, "%02d:%02d:%02d", hours, minutes, seconds)
}
