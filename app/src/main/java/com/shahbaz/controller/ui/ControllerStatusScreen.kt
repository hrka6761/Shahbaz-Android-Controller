package com.shahbaz.controller.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.shahbaz.controller.domain.ControllerSnapshot
import com.shahbaz.controller.domain.SensorReading
import com.shahbaz.controller.domain.connectionLabel
import com.shahbaz.controller.domain.controlAccessLabel
import com.shahbaz.controller.domain.formatAltitude
import com.shahbaz.controller.domain.formatFlightTime
import com.shahbaz.controller.domain.presentSample
import com.shahbaz.controller.domain.shouldShowCriticalSignalWarning
import com.shahbaz.controller.domain.signalQualityLabel

@Composable
fun ControllerStatusScreen(
    snapshot: ControllerSnapshot,
    nowElapsedMs: Long,
    modifier: Modifier = Modifier,
) {
    Surface(modifier = modifier.fillMaxSize()) {
        Column(
            modifier = Modifier.fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text("کنترلر شهباز", style = MaterialTheme.typography.headlineMedium)
            Text("وضعیت ارتباط و تله‌متری", style = MaterialTheme.typography.titleMedium)
            StatusCard(snapshot)
            SignalCard(snapshot)
            if (shouldShowCriticalSignalWarning(snapshot.signalQuality)) {
                Card(modifier = Modifier.fillMaxWidth()) {
                    Column(modifier = Modifier.padding(16.dp)) {
                        Text(
                            "هشدار: کیفیت سیگنال بحرانی است",
                            style = MaterialTheme.typography.titleMedium,
                            color = MaterialTheme.colorScheme.error,
                        )
                        Text(
                            "ارتباط را بررسی کنید. این هشدار به‌تنهایی فرمان فرود صادر نمی‌کند.",
                            style = MaterialTheme.typography.bodyMedium,
                        )
                    }
                }
            }
            TelemetryCard(snapshot, nowElapsedMs)
        }
    }
}

@Composable
private fun StatusCard(snapshot: ControllerSnapshot) {
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            InfoRow("وضعیت ارتباط", connectionLabel(snapshot))
            InfoRow("دسترسی", controlAccessLabel(snapshot.controlAccess))
            InfoRow(
                "وضعیت موتورها",
                when (snapshot.isArmed) {
                    true -> "Armed"
                    false -> "Disarmed"
                    null -> "نامشخص"
                },
            )
        }
    }
}

@Composable
private fun SignalCard(snapshot: ControllerSnapshot) {
    val rssiText = snapshot.rssiDbm?.let { "$it dBm" } ?: "ناموجود"
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            InfoRow("کیفیت سیگنال", signalQualityLabel(snapshot.signalQuality))
            InfoRow("RSSI", rssiText)
        }
    }
}

@Composable
private fun TelemetryCard(snapshot: ControllerSnapshot, nowElapsedMs: Long) {
    val altitude = presentSample(
        snapshot.relativeAltitudeMeters,
        nowElapsedMs,
        ::formatAltitude,
    )
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text("اطلاعات پرواز", style = MaterialTheme.typography.titleMedium)
            InfoRow("ارتفاع نسبی", altitude.text)
            InfoRow("مدت پرواز", formatFlightTime(snapshot.flightTimeMs))
            Spacer(modifier = Modifier.height(4.dp))
            Text("حسگرها", style = MaterialTheme.typography.titleSmall)
            if (snapshot.sensors.isEmpty()) {
                Text("هنوز داده حسگری دریافت نشده است.", style = MaterialTheme.typography.bodyMedium)
            } else {
                snapshot.sensors.forEach { SensorRow(it, nowElapsedMs) }
            }
        }
    }
}

@Composable
private fun SensorRow(sensor: SensorReading, nowElapsedMs: Long) {
    val reading = presentSample(sensor.sample, nowElapsedMs) { value ->
        if (value.isFinite()) {
            java.lang.String.format(java.util.Locale.ROOT, "%.2f %s", value, sensor.unit)
        } else {
            "نامعتبر"
        }
    }
    InfoRow(sensor.name, reading.text)
}

@Composable
private fun InfoRow(label: String, value: String) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Text(label, style = MaterialTheme.typography.bodyMedium)
        Text(value, style = MaterialTheme.typography.bodyLarge)
    }
}
