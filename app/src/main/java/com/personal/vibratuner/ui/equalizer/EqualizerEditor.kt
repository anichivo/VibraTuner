package com.personal.vibratuner.ui.equalizer

import com.personal.vibratuner.audio.eq.EqualizerSettings
import com.personal.vibratuner.data.repository.EqualizerRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlin.math.abs
import kotlin.math.roundToInt

/** Регуляторы эквалайзера, которые меняются протяжкой слайдера. */
enum class EqualizerControl {
    BASS,
    TREBLE,
    OVERBOOST,
    SPEED,
    ECHO_DELAY
}

/**
 * Состояние экрана эквалайзера и отложенная запись настроек.
 *
 * Чистый Kotlin (без Android), поэтому вся логика проверяется JVM-тестами
 * (`EqualizerEditorTest`). Экран показывает [settings]; единственный источник
 * истины — `EqualizerRepository.settings`:
 *  - пока пользователь тянет слайдер, показанное значение — локальная
 *    «незаписанная» дельта, наложенная на последние настройки из репозитория;
 *  - запись выполняется не чаще одного раза в [debounceMillis] мс (conflated:
 *    пока таймер идёт, новые значения только заменяют предыдущее), поэтому
 *    звук обновляется прямо во время протяжки;
 *  - `onSliderChangeFinished` (конец жеста) записывает последнее значение
 *    немедленно;
 *  - когда репозиторий присылает подтверждённое значение, локальная дельта
 *    снимается, поэтому показанное состояние не может разойтись с хранилищем.
 *
 * Все методы и сбор Flow вызываются в одном (главном) потоке, как и остальные
 * ViewModel-ы проекта. Записи сериализованы [writeMutex], чтобы параллельные
 * действия (переключатель во время протяжки) не теряли данные при
 * read-modify-write в репозитории.
 */
