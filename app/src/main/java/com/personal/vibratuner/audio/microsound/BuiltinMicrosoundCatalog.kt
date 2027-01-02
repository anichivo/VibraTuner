package com.personal.vibratuner.audio.microsound

import androidx.annotation.RawRes
import androidx.annotation.StringRes
import com.personal.vibratuner.R

/**
 * Один встроенный микрозвук каталога.
 *
 * @property id Стабильный строковый идентификатор. НИКОГДА не переименовывать:
 * он сохраняется в БД (`microsounds.uri`) в виде `builtin:<id>`.
 * @property nameRes Отображаемое название (только из `strings.xml`).
 * @property rawRes Ссылка на файл в `res/raw` (формат — MP3, см. STATE.md).
 * @property categoryRes Необязательная категория (вторая строка в списке выбора).
 */
data class BuiltinMicrosound(
    val id: String,
    @param:StringRes val nameRes: Int,
    @param:RawRes val rawRes: Int,
    val library: MicrosoundLibrary,
    @param:StringRes val categoryRes: Int? = null
)

/** Два списка выбора. Общие записи хранятся в APK в одном экземпляре. */
enum class MicrosoundLibrary { SPEAKER, REGULAR, BOTH }

/**
 * ЕДИНСТВЕННЫЙ каталог встроенных микрозвуков (поставляются внутри APK).
 *
 * Выбор хранится в существующем поле `microsounds.uri` как `builtin:<id>`,
 * поэтому схема Room НЕ меняется, а старые пользовательские файлы (content://)
 * продолжают работать без конвертации.
 *
 * Чтобы добавить новый звук: 1) положить файл в `app/src/main/res/raw`
 * (имя — строчное snake_case, MP3); 2) добавить одну строку названия (и, если
 * нужно, категории) в `strings.xml`; 3) добавить одну запись в [entries].
 *
 * Каталог содержит ТОЛЬКО реальные записи владельца (папки `KolonkaZvuki/` и `microsounds/`).
 * Сгенерированные плейсхолдеры v1 (`chime`, `bell`, `droplet`, `ping`,
 * `low_gong`, `pulse`) удалены навсегда — их id НИКОГДА не возвращаются:
 * сохранённые строки с ними дают «звук недоступен» и пропускаются с логом.
 */
object BuiltinMicrosoundCatalog {

    /** Префикс сохранённого значения для встроенного звука. */
    const val SCHEME_PREFIX = "builtin:"

