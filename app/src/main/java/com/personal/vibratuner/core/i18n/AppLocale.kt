package com.personal.vibratuner.core.i18n

import android.annotation.SuppressLint
import android.content.Context
import android.content.res.Configuration
import android.content.res.Resources
import android.os.LocaleList
import java.util.Locale

/**
 * Единая точка применения языка интерфейса (API 28–36).
 *
 * Синхронный кеш нужен `attachBaseContext`, сервисам и ресиверам до старта
 * корутин; каноническая настройка хранится в общем `DataStore`.
 */
object AppLocale {
    private const val PREFS_NAME = "app_language_cache"
    private const val KEY_LANGUAGE = "app_language"

    @Volatile
    private var cachedLanguage: AppLanguage? = null

    fun readLanguage(context: Context): AppLanguage {
        cachedLanguage?.let { return it }
        val raw = runCatching {
            context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .getString(KEY_LANGUAGE, null)
        }.getOrNull()
        return AppLanguage.fromStorage(raw).also { cachedLanguage = it }
    }

    fun hasCachedLanguage(context: Context): Boolean = runCatching {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).contains(KEY_LANGUAGE)
    }.getOrDefault(false)

    @SuppressLint("ApplySharedPref")
    fun saveLanguage(context: Context, language: AppLanguage) {
        cachedLanguage = language
        runCatching {
            context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .edit()
                .putString(KEY_LANGUAGE, language.storageValue)
                .commit()
        }
        Locale.setDefault(resolveEffectiveLocale(language))
    }

    fun resolveEffectiveLocale(context: Context): Locale =
        resolveEffectiveLocale(readLanguage(context))

    fun resolveEffectiveLocale(language: AppLanguage): Locale =
        AppLanguage.resolveLocale(language, systemLocales())

    fun applyDefaultLocale(context: Context): Locale =
        resolveEffectiveLocale(context).also(Locale::setDefault)

    fun wrapContext(base: Context): Context {
        val locale = applyDefaultLocale(base)
        return applyLocaleToContext(base, locale)
    }

    fun localizedContext(context: Context): Context {
        val locale = resolveEffectiveLocale(context)
        val current = context.resources.configuration.locales
        if (!current.isEmpty && current[0].language == locale.language) {
            return context
        }
        return applyLocaleToContext(context, locale)
    }

    private fun applyLocaleToContext(base: Context, locale: Locale): Context {
        val config = Configuration(base.resources.configuration).apply {
            setLocales(LocaleList(locale))
            setLayoutDirection(locale)
        }
        return base.createConfigurationContext(config)
    }

    private fun systemLocales(): List<Locale> {
        val list = Resources.getSystem().configuration.locales
        return List(list.size()) { index -> list[index] }
    }
}
