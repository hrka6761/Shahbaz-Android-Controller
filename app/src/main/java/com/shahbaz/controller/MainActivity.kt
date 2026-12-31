package com.shahbaz.controller

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.ActivityResultLauncher
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import com.shahbaz.controller.domain.ControlAccess
import com.shahbaz.controller.domain.ControllerSnapshot
import com.shahbaz.controller.network.WifiCredentials
import com.shahbaz.controller.mavlink.ManualControlAxes
import com.shahbaz.controller.service.ShahbazControllerConnection
import com.shahbaz.controller.mavlink.FlightCommandFactory
import com.shahbaz.controller.service.ShahbazControllerConnection
import com.shahbaz.controller.ui.ControllerStatusScreen

class MainActivity : ComponentActivity(), ShahbazControllerConnection.Listener {
    private var snapshot by mutableStateOf(ControllerSnapshot.Disconnected)
    private var linkStatus by mutableStateOf("اتصال برقرار نشده است")
    private var clockStatus by mutableStateOf("همگام‌سازی ساعت انجام نشده است")
    private var manualControlEnabled by mutableStateOf(false)
    private var manualRoll by mutableStateOf(0f)
    private var manualPitch by mutableStateOf(0f)
    private var manualYaw by mutableStateOf(0f)
    private var manualThrottle by mutableStateOf(0.5f)
    private var manualStatus by mutableStateOf("کنترل دستی خاموش است")
    private var vehicleCommandStatus by mutableStateOf("هنوز فرمان پروازی ارسال نشده است")
    private var takeoffAltitudeMeters by mutableStateOf(1.5f)

    private var ssid by mutableStateOf("")
    private var passphrase by mutableStateOf("")
    private var deviceId by mutableStateOf("")
    private var phoneId by mutableStateOf("A")
    private var controllerAddress by mutableStateOf("192.168.4.1")

    private var connection: ShahbazControllerConnection? = null
    private var pendingConnection: PendingConnection? = null
    private lateinit var permissionLauncher: ActivityResultLauncher<Array<String>>

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        permissionLauncher = registerForActivityResult(
            ActivityResultContracts.RequestMultiplePermissions(),
        ) { result ->
            val pending = pendingConnection
            pendingConnection = null
            if (pending == null) return@registerForActivityResult
            if (result.values.all { it }) {
                connectNow(pending)
            } else {
                linkStatus = "مجوز Wi-Fi نزدیک داده نشد"
            }
        }

