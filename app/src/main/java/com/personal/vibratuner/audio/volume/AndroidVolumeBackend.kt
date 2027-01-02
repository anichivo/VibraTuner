package com.personal.vibratuner.audio.volume

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioManager
import android.util.Log
import kotlin.math.abs

/**
 * Реальная обёртка над AudioManager. ЕДИНСТВЕННОЕ место в приложении, где
 * меняется системная громкость.
 *
 * По умолчанию используется `setStreamVolume(..., flags = 0)` (без UI).
 * На прошивках ColorOS / OxygenOS (OnePlus, Android 15–16) `OplusAudioService`
 * может молча игнорировать абсолютный `setStreamVolume` из сервиса, но
 * пропускать пошаговый `adjustStreamVolume` или mute/unmute. Поэтому при отсутствии
 * эффекта бэкенд пробует:
 * 1) unmute (при подъёме из 0) или mute (при возврате в 0) + повтор `setStreamVolume(..., 0)`;
 * 2) пошаговый `adjustStreamVolume(..., 0)` к цели;
 * 3) в крайнем случае, если тихие вызовы (`flags = 0`) не довели до цели —
 *    те же вызовы с `FLAG_SHOW_UI`.
 *
 * Все возможные исключения перехватываются в [SystemVolumeController].
 */
class AndroidVolumeBackend(context: Context) : VolumeBackend {

    private val audioManager: AudioManager? =
        context.applicationContext.getSystemService(Context.AUDIO_SERVICE) as? AudioManager

    override fun getVolume(stream: Int): Int = requireAudioManager().getStreamVolume(stream)

    override fun getMaxVolume(stream: Int): Int = requireAudioManager().getStreamMaxVolume(stream)

    override fun setVolume(stream: Int, index: Int) {
        val manager = requireAudioManager()
        val maxIndex = manager.getStreamMaxVolume(stream)
        val minIndex = runCatching { manager.getStreamMinVolume(stream) }.getOrDefault(0)
        val clampedTarget = index.coerceIn(minIndex, maxIndex.coerceAtLeast(minIndex))
        var lastError: Exception? = null
        val strategy = VolumeAdjustStrategy.apply(
            targetIndex = clampedTarget,
            maxIndex = maxIndex,
            getVolume = { manager.getStreamVolume(stream) },
            isMuted = { runCatching { manager.isStreamMute(stream) }.getOrDefault(false) },
            setDirect = { target, flags ->
                try {
                    manager.setStreamVolume(stream, target, flags)
                } catch (e: Exception) {
                    lastError = e
                }
            },
            adjust = { direction, flags ->
                try {
                    manager.adjustStreamVolume(stream, direction, flags)
                } catch (e: Exception) {
                    lastError = e
                }
            }
        )
        val actual = manager.getStreamVolume(stream)
        if (strategy == VolumeAdjustStrategy.UNCHANGED && lastError != null) {
            throw lastError!!
        }
        if (strategy != VolumeAdjustStrategy.DIRECT) {
            Log.i(
                TAG,
                "Поток $stream: цель $clampedTarget, стратегия=$strategy, факт=$actual"
            )
        }
    }

    private fun requireAudioManager(): AudioManager =
        audioManager ?: throw IllegalStateException("AudioManager недоступен")

    private companion object {
        const val TAG = "SystemVolume"
    }
}

/**
 * Чистая (без Android-контекста) логика установки громкости с обходом
 * молчаливого отклонения `setStreamVolume` на OEM-прошивках (OxygenOS/ColorOS).
 * Покрывается JVM-тестами без Robolectric.
 */
internal enum class VolumeAdjustStrategy {
    DIRECT,
    UNMUTE_AND_DIRECT,
    MUTE_AND_DIRECT,
    STEP_SILENT,
    DIRECT_WITH_UI,
    STEP_WITH_UI,
    UNCHANGED;

