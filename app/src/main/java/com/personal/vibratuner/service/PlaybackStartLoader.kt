package com.personal.vibratuner.service

import com.personal.vibratuner.data.local.db.TrackEntity
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch

/**
 * Подготовка источника воспроизведения. Команды и применение результата идут
 * в главном потоке сервиса, чтение БД может завершиться уже после отмены.
 */
internal class PlaybackStartLoader(
    private val scope: CoroutineScope,
    private val onFailure: (Exception) -> Unit
) {
    private var pending: Job? = null
    val isLoading: Boolean get() = pending?.isActive == true

    fun cancel() {
        pending?.cancel()
        pending = null
    }

    /** Команда может прийти до первого снимка библиотеки из SQLite. */
    fun startTrack(
        trackId: Long,
        library: List<TrackEntity>,
        lookup: suspend (Long) -> TrackEntity?,
        onReady: (TrackEntity?) -> Unit
    ) {
        val cached = library.firstOrNull { it.id == trackId }
        if (cached != null) {
            cancel()
            onReady(cached)
        } else {
            start(load = { lookup(trackId) }, onReady = onReady)
        }
    }

    fun <T> start(load: suspend () -> T, onReady: (T) -> Unit) {
        cancel()
        val job = scope.launch(start = CoroutineStart.LAZY) {
            val result = try {
                load()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                ensureActive()
                pending = null
                onFailure(e)
                return@launch
            }
            ensureActive()
            pending = null
            onReady(result)
        }
        pending = job
        job.start()
    }
}
