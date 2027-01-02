package com.personal.vibratuner.ui.schedule

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.personal.vibratuner.VibraTunerApplication
import com.personal.vibratuner.data.local.alarm.AlarmCalculator
import com.personal.vibratuner.data.local.alarm.AlarmScheduler
import com.personal.vibratuner.data.local.db.AlarmEntity
import com.personal.vibratuner.data.local.db.AlarmSoundSource
import com.personal.vibratuner.data.local.db.PlaylistSummary
import com.personal.vibratuner.data.local.db.TrackEntity
import com.personal.vibratuner.service.SoundPlaybackService
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

class ScheduleViewModel(application: Application) : AndroidViewModel(application) {

    private val app = application as VibraTunerApplication
    val bluetoothConnection = app.bluetoothAudio.connection
    private val alarmDao = app.database.alarmDao()
    private val bluetoothOffer = MutableStateFlow<String?>(null)
    val suggestedBluetoothName = bluetoothOffer.asStateFlow()
    val connectedDevices = app.bluetoothAudio.connectedDevices

    fun dismissBluetoothOffer() {
        bluetoothOffer.value = null
    }

    fun enableBluetooth(name: String) {
        viewModelScope.launch {
            app.preferencesDataStore.enableScheduleBluetooth(name)
            dismissBluetoothOffer()
        }
    }

    private val playlistRepository = app.playlistRepository

    /**
     * Сеансы из Room. `null` — первый ответ БД ещё не пришёл: экран обязан
     * отличать такую загрузку от настоящего пустого списка, иначе на кадр
     * мелькает «Сеансы не настроены». После первого ответа значение уже
     * никогда не сбрасывается в `null` (в том числе при возврате на вкладку).
     */
    val alarms: StateFlow<List<AlarmEntity>?> = alarmDao.getAllAlarmsFlow()
        .stateIn(viewModelScope, SharingStarted.Eagerly, null)

    /**
     * Имена плейлистов каталога «От автора» (catalogId -> name) из КЕША манифеста,
     * без сети. Обновляются реактивно, как только каталог загрузил/перечитал манифест.
     */
    val catalogPlaylistNames: StateFlow<Map<String, String>> = app.authorManifest.cachedPlaylists
        .onStart {
            if (app.authorManifest.cachedPlaylists.value == null) {
                try {
                    app.authorManifest.loadCached()
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    // Ошибка чтения кеша не мешает расписанию.
                }
            }
        }
        .map { playlists -> playlists.orEmpty().associate { it.id to it.name } }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyMap())

    /** Библиотека треков для выбора мелодии будильника. */
    val tracks: StateFlow<List<TrackEntity>> =
        app.database.trackDao().getAllTracksFlow()
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    /** Локальные плейлисты (включая «Любимое») для источника PLAYLIST. */
    val playlistList: StateFlow<List<PlaylistSummary>> = playlistRepository.playlistsWithCounts()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    fun toggleAlarm(alarm: AlarmEntity) {
        viewModelScope.launch {
            val updated = alarm.copy(isEnabled = !alarm.isEnabled)
            if (!updated.isEnabled) {
                // Если «Включение колонки» уже играет, отменяем остаток последовательности.
                SoundPlaybackService.cancelAlarmSequence(alarm.id)
            }
            alarmDao.updateAlarm(updated)
            AlarmScheduler.rescheduleAll(
                getApplication(),
                reason = "вкл/выкл будильника id=${alarm.id}"
            )
        }
    }

    fun deleteAlarm(alarm: AlarmEntity) {
        viewModelScope.launch {
            SoundPlaybackService.cancelAlarmSequence(alarm.id)
            alarmDao.deleteAlarm(alarm)
            AlarmScheduler.rescheduleAll(
                getApplication(),
                reason = "удаление будильника id=${alarm.id}"
            )
        }
    }

    /**
     * Создание/правка будильника из единого редактора.
     * Для источника PLAYLIST проверяется только валидация формы: существование
     * плейлиста не гарантируется (его могут удалить) — это решается при срабатывании.
     *
     * Плейлист каталога «От автора» хранится в `alarms.catalogPlaylistId` (v11):
     * его не нужно добавлять в библиотеку и скачивать, а треки при срабатывании
     * читаются из кеша манифеста.
     */
    fun saveAlarm(id: Long = 0, draft: AlarmEditResult) {
        viewModelScope.launch {
            val isPlaylist = draft.source == AlarmSoundSource.PLAYLIST
            val daysStr = AlarmCalculator.formatDaysOfWeek(draft.days)
            val alarm = AlarmEntity(
                id = id,
                hour = draft.hour,
                minute = draft.minute,
                durationMinutes = draft.durationMinutes,
                isEnabled = true,
                daysOfWeek = daysStr,
                label = "",
                trackId = draft.trackId,
                gain = draft.gain.coerceIn(0f, 1f),
                sourceType = draft.source.value,
                playlistId = if (isPlaylist) draft.playlistId else null,
                catalogPlaylistId = if (isPlaylist) draft.catalogPlaylistId else null,
                shuffle = isPlaylist && draft.shuffle
            )
            val insertedId = if (id == 0L) {
                alarmDao.insertAlarm(alarm)
            } else {
                // Редактирование отменяет возможный уже идущий предзвук этого будильника.
                SoundPlaybackService.cancelAlarmSequence(id)
                alarmDao.updateAlarm(alarm)
                null
            }
            AlarmScheduler.rescheduleAll(
                getApplication(),
                reason = if (id == 0L) "создание будильника" else "правка будильника id=$id"
            )
            // alarms.id — AUTOINCREMENT. Даже после удаления всех сеансов 1 не выдаётся повторно.
            if (insertedId == 1L) {
                val rule = app.preferencesDataStore.scheduleBluetoothFlow.first()
                if (!rule.enabled) bluetoothOffer.value = rule.deviceName
            }
        }
    }
}