    companion object {
        private const val MAX_STEP_CAP = 200
        private const val FLAGS_SILENT = 0

        fun apply(
            targetIndex: Int,
            maxIndex: Int,
            getVolume: () -> Int,
            isMuted: () -> Boolean,
            setDirect: (index: Int, flags: Int) -> Unit,
            adjust: (direction: Int, flags: Int) -> Unit,
            flagShowUi: Int = AudioManager.FLAG_SHOW_UI,
            adjustRaise: Int = AudioManager.ADJUST_RAISE,
            adjustLower: Int = AudioManager.ADJUST_LOWER,
            adjustUnmute: Int = AudioManager.ADJUST_UNMUTE,
            adjustMute: Int = AudioManager.ADJUST_MUTE
        ): VolumeAdjustStrategy {
            val before = getVolume()
            setDirect(targetIndex, FLAGS_SILENT)
            var actual = getVolume()
            if (actual == targetIndex) return DIRECT

            if (targetIndex > 0 && (actual == 0 || isMuted())) {
                adjust(adjustUnmute, FLAGS_SILENT)
                setDirect(targetIndex, FLAGS_SILENT)
                actual = getVolume()
                if (actual == targetIndex) return UNMUTE_AND_DIRECT
            } else if (targetIndex == 0 && actual > 0) {
                adjust(adjustMute, FLAGS_SILENT)
                actual = getVolume()
                if (actual == 0) return MUTE_AND_DIRECT
                setDirect(0, FLAGS_SILENT)
                actual = getVolume()
                if (actual == 0) return MUTE_AND_DIRECT
            }

            if (actual != targetIndex) {
                val reached = stepToward(
                    targetIndex = targetIndex,
                    maxIndex = maxIndex,
                    getVolume = getVolume,
                    adjust = adjust,
                    flags = FLAGS_SILENT,
                    adjustRaise = adjustRaise,
                    adjustLower = adjustLower
                )
                actual = getVolume()
                if (targetIndex == 0 && actual > 0) {
                    adjust(adjustMute, FLAGS_SILENT)
                    actual = getVolume()
                }
                if (actual == targetIndex || (reached && actual != before)) return STEP_SILENT
            }

            if (actual != targetIndex) {
                if (targetIndex > 0 && (actual == 0 || isMuted())) {
                    adjust(adjustUnmute, flagShowUi)
                } else if (targetIndex == 0 && actual > 0) {
                    adjust(adjustMute, flagShowUi)
                    actual = getVolume()
                    if (actual == 0) return DIRECT_WITH_UI
                }
                val beforeUiDirect = actual
                setDirect(targetIndex, flagShowUi)
                actual = getVolume()
                if (actual == targetIndex) return DIRECT_WITH_UI

                stepToward(
                    targetIndex = targetIndex,
                    maxIndex = maxIndex,
                    getVolume = getVolume,
                    adjust = adjust,
                    flags = flagShowUi,
                    adjustRaise = adjustRaise,
                    adjustLower = adjustLower
                )
                actual = getVolume()
                if (targetIndex == 0 && actual > 0) {
                    adjust(adjustMute, flagShowUi)
                    actual = getVolume()
                }
                if (actual != beforeUiDirect && actual != before) return STEP_WITH_UI
                if (beforeUiDirect != before) return DIRECT_WITH_UI
            }

            return if (actual == before) UNCHANGED else STEP_SILENT
        }

        /**
         * Пошагово ведёт громкость к [targetIndex]. Возвращает `true`, если цель
         * достигнута или найдена ближайшая ступенька на устройстве с крупным шагом;
         * `false`, если система перестала принимать шаги до достижения цели.
         */
        private fun stepToward(
            targetIndex: Int,
            maxIndex: Int,
            getVolume: () -> Int,
            adjust: (direction: Int, flags: Int) -> Unit,
            flags: Int,
            adjustRaise: Int,
            adjustLower: Int
        ): Boolean {
            val maxSteps = (maxIndex.coerceAtLeast(1) + 2).coerceAtMost(MAX_STEP_CAP)
            var current = getVolume()
            repeat(maxSteps) {
                if (current == targetIndex) return true
                val direction = if (current < targetIndex) adjustRaise else adjustLower
                adjust(direction, flags)
                val after = getVolume()
                if (after == current) return false
                val overshot = (current < targetIndex && after > targetIndex) ||
                    (current > targetIndex && after < targetIndex)
                if (overshot) {
                    if (abs(after - targetIndex) > abs(current - targetIndex)) {
                        val back = if (after > targetIndex) adjustLower else adjustRaise
                        adjust(back, flags)
                    }
                    return true
                }
                current = after
            }
            return current == targetIndex
        }
    }
}

/**
 * Преобразование `AudioAttributes.usage` в поток системной громкости по
 * правилам Android (`AudioAttributes.getVolumeControlStream()`), а не
 * захардкоженный STREAM_MUSIC.
 *
 * Потоки вычисляются из атрибутов, с которыми РЕАЛЬНО созданы плееры
 * приложения (музыка и микрозвук); значения usage у Media3 `C.USAGE_*`
 * совпадают с `android.media.AudioAttributes.USAGE_*`.
 */
object AudioUsageStreams {

    /** null — usage неподдерживаемый/невалидный: поток пропускается. */
    fun streamForUsage(usage: Int): Int? = try {
        AudioAttributes.Builder()
            .setUsage(usage)
            .build()
            .volumeControlStream
            .takeIf { it >= 0 }
    } catch (e: Exception) {
        null
    }

    /** Различные потоки для набора usage'ов (без дублей). */
    fun streamsForUsages(usages: Collection<Int>): Set<Int> =
        usages.asSequence()
            .mapNotNull(::streamForUsage)
            .toSet()
}
