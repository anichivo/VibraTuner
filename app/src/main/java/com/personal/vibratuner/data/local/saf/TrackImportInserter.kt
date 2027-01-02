package com.personal.vibratuner.data.local.saf

import com.personal.vibratuner.data.local.db.TrackDao
import com.personal.vibratuner.data.local.db.TrackEntity
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit

/** Итог вставки: сколько добавлено и сколько пропущено как уже существующие. */
data class TrackInsertResult(
    val added: Int,
    val skipped: Int
)

/**
 * Вставка нового трека(ов) с единственной проверкой «уже есть».
 *
 * Интерфейс нужен, чтобы автосканирование папки можно было проверить
 * JVM-тестом с фейком (Room в юнит-тестах недоступен).
 */
interface NewTrackInserter {
    /** Вставляет отсутствующие треки; `null` — вставлять нечего. */
    suspend fun insertNew(tracks: List<TrackEntity>): TrackInsertResult?
}

/**
 * ЕДИНАЯ точка вставки треков для ОБЕИХ SAF-ветвей импорта и автосканирования
 * сохранённой папки.
 *
 * Перед вставкой канонический ключ файла ([TrackIdentity]) сверяется с БД и с
 * дублями внутри пачки, поэтому tree-URI и документ-URI одного файла не дают
 * второй строки. Существующие строки не изменяются и не удаляются —
 * автосканирование только ДОБАВЛЯЕТ новые файлы.
 */
class TrackImportInserter(
    private val trackDao: TrackDao,
    private val readMetadata: (TrackEntity) -> TrackEntity?
) : NewTrackInserter {
    // Ручной импорт и автосканирование могут одновременно найти один документ
    // с разными URI. Индекс по строке URI от такой гонки не защищает.
    private val mutex = Mutex()

    override suspend fun insertNew(tracks: List<TrackEntity>): TrackInsertResult? = mutex.withLock {
        if (tracks.isEmpty()) return null
        val existingKeys = trackDao.getAllTrackUris().mapTo(HashSet(), TrackIdentity::keyOf)
        val newTracks = TrackIdentity.selectNew(candidates = tracks, existingKeys = existingKeys)
        val duplicates = tracks.size - newTracks.size
        val resolved = if (newTracks.size <= 1) {
            newTracks.mapNotNull {
                currentCoroutineContext().ensureActive()
                readMetadata(it)
            }
        } else {
            val semaphore = Semaphore(METADATA_CONCURRENCY)
            coroutineScope {
                newTracks.map { candidate ->
                    async {
                        semaphore.withPermit {
                            ensureActive()
                            readMetadata(candidate)
                        }
                    }
                }.awaitAll().filterNotNull()
            }
        }
        if (resolved.isEmpty()) return if (duplicates > 0) TrackInsertResult(0, duplicates) else null
        val insertedIds = trackDao.insertTracks(resolved)
        val added = insertedIds.count { it != -1L }
        // «Страховка» unique-индекса тоже может дать -1 — считаем это пропуском.
        TrackInsertResult(added = added, skipped = duplicates + resolved.size - added)
    }

    private companion object {
        const val METADATA_CONCURRENCY = 4
    }
}
