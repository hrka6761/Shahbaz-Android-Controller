package com.shahbaz.controller

import android.os.Bundle
import android.os.SystemClock
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import com.shahbaz.controller.domain.ControllerSnapshot
import com.shahbaz.controller.ui.ControllerStatusScreen

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            MaterialTheme {
                Surface {
                    // No fabricated telemetry is shown before a secure peer is connected.
                    ControllerStatusScreen(
                        snapshot = ControllerSnapshot.Disconnected,
                        nowElapsedMs = SystemClock.elapsedRealtime(),
                    )
                }
            }
        }
    }
}
