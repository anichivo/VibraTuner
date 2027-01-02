package com.personal.vibratuner.service

import com.personal.vibratuner.data.local.db.TrackEntity
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class PlaybackStartLoaderTest {
    @Test
    fun firstClickBeforeLibraryEmissionLoadsRequestedTrackOnce() = runTest {
        val loader = PlaybackStartLoader(this) { throw it }
        val requested = TrackEntity(id = 7L, uri = "content://track/7", title = "Трек")
        val results = mutableListOf<TrackEntity?>()
        loader.startTrack(7L, emptyList(), lookup = { id ->
            delay(10)
            requested.takeIf { it.id == id }
        }) { results.add(it) }
        advanceUntilIdle()
        assertEquals(listOf(requested), results)
    }

    @Test
    fun cachedSelectionSupersedesSlowLookupWithoutSecondRead() = runTest {
        val loader = PlaybackStartLoader(this) { throw it }
        val cached = TrackEntity(id = 8L, uri = "content://track/8", title = "Трек")
        val results = mutableListOf<TrackEntity?>()
        loader.startTrack(7L, emptyList(), lookup = { delay(10); null }) { results.add(it) }
        runCurrent()
        loader.startTrack(8L, listOf(cached), lookup = { error("Лишний запрос") }) { results.add(it) }
        advanceUntilIdle()
        assertEquals(listOf(cached), results)
    }

    @Test
    fun stopPreventsLateStartEvenIfSourceSwallowsCancellation() = runTest {
        val loader = PlaybackStartLoader(this) { throw it }
        val started = mutableListOf<Int>()
        loader.start(load = {
            try {
                delay(1_000)
            } catch (_: CancellationException) {
                // Источник уже получил результат и вернул его, несмотря на отмену.
            }
            1
        }) { started.add(it) }
        runCurrent()
        assertTrue(loader.isLoading)
        loader.cancel()
        advanceUntilIdle()
        assertFalse(loader.isLoading)
        assertTrue(started.isEmpty())
    }

    @Test
    fun supersededLoadCannotClearNewRequestOrReportFailure() = runTest {
        val loader = PlaybackStartLoader(this) { throw it }
        val started = mutableListOf<Int>()
        loader.start(load = {
            try {
                delay(1_000)
            } catch (_: CancellationException) {
                error("Ошибка устаревшего источника")
            }
            1
        }) { started.add(it) }
        runCurrent()
        val second = CompletableDeferred<Int>()
        loader.start(load = { second.await() }) { started.add(it) }
        runCurrent()
        assertTrue(loader.isLoading)
        second.complete(2)
        advanceUntilIdle()
        assertEquals(listOf(2), started)
        assertFalse(loader.isLoading)
    }

    @Test
    fun sourceFailureAllowsRetryAndDoesNotRunSuccessCallback() = runTest {
        val failures = mutableListOf<Exception>()
        val loader = PlaybackStartLoader(this) { failures.add(it) }
        val failure = IllegalStateException("Нет доступа к источнику")
        loader.start<Int>(load = { throw failure }) { error("Запуск невозможен") }
        runCurrent()
        assertEquals(listOf(failure), failures)
        assertFalse(loader.isLoading)

        var playing = false
        loader.start(load = { true }) {
            assertFalse(loader.isLoading)
            playing = it
        }
        runCurrent()
        assertTrue(playing)
    }
}