    val entries: List<BuiltinMicrosound> = listOf(
        BuiltinMicrosound(
            id = "s3_power_on",
            nameRes = R.string.microsound_builtin_s3_power_on,
            rawRes = R.raw.microsound_s3_power_on,
            library = MicrosoundLibrary.SPEAKER,
            categoryRes = R.string.microsound_category_notification
        ),
        BuiltinMicrosound(
            id = "ardilla",
            nameRes = R.string.microsound_builtin_ardilla,
            rawRes = R.raw.microsound_ardilla,
            library = MicrosoundLibrary.SPEAKER,
            categoryRes = R.string.microsound_category_notification
        ),
        BuiltinMicrosound(
            id = "astra",
            nameRes = R.string.microsound_builtin_astra,
            rawRes = R.raw.microsound_astra,
            library = MicrosoundLibrary.SPEAKER,
            categoryRes = R.string.microsound_category_notification
        ),
        BuiltinMicrosound(
            id = "bubbles",
            nameRes = R.string.microsound_builtin_bubbles,
            rawRes = R.raw.microsound_bubbles,
            library = MicrosoundLibrary.SPEAKER,
            categoryRes = R.string.microsound_category_notification
        ),
        BuiltinMicrosound(
            id = "dong",
            nameRes = R.string.microsound_builtin_dong,
            rawRes = R.raw.microsound_dong,
            library = MicrosoundLibrary.SPEAKER,
            categoryRes = R.string.microsound_category_notification
        ),
        BuiltinMicrosound(
            id = "galaxy",
            nameRes = R.string.microsound_builtin_galaxy,
            rawRes = R.raw.microsound_galaxy,
            library = MicrosoundLibrary.SPEAKER,
            categoryRes = R.string.microsound_category_notification
        ),
        BuiltinMicrosound(
            id = "marimba",
            nameRes = R.string.microsound_builtin_marimba,
            rawRes = R.raw.microsound_marimba,
            library = MicrosoundLibrary.SPEAKER,
            categoryRes = R.string.microsound_category_notification
        ),
        BuiltinMicrosound(
            id = "nokiapower",
            nameRes = R.string.microsound_builtin_nokiapower,
            rawRes = R.raw.microsound_nokiapower,
            library = MicrosoundLibrary.SPEAKER,
            categoryRes = R.string.microsound_category_notification
        ),
        BuiltinMicrosound(
            id = "outlook",
            nameRes = R.string.microsound_builtin_outlook,
            rawRes = R.raw.microsound_outlook,
            library = MicrosoundLibrary.SPEAKER,
            categoryRes = R.string.microsound_category_notification
        ),
        BuiltinMicrosound(
            id = "powerranger",
            nameRes = R.string.microsound_builtin_powerranger,
            rawRes = R.raw.microsound_powerranger,
            library = MicrosoundLibrary.SPEAKER,
            categoryRes = R.string.microsound_category_notification
        ),
        BuiltinMicrosound(
            id = "vivobullet",
            nameRes = R.string.microsound_builtin_vivobullet,
            rawRes = R.raw.microsound_vivobullet,
            library = MicrosoundLibrary.SPEAKER,
            categoryRes = R.string.microsound_category_notification
        ),
        BuiltinMicrosound(
            id = "whippl",
            nameRes = R.string.microsound_builtin_whippl,
            rawRes = R.raw.microsound_whippl,
            library = MicrosoundLibrary.SPEAKER,
            categoryRes = R.string.microsound_category_notification
        ),
        BuiltinMicrosound(
            id = "windows",
            nameRes = R.string.microsound_builtin_windows,
            rawRes = R.raw.microsound_windows,
            library = MicrosoundLibrary.SPEAKER,
            categoryRes = R.string.microsound_category_notification
        ),
        BuiltinMicrosound(
            id = "telegram",
            nameRes = R.string.microsound_builtin_telegram,
            rawRes = R.raw.microsound_telegram,
            library = MicrosoundLibrary.REGULAR,
            categoryRes = R.string.microsound_category_notification
        ),
        BuiltinMicrosound(
            id = "notification",
            nameRes = R.string.microsound_builtin_notification,
            rawRes = R.raw.microsound_notification,
            library = MicrosoundLibrary.REGULAR,
            categoryRes = R.string.microsound_category_notification
        ),
        BuiltinMicrosound(
            id = "notification_2",
            nameRes = R.string.microsound_builtin_notification_2,
            rawRes = R.raw.microsound_notification_2,
            library = MicrosoundLibrary.SPEAKER,
            categoryRes = R.string.microsound_category_notification
        ),
        BuiltinMicrosound(
            id = "notification_3",
            nameRes = R.string.microsound_builtin_notification_3,
            rawRes = R.raw.microsound_notification_3,
            library = MicrosoundLibrary.SPEAKER,
            categoryRes = R.string.microsound_category_notification
        ),
        BuiltinMicrosound(
            id = "bluetooth_connected",
            nameRes = R.string.microsound_builtin_bluetooth_connected,
            rawRes = R.raw.microsound_bluetooth_connected,
            library = MicrosoundLibrary.BOTH,
            categoryRes = R.string.microsound_category_notification
        ),
        BuiltinMicrosound(
            id = "iphone_ringtone",
            nameRes = R.string.microsound_builtin_iphone_ringtone,
            rawRes = R.raw.microsound_iphone_ringtone,
            library = MicrosoundLibrary.REGULAR,
            categoryRes = R.string.microsound_category_notification
        ),
        BuiltinMicrosound(
            id = "phone_vibration",
            nameRes = R.string.microsound_builtin_phone_vibration,
            rawRes = R.raw.microsound_phone_vibration,
            library = MicrosoundLibrary.REGULAR,
            categoryRes = R.string.microsound_category_notification
        ),
        BuiltinMicrosound(
            id = "short_triple_vibration",
            nameRes = R.string.microsound_builtin_short_triple_vibration,
            rawRes = R.raw.microsound_short_triple_vibration,
            library = MicrosoundLibrary.REGULAR,
            categoryRes = R.string.microsound_category_notification
        ),
        BuiltinMicrosound(
            id = "doorbell",
            nameRes = R.string.microsound_builtin_doorbell,
            rawRes = R.raw.microsound_doorbell,
            library = MicrosoundLibrary.REGULAR,
            categoryRes = R.string.microsound_category_home
        ),
        BuiltinMicrosound(
            id = "door_slam",
            nameRes = R.string.microsound_builtin_door_slam,
            rawRes = R.raw.microsound_door_slam,
            library = MicrosoundLibrary.REGULAR,
            categoryRes = R.string.microsound_category_home
        ),
        BuiltinMicrosound(
            id = "furniture_move",
            nameRes = R.string.microsound_builtin_furniture_move,
            rawRes = R.raw.microsound_furniture_move,
            library = MicrosoundLibrary.REGULAR,
            categoryRes = R.string.microsound_category_home
        ),
        BuiltinMicrosound(
            id = "item_fall",
            nameRes = R.string.microsound_builtin_item_fall,
            rawRes = R.raw.microsound_item_fall,
            library = MicrosoundLibrary.REGULAR,
            categoryRes = R.string.microsound_category_home
        ),
        BuiltinMicrosound(
            id = "smoke_detector",
            nameRes = R.string.microsound_builtin_smoke_detector,
            rawRes = R.raw.microsound_smoke_detector,
            library = MicrosoundLibrary.REGULAR,
            categoryRes = R.string.microsound_category_home
        ),
        BuiltinMicrosound(
            id = "desk_alarm_clock",
            nameRes = R.string.microsound_builtin_desk_alarm_clock,
            rawRes = R.raw.microsound_desk_alarm_clock,
            library = MicrosoundLibrary.REGULAR,
            categoryRes = R.string.microsound_category_home
        ),
        BuiltinMicrosound(
            id = "glass_knock",
            nameRes = R.string.microsound_builtin_glass_knock,
            rawRes = R.raw.microsound_glass_knock,
            library = MicrosoundLibrary.REGULAR,
            categoryRes = R.string.microsound_category_home
        ),
        BuiltinMicrosound(
            id = "knocks_15s",
            nameRes = R.string.microsound_builtin_knocks_15s,
            rawRes = R.raw.microsound_knocks_15s,
            library = MicrosoundLibrary.REGULAR,
            categoryRes = R.string.microsound_category_home
        ),
        BuiltinMicrosound(
            id = "perforator_1",
            nameRes = R.string.microsound_builtin_perforator_1,
            rawRes = R.raw.microsound_perforator_1,
            library = MicrosoundLibrary.REGULAR,
            categoryRes = R.string.microsound_category_technique
        ),
        BuiltinMicrosound(
            id = "perforator_2",
            nameRes = R.string.microsound_builtin_perforator_2,
            rawRes = R.raw.microsound_perforator_2,
            library = MicrosoundLibrary.REGULAR,
            categoryRes = R.string.microsound_category_technique
        ),
        BuiltinMicrosound(
            id = "yandex_speaker_activation",
            nameRes = R.string.microsound_builtin_yandex_speaker_activation,
            rawRes = R.raw.microsound_yandex_speaker_activation,
            library = MicrosoundLibrary.BOTH,
            categoryRes = R.string.microsound_category_technique
        ),
        BuiltinMicrosound(
            id = "squeak",
            nameRes = R.string.microsound_builtin_squeak,
            rawRes = R.raw.microsound_squeak,
            library = MicrosoundLibrary.REGULAR,
            categoryRes = R.string.microsound_category_other
        ),
        BuiltinMicrosound(
            id = "arabian_mystery",
            nameRes = R.string.microsound_builtin_arabian_mystery,
            rawRes = R.raw.microsound_arabian_mystery,
            library = MicrosoundLibrary.SPEAKER,
            categoryRes = R.string.microsound_category_other
        )
    )

