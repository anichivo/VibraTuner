package com.personal.vibratuner.core.i18n

import java.util.Locale

enum class AppLanguage(val storageValue: String) {
    SYSTEM("system"),
    RUSSIAN("ru"),
    ENGLISH("en");

    companion object {
        val LOCALE_RU: Locale = Locale.forLanguageTag("ru")
        val LOCALE_EN: Locale = Locale.forLanguageTag("en")

        fun fromStorage(raw: String?): AppLanguage = when (raw?.trim()?.lowercase(Locale.ROOT)) {
            RUSSIAN.storageValue -> RUSSIAN
            ENGLISH.storageValue -> ENGLISH
            else -> SYSTEM
        }

        /**
         * Выбирает фактическую локаль интерфейса (`ru` или `en`) по настройке
         * пользователя и упорядоченному списку системных языков.
         */
        fun resolveLocale(language: AppLanguage, systemLocales: List<Locale>): Locale = when (language) {
            RUSSIAN -> LOCALE_RU
            ENGLISH -> LOCALE_EN
            SYSTEM -> {
                val matched = systemLocales.firstNotNullOfOrNull { locale ->
                    when (locale.language.lowercase(Locale.ROOT)) {
                        "ru" -> LOCALE_RU
                        "en" -> LOCALE_EN
                        else -> null
                    }
                }
                matched ?: LOCALE_EN
            }
        }
    }
}
