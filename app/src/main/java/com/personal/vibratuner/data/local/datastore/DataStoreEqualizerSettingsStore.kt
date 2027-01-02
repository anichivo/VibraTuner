package com.personal.vibratuner.data.local.datastore

import android.content.Context
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.floatPreferencesKey
import androidx.datastore.preferences.core.intPreferencesKey
import com.personal.vibratuner.audio.eq.EqualizerSettings
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

/**
 * Реализация [EqualizerSettingsStore] поверх существующего `DataStore<Preferences>`
 * приложения (`vibra_tuner_preferences`), того же механизма, что и остальные
 * настройки. Значения санитизируются и при чтении, и при записи.
 */
class DataStoreEqualizerSettingsStore(context: Context) : EqualizerSettingsStore {

    private val dataStore = context.dataStore

    override val settings: Flow<EqualizerSettings> = dataStore.safeData(TAG).map { preferences ->
        EqualizerSettings.sanitize(
            enabled = preferences[KEY_ENABLED] ?: false,
            bassPercent = preferences[KEY_BASS_PERCENT]
                ?: EqualizerSettings.TONE_NEUTRAL_PERCENT,
            treblePercent = preferences[KEY_TREBLE_PERCENT]
                ?: EqualizerSettings.TONE_NEUTRAL_PERCENT,
            overboostPercent = preferences[KEY_OVERBOOST_PERCENT]
                ?: EqualizerSettings.OVERBOOST_MIN_PERCENT,
            speed = preferences[KEY_SPEED] ?: EqualizerSettings.DEFAULT_SPEED,
            scheduledFromMax = preferences[KEY_SCHEDULED_FROM_MAX] ?: EqualizerSettings.DEFAULT.scheduledFromMax,
            // Старые версии сохраняли ненулевую задержку даже при выключенном эхе.
            echoDelayMs = if (preferences[KEY_ECHO_ENABLED] == true) {
                preferences[KEY_ECHO_DELAY_MS] ?: LEGACY_ECHO_DELAY_MS
            } else EqualizerSettings.DEFAULT_ECHO_DELAY_MS
        )
    }

    override suspend fun save(settings: EqualizerSettings) {
        val s = EqualizerSettings.sanitize(settings)
        dataStore.edit { preferences ->
            preferences[KEY_ENABLED] = s.enabled
            preferences[KEY_BASS_PERCENT] = s.bassPercent
            preferences[KEY_TREBLE_PERCENT] = s.treblePercent
            preferences[KEY_OVERBOOST_PERCENT] = s.overboostPercent
            preferences[KEY_SPEED] = s.speed
            preferences[KEY_SCHEDULED_FROM_MAX] = s.scheduledFromMax
            preferences[KEY_ECHO_ENABLED] = s.echoDelayMs > 0
            preferences[KEY_ECHO_DELAY_MS] = s.echoDelayMs
        }
    }

    private companion object {
        const val LEGACY_ECHO_DELAY_MS = 200
        const val TAG = "EqualizerSettingsStore"
        val KEY_ENABLED = booleanPreferencesKey("equalizer_enabled")
        val KEY_BASS_PERCENT = intPreferencesKey("equalizer_bass_percent")
        val KEY_TREBLE_PERCENT = intPreferencesKey("equalizer_treble_percent")
        val KEY_OVERBOOST_PERCENT = intPreferencesKey("equalizer_overboost_percent")
        val KEY_SPEED = floatPreferencesKey("equalizer_speed")
        val KEY_SCHEDULED_FROM_MAX = booleanPreferencesKey("scheduled_volume_from_max")
        val KEY_ECHO_ENABLED = booleanPreferencesKey("equalizer_echo_enabled")
        val KEY_ECHO_DELAY_MS = intPreferencesKey("equalizer_echo_delay_ms")
    }
}
