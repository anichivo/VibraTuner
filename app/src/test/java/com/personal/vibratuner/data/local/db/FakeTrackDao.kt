package com.personal.vibratuner.data.local.db

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import java.io.IOException

/** Фейк `TrackDao`: хранит строки в памяти, чтение может падать. */
internal class FakeTrackDao(
    val stored: MutableList<TrackEntity> = mutableListOf(),
    private val failQuery: Boolean = false
) : TrackDao {

    override fun getAllTracksFlow(): Flow<List<TrackEntity>> = flowOf(stored)

    override suspend fun getAllTracks(): List<TrackEntity> = stored
    override suspend fun getAllTrackUris(): List<String> = stored.map { it.uri }

    override suspend fun getTrackById(id: Long): TrackEntity? =
        stored.firstOrNull { it.id == id }

    override suspend fun getUrisBySource(source: String): List<String> =
        stored.filter { it.source == source }.map { it.uri }

    override suspend fun getTracksWithoutDuration(source: String): List<TrackEntity> {
        if (failQuery) throw IOException("database is locked")
        // Как в SQL: скачанные по source ИЛИ https-строки (старые скачанные).
        return stored.filter {
            it.durationMs <= 0L && (it.source == source || it.uri.startsWith("https://"))
        }
    }

    override suspend fun updateDurationIfMissing(uri: String, durationMs: Long): Int {
        val index = stored.indexOfFirst { it.uri == uri && it.durationMs <= 0L }
        if (index < 0) return 0
        stored[index] = stored[index].copy(durationMs = durationMs)
        return 1
    }

    override suspend fun insertTracks(tracks: List<TrackEntity>): List<Long> =
        tracks.map { track ->
            stored.add(track)
            track.id
        }

    override suspend fun updateGeneratedTrack(
        id: Long,
        oldUri: String,
        newUri: String,
        title: String,
        durationMs: Long
    ): Boolean {
        val index = stored.indexOfFirst { it.id == id && it.source == TrackSource.GENERATED.value }
        if (index < 0) return false
        stored[index] = stored[index].copy(uri = newUri, title = title, durationMs = durationMs)
        return true
    }

    override suspend fun deleteTrack(track: TrackEntity) {
        stored.removeAll { it.id == track.id }
    }
}
