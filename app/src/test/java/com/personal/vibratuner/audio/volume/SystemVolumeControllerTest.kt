package com.personal.vibratuner.audio.volume

import com.personal.vibratuner.audio.eq.EqualizerSettings
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * JVM-тесты state machine [SystemVolumeController] с фейковыми backend/store
 * и виртуальным временем. Robolectric и новые библиотеки не используются.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class SystemVolumeControllerTest {

    private val settingsOn = EqualizerSettings(enabled = true, scheduledFromMax = true)
    private val settingsScheduledOff = EqualizerSettings(enabled = true, scheduledFromMax = false)

    // ------------------------------------------------------------------
    // Фейки
    // ------------------------------------------------------------------

    private class FakeVolumeBackend(
        val volumes: MutableMap<Int, Int> = mutableMapOf(),
        private val maxVolumes: MutableMap<Int, Int> = mutableMapOf()
    ) : VolumeBackend {
        val setCalls = mutableListOf<Pair<Int, Int>>()
        var ignoreNextWrite = false
        var ignoreRemainingWrites = 0
        var coarseStep: Int? = null
        var throwOnGet = false
        var throwOnMax = false
        var throwOnSet = false
        var onSet: ((Int, Int) -> Unit)? = null

        override fun getVolume(stream: Int): Int {
            if (throwOnGet) throw SecurityException("getVolume failed")
            return volumes[stream] ?: 0
        }

        override fun getMaxVolume(stream: Int): Int {
            if (throwOnMax) throw IllegalArgumentException("stream unsupported")
            return maxVolumes[stream] ?: 0
        }

        override fun setVolume(stream: Int, index: Int) {
            if (throwOnSet) throw SecurityException("setVolume failed")
            onSet?.invoke(stream, index)
            setCalls += stream to index
            when {
                ignoreNextWrite -> ignoreNextWrite = false
                ignoreRemainingWrites > 0 -> ignoreRemainingWrites--
                coarseStep != null -> {
                    val step = coarseStep!!
                    volumes[stream] = ((index + step / 2) / step) * step
                }
                else -> volumes[stream] = index
            }
        }
    }

    private class FakeBackupStore(
        initial: Map<Int, VolumeBackupEntry> = emptyMap()
    ) : VolumeBackupStore {
        var saved: Map<Int, VolumeBackupEntry> = initial.toMap()
            private set
        var saveCount: Int = 0
            private set
        var throwOnLoad = false
        var throwOnSave = false
        var persistThenThrow = false

        override suspend fun load(): Map<Int, VolumeBackupEntry> {
            if (throwOnLoad) throw IllegalStateException("load failed")
            return saved
        }

        override suspend fun save(entries: Map<Int, VolumeBackupEntry>) {
            saveCount++
            saved = entries.toMap()
            if (throwOnSave || persistThenThrow) throw IllegalStateException("save failed")
        }
    }

    private fun TestScope.newController(
        backend: VolumeBackend,
        store: VolumeBackupStore,
        streams: Set<Int>
    ): SystemVolumeController = SystemVolumeController(
        backend = backend,
        backupStore = store,
        streams = streams,
        scope = this,
    )

    // ------------------------------------------------------------------
    // shouldBoost
    // ------------------------------------------------------------------

    @Test
    fun levelsFollowSourceAndRestoreOriginalWithoutPausing() = runTest {
        val backend = FakeVolumeBackend(mutableMapOf(3 to 4), mutableMapOf(3 to 15))
        val store = FakeBackupStore()
        val controller = newController(backend, store, setOf(3))
        for ((target, index) in listOf(1f to 15, 0.5f to 8, 0.2f to 3, 0.5f to 8, 0f to 0)) {
            controller.update(settingsOn, true, target)
            testScheduler.runCurrent()
            assertEquals(index, backend.getVolume(3))
            assertEquals(VolumeBackupEntry(4, index), store.saved[3])
        }
        controller.update(settingsOn, false)
        testScheduler.runCurrent()
        assertEquals(4, backend.getVolume(3))
        assertTrue(store.saved.isEmpty())
    }

    @Test
    fun scheduledVolumeNeedsPermissionAndHonorsUserChanges() = runTest {
        val backend = FakeVolumeBackend(mutableMapOf(3 to 9), mutableMapOf(3 to 15))
        val store = FakeBackupStore()
        val controller = newController(backend, store, setOf(3))
        controller.update(settingsOn.copy(scheduledFromMax = false), true, 0.5f)
        testScheduler.runCurrent()
        assertTrue(backend.setCalls.isEmpty())
        controller.update(settingsOn, true, 0.5f)
        testScheduler.runCurrent()
        assertEquals(8, backend.getVolume(3))
        backend.volumes[3] = 2
        controller.update(settingsOn, false)
        testScheduler.runCurrent()
        assertEquals(2, backend.getVolume(3))
        assertTrue(store.saved.isEmpty())
    }

    @Test
    fun recoveryDuringSwitchFromSessionToMicrosound() = runTest {
        for (interruptedAt in listOf(12, 3, 0, 7)) {
            val backend = FakeVolumeBackend(mutableMapOf(3 to interruptedAt))
            val store = FakeBackupStore(mapOf(3 to VolumeBackupEntry(5, 3, previousTarget = 12)))
            newController(backend, store, emptySet()).recoverIfPending()
            val expected = if (interruptedAt == 12 || interruptedAt == 3) 5 else interruptedAt
            assertEquals(expected, backend.getVolume(3))
            assertTrue(store.saved.isEmpty())
        }
    }

    @Test
    fun stopDuringRetargetDoesNotApplyStaleLevel() = runTest {
        val backend = FakeVolumeBackend(mutableMapOf(3 to 3), mutableMapOf(3 to 15))
        val store = object : VolumeBackupStore {
            var entries = emptyMap<Int, VolumeBackupEntry>()
            override suspend fun load() = entries
            override suspend fun save(entries: Map<Int, VolumeBackupEntry>) {
                kotlinx.coroutines.delay(20)
                this.entries = entries
            }
        }
        val controller = newController(backend, store, setOf(3))
        controller.update(settingsOn, true, 0.8f)
        testScheduler.advanceUntilIdle()
        controller.update(settingsOn, true, 0.5f)
        testScheduler.runCurrent()
        controller.restoreImmediately()
        testScheduler.advanceUntilIdle()
        assertEquals(listOf(3 to 12, 3 to 3), backend.setCalls)
        assertTrue(store.entries.isEmpty())
    }

    @Test
    fun manualPlayback_neverTouchesSystemVolume() = runTest {
        val backend = FakeVolumeBackend(mutableMapOf(3 to 5), mutableMapOf(3 to 15))
        val store = FakeBackupStore()
        val controller = newController(backend, store, setOf(3))

        controller.update(settingsOn, appIsAudible = true, scheduledLevel = null)
        testScheduler.runCurrent()

        assertEquals(5, backend.getVolume(3))
        assertTrue(backend.setCalls.isEmpty())
        assertTrue(store.saved.isEmpty())
    }

    @Test
    fun scheduledFromMaxOff_doesNotTouchSystemVolume() = runTest {
        val backend = FakeVolumeBackend(mutableMapOf(3 to 5), mutableMapOf(3 to 15))
        val store = FakeBackupStore()
        val controller = newController(backend, store, setOf(3))

        controller.update(settingsScheduledOff, appIsAudible = true, scheduledLevel = 0.8f)
        testScheduler.runCurrent()

        assertEquals(5, backend.getVolume(3))
        assertTrue(backend.setCalls.isEmpty())
        assertTrue(store.saved.isEmpty())
    }

    @Test
    fun scheduledEnabledButNoSound_doesNotBoost() = runTest {
        val backend = FakeVolumeBackend(mutableMapOf(3 to 5), mutableMapOf(3 to 15))
        val store = FakeBackupStore()
        val controller = newController(backend, store, setOf(3))

        controller.update(settingsOn, appIsAudible = false, scheduledLevel = 0.8f)
        testScheduler.runCurrent()

        assertTrue(backend.setCalls.isEmpty())
    }

    // ------------------------------------------------------------------
    // Повтор записи после запуска аудиовыхода
    @Test
    fun ignoredWriteIsRetriedOnceAndRestoredOnStop() = runTest {
        val backend = FakeVolumeBackend(mutableMapOf(3 to 5), mutableMapOf(3 to 30))
        val store = FakeBackupStore()
        val controller = newController(backend, store, setOf(3))
        backend.ignoreNextWrite = true
        controller.update(EqualizerSettings.DEFAULT, true, 0.8f)
        testScheduler.runCurrent()
        assertEquals(5, backend.getVolume(3))
        controller.onPlaybackStarted()
        controller.onPlaybackStarted()
        assertEquals(24, backend.getVolume(3))
        assertEquals(2, backend.setCalls.size)
        assertEquals(VolumeBackupEntry(5, 24), store.saved[3])
        backend.ignoreNextWrite = true
        controller.update(EqualizerSettings.DEFAULT, false)
        assertEquals(5, backend.getVolume(3))
        testScheduler.advanceUntilIdle()
        assertTrue(store.saved.isEmpty())
    }

    @Test
    fun ignoredMicrosoundWhileSessionPlaysKeepsOriginalBackup() = runTest {
        val backend = FakeVolumeBackend(mutableMapOf(3 to 5), mutableMapOf(3 to 15))
        val store = FakeBackupStore()
        val controller = newController(backend, store, setOf(3))
        controller.update(EqualizerSettings.DEFAULT, true, 0.6f)
        testScheduler.runCurrent()
        backend.ignoreNextWrite = true
        controller.update(EqualizerSettings.DEFAULT, true, 0.8f)
        testScheduler.runCurrent()
        assertEquals(9, backend.getVolume(3))
        controller.restoreImmediately()
        assertEquals(5, backend.getVolume(3))
        testScheduler.advanceUntilIdle()
        assertTrue(store.saved.isEmpty())
    }

    @Test
    fun stopCancelsRetryBeforePlaybackStarts() = runTest {
        val backend = FakeVolumeBackend(mutableMapOf(3 to 5), mutableMapOf(3 to 15))
        val controller = newController(backend, FakeBackupStore(), setOf(3))
        backend.ignoreNextWrite = true
        controller.update(EqualizerSettings.DEFAULT, true, 1f)
        testScheduler.runCurrent()
        controller.update(EqualizerSettings.DEFAULT, false)
        controller.onPlaybackStarted()
        testScheduler.advanceUntilIdle()
        assertEquals(5, backend.getVolume(3))
        assertEquals(1, backend.setCalls.size)
    }

    @Test
    fun delayedPlaybackStartAfterFirstTimerStillRetriesAndSucceeds() = runTest {
        val backend = FakeVolumeBackend(mutableMapOf(3 to 1), mutableMapOf(3 to 15))
        val store = FakeBackupStore()
        val controller = newController(backend, store, setOf(3))
        // Имитируем OxygenOS: первый вызов и первый отложенный таймер игнорируются,
        // пока AudioTrack не открылся; затем onPlaybackStarted() проходит успешно.
        backend.ignoreRemainingWrites = 2
        controller.update(settingsOn, true, 0.5f)
        testScheduler.runCurrent()
        assertEquals(1, backend.getVolume(3))
        testScheduler.advanceTimeBy(200L)
        testScheduler.runCurrent()
        assertEquals(1, backend.getVolume(3))
        controller.onPlaybackStarted()
        assertEquals(8, backend.getVolume(3))
        testScheduler.advanceUntilIdle()
        assertEquals(VolumeBackupEntry(1, 8), store.saved[3])
    }

    @Test
    fun coarseSteppedActualVolumeIsRecordedAndRestoredOnStop() = runTest {
        val backend = FakeVolumeBackend(mutableMapOf(3 to 0), mutableMapOf(3 to 150))
        backend.coarseStep = 10
        val store = FakeBackupStore()
        val controller = newController(backend, store, setOf(3))
        controller.update(settingsOn, true, 0.5f)
        testScheduler.runCurrent()
        // 50% от 150 = 75, шаг 10 даёт 80 — контроллер запоминает фактический target 80.
        assertEquals(80, backend.getVolume(3))
        assertEquals(VolumeBackupEntry(0, 80), store.saved[3])
        controller.update(settingsOn, false)
        testScheduler.runCurrent()
        assertEquals(0, backend.getVolume(3))
        assertTrue(store.saved.isEmpty())
    }

    @Test
    fun pauseImmediatelyRestoresAndResumeCapturesNewLevel() = runTest {
        val backend = FakeVolumeBackend(mutableMapOf(3 to 5), mutableMapOf(3 to 15))
        val store = FakeBackupStore()
        val controller = newController(backend, store, setOf(3))
        controller.update(settingsOn, true, 1f)
        testScheduler.runCurrent()
        assertEquals(15, backend.getVolume(3))
        controller.update(settingsOn, false, 1f)
        assertEquals(5, backend.getVolume(3))
        backend.volumes[3] = 7
        controller.update(settingsOn, true, 1f)
        testScheduler.runCurrent()
        assertEquals(VolumeBackupEntry(7, 15), store.saved[3])
        controller.update(settingsOn, false, 1f)
        assertEquals(7, backend.getVolume(3))
    }

    // Немедленное восстановление
    // ------------------------------------------------------------------

    @Test
    fun scheduledModeOff_restoresImmediatelyWithoutGrace() = runTest {
        val backend = FakeVolumeBackend(mutableMapOf(3 to 5), mutableMapOf(3 to 15))
        val store = FakeBackupStore()
        val controller = newController(backend, store, setOf(3))

        controller.update(settingsOn, appIsAudible = true, scheduledLevel = 1f)
        testScheduler.runCurrent()
        assertEquals(15, backend.getVolume(3))

        controller.update(settingsScheduledOff, appIsAudible = true, scheduledLevel = 1f)
        assertEquals("Режим от максимума выключен — уровень вернулся сразу", 5, backend.getVolume(3))

        testScheduler.runCurrent()
        assertTrue(store.saved.isEmpty())
    }

    @Test
    fun restoreImmediately_usedForDestroyAndTaskRemoved() = runTest {
        val backend = FakeVolumeBackend(mutableMapOf(3 to 5), mutableMapOf(3 to 15))
        val store = FakeBackupStore()
        val controller = newController(backend, store, setOf(3))

        controller.update(settingsOn, appIsAudible = true, scheduledLevel = 1f)
        testScheduler.runCurrent()

        controller.restoreImmediately()

        assertEquals("Восстановление без grace", 5, backend.getVolume(3))
        testScheduler.runCurrent()
        assertTrue(store.saved.isEmpty())
    }

    @Test
    fun restoreImmediately_withoutBackup_isSafeNoOp() = runTest {
        val backend = FakeVolumeBackend(mutableMapOf(3 to 5), mutableMapOf(3 to 15))
        val store = FakeBackupStore()
        val controller = newController(backend, store, setOf(3))

        controller.restoreImmediately()
        testScheduler.runCurrent()

        assertEquals(5, backend.getVolume(3))
        assertTrue(backend.setCalls.isEmpty())
    }

    // ------------------------------------------------------------------
    // Ручное изменение громкости пользователем
    // ------------------------------------------------------------------

    @Test
    fun userChangedVolume_restoreDoesNotOverwriteAndDropsBackup() = runTest {
        val backend = FakeVolumeBackend(mutableMapOf(3 to 5), mutableMapOf(3 to 15))
        val store = FakeBackupStore()
        val controller = newController(backend, store, setOf(3))

        controller.update(settingsOn, appIsAudible = true, scheduledLevel = 1f)
        testScheduler.runCurrent()

        // Пользователь вручную изменил громкость, пока играла музыка.
        backend.volumes[3] = 8

        controller.update(settingsOn, appIsAudible = false, scheduledLevel = 1f)
        testScheduler.runCurrent()

        assertEquals("Ручной уровень пользователя не перезаписан", 8, backend.getVolume(3))
        assertEquals("Был только подъём, обратной записи нет", listOf(3 to 15), backend.setCalls)
        assertTrue("Резерв снят", store.saved.isEmpty())
    }

    // ------------------------------------------------------------------
    // Несколько потоков
    // ------------------------------------------------------------------

    @Test
    fun twoStreams_eachRestoredToItsOwnLevel() = runTest {
        val backend = FakeVolumeBackend(
            volumes = mutableMapOf(3 to 5, 4 to 9),
            maxVolumes = mutableMapOf(3 to 15, 4 to 7)
        )
        val store = FakeBackupStore()
        val controller = newController(backend, store, setOf(3, 4))

        controller.update(settingsOn, appIsAudible = true, scheduledLevel = 1f)
        testScheduler.runCurrent()
        assertEquals(15, backend.getVolume(3))
        assertEquals(7, backend.getVolume(4))
        assertEquals(
            mapOf(
                3 to VolumeBackupEntry(5, 15),
                4 to VolumeBackupEntry(9, 7)
            ),
            store.saved
        )

        controller.update(settingsOn, appIsAudible = false, scheduledLevel = 1f)
        testScheduler.runCurrent()

        assertEquals("Поток 3 вернулся к 5", 5, backend.getVolume(3))
        assertEquals("Поток 4 вернулся к 9", 9, backend.getVolume(4))
        assertTrue(store.saved.isEmpty())
    }

    // ------------------------------------------------------------------
    // Идемпотентность и порядок сохранения
    // ------------------------------------------------------------------

    @Test
    fun doubleBoost_isIdempotent() = runTest {
        val backend = FakeVolumeBackend(mutableMapOf(3 to 5), mutableMapOf(3 to 15))
        val store = FakeBackupStore()
        val controller = newController(backend, store, setOf(3))

        controller.update(settingsOn, appIsAudible = true, scheduledLevel = 1f)
        testScheduler.runCurrent()
        assertEquals(1, store.saveCount)

        controller.update(settingsOn, appIsAudible = true, scheduledLevel = 1f)
        testScheduler.runCurrent()

        assertEquals("Повторный подъём не перезаписывает резерв", 1, store.saveCount)
        assertEquals(mapOf(3 to VolumeBackupEntry(5, 15)), store.saved)
        assertEquals(15, backend.getVolume(3))
    }

    @Test
    fun backupIsPersistedBeforeFirstSet() = runTest {
        val backend = FakeVolumeBackend(mutableMapOf(3 to 5), mutableMapOf(3 to 15))
        val store = FakeBackupStore()
        val controller = newController(backend, store, setOf(3))

        var backupPresentAtFirstSet = false
        backend.onSet = { stream, _ ->
            if (backend.setCalls.isEmpty()) {
                backupPresentAtFirstSet = store.saved.containsKey(stream)
            }
        }

        controller.update(settingsOn, appIsAudible = true, scheduledLevel = 1f)
        testScheduler.runCurrent()

        assertTrue(
            "К моменту первого setVolume резерв уже сохранён",
            backupPresentAtFirstSet
        )
        assertEquals(listOf(3 to 15), backend.setCalls)
    }

    @Test
    fun failedPersist_doesNotRaiseVolume_andRecoveryLeavesUserLevel() = runTest {
        val backend = FakeVolumeBackend(mutableMapOf(3 to 5), mutableMapOf(3 to 15))
        val store = FakeBackupStore().apply { persistThenThrow = true }
        val controller = newController(backend, store, setOf(3))

        // Процесс «умер» сразу после записи резерва, но до setVolume.
        controller.update(settingsOn, appIsAudible = true, scheduledLevel = 1f)
        testScheduler.runCurrent()

        assertEquals("Без сохранённого резерва громкость не поднимается", 5, backend.getVolume(3))
        assertTrue(backend.setCalls.isEmpty())
        assertEquals(mapOf(3 to VolumeBackupEntry(5, 15)), store.saved)

        // Новый процесс: громкость осталась пользовательской, target не достигнут.
        store.persistThenThrow = false
        val newBackend = FakeVolumeBackend(mutableMapOf(3 to 5), mutableMapOf(3 to 15))
        val recovered = newController(newBackend, store, emptySet())
        recovered.recoverIfPending()

        assertEquals(5, newBackend.getVolume(3))
        assertTrue("Пользовательский уровень не перезаписан", newBackend.setCalls.isEmpty())
        assertTrue("Устаревший резерв снят", store.saved.isEmpty())
    }

    // ------------------------------------------------------------------
    // Crash/kill recovery
    // ------------------------------------------------------------------

    @Test
    fun recoverIfPending_restoresPersistedBackup() = runTest {
        val backend = FakeVolumeBackend(mutableMapOf(3 to 15), mutableMapOf(3 to 15))
        val store = FakeBackupStore(mapOf(3 to VolumeBackupEntry(4, 15)))
        val controller = newController(backend, store, emptySet())

        controller.recoverIfPending()

        assertEquals("Исходная громкость восстановлена", 4, backend.getVolume(3))
        assertEquals(listOf(3 to 4), backend.setCalls)
        assertTrue(store.saved.isEmpty())
    }

    @Test
    fun recoverIfPending_withoutBackup_doesNothing() = runTest {
        val backend = FakeVolumeBackend(mutableMapOf(3 to 15), mutableMapOf(3 to 15))
        val store = FakeBackupStore()
        val controller = newController(backend, store, emptySet())

        controller.recoverIfPending()

        assertTrue(backend.setCalls.isEmpty())
        assertTrue(store.saved.isEmpty())
    }

    @Test
    fun recoverIfPending_whenCurrentDiffers_doesNotOverwrite() = runTest {
        val backend = FakeVolumeBackend(mutableMapOf(3 to 8), mutableMapOf(3 to 15))
        val store = FakeBackupStore(mapOf(3 to VolumeBackupEntry(4, 15)))
        val controller = newController(backend, store, emptySet())

        controller.recoverIfPending()

        assertEquals("Ручной уровень пользователя не перезаписан", 8, backend.getVolume(3))
        assertTrue(backend.setCalls.isEmpty())
        assertTrue(store.saved.isEmpty())
    }

    @Test
    fun recoverIfPending_skippedWhileLiveControllerBoosts() = runTest {
        val backend = FakeVolumeBackend(mutableMapOf(3 to 5), mutableMapOf(3 to 15))
        val store = FakeBackupStore()
        val controller = newController(backend, store, setOf(3))

        controller.update(settingsOn, appIsAudible = true, scheduledLevel = 1f)
        testScheduler.runCurrent()
        assertEquals(15, backend.getVolume(3))

        controller.recoverIfPending()

        assertEquals("Живой подъём не откатывается recovery", 15, backend.getVolume(3))
        assertEquals(mapOf(3 to VolumeBackupEntry(5, 15)), store.saved)
    }

    // ------------------------------------------------------------------
    // Ошибки backend/store
    // ------------------------------------------------------------------

    @Test
    fun backendExceptions_areSwallowed() = runTest {
        val backend = FakeVolumeBackend(mutableMapOf(3 to 5), mutableMapOf(3 to 15))
        val store = FakeBackupStore()
        val controller = newController(backend, store, setOf(3))

        backend.throwOnMax = true
        controller.update(settingsOn, appIsAudible = true, scheduledLevel = 1f)
        testScheduler.runCurrent()
        assertTrue(backend.setCalls.isEmpty())

        backend.throwOnMax = false
        backend.throwOnGet = true
        controller.update(settingsOn, appIsAudible = false, scheduledLevel = 1f)
        testScheduler.runCurrent()

        backend.throwOnGet = false
        backend.throwOnSet = true
        controller.update(settingsOn, appIsAudible = false, scheduledLevel = 1f)
        testScheduler.runCurrent()
        controller.update(settingsOn, appIsAudible = true, scheduledLevel = 1f)
        testScheduler.runCurrent()

        // Неудачная попытка без изменения уровня не оставляет ложную цель.
        assertTrue(store.saveCount > 0)
        assertTrue(store.saved.isEmpty())
        assertTrue("Сбой set не добавил вызовов", backend.setCalls.isEmpty())
        assertEquals(5, backend.getVolume(3))
    }

    @Test
    fun backendExceptionsDuringRestore_areSwallowed() = runTest {
        val backend = FakeVolumeBackend(mutableMapOf(3 to 5), mutableMapOf(3 to 15))
        val store = FakeBackupStore()
        val controller = newController(backend, store, setOf(3))

        controller.update(settingsOn, appIsAudible = true, scheduledLevel = 1f)
        testScheduler.runCurrent()
        assertEquals(15, backend.getVolume(3))

        backend.throwOnGet = true
        controller.restoreImmediately()
        assertEquals("Не удалось прочитать — уровень не тронут", 15, backend.volumes[3])
        assertEquals("Резерв оставлен для следующей попытки", mapOf(3 to VolumeBackupEntry(5, 15)), store.saved)

        backend.throwOnGet = false
        backend.throwOnSet = true
        controller.restoreImmediately()
        assertEquals("Не удалось записать — уровень не тронут", 15, backend.volumes[3])
        assertEquals(mapOf(3 to VolumeBackupEntry(5, 15)), store.saved)

        backend.throwOnSet = false
        controller.restoreImmediately()
        assertEquals(5, backend.getVolume(3))
        testScheduler.runCurrent()
        assertTrue(store.saved.isEmpty())
    }

    @Test
    fun storeLoadAndSaveFailures_areSwallowed() = runTest {
        val backend = FakeVolumeBackend(mutableMapOf(3 to 5), mutableMapOf(3 to 15))
        val store = FakeBackupStore().apply { throwOnLoad = true }
        val controller = newController(backend, store, setOf(3))

        controller.update(settingsOn, appIsAudible = true, scheduledLevel = 1f)
        testScheduler.runCurrent()
        assertTrue("Без резерва подъём не выполняется", backend.setCalls.isEmpty())

        store.throwOnLoad = false
        store.throwOnSave = true
        controller.update(settingsOn, appIsAudible = false, scheduledLevel = 1f)
        testScheduler.runCurrent()
        controller.update(settingsOn, appIsAudible = true, scheduledLevel = 1f)
        testScheduler.runCurrent()
        assertTrue("Сбой записи резерва отменяет подъём", backend.setCalls.isEmpty())
    }

    @Test
    fun maxIndexZero_isSkipped() = runTest {
        val backend = FakeVolumeBackend(mutableMapOf(3 to 5), mutableMapOf(3 to 0))
        val store = FakeBackupStore()
        val controller = newController(backend, store, setOf(3))

        controller.update(settingsOn, appIsAudible = true, scheduledLevel = 1f)
        testScheduler.runCurrent()

        assertEquals(5, backend.getVolume(3))
        assertTrue(backend.setCalls.isEmpty())
        assertTrue(store.saved.isEmpty())
    }

    @Test
    fun recoverWithBackendException_isSwallowedAndKeepsBackup() = runTest {
        val backend = FakeVolumeBackend(mutableMapOf(3 to 15), mutableMapOf(3 to 15))
        val store = FakeBackupStore(mapOf(3 to VolumeBackupEntry(4, 15)))
        val controller = newController(backend, store, emptySet())
        backend.throwOnGet = true

        controller.recoverIfPending()

        assertTrue(backend.setCalls.isEmpty())
        assertEquals("Резерв сохранён для следующей попытки", mapOf(3 to VolumeBackupEntry(4, 15)), store.saved)
    }

    // ------------------------------------------------------------------
    // VolumeAdjustStrategy: обход блокировки setStreamVolume (OxygenOS/ColorOS)
    // ------------------------------------------------------------------

    @Test
    fun volumeAdjustStrategy_usesDirectWhenAllowed() {
        var current = 0
        var adjustCalls = 0
        val strategy = VolumeAdjustStrategy.apply(
            targetIndex = 8,
            maxIndex = 15,
            getVolume = { current },
            isMuted = { current == 0 },
            setDirect = { target, flags -> if (flags == 0) current = target },
            adjust = { _, _ -> adjustCalls++ },
            flagShowUi = 1,
            adjustRaise = 1,
            adjustLower = -1,
            adjustUnmute = 100
        )
        assertEquals(VolumeAdjustStrategy.DIRECT, strategy)
        assertEquals(8, current)
        assertEquals(0, adjustCalls)
    }

    @Test
    fun volumeAdjustStrategy_fallsBackToSilentSteppingWhenDirectBlocked() {
        var current = 0
        val usedFlags = mutableListOf<Int>()
        val strategy = VolumeAdjustStrategy.apply(
            targetIndex = 8,
            maxIndex = 15,
            getVolume = { current },
            isMuted = { false },
            setDirect = { _, _ -> /* OxygenOS игнорирует setStreamVolume */ },
            adjust = { dir, flags ->
                usedFlags += flags
                if (dir == 1) current = (current + 1).coerceAtMost(15)
                if (dir == -1) current = (current - 1).coerceAtLeast(0)
            },
            flagShowUi = 1,
            adjustRaise = 1,
            adjustLower = -1,
            adjustUnmute = 100
        )
        assertEquals(VolumeAdjustStrategy.STEP_SILENT, strategy)
        assertEquals(8, current)
        assertTrue("Только тихие флаги", usedFlags.all { it == 0 })
    }

    @Test
    fun volumeAdjustStrategy_handlesCoarseStepsWithoutInfiniteLoop() {
        var current = 0
        val strategy = VolumeAdjustStrategy.apply(
            targetIndex = 72,
            maxIndex = 150,
            getVolume = { current },
            isMuted = { false },
            setDirect = { _, _ -> },
            adjust = { dir, _ ->
                if (dir == 1) current = (current + 10).coerceAtMost(150)
                if (dir == -1) current = (current - 10).coerceAtLeast(0)
            },
            flagShowUi = 1,
            adjustRaise = 1,
            adjustLower = -1,
            adjustUnmute = 100
        )
        assertEquals(VolumeAdjustStrategy.STEP_SILENT, strategy)
        assertEquals("Остановился на ближайшем шаге 70", 70, current)
    }

    @Test
    fun volumeAdjustStrategy_unmutesThenSetsDirect() {
        var current = 0
        var muted = true
        val strategy = VolumeAdjustStrategy.apply(
            targetIndex = 8,
            maxIndex = 15,
            getVolume = { current },
            isMuted = { muted },
            setDirect = { target, _ -> if (!muted) current = target },
            adjust = { dir, _ -> if (dir == 100) muted = false },
            flagShowUi = 1,
            adjustRaise = 1,
            adjustLower = -1,
            adjustUnmute = 100
        )
        assertEquals(VolumeAdjustStrategy.UNMUTE_AND_DIRECT, strategy)
        assertEquals(8, current)
    }

    @Test
    fun volumeAdjustStrategy_usesUiFlagOnlyWhenSilentCallsCompletelyIgnored() {
        var current = 1
        val strategy = VolumeAdjustStrategy.apply(
            targetIndex = 8,
            maxIndex = 15,
            getVolume = { current },
            isMuted = { false },
            setDirect = { target, flags -> if (flags == 1) current = target },
            adjust = { _, _ -> },
            flagShowUi = 1,
            adjustRaise = 1,
            adjustLower = -1,
            adjustUnmute = 100
        )
        assertEquals(VolumeAdjustStrategy.DIRECT_WITH_UI, strategy)
        assertEquals(8, current)
    }

    @Test
    fun delayedRestoreRetriesUntilConfirmedAndClearsBackup() = runTest {
        val backend = FakeVolumeBackend(mutableMapOf(3 to 4), mutableMapOf(3 to 15))
        val store = FakeBackupStore()
        val controller = newController(backend, store, setOf(3))
        controller.update(settingsOn, appIsAudible = true, scheduledLevel = 0.8f)
        testScheduler.runCurrent()
        assertEquals(12, backend.getVolume(3))

        // Имитируем OEM/Bluetooth: обе немедленные записи возврата игнорируются,
        // затем отложенный повтор успешно уменьшает громкость до исходных 4.
        backend.ignoreRemainingWrites = 2
        controller.update(settingsOn, appIsAudible = false, scheduledLevel = 0.8f)
        testScheduler.runCurrent()
        assertEquals(12, backend.getVolume(3))
        assertEquals(VolumeBackupEntry(4, 12), store.saved[3])

        testScheduler.advanceTimeBy(150L)
        testScheduler.runCurrent()
        assertEquals(4, backend.getVolume(3))
        assertTrue(store.saved.isEmpty())
    }

    @Test
    fun partialRestoreStepIsCompletedOnRetryWithoutMistakingForUserChange() = runTest {
        var stepCalls = 0
        val backend = FakeVolumeBackend(mutableMapOf(3 to 3), mutableMapOf(3 to 15))
        val store = FakeBackupStore()
        val controller = newController(backend, store, setOf(3))
        controller.update(settingsOn, appIsAudible = true, scheduledLevel = 0.8f)
        testScheduler.runCurrent()
        assertEquals(12, backend.getVolume(3))

        // На первых двух вызовах возврата громкость падает лишь частично (12 -> 10),
        // на отложенном повторе доходит до 3.
        backend.onSet = { stream, target ->
            if (target == 3) {
                stepCalls++
                if (stepCalls <= 2) {
                    backend.ignoreNextWrite = true
                    backend.volumes[stream] = 10
                }
            }
        }
        controller.update(settingsOn, appIsAudible = false, scheduledLevel = null)
        testScheduler.runCurrent()
        assertEquals(10, backend.getVolume(3))

        testScheduler.advanceTimeBy(150L)
        testScheduler.runCurrent()
        assertEquals(3, backend.getVolume(3))
        assertTrue(store.saved.isEmpty())
    }

    @Test
    fun restoreImmediatelyBeforeBackupLoadedStillRestoresPersistedBackup() = runTest {
        val backend = FakeVolumeBackend(mutableMapOf(3 to 12), mutableMapOf(3 to 15))
        val store = FakeBackupStore(mapOf(3 to VolumeBackupEntry(4, 12)))
        val controller = newController(backend, store, setOf(3))

        controller.restoreImmediately()
        testScheduler.runCurrent()

        assertEquals(4, backend.getVolume(3))
        assertTrue(store.saved.isEmpty())
    }

    @Test
    fun volumeAdjustStrategy_mutesWhenRestoringToZeroAndDirectBlocked() {
        var current = 12
        val strategy = VolumeAdjustStrategy.apply(
            targetIndex = 0,
            maxIndex = 15,
            getVolume = { current },
            isMuted = { current == 0 },
            setDirect = { _, _ -> /* игнорируется */ },
            adjust = { dir, _ ->
                if (dir == -100) current = 0
                if (dir == -1 && current > 1) current--
            },
            flagShowUi = 1,
            adjustRaise = 1,
            adjustLower = -1,
            adjustUnmute = 100,
            adjustMute = -100
        )
        assertEquals(VolumeAdjustStrategy.MUTE_AND_DIRECT, strategy)
        assertEquals(0, current)
    }

    @Test
    fun volumeAdjustStrategy_stalledSilentStepFallsBackToUiToReachTarget() {
        var current = 12
        var silentLowerCalls = 0
        val strategy = VolumeAdjustStrategy.apply(
            targetIndex = 4,
            maxIndex = 15,
            getVolume = { current },
            isMuted = { false },
            setDirect = { target, flags -> if (flags == 1) current = target },
            adjust = { dir, flags ->
                if (dir == -1 && flags == 0 && silentLowerCalls < 1) {
                    silentLowerCalls++
                    current--
                }
            },
            flagShowUi = 1,
            adjustRaise = 1,
            adjustLower = -1,
            adjustUnmute = 100,
            adjustMute = -100
        )
        assertEquals(VolumeAdjustStrategy.DIRECT_WITH_UI, strategy)
        assertEquals(4, current)
    }
}