        setContent {
            MaterialTheme {
                Surface {
                    Column(
                        modifier = Modifier.padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Text("اتصال به کنترلر", style = MaterialTheme.typography.titleLarge)
                        OutlinedTextField(
                            value = ssid,
                            onValueChange = { ssid = it },
                            label = { Text("نام شبکه Wi-Fi") },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth(),
                        )
                        OutlinedTextField(
                            value = passphrase,
                            onValueChange = { passphrase = it },
                            label = { Text("رمز WPA2") },
                            visualTransformation = PasswordVisualTransformation(),
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth(),
                        )
                        OutlinedTextField(
                            value = deviceId,
                            onValueChange = { deviceId = it },
                            label = { Text("شناسه دستگاه (Device ID)") },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth(),
                        )
                        OutlinedTextField(
                            value = phoneId,
                            onValueChange = { phoneId = it },
                            label = { Text("شناسه این گوشی در لاگ (A یا B)") },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth(),
                        )
                        OutlinedTextField(
                            value = controllerAddress,
                            onValueChange = { controllerAddress = it },
                            label = { Text("IP کنترلر") },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth(),
                        )
                        Button(
                            onClick = { requestConnection() },
                            enabled = connection == null,
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text("اتصال امن")
                        }
                        if (connection != null) {
                            Button(
                                onClick = {
                                    connection?.setManualControlEnabled(false)
                                    connection?.close()
                                    connection = null
                                    manualControlEnabled = false
                                    snapshot = ControllerSnapshot.Disconnected
                                    linkStatus = "اتصال قطع شد"
                                },
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Text("قطع اتصال")
                            }
                        }
                        if (snapshot.connected && snapshot.controlAccess == ControlAccess.OBSERVER) {
                            Button(
                                onClick = { connection?.requestControl() },
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Text("درخواست مالکیت کنترل")
                            }
                        }
                        Text(linkStatus, style = MaterialTheme.typography.bodyMedium)
                        Text(clockStatus, style = MaterialTheme.typography.bodySmall)
                        if (snapshot.connected && snapshot.controlAccess == ControlAccess.OWNER) {
                            FlightCommandPanel(
                                isArmed = snapshot.isArmed,
                                takeoffAltitudeMeters = takeoffAltitudeMeters,
                                commandStatus = vehicleCommandStatus,
                                onTakeoffAltitudeChanged = { takeoffAltitudeMeters = it },
                                onArm = {
                                    vehicleCommandStatus = if (connection?.requestArm() == true) "درخواست ARM در صف ارسال قرار گرفت" else "درخواست ARM ارسال نشد"
                                },
                                onDisarm = {
                                    vehicleCommandStatus = if (connection?.requestDisarm() == true) "درخواست DISARM در صف ارسال قرار گرفت" else "درخواست DISARM ارسال نشد"
                                },
                                onTakeoff = {
                                    vehicleCommandStatus = try {
                                        if (connection?.requestTakeoff(takeoffAltitudeMeters) == true) "درخواست برخاست در صف ارسال قرار گرفت" else "درخواست برخاست ارسال نشد"
                                    } catch (error: IllegalArgumentException) {
                                        error.message ?: "ارتفاع برخاست نامعتبر است"
                                    }
                                },
                                onLand = {
                                    vehicleCommandStatus = if (connection?.requestLand() == true) "درخواست فرود در صف ارسال قرار گرفت" else "درخواست فرود ارسال نشد"
                                },
                            )
                        }
                        if (snapshot.connected && snapshot.controlAccess == ControlAccess.OWNER) {
                            ManualControlPanel(
                                enabled = manualControlEnabled,
                                roll = manualRoll,
                                pitch = manualPitch,
                                yaw = manualYaw,
                                throttle = manualThrottle,
                                status = manualStatus,
                                onEnable = {
                                    manualControlAxesReset()
                                    connection?.setManualControlEnabled(true)
                                },
                                onDisable = { connection?.setManualControlEnabled(false) },
                                onAxesChanged = { roll, pitch, yaw, throttle ->
                                    manualRoll = roll
                                    manualPitch = pitch
                                    manualYaw = yaw
                                    manualThrottle = throttle
                                    connection?.updateManualControl(
                                        ManualControlAxes(roll, pitch, yaw, throttle),
                                    )
                                },
                            )
                        }
                        Spacer(Modifier.height(4.dp))
                        ControllerStatusScreen(
                            snapshot = snapshot,
                            nowElapsedMs = SystemClock.elapsedRealtime(),
                            modifier = Modifier.weight(1f),
                        )
                    }
                }
            }
        }
    }

    private fun manualControlAxesReset() {
        manualRoll = 0f
        manualPitch = 0f
        manualYaw = 0f
        manualThrottle = 0.5f
        connection?.updateManualControl(ManualControlAxes.NeutralAltitudeHold)
    }

    private fun requestConnection() {
        val pending = PendingConnection(
            ssid = ssid,
            passphrase = passphrase,
            deviceId = deviceId,
            host = controllerAddress,
            phoneId = phoneId,
        )
        val permission = if (Build.VERSION.SDK_INT >= 33) {
            Manifest.permission.NEARBY_WIFI_DEVICES
        } else {
            Manifest.permission.ACCESS_FINE_LOCATION
        }
        if (checkSelfPermission(permission) != PackageManager.PERMISSION_GRANTED) {
            pendingConnection = pending
            permissionLauncher.launch(arrayOf(permission))
        } else {
            connectNow(pending)
        }
    }

    private fun connectNow(pending: PendingConnection) {
        val credentials = WifiCredentials(
            ssid = pending.ssid,
            passphrase = pending.passphrase.toCharArray(),
            deviceId = pending.deviceId,
        )
        val validation = credentials.validate()
        if (validation.isFailure) {
            credentials.wipe()
            linkStatus = validation.exceptionOrNull()?.message ?: "تنظیمات Wi-Fi نامعتبر است"
            return
        }

        try {
            connection = ShahbazControllerConnection(applicationContext, this, pending.phoneId).also {
                it.connect(credentials, pending.host)
            }
            linkStatus = "درخواست اتصال Wi-Fi ارسال شد"
        } catch (error: Exception) {
            credentials.wipe()
            connection = null
            linkStatus = error.message ?: "اتصال برقرار نشد"
        } finally {
            passphrase = ""
        }
    }

    override fun onSnapshot(snapshot: ControllerSnapshot) {
        runOnUiThread {
            this.snapshot = snapshot
            if (snapshot.controlAccess != ControlAccess.OWNER ||
                !snapshot.connected || !snapshot.heartbeatValid) {
                manualControlEnabled = false
                manualStatus = "مالکیت/Heartbeat معتبر نیست؛ کنترل دستی متوقف شد"
            }
        }
    }

    override fun onManualControlState(enabled: Boolean, reason: String?) {
        runOnUiThread {
            manualControlEnabled = enabled
            manualStatus = reason ?: if (enabled) {
                "ارسال کنترل دستی با نرخ ۲۰ هرتز فعال است"
            } else {
                "کنترل دستی خاموش است"
            }
        }
    }

    override fun onManualControlSent(probeId: Long, appTxUs: Long) {
        runOnUiThread {
            manualStatus = "کنترل دستی فعال؛ sequence=$probeId، ارسال=${appTxUs} µs"
        }
    }

    override fun onVehicleCommandStatus(commandId: Int, accepted: Boolean, detail: String) {
        runOnUiThread { vehicleCommandStatus = "command=$commandId: $detail" }
    }

    override fun onConnecting() {
        runOnUiThread { linkStatus = "در انتظار اتصال به شبکه کنترلر…" }
    }

    override fun onConnected() {
        runOnUiThread { linkStatus = "DTLS 1.2 احرازشده؛ در حال دریافت تله‌متری" }
    }

    override fun onDisconnected(reason: String?) {
        runOnUiThread { linkStatus = reason ?: "اتصال قطع شد" }
    }

    override fun onClockEstimate(estimate: com.shahbaz.controller.mavlink.TimesyncEstimator.Estimate) {
        runOnUiThread {
            clockStatus = "اختلاف ساعت FC/گوشی: ${estimate.fcMinusAppOffsetUs} µs؛ عدم‌قطعیت: ${estimate.clockUncertaintyUs} µs"
        }
    }

    override fun onDestroy() {
        connection?.setManualControlEnabled(false)
        connection?.close()
        connection = null
        super.onDestroy()
    }

 