    // Ограничиваем только новый выбор. Сохранённые до разделения URI разрешаются по всем entries.
    val speakerSounds = entries.filter { it.library != MicrosoundLibrary.REGULAR }
    val regularSounds = entries.filter { it.library != MicrosoundLibrary.SPEAKER }

    /** Значение для сохранения в БД. */
    fun encode(id: String): String = SCHEME_PREFIX + id

    /** Начинается ли сохранённое значение с префикса встроенного звука. */
    fun hasBuiltinPrefix(stored: String): Boolean = stored.trim().startsWith(SCHEME_PREFIX)

    /**
     * Идентификатор из `builtin:<id>`. `null` — это не встроенный звук
     * (пользовательский URI) либо идентификатор пустой.
     */
    fun parseId(stored: String): String? {
        val trimmed = stored.trim()
        if (!trimmed.startsWith(SCHEME_PREFIX)) return null
        return trimmed.removePrefix(SCHEME_PREFIX).trim().ifEmpty { null }
    }

    /** Запись каталога по стабильному id; `null` — такого звука в каталоге нет. */
    fun findById(id: String): BuiltinMicrosound? = entries.firstOrNull { it.id == id }

    /** Запись каталога по сохранённому значению `builtin:<id>`. */
    fun findByStored(stored: String): BuiltinMicrosound? = parseId(stored)?.let(::findById)

    /**
     * Звук по умолчанию для «Включения колонки»: первый встроенный звук каталога
     * в сохранённом виде `builtin:<id>`. Пустая строка — каталог пуст (не бывает).
     * Используется при включении звука без предварительного выбора: сохранённое
     * состояние обязано оставаться валидным.
     */
    fun defaultStoredUri(): String = speakerSounds.firstOrNull()?.let { encode(it.id) } ?: ""

    /**
     * URI для Media3 (`android.resource://<package>/<resId>`).
     * `null` — неизвестный/пустой id: вызывающая сторона обязана пропустить
     * звук с записью в лог, а не падать (инвариант отказоустойчивости).
     */
    fun resourceUriString(packageName: String, stored: String): String? {
        val entry = findByStored(stored) ?: return null
        return "android.resource://$packageName/${entry.rawRes}"
    }
}
