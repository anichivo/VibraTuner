package com.personal.vibratuner.core.i18n

import org.junit.Assert.assertEquals
import org.junit.Test
import java.util.Locale

class AppLanguageTest {

    @Test
    fun fromStorageParsesKnownValuesAndDefaultsToSystem() {
        assertEquals(AppLanguage.SYSTEM, AppLanguage.fromStorage(null))
        assertEquals(AppLanguage.SYSTEM, AppLanguage.fromStorage(""))
        assertEquals(AppLanguage.SYSTEM, AppLanguage.fromStorage("system"))
        assertEquals(AppLanguage.SYSTEM, AppLanguage.fromStorage("de"))
        assertEquals(AppLanguage.RUSSIAN, AppLanguage.fromStorage("ru"))
        assertEquals(AppLanguage.RUSSIAN, AppLanguage.fromStorage(" RU "))
        assertEquals(AppLanguage.ENGLISH, AppLanguage.fromStorage("en"))
        assertEquals(AppLanguage.ENGLISH, AppLanguage.fromStorage("EN"))
    }

    @Test
    fun explicitLanguageOverridesSystemLocales() {
        assertEquals(
            AppLanguage.LOCALE_RU,
            AppLanguage.resolveLocale(AppLanguage.RUSSIAN, listOf(Locale.US))
        )
        assertEquals(
            AppLanguage.LOCALE_EN,
            AppLanguage.resolveLocale(AppLanguage.ENGLISH, listOf(Locale.forLanguageTag("ru-RU")))
        )
    }

    @Test
    fun systemLanguageUsesFirstMatchingLocaleAndFallsBackToEnglish() {
        assertEquals(
            AppLanguage.LOCALE_RU,
            AppLanguage.resolveLocale(
                AppLanguage.SYSTEM,
                listOf(Locale.forLanguageTag("ru-RU"), Locale.US)
            )
        )
        assertEquals(
            AppLanguage.LOCALE_EN,
            AppLanguage.resolveLocale(
                AppLanguage.SYSTEM,
                listOf(Locale.UK, Locale.forLanguageTag("ru-RU"))
            )
        )
        assertEquals(
            AppLanguage.LOCALE_RU,
            AppLanguage.resolveLocale(
                AppLanguage.SYSTEM,
                listOf(Locale.forLanguageTag("uk-UA"), Locale.forLanguageTag("ru-RU"))
            )
        )
        assertEquals(
            AppLanguage.LOCALE_EN,
            AppLanguage.resolveLocale(
                AppLanguage.SYSTEM,
                listOf(Locale.GERMANY, Locale.FRANCE)
            )
        )
        assertEquals(
            AppLanguage.LOCALE_EN,
            AppLanguage.resolveLocale(AppLanguage.SYSTEM, emptyList())
        )
    }
}