@androidx.compose.runtime.Composable
private fun ManualControlPanel(
    enabled: Boolean,
    roll: Float,
    pitch: Float,
    yaw: Float,
    throttle: Float,
    status: String,
    onEnable: () -> Unit,
    onDisable: () -> Unit,
    onAxesChanged: (Float, Float, Float, Float) -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text("کنترل دستی", style = MaterialTheme.typography.titleMedium)
        Text(
            "فقط مالک کنترل می‌تواند از این بخش استفاده کند؛ هیچ فرمان ARM/Takeoff/Land ارسال نمی‌شود.",
            style = MaterialTheme.typography.bodySmall,
        )
        Text(status, style = MaterialTheme.typography.bodySmall)
        Button(
            onClick = if (enabled) onDisable else onEnable,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Text(if (enabled) "توقف کنترل دستی" else "فعال‌سازی صریح کنترل دستی")
        }
        if (enabled) {
            AxisSlider("Roll", roll, -1f..1f) { onAxesChanged(it, pitch, yaw, throttle) }
            AxisSlider("Pitch", pitch, -1f..1f) { onAxesChanged(roll, it, yaw, throttle) }
            AxisSlider("Yaw", yaw, -1f..1f) { onAxesChanged(roll, pitch, it, throttle) }
            AxisSlider("Throttle", throttle, 0f..1f) { onAxesChanged(roll, pitch, yaw, it) }
        }
    }
}

@androidx.compose.runtime.Composable
private fun AxisSlider(
    label: String,
    value: Float,
    range: ClosedFloatingPointRange<Float>,
    onValueChanged: (Float) -> Unit,
) {
    Column {
        Text("$label: ${"%.2f".format(java.util.Locale.ROOT, value)}")
        Slider(value = value, onValueChange = onValueChanged, valueRange = range)
    }
}


@androidx.compose.runtime.Composable
private fun FlightCommandPanel(
    isArmed: Boolean?,
    takeoffAltitudeMeters: Float,
    commandStatus: String,
    onTakeoffAltitudeChanged: (Float) -> Unit,
    onArm: () -> Unit,
    onDisarm: () -> Unit,
    onTakeoff: () -> Unit,
    onLand: () -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text("فرمان‌های پرواز", style = MaterialTheme.typography.titleMedium)
        Text("فرمان‌ها فقط با اقدام صریح کاربر و مالکیت کنترل ارسال می‌شوند.", style = MaterialTheme.typography.bodySmall)
        Text(
            when (isArmed) {
                true -> "وضعیت موتورها: Armed"
                false -> "وضعیت موتورها: Disarmed"
                null -> "وضعیت موتورها: نامشخص"
            },
            style = MaterialTheme.typography.bodyMedium,
        )
        Button(onClick = onArm, enabled = isArmed == false, modifier = Modifier.fillMaxWidth()) {
            Text("ARM")
        }
        Button(onClick = onDisarm, enabled = isArmed == true, modifier = Modifier.fillMaxWidth()) {
            Text("DISARM")
        }
        Text("ارتفاع برخاست: ${"%.1f".format(java.util.Locale.ROOT, takeoffAltitudeMeters)} m")
        Slider(value = takeoffAltitudeMeters, onValueChange = onTakeoffAltitudeChanged, valueRange = 1f..3f, enabled = isArmed == true)
        Button(onClick = onTakeoff, enabled = isArmed == true, modifier = Modifier.fillMaxWidth()) {
            Text("برخاست خودکار")
        }
        Button(onClick = onLand, enabled = isArmed == true, modifier = Modifier.fillMaxWidth()) {
            Text("فرود")
        }
        Text(commandStatus, style = MaterialTheme.typography.bodySmall)
    }
}

    private data class PendingConnection(
        val ssid: String,
        val passphrase: String,
        val deviceId: String,
        val host: String,
        val phoneId: String,
    )
}
