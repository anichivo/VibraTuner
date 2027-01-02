package com.personal.vibratuner.core.platform

import android.content.Context
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Handler
import android.os.Looper
import android.util.Log
import com.personal.vibratuner.audio.ScheduleBluetooth
import com.personal.vibratuner.audio.ScheduleConnection
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn

/** Только подключённые аудиовыходы Android. Сопряжение и поиск устройств не нужны. */
class BluetoothAudioMonitor(
    context: Context,
    settings: Flow<ScheduleBluetooth>,
    scope: CoroutineScope
) {
    private val audio = context.getSystemService(AudioManager::class.java)

    val connectedDevices = callbackFlow {
        fun refresh() { trySend(connectedNames()) }
        val callback = object : AudioDeviceCallback() {
            override fun onAudioDevicesAdded(addedDevices: Array<AudioDeviceInfo>) = refresh()
            override fun onAudioDevicesRemoved(removedDevices: Array<AudioDeviceInfo>) = refresh()
        }
        val registered = try {
            audio?.registerAudioDeviceCallback(callback, Handler(Looper.getMainLooper()))
            audio != null
        } catch (e: RuntimeException) {
            Log.e(TAG, "Не удалось подписаться на аудиовыходы Bluetooth", e)
            false
        }
        refresh()
        awaitClose {
            if (registered) {
                try {
                    audio?.unregisterAudioDeviceCallback(callback)
                } catch (e: RuntimeException) {
                    Log.w(TAG, "Не удалось отписаться от аудиовыходов Bluetooth", e)
                }
            }
        }
    }.conflate()

    // null до первого чтения DataStore. На холодном старте нельзя предполагать,
    // что ограничение выключено.
    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    val connection = settings.distinctUntilChanged()
        .flatMapLatest { rule ->
            if (!rule.enabled) flowOf(ScheduleConnection(rule, emptySet()))
            else connectedDevices.map { ScheduleConnection(rule, it) }
        }
        .catch { error ->
            Log.e(TAG, "Не удалось проверить Bluetooth", error)
            emit(ScheduleConnection(ScheduleBluetooth(enabled = true), emptySet()))
        }
        .stateIn(scope, SharingStarted.Eagerly, null)

    /** Повторный снимок непосредственно перед стартом, в том числе после ожидания БД. */
    fun allowsStart(): Boolean {
        val rule = connection.value?.settings ?: return false
        return !rule.enabled || rule.allowsPlayback(connectedNames())
    }

    private fun connectedNames(): Set<String> = try {
        audio?.getDevices(AudioManager.GET_DEVICES_OUTPUTS).orEmpty()
            .filter(PlatformCompat::isBluetoothAudioOutput)
            .map { it.productName?.toString()?.trim().orEmpty() }
            .filter { it.isNotEmpty() }
            .toSet()
    } catch (e: RuntimeException) {
        Log.w(TAG, "Не удалось получить аудиовыходы Bluetooth", e)
        emptySet()
    }

    private companion object {
        const val TAG = "BluetoothAudioMonitor"
    }
}
