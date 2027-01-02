package com.personal.vibratuner.data.youtube

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.longPreferencesKey
import com.personal.vibratuner.data.local.datastore.safeData
import java.io.IOException
import kotlinx.coroutines.flow.first

/** Ошибка проверки не продлевает и не отменяет предыдущую успешную проверку. */
internal class YouTubeUpdateHistory(
    private val store: DataStore<Preferences>? = null,
    private val installedAt: () -> Long = { 0L },
    private val now: () -> Long = System::currentTimeMillis
) {
    private val confirmedKey = longPreferencesKey("youtube_yt_dlp_confirmed_at")
    @Volatile private var confirmedAt: Long? = null

    suspend fun confirm() {
        val time = now()
        confirmedAt = time
        try {
            store?.edit { it[confirmedKey] = time }
        } catch (e: IOException) {
            android.util.Log.w("YouTube", "Не удалось сохранить время проверки yt-dlp", e)
        }
    }

    suspend fun remainingMillis(): Long {
        val time = confirmedAt ?: store?.safeData("YouTube")?.first()?.get(confirmedKey) ?: return 0L
        val elapsed = now() - time
        return if (elapsed in 0 until DAY_MS && time >= installedAt()) DAY_MS - elapsed else 0L
    }

    private companion object {
        const val DAY_MS = 86_400_000L
    }
}
