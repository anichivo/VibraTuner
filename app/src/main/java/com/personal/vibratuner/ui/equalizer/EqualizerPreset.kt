package com.personal.vibratuner.ui.equalizer

import androidx.annotation.StringRes
import com.personal.vibratuner.R
import com.personal.vibratuner.audio.eq.EqualizerSettings

/**
 * Быстрые пресеты эквалайзера. Пресет меняет bass/treble/overboost/echoDelayMs;
 * скорость и переключатели (включение, режим громкости сеансов) не трогает.
 *
 * Проценты тембра рассчитаны для стандартного диапазона ±15 дБ:
 * -80% = -12 дБ, -60% = -9 дБ, -40% = -6 дБ, +60% = +9 дБ.
 *
 * Чистая логика без Android: сопоставление с текущими настройками и применение
 * покрыты обычными JVM-тестами (`EqualizerPresetTest`).
 */
enum class EqualizerPreset(
    @param:StringRes val nameRes: Int,
    val bassPercent: Int,
    val treblePercent: Int,
    val overboostPercent: Int,
    val echoDelayMs: Int
) {
    NEUTRAL(
        R.string.equalizer_preset_neutral,
        bassPercent = 0,
        treblePercent = 0,
        overboostPercent = 0,
        echoDelayMs = 0
    ),
    BASS(
        R.string.equalizer_preset_bass,
        bassPercent = 70,
        treblePercent = -80,
        overboostPercent = 0,
        echoDelayMs = 0
    ),
    TREBLE(
        R.string.equalizer_preset_treble,
        bassPercent = -60,
        treblePercent = 70,
        overboostPercent = 0,
        echoDelayMs = 0
    ),
    ECHO(
        R.string.equalizer_preset_echo,
        bassPercent = 60,
        treblePercent = -40,
        overboostPercent = 0,
        echoDelayMs = 100
    );

    /**
     * Чип показан выбранным ТОЛЬКО при точном совпадении всех четырёх значений
     * пресета. Скорость и переключатели на совпадение не влияют.
     */
    fun matches(settings: EqualizerSettings): Boolean =
        settings.bassPercent == bassPercent &&
            settings.treblePercent == treblePercent &&
            settings.overboostPercent == overboostPercent &&
            settings.echoDelayMs == echoDelayMs

    /** Копия настроек со значениями пресета; остальные поля не меняются. */
    fun applyTo(settings: EqualizerSettings): EqualizerSettings = settings.copy(
        bassPercent = bassPercent,
        treblePercent = treblePercent,
        overboostPercent = overboostPercent,
        echoDelayMs = echoDelayMs
    )

    companion object {
        /** Единственный пресет, точно совпадающий с настройками, либо null. */
        fun of(settings: EqualizerSettings): EqualizerPreset? =
            entries.firstOrNull { it.matches(settings) }
    }
}
