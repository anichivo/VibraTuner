package com.personal.vibratuner.ui.settings

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.personal.vibratuner.VibraTunerApplication
import com.personal.vibratuner.audio.choppy.ChoppyValidator
import com.personal.vibratuner.audio.eq.EqualizerSettings
import com.personal.vibratuner.core.i18n.AppLanguage
import com.personal.vibratuner.core.i18n.AppLocale
import com.personal.vibratuner.core.platform.PlatformCompat
import com.personal.vibratuner.service.SoundPlaybackService
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

data class ReliabilityStatus(
    val exactAlarms: Boolean,
    val permissionGranted: Boolean,
    val notificationsEnabled: Boolean?,
    val ignoringBattery: Boolean
)

class SettingsViewModel(application: Application) : AndroidViewModel(application) {

    private val app = application as VibraTunerApplication

    private val preferences = app.preferencesDataStore
    internal val youtubePlugin = app.youtubePlugin.state
    val youtubeEnabled: StateFlow<Boolean> = preferences.youtubePluginEnabledFlow
        .distinctUntilChanged()
        .stateIn(viewModelScope, SharingStarted.Eagerly, false)
    internal val youtube get() = app.youtube

    private val _reliabilityStatus = MutableStateFlow<ReliabilityStatus?>(null)
    val reliabilityStatus: StateFlow<ReliabilityStatus?> = _reliabilityStatus.asStateFlow()

    fun refreshReliabilityStatus() {
        viewModelScope.launch {
            _reliabilityStatus.value = withContext(Dispatchers.IO) {
                ReliabilityStatus(
                    exactAlarms = PlatformCompat.canScheduleExactAlarms(app),
                    permissionGranted = PlatformCompat.hasNotificationPermission(app),
                    notificationsEnabled = PlatformCompat.notificationsEnabled(app, VibraTunerApplication.CHANNEL_ID),
                    ignoringBattery = PlatformCompat.isIgnoringBatteryOptimizations(app)
                )
            }
        }
    }

    fun setYouTubeEnabled(enabled: Boolean) {
        app.appScope.launch {
            preferences.setYoutubePluginEnabled(enabled)
            if (enabled) youtube.initialize() else youtube.invalidate()
        }
    }
    val bluetoothConnection = app.bluetoothAudio.connection
    val missedBluetooth = preferences.missedBluetoothFlow

    fun onBluetoothEnabledChanged(enabled: Boolean) {
        viewModelScope.launch { preferences.setScheduleBluetoothEnabled(enabled) }
    }

    fun onBluetoothNameChanged(name: String) {
        viewModelScope.launch { preferences.setScheduleBluetoothName(name) }
    }

    fun clearMissedBluetooth() {
        viewModelScope.launch { preferences.setMissedBluetooth(null) }
    }

    /**
     * Единственный источник состояния проверки обновлений (часть 1). UI «Настроек»
     * (часть 2) читает отсюда переключатель и данные последнего релиза.
     */
    private val updateRepository = app.updateRepository

    val autoUpdateCheckEnabled: StateFlow<Boolean> = updateRepository.autoUpdateCheckEnabled
    val updateAvailable: StateFlow<Boolean> = updateRepository.updateAvailable
    val latestVersionName: StateFlow<String?> = updateRepository.latestVersionName
    val latestReleaseUrl: StateFlow<String> = updateRepository.latestReleaseUrl

    private val _volumeRampDurationSec = MutableStateFlow(10)
    val volumeRampDurationSec: StateFlow<Int> = _volumeRampDurationSec.asStateFlow()

    val scheduledFromMax: StateFlow<Boolean> = app.equalizerRepository.settings
        .map { it.scheduledFromMax }
        .distinctUntilChanged()
        .stateIn(viewModelScope, SharingStarted.Eagerly, EqualizerSettings.DEFAULT.scheduledFromMax)