class EqualizerEditor(
    private val repository: EqualizerRepository,
    private val scope: CoroutineScope,
    private val debounceMillis: Long = DEBOUNCE_WRITE_MS
) {
    private val _settings = MutableStateFlow(EqualizerSettings.DEFAULT)

    /** Показанные настройки: репозиторий + ещё не подтверждённая локальная дельта. */
    val settings: StateFlow<EqualizerSettings> = _settings.asStateFlow()

    /** Последние настройки, реально пришедшие из репозитория. */
    private var persisted = EqualizerSettings.DEFAULT

    private var pendingEnabled: Boolean? = null
    private val pendingSliders = mutableMapOf<EqualizerControl, Float>()

    private val writeMutex = Mutex()
    private var debounceJob: Job? = null
    private val dirtyControls = linkedSetOf<EqualizerControl>()

    init {
        scope.launch {
            repository.settings.collect { value ->
                persisted = value
                if (pendingEnabled == value.enabled) pendingEnabled = null
                val iterator = pendingSliders.entries.iterator()
                while (iterator.hasNext()) {
                    val entry = iterator.next()
                    if (confirmedBy(entry.key, entry.value, value)) iterator.remove()
                }
                _settings.value = displaySettings(value)
            }
        }
    }

    /** Включение/выключение эквалайзера сохраняется сразу. */
    fun setEnabled(enabled: Boolean) {
        pendingEnabled = enabled
        publish()
        write { repository.setEnabled(enabled) }
    }

    fun setScheduledFromMax(fromMax: Boolean) {
        write { repository.setScheduledFromMax(fromMax) }
    }

    /**
     * Пресет меняет bass/treble/overboost/echoDelayMs. Незаписанная протяжка по
     * этим же полям отменяется, чтобы не перезаписать пресет старым значением.
     */
    fun selectPreset(preset: EqualizerPreset) {
        dirtyControls.removeAll(PRESET_CONTROLS)
        if (dirtyControls.isEmpty()) cancelDebounceJob()
        pendingSliders[EqualizerControl.BASS] = preset.bassPercent.toFloat()
        pendingSliders[EqualizerControl.TREBLE] = preset.treblePercent.toFloat()
        pendingSliders[EqualizerControl.OVERBOOST] = preset.overboostPercent.toFloat()
        pendingSliders[EqualizerControl.ECHO_DELAY] = preset.echoDelayMs.toFloat()
        publish()
        write {
            repository.applyPreset(
                bassPercent = preset.bassPercent,
                treblePercent = preset.treblePercent,
                overboostPercent = preset.overboostPercent,
                echoDelayMs = preset.echoDelayMs
            )
        }
    }

    /**
     * Новое значение слайдера: сразу показывается и планируется отложенная
     * запись. Значение нормализуется (округление процентов, пределы из
     * [EqualizerSettings]).
     */
    fun onSliderChanged(control: EqualizerControl, rawValue: Float) {
        val value = normalize(control, rawValue)
        pendingSliders[control] = value
        dirtyControls.add(control)
        publish()
        scheduleDebouncedWrite()
    }

    /** Конец жеста: все незаписанные значения записываются немедленно. */
    fun onSliderChangeFinished() {
        val batch = drainDirtySliders()
        cancelDebounceJob()
        if (batch.isNotEmpty()) {
            write {
                for ((control, value) in batch) {
                    writeSlider(control, value)
                }
            }
        }
    }

    /** Сброс одного регулятора к значению по умолчанию (сразу сохраняется). */
    fun reset(control: EqualizerControl) {
        val value = defaultSliderValue(control)
        dirtyControls.remove(control)
        if (dirtyControls.isEmpty()) cancelDebounceJob()
        pendingSliders[control] = value
        publish()
        write { writeSlider(control, value) }
    }

    // --- Отложенная запись -------------------------------------------------

    private fun scheduleDebouncedWrite() {
        // Conflated: пока таймер уже идёт, новое значение лишь заменяет
        // предыдущее в pendingSliders; если правки пришли во время IO-записи,
        // цикл ниже подхватит их в следующей итерации.
        if (debounceJob?.isActive == true) return
        debounceJob = scope.launch {
            while (dirtyControls.isNotEmpty()) {
                delay(debounceMillis)
                val batch = drainDirtySliders()
                if (batch.isEmpty()) break
                writeMutex.withLock {
                    for ((control, value) in batch) {
                        writeSlider(control, value)
                    }
                }
            }
        }
    }

    private fun drainDirtySliders(): List<Pair<EqualizerControl, Float>> {
        if (dirtyControls.isEmpty()) return emptyList()
        val batch = dirtyControls.mapNotNull { control ->
            pendingSliders[control]?.let { value -> control to value }
        }
        dirtyControls.clear()
        return batch
    }

    private fun cancelDebounceJob() {
        debounceJob?.cancel()
        debounceJob = null
    }

    private fun write(block: suspend () -> Unit) {
        scope.launch { writeMutex.withLock { block() } }
    }

    private suspend fun writeSlider(control: EqualizerControl, value: Float) {
        when (control) {
            EqualizerControl.BASS -> repository.setBassPercent(value.roundToInt())
            EqualizerControl.TREBLE -> repository.setTreblePercent(value.roundToInt())
            EqualizerControl.OVERBOOST -> repository.setOverboostPercent(value.roundToInt())
            EqualizerControl.SPEED -> repository.setSpeed(value)
            EqualizerControl.ECHO_DELAY -> repository.setEchoDelayMs(value.roundToInt())
        }
    }

    // --- Состояние ---------------------------------------------------------

    private fun publish() {
        _settings.value = displaySettings(persisted)
    }

    private fun displaySettings(base: EqualizerSettings): EqualizerSettings {
        var result = base
        pendingEnabled?.let { result = result.copy(enabled = it) }
        pendingSliders.forEach { (control, value) ->
            result = when (control) {
                EqualizerControl.BASS -> result.copy(
                    bassPercent = value.roundToInt().coerceIn(
                        EqualizerSettings.TONE_MIN_PERCENT,
                        EqualizerSettings.TONE_MAX_PERCENT
                    )
                )

                EqualizerControl.TREBLE -> result.copy(
                    treblePercent = value.roundToInt().coerceIn(
                        EqualizerSettings.TONE_MIN_PERCENT,
                        EqualizerSettings.TONE_MAX_PERCENT
                    )
                )

                EqualizerControl.OVERBOOST -> result.copy(
                    overboostPercent = value.roundToInt().coerceIn(
                        EqualizerSettings.OVERBOOST_MIN_PERCENT,
                        EqualizerSettings.OVERBOOST_MAX_PERCENT
                    )
                )

                EqualizerControl.SPEED -> result.copy(speed = value)
                EqualizerControl.ECHO_DELAY -> result.copy(echoDelayMs = value.roundToInt())
            }
        }
        return result
    }

    private fun normalize(control: EqualizerControl, rawValue: Float): Float = when (control) {
        EqualizerControl.BASS -> rawValue.roundToInt()
            .coerceIn(EqualizerSettings.TONE_MIN_PERCENT, EqualizerSettings.TONE_MAX_PERCENT)
            .toFloat()

        EqualizerControl.TREBLE -> rawValue.roundToInt()
            .coerceIn(
                EqualizerSettings.TONE_MIN_PERCENT,
                EqualizerSettings.TONE_MAX_PERCENT
            )
            .toFloat()

        EqualizerControl.OVERBOOST -> rawValue.roundToInt()
            .coerceIn(
                EqualizerSettings.OVERBOOST_MIN_PERCENT,
                EqualizerSettings.OVERBOOST_MAX_PERCENT
            )
            .toFloat()

        EqualizerControl.ECHO_DELAY -> rawValue.roundToInt()
            .coerceIn(EqualizerSettings.ECHO_DELAY_MIN_MS, EqualizerSettings.ECHO_DELAY_MAX_MS)
            .toFloat()

        EqualizerControl.SPEED -> when {
            rawValue.isNaN() -> EqualizerSettings.DEFAULT_SPEED
            else -> rawValue.coerceIn(EqualizerSettings.SPEED_MIN, EqualizerSettings.SPEED_MAX)
        }
    }

    private fun confirmedBy(
        control: EqualizerControl,
        pendingValue: Float,
        settings: EqualizerSettings
    ): Boolean = when (control) {
        EqualizerControl.BASS -> pendingValue.roundToInt() == settings.bassPercent
        EqualizerControl.TREBLE -> pendingValue.roundToInt() == settings.treblePercent
        EqualizerControl.OVERBOOST -> pendingValue.roundToInt() == settings.overboostPercent
        EqualizerControl.SPEED -> abs(pendingValue - settings.speed) < SPEED_EPSILON
        EqualizerControl.ECHO_DELAY -> pendingValue.roundToInt() == settings.echoDelayMs
    }

    private fun defaultSliderValue(control: EqualizerControl): Float = when (control) {
        EqualizerControl.BASS -> EqualizerSettings.TONE_NEUTRAL_PERCENT.toFloat()
        EqualizerControl.TREBLE -> EqualizerSettings.TONE_NEUTRAL_PERCENT.toFloat()
        EqualizerControl.OVERBOOST -> EqualizerSettings.OVERBOOST_MIN_PERCENT.toFloat()
        EqualizerControl.SPEED -> EqualizerSettings.DEFAULT_SPEED
        EqualizerControl.ECHO_DELAY -> EqualizerSettings.DEFAULT_ECHO_DELAY_MS.toFloat()
    }

    companion object {
        /** Пауза conflated-записи во время протяжки слайдера. */
        const val DEBOUNCE_WRITE_MS: Long = 100L

        private const val SPEED_EPSILON = 0.0001f

        private val PRESET_CONTROLS = setOf(
            EqualizerControl.BASS,
            EqualizerControl.TREBLE,
            EqualizerControl.OVERBOOST,
            EqualizerControl.ECHO_DELAY
        )
    }
}
