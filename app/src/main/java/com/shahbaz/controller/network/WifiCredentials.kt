package com.shahbaz.controller.network

/**
 * Ephemeral SoftAP credentials. This type deliberately has no persistence API.
 * Callers must not log these values or place them in saved state/preferences.
 */
data class WifiCredentials(
    val ssid: String,
    val passphrase: CharArray,
    val deviceId: String,
) {
    fun validate(): Result<Unit> {
        val ssidBytes = ssid.toByteArray(Charsets.US_ASCII)
        if (ssid.isEmpty() || ssidBytes.size !in 1..32 ||
            ssid.any { it.code !in 0x20..0x7e }) {
            return Result.failure(IllegalArgumentException("SSID must be 1..32 printable ASCII bytes"))
        }
        if (passphrase.size !in 32..63 ||
            passphrase.any { it.code !in 0x21..0x7e }) {
            return Result.failure(IllegalArgumentException("Passphrase must be 32..63 visible ASCII bytes"))
        }
        if (deviceId.isEmpty() || deviceId.length > 48 ||
            deviceId.any { !(it in 'a'..'z' || it in 'A'..'Z' || it in '0'..'9' || it == '-' || it == '_' || it == '.') }) {
            return Result.failure(IllegalArgumentException("Device ID has an invalid format"))
        }
        return Result.success(Unit)
    }

    fun wipe() {
        passphrase.fill('\u0000')
    }
}
