package com.personal.vibratuner.audio

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ScheduleBluetoothTest {
    private val rule = ScheduleBluetooth(enabled = true, deviceName = " Flip6 ")

    @Test
    fun disabledWorksWithoutDevicesEvenWithSavedName() {
        assertTrue(ScheduleBluetooth().allowsPlayback(emptyList()))
        assertTrue(rule.copy(enabled = false).allowsPlayback(emptyList()))
    }

    @Test
    fun emptyNameNeverMatchesWhenEnabled() {
        assertFalse(ScheduleBluetooth(true, "  ").allowsPlayback(listOf("", "Flip6")))
    }

    @Test
    fun requiresFullNameButIgnoresCaseAndOuterSpaces() {
        assertTrue(rule.allowsPlayback(listOf("Headset", " FLIP6 ")))
        assertFalse(rule.allowsPlayback(listOf("Flip", "Flip60", "JBL Flip6")))
        assertFalse(rule.allowsPlayback(emptyList()))
    }

    @Test
    fun disconnectBlocksUntilTheRequiredDeviceReturns() {
        val connection = ScheduleConnection(rule, setOf("Flip6", "Other"))
        assertTrue(connection.allowed)
        assertFalse(connection.copy(connectedNames = setOf("Other")).allowed)
        assertTrue(connection.copy(connectedNames = setOf("Flip6")).allowed)
    }
}
