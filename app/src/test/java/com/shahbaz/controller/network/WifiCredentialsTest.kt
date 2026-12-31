package com.shahbaz.controller.network

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WifiCredentialsTest {
    @Test
    fun acceptsFirmwareCompatibleAsciiCredentials() {
        val credentials = WifiCredentials("SHAHBAZ", CharArray(32) { 'A' }, "controller-01")
        assertTrue(credentials.validate().isSuccess)
        credentials.wipe()
        assertTrue(credentials.passphrase.all { it == '\u0000' })
    }

    @Test
    fun rejectsInvalidPassphraseAndDeviceId() {
        assertFalse(WifiCredentials("AP", CharArray(31) { 'A' }, "fc01").validate().isSuccess)
        assertFalse(WifiCredentials("AP", CharArray(32) { 'ا' }, "fc01").validate().isSuccess)
        assertFalse(WifiCredentials("AP", CharArray(32) { 'A' }, "invalid id").validate().isSuccess)
    }

    @Test
    fun rejectsNonAsciiSsid() {
        val credentials = WifiCredentials("شبکه", CharArray(32) { 'A' }, "fc01")
        assertFalse(credentials.validate().isSuccess)
    }
}
