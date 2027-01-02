package com.personal.vibratuner.data.local.generated

import android.content.Context
import android.util.Log
import com.personal.vibratuner.audio.generator.GeneratorSettings
import com.personal.vibratuner.data.local.db.TrackDao
import com.personal.vibratuner.data.local.db.TrackEntity
import com.personal.vibratuner.data.local.db.TrackSource
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

enum class GeneratorSaveResult { SAVED, UPDATED, FAILED }

internal class GeneratedTrackStore(
    context: Context,
    private val tracks: TrackDao,
    private val scope: CoroutineScope
) {
    private val app = context.applicationContext
    private val directory = File(app.filesDir, "generated")
    private val _saving = MutableStateFlow(false)
    val saving = _saving.asStateFlow()
    private val _result = MutableStateFlow<GeneratorSaveResult?>(null)
    val result = _result.asStateFlow()

    fun consumeResult() { _result.value = null }

    /** Моментальное сохранение нового процедурного трека в БД (без кодирования M4A). */
    fun save(settings: GeneratorSettings, title: String) {
        if (!_saving.compareAndSet(false, true)) return
        scope.launch(Dispatchers.IO) {
            var ok = false
            try {
                val track = TrackEntity(
                    uri = GeneratedTrack.syntheticUri(settings.copy(minutes = 0)),
                    title = title,
                    durationMs = 0L,
                    source = TrackSource.GENERATED.value
                )
                ok = tracks.insertTracks(listOf(track)).single() > 0L
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e(TAG, "Не удалось сохранить трек генератора", e)
            } finally {
                _saving.value = false
                _result.value = if (ok) GeneratorSaveResult.SAVED else GeneratorSaveResult.FAILED
            }
        }
    }

    /** Моментальное обновление ранее сохранённого трека генератора на месте. */
    fun update(track: TrackEntity, settings: GeneratorSettings, title: String) {
        if (!_saving.compareAndSet(false, true)) return
        scope.launch(Dispatchers.IO) {
            var ok = false
            try {
                val newUri = GeneratedTrack.syntheticUri(settings.copy(minutes = 0))
                ok = tracks.updateGeneratedTrack(
                    id = track.id,
                    oldUri = track.uri,
                    newUri = newUri,
                    title = title,
                    durationMs = 0L
                )
                if (ok) deleteFile(track)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e(TAG, "Не удалось обновить трек генератора id=${track.id}", e)
            } finally {
                _saving.value = false
                _result.value = if (ok) GeneratorSaveResult.UPDATED else GeneratorSaveResult.FAILED
            }
        }
    }

    /** Удаляет устаревший локальный `.m4a`-файл, если трек был сохранён прежним форматом. */
    fun deleteFile(track: TrackEntity) {
        if (track.source != TrackSource.GENERATED.value || !GeneratedTrack.isOwnFileUri(track.uri)) return
        val file = File(directory, track.uri.substringAfterLast('/'))
        if (file.exists() && !file.delete()) Log.w(TAG, "Не удалось удалить файл ${file.name}")
    }

    private companion object { const val TAG = "GeneratedTrackStore" }
}
