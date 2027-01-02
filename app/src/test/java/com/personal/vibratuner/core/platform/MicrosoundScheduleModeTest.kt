package com.personal.vibratuner.core.platform

import android.content.Intent
import android.media.AudioDeviceInfo
import android.os.Build
import com.personal.vibratuner.receiver.BootCompletedReceiver
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MicrosoundScheduleModeTest {

    @Test
    fun exactAlarmsAvailable_selectsExactMode() {
        // Когда разрешение на точные будильники предоставлено
        val mode = PlatformCompat.determineMicrosoundScheduleMode(canScheduleExact = true)
        assertEquals(AlarmScheduleMode.EXACT, mode)
    }

    @Test
    fun exactAlarmsUnavailable_selectsInexactFallbackMode() {
        // Когда точные будильники недоступны (отозваны или ограничены системой)
        // выбирается запасной неточный режим (Inexact / setAndAllowWhileIdle)
        val mode = PlatformCompat.determineMicrosoundScheduleMode(canScheduleExact = false)
        assertEquals(AlarmScheduleMode.INEXACT, mode)
    }

    @Test
    fun olderDevicesRecognizeClassicBluetoothWithoutBleAudio() {
        for (sdk in 28..30) {
            assertTrue(PlatformCompat.isBluetoothAudioOutputType(AudioDeviceInfo.TYPE_BLUETOOTH_A2DP, sdk))
            assertTrue(PlatformCompat.isBluetoothAudioOutputType(AudioDeviceInfo.TYPE_BLUETOOTH_SCO, sdk))
            assertFalse(PlatformCompat.isBluetoothAudioOutputType(AudioDeviceInfo.TYPE_BLE_HEADSET, sdk))
            assertFalse(PlatformCompat.isBluetoothAudioOutputType(AudioDeviceInfo.TYPE_BLE_SPEAKER, sdk))
        }
    }

    @Test
    fun bluetoothAudioOutputType_coversClassicBleAndTiramisuBroadcast() {
        for (sdk in listOf(Build.VERSION_CODES.S, Build.VERSION_CODES.TIRAMISU, 36)) {
            assertTrue(PlatformCompat.isBluetoothAudioOutputType(AudioDeviceInfo.TYPE_BLUETOOTH_A2DP, sdk))
            assertTrue(PlatformCompat.isBluetoothAudioOutputType(AudioDeviceInfo.TYPE_BLUETOOTH_SCO, sdk))
            assertTrue(PlatformCompat.isBluetoothAudioOutputType(AudioDeviceInfo.TYPE_BLE_HEADSET, sdk))
            assertTrue(PlatformCompat.isBluetoothAudioOutputType(AudioDeviceInfo.TYPE_BLE_SPEAKER, sdk))
            assertTrue(PlatformCompat.isBluetoothAudioOutputType(AudioDeviceInfo.TYPE_HEARING_AID, sdk))
            assertFalse(PlatformCompat.isBluetoothAudioOutputType(AudioDeviceInfo.TYPE_BUILTIN_SPEAKER, sdk))
            assertFalse(PlatformCompat.isBluetoothAudioOutputType(AudioDeviceInfo.TYPE_WIRED_HEADPHONES, sdk))
        }
        assertFalse(
            PlatformCompat.isBluetoothAudioOutputType(
                AudioDeviceInfo.TYPE_BLE_BROADCAST,
                Build.VERSION_CODES.S_V2
            )
        )
        assertTrue(
            PlatformCompat.isBluetoothAudioOutputType(
                AudioDeviceInfo.TYPE_BLE_BROADCAST,
                Build.VERSION_CODES.TIRAMISU
            )
        )
    }

    @Test
    fun bootReceiverHandlesStandardAndOemQuickBootActions() {
        assertTrue(BootCompletedReceiver.isBootAction(Intent.ACTION_BOOT_COMPLETED))
        assertTrue(BootCompletedReceiver.isBootAction(BootCompletedReceiver.ACTION_QUICKBOOT_POWERON))
        assertTrue(BootCompletedReceiver.isBootAction(BootCompletedReceiver.ACTION_HTC_QUICKBOOT_POWERON))
        assertFalse(BootCompletedReceiver.isBootAction(Intent.ACTION_MY_PACKAGE_REPLACED))
        assertFalse(BootCompletedReceiver.isBootAction(Intent.ACTION_TIME_CHANGED))
        assertTrue(BootCompletedReceiver.ACTION_QUICKBOOT_POWERON in BootCompletedReceiver.HANDLED_ACTIONS)
        assertTrue(BootCompletedReceiver.ACTION_HTC_QUICKBOOT_POWERON in BootCompletedReceiver.HANDLED_ACTIONS)
        assertTrue(
            BootCompletedReceiver.ACTION_SCHEDULE_EXACT_ALARM_PERMISSION_STATE_CHANGED in
                BootCompletedReceiver.HANDLED_ACTIONS
        )
        assertFalse(
            BootCompletedReceiver.isBootAction(
                BootCompletedReceiver.ACTION_SCHEDULE_EXACT_ALARM_PERMISSION_STATE_CHANGED
            )
        )
    }

    @Test
    fun android17RecognizesAllBluetoothOutputTypes() {
        val api37 = 37
        assertTrue(PlatformCompat.isBluetoothAudioOutputType(AudioDeviceInfo.TYPE_BLUETOOTH_A2DP, api37))
        assertTrue(PlatformCompat.isBluetoothAudioOutputType(AudioDeviceInfo.TYPE_BLUETOOTH_SCO, api37))
        assertTrue(PlatformCompat.isBluetoothAudioOutputType(AudioDeviceInfo.TYPE_HEARING_AID, api37))
        assertTrue(PlatformCompat.isBluetoothAudioOutputType(AudioDeviceInfo.TYPE_BLE_HEADSET, api37))
        assertTrue(PlatformCompat.isBluetoothAudioOutputType(AudioDeviceInfo.TYPE_BLE_SPEAKER, api37))
        assertTrue(PlatformCompat.isBluetoothAudioOutputType(AudioDeviceInfo.TYPE_BLE_BROADCAST, api37))
        assertFalse(PlatformCompat.isBluetoothAudioOutputType(AudioDeviceInfo.TYPE_BUILTIN_SPEAKER, api37))
    }
}
