package com.personal.vibratuner.data.local.generated

import com.personal.vibratuner.audio.generator.GeneratorSettings
import com.personal.vibratuner.audio.generator.Rhythm
import com.personal.vibratuner.audio.generator.Signal
import java.util.UUID

/**
 * Параметры сохранённого трека генератора, закодированные прямо в URI.
 *
 * Новые треки сохраняются моментально без кодирования M4A с URI вида
 * `vibratuner:generated/v2_..._<uuid>` и синтезируются на лету в `GeneratorMediaSource`
 * без ограничения времени (minutes = 0). Старые приватные `.m4a`-файлы
 * (`content://com.personal.vibratuner.generated/tracks/v1|v2_...m4a`) по-прежнему
 * разбираются для редактирования и удаления.
 */
internal object GeneratedTrack {
    const val AUTHORITY = "com.personal.vibratuner.generated"
    private const val LEGACY_PREFIX = "content://$AUTHORITY/tracks/"
    private const val LEGACY_SUFFIX = ".m4a"
    private const val SYNTHETIC_PREFIX = "vibratuner:generated/"
    private val payloadPattern = Regex(
        "v([12])_([A-Z]+)_([0-9]+)_([A-Z]+)_([0-9]+)_([0-9]+)_((?:[0-9]+_){0,9})[0-9a-f-]{36}"
    )

    private fun payload(settings: GeneratorSettings): String = with(settings) {
        "v2_${signal.name}_${hz}_${rhythm.name}_${bpm}_${minutes}_" +
            "${volume}_${motion}_${variety}_${percussion}_${length}_${minGapMs}_${maxGapMs}_0_${seed}_${UUID.randomUUID()}"
    }

    /** Имя файла для обратной совместимости с прежним форматом хранения. */
    fun fileName(settings: GeneratorSettings): String = payload(settings) + LEGACY_SUFFIX

    /** Моментальный процедурный URI (без создания файла на диске). */
    fun syntheticUri(settings: GeneratorSettings): String = SYNTHETIC_PREFIX + payload(settings)

    /** Приватный M4A-файл старого формата в `filesDir/generated`. */
    fun isOwnFileUri(uri: String): Boolean {
        if (!uri.startsWith(LEGACY_PREFIX) || !uri.endsWith(LEGACY_SUFFIX)) return false
        val body = uri.removePrefix(LEGACY_PREFIX).removeSuffix(LEGACY_SUFFIX)
        return payloadPattern.matches(body)
    }

    /** Процедурный сохранённый трек, воспроизводимый через `GeneratorMediaSource`. */
    fun isSyntheticUri(uri: String): Boolean {
        if (!uri.startsWith(SYNTHETIC_PREFIX)) return false
        return payloadPattern.matches(uri.removePrefix(SYNTHETIC_PREFIX))
    }

    fun settings(uri: String): GeneratorSettings? {
        val body = when {
            uri.startsWith(SYNTHETIC_PREFIX) -> uri.removePrefix(SYNTHETIC_PREFIX)
            uri.startsWith(LEGACY_PREFIX) && uri.endsWith(LEGACY_SUFFIX) ->
                uri.removePrefix(LEGACY_PREFIX).removeSuffix(LEGACY_SUFFIX)
            else -> return null
        }
        val match = payloadPattern.matchEntire(body) ?: return null
        val (version, signal, hz, rhythm, bpm, minutes, extras) = match.destructured
        return try {
            val base = GeneratorSettings(
                Signal.valueOf(signal), hz.toInt(), Rhythm.valueOf(rhythm), bpm.toInt(), minutes.toInt()
            )
            if (version == "1") return base.takeIf { extras.isEmpty() }
            val values = extras.removeSuffix("_").split('_').map { it.toInt() }
            if (values.size != 9) return null
            base.copy(
                volume = values[0], motion = values[1], variety = values[2], percussion = values[3],
                length = values[4], minGapMs = values[5], maxGapMs = values[6], seed = values[8]
            )
        } catch (_: IllegalArgumentException) {
            null
        }
    }
}
