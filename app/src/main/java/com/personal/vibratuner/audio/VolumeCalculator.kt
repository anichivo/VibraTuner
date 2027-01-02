package com.personal.vibratuner.audio

import com.personal.vibratuner.audio.eq.EqualizerSettings

/** Громкость плееров. Уровни сеанса и микрозвука задаются на шкале Android отдельно. */
object VolumeCalculator {

    /** Программные усиления двух плееров сервиса после композиции. */
    data class EffectiveVolumes(
        val music: Float,
        val microsound: Float
    )

    /** Нейтральное усиление: ничего не усиливает и не приглушает. */
    const val NEUTRAL_GAIN: Float = 1.0f

    /**
     * Приводит любое усиление к 0..1. NaN (битые данные DataStore/БД) даёт
     * нейтральное 1.0, чтобы неожиданный ноль не заглушил сеанс.
     */
    fun sanitizeGain(value: Float): Float = when {
        value.isNaN() -> NEUTRAL_GAIN
        value < 0f -> 0f
        value > 1f -> 1f
        else -> value
    }

    /**
     * Здесь остаются ручное усиление и нарастание. Системные проценты
     * повторно не умножаются на громкость плеера.
     */
    @Suppress("UNUSED_PARAMETER")
    fun effectiveVolumes(
        sessionVolume: Float,
        microsoundVolume: Float = NEUTRAL_GAIN,
        duckingFactor: Float = NEUTRAL_GAIN,
        settings: EqualizerSettings = EqualizerSettings.DEFAULT
    ): EffectiveVolumes {
        val session = sanitizeGain(sessionVolume)
        val microsound = sanitizeGain(microsoundVolume)
        val ducking = sanitizeGain(duckingFactor)
        return EffectiveVolumes(
            music = session * ducking,
            microsound = microsound * ducking
        )
    }

    /**
     * Усиление музыки, запущенной будильником. Источник громкости — усиление
     * самого будильника (0.0f–1.0f), ограничивается диапазоном [0.0f, 1.0f].
     */
    fun calculateAlarmMusicGain(alarmGain: Float): Float = sanitizeGain(alarmGain)

    /**
     * Выбор громкости сеанса по источнику запуска:
     * будильник → процент применяется один раз, в Android или в плеере;
     * ручное воспроизведение → текущее усиление музыки (0..1).
     */
    fun calculateTargetMusicGain(
        alarmGain: Float?,
        currentGain: Float,
        settings: EqualizerSettings = EqualizerSettings.DEFAULT
    ): Float {
        return if (alarmGain != null) {
            scheduledPlayerGain(alarmGain, settings)
        } else {
            sanitizeGain(currentGain)
        }
    }

    fun scheduledPlayerGain(level: Float, settings: EqualizerSettings): Float =
        if (settings.scheduledFromMax) NEUTRAL_GAIN else sanitizeGain(level)

    /**
     * Прогресс нарастания громкости от 0.0f до 1.0f (это ducking-фактор
     * композиции). Если rampDurationMs <= 0, нарастание отключено и сразу
     * возвращается 1.0f.
     */
    fun calculateRampProgress(elapsedMs: Long, rampDurationMs: Long): Float {
        if (rampDurationMs <= 0L) return 1.0f
        val elapsedClamped = elapsedMs.coerceAtLeast(0L)
        return (elapsedClamped.toFloat() / rampDurationMs.toFloat()).coerceIn(0.0f, 1.0f)
    }
}
