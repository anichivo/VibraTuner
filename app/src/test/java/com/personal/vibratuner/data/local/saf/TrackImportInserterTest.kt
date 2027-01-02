package com.personal.vibratuner.data.local.saf

import com.personal.vibratuner.data.local.db.FakeTrackDao
import com.personal.vibratuner.data.local.db.TrackEntity
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test

class TrackImportInserterTest {
    private fun file(index: Int, tree: Boolean = false): TrackEntity {
        val path = if (tree) "/tree/music" else ""
        return TrackEntity(uri = "content://provider$path/document/music%2F$index.mp3", title = "$index.mp3")
    }

    @Test
    fun rescanOpensOnlyNewFilesAndSkipsAliases() = runTest {
        val dao = FakeTrackDao((1..1000).map { file(it) }.toMutableList())
        val opened = mutableListOf<String>()
        val inserter = TrackImportInserter(dao) {
            opened.add(it.title)
            it.copy(title = "Метаданные", durationMs = 42_000L)
        }
        val candidates = (1..1001).map { file(it, tree = true) } + file(1001)
        assertEquals(TrackInsertResult(1, 1001), inserter.insertNew(candidates))
        assertEquals(TrackInsertResult(0, 1002), inserter.insertNew(candidates))
        assertEquals(listOf("1001.mp3"), opened)
        assertEquals(1001, dao.stored.size)
        assertEquals("1.mp3", dao.stored.first().title)
        assertEquals(42_000L, dao.stored.last().durationMs)
    }

    @Test
    fun unreadableFilesAreNotDuplicatesAndDoNotBlockTheRest() = runTest {
        val dao = FakeTrackDao()
        val inserter = TrackImportInserter(dao) { it.takeUnless { row -> row.title == "2.mp3" } }
        assertEquals(TrackInsertResult(2, 0), inserter.insertNew((1..3).map { file(it) }))
        assertEquals(listOf("1.mp3", "3.mp3"), dao.stored.map { it.title })
    }

    @Test
    fun multiFileBatchPreservesDeterministicCandidateOrder() = runTest {
        val dao = FakeTrackDao()
        val inserter = TrackImportInserter(dao) { it.copy(durationMs = 15_000L) }
        val candidates = (1..20).map { file(it) }
        assertEquals(TrackInsertResult(20, 0), inserter.insertNew(candidates))
        assertEquals((1..20).map { "$it.mp3" }, dao.stored.map { it.title })
    }
}
