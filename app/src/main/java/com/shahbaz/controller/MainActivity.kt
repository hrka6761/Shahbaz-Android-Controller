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
import com.shahbaz.controller.service.ShahbazControllerConnection
import com.shahbaz.controller.ui.ControllerStatusScreen

class MainActivity : ComponentActivity(), ShahbazControllerConnection.Listener {
    private var snapshot by mutableStateOf(ControllerSnapshot.Disconnected)
    private var linkStatus by mutableStateOf("اتصال برقرار نشده است")
    private var clockStatus by mutableStateOf("همگام‌سازی ساعت انجام نشده است")

    private var ssid by mutableStateOf("")
    private var passphrase by mutableStateOf("")
    private var deviceId by mutableStateOf("")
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
                                    connection?.close()
                                    connection = null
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

    private fun requestConnection() {
        val pending = PendingConnection(
            ssid = ssid,
            passphrase = passphrase,
            deviceId = deviceId,
            host = controllerAddress,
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
            connection = ShahbazControllerConnection(applicationContext, this).also {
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
        runOnUiThread { this.snapshot = snapshot }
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
        connection?.close()
        connection = null
        super.onDestroy()
    }

    private data class PendingConnection(
        val ssid: String,
        val passphrase: String,
        val deviceId: String,
        val host: String,
    )
}