    private val _choppyEnabled = MutableStateFlow(false)
    val choppyEnabled: StateFlow<Boolean> = _choppyEnabled.asStateFlow()

    private val _choppyPlayMinutes = MutableStateFlow(6)
    val choppyPlayMinutes: StateFlow<Int> = _choppyPlayMinutes.asStateFlow()

    private val _choppyPauseMinutes = MutableStateFlow(1)
    val choppyPauseMinutes: StateFlow<Int> = _choppyPauseMinutes.asStateFlow()

    private val _appLanguage = MutableStateFlow(AppLocale.readLanguage(app))
    val appLanguage: StateFlow<AppLanguage> = _appLanguage.asStateFlow()

    init {
        refreshReliabilityStatus()
        viewModelScope.launch {
            combine(
                preferences.volumeRampDurationSecFlow,
                preferences.choppyEnabledFlow,
                preferences.choppyPlayMinutesFlow,
                preferences.choppyPauseMinutesFlow
            ) { sec, enabled, playMin, pauseMin ->
                SettingsSnapshot(sec, enabled, playMin, pauseMin)
            }.distinctUntilChanged().collectLatest { snapshot ->
                _volumeRampDurationSec.value = snapshot.volumeRampSec
                _choppyEnabled.value = snapshot.choppyEnabled
                _choppyPlayMinutes.value = snapshot.choppyPlayMinutes
                _choppyPauseMinutes.value = snapshot.choppyPauseMinutes
            }
        }
    }

    private data class SettingsSnapshot(
        val volumeRampSec: Int,
        val choppyEnabled: Boolean,
        val choppyPlayMinutes: Int,
        val choppyPauseMinutes: Int
    )

    fun onVolumeRampDurationChanged(seconds: Int) {
        val clamped = seconds.coerceIn(0, MAX_VOLUME_RAMP_SEC)
        _volumeRampDurationSec.value = clamped
        viewModelScope.launch {
            preferences.setVolumeRampDurationSec(clamped)
        }
    }

    fun onScheduledFromMaxChanged(fromMax: Boolean) {
        viewModelScope.launch {
            app.equalizerRepository.setScheduledFromMax(fromMax)
        }
    }

    fun onChoppyEnabledChanged(enabled: Boolean) {
        _choppyEnabled.value = enabled
        viewModelScope.launch {
            preferences.setChoppyEnabled(enabled)
        }
    }

    fun onChoppyIntervalsChanged(playMin: Int, pauseMin: Int) {
        if (!ChoppyValidator.validate(playMin, pauseMin)) return
        _choppyPlayMinutes.value = playMin
        _choppyPauseMinutes.value = pauseMin
        viewModelScope.launch {
            preferences.setChoppyIntervals(playMin, pauseMin)
        }
    }

    companion object {
        const val MAX_VOLUME_RAMP_SEC = 60
    }

    /**
     * Переключатель «Проверять обновления» (часть 2 вызывает его из Switch).
     * Включение сразу запускает одну проверку в фоне; выключение снимает
     * флаг обновления, сохранённые данные не удаляются.
     */
    fun onAutoUpdateCheckEnabledChanged(enabled: Boolean) {
        updateRepository.setAutoUpdateCheckEnabled(enabled)
    }

    /**
     * Меняет язык интерфейса. Возвращает `true`, если фактическая локаль
     * изменилась и Activity нужно пересоздать.
     */
    fun onAppLanguageChanged(language: AppLanguage): Boolean {
        if (_appLanguage.value == language) return false
        val previousLocale = AppLocale.resolveEffectiveLocale(_appLanguage.value)
        val nextLocale = AppLocale.resolveEffectiveLocale(language)
        _appLanguage.value = language
        AppLocale.saveLanguage(app, language)
        app.appScope.launch {
            preferences.setAppLanguage(language)
        }
        if (previousLocale.language != nextLocale.language) {
            app.refreshNotificationChannel()
            SoundPlaybackService.refreshNotification()
            return true
        }
        return false
    }
}
