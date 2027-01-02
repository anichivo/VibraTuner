package com.personal.vibratuner.audio.volume

import com.personal.vibratuner.audio.eq.EqualizerSettings
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlin.math.roundToInt

/**
 * Исходный уровень системной громкости потока и уровень, который выставило
 * приложение. [target] нужен, чтобы при восстановлении отличить «громкость
 * всё ещё наша» от «пользователь изменил её вручную» даже после смерти
 * процесса (максимум потока мог измениться, например при смене Bluetooth-устройства).
 */
data class VolumeBackupEntry(
    val original: Int,
    val target: Int,
    // В резерве на диске только на время перехода между двумя уровнями приложения.
    val previousTarget: Int? = null
)

/**
 * Тонкая абстракция над AudioManager: единственное место, где приложение
 * реально читает и меняет системную громкость. JVM-тесты используют фейк,
 * поэтому Robolectric не нужен.
 */
interface VolumeBackend {
    fun getVolume(stream: Int): Int

    fun getMaxVolume(stream: Int): Int

    /** Выставляет индекс; реализация ОБЯЗАНА использовать flags = 0 (без UI). */
    fun setVolume(stream: Int, index: Int)
}

/**
 * Постоянное хранилище исходных уровней громкости. Живёт в существующем
 * `DataStore<Preferences>` приложения; нужен для восстановления после смерти
 * процесса/перезагрузки. Реализация за интерфейсом, чтобы тесты работали
 * с фейком без Android runtime.
 */
interface VolumeBackupStore {
    suspend fun load(): Map<Int, VolumeBackupEntry>

    suspend fun save(entries: Map<Int, VolumeBackupEntry>)
}

/**
 * Меняет системный уровень только на время слышимого воспроизведения.
 * Резерв пишется до изменения громкости. Остановка возвращает уровень синхронно
 * и отменяет операции, которые ждут DataStore или запуска аудиовыхода.
 * Все вызовы и scope контроллера сервиса работают на главном потоке.
 */
class SystemVolumeController(
    private val backend: VolumeBackend,
    private val backupStore: VolumeBackupStore,
    streams: Set<Int> = emptySet(),
    private val scope: CoroutineScope,
    private val log: (String) -> Unit = {}
) {

    private val targetStreams: Set<Int> = streams.toSet()

    /** Резерв в памяти: поток -> исходный и выставленный уровни. */
    private val backup = linkedMapOf<Int, VolumeBackupEntry>()
    private var backupLoaded: Boolean = false

    /** Текущее решение state machine; сюда же смотрит in-flight подъём. */
    private var shouldBoost: Boolean = false
    private var targetFraction: Float? = null
    private var revision = 0L

    // Только для ещё не подтверждённой Android записи. После успешного
    // изменения не пытаемся перебить аппаратные кнопки громкости.
    private val unconfirmed = mutableMapOf<Int, Int>()

    private val operationMutex = Mutex()
    private val persistMutex = Mutex()
    private var restoreRetryJob: Job? = null

    /**
     * Новые входы state machine. Вызывается на КАЖДОЕ изменение настроек
     * эквалайзера или флага слышимости; повтор того же решения — no-op.
     */
    fun update(
        newSettings: EqualizerSettings,
        appIsAudible: Boolean,
        scheduledLevel: Float? = null
    ) {
        val level = scheduledLevel?.takeIf { it.isFinite() }?.coerceIn(0f, 1f)
        val allowed = level != null && newSettings.scheduledFromMax
        if (!appIsAudible || !allowed) {
            if (shouldBoost || backup.isNotEmpty()) restoreImmediately()
            return
        }
        if (shouldBoost && level == targetFraction) return
        restoreRetryJob?.cancel()
        restoreRetryJob = null
        targetFraction = level
        shouldBoost = true
        unconfirmed.clear()
        val request = ++revision
        scope.launch { applyTargetIfNeeded(request, level) }
    }

    fun restoreImmediately() {
        val request = ++revision
        targetFraction = null
        shouldBoost = false
        unconfirmed.clear()
        restoreRetryJob?.cancel()
        restoreRetryJob = null
        if (!backupLoaded) {
            restoreRetryJob = scope.launch { loadAndRestoreIfIdle(request) }
            return
        }
        if (restoreBackupNow("остановка или смена режима")) persistAsync()
        scheduleRestoreRetriesIfNeeded(request)
    }

    private suspend fun loadAndRestoreIfIdle(request: Long) {
        operationMutex.withLock {
            if (shouldBoost || request != revision) return
            if (!backupLoaded) {
                val stored = try {
                    backupStore.load()
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    log("Не удалось прочитать резерв системной громкости: ${e.message}")
                    return
                }
                backup.clear()
                backup.putAll(stored)
                backupLoaded = true
            }
            if (shouldBoost || request != revision) return
            if (restoreBackupNow("остановка после загрузки резерва")) {
                saveBackupSnapshot(backup.toMap())
            }
        }
        if (!shouldBoost && request == revision && backup.isNotEmpty()) {
            runRestoreRetries(request)
        }
    }

    private fun scheduleRestoreRetriesIfNeeded(request: Long) {
        if (backup.isEmpty()) return
        restoreRetryJob?.cancel()
        restoreRetryJob = scope.launch { runRestoreRetries(request) }
    }

    private suspend fun runRestoreRetries(request: Long) {
        for (waitMs in RESTORE_RETRY_DELAYS_MS) {
            delay(waitMs)
            if (request != revision || shouldBoost || backup.isEmpty()) break
            if (restoreBackupNow("повторный возврат")) {
                saveBackupSnapshot(backup.toMap())
            }
        }
    }

    /** На некоторых устройствах запись до запуска аудиовыхода игнорируется без ошибки. */
    fun onPlaybackStarted() {
        retryUnconfirmed("старт плеера")
    }

    private fun retryUnconfirmed(reason: String) {
        if (!shouldBoost || unconfirmed.isEmpty()) return
        var backupChanged = false
        for ((stream, before) in unconfirmed.toMap()) {
            val entry = backup[stream] ?: continue
            try {
                val current = backend.getVolume(stream)
                if (current != before) {
                    // Уровень уже изменился (пользователем или асинхронно системой) — не перебиваем.
                    if (current == entry.target && entry.previousTarget != null) {
                        backup[stream] = entry.copy(previousTarget = null)
                        backupChanged = true
                    }
                    unconfirmed.remove(stream)
                    continue
                }
                backend.setVolume(stream, entry.target)
                val actual = backend.getVolume(stream)
                log("Поток $stream: повтор ($reason), цель ${entry.target}, факт $actual")
                if (actual != before) {
                    backup[stream] = entry.copy(target = actual, previousTarget = null)
                    unconfirmed.remove(stream)
                    backupChanged = true
                }
            } catch (e: Exception) {
                log("Поток $stream: ошибка повторной установки ($reason): ${e.message}")
            }
        }
        if (backupChanged) persistAsync()
    }

    /** Дожидается завершения активных операций и записи резерва перед закрытием scope. */
    suspend fun awaitIdle() {
        restoreRetryJob?.join()
        operationMutex.withLock { }
        persistMutex.withLock { }
    }

    /**
     * Восстановление забытого подъёма после смерти процесса/перезагрузки.
     * Действует по тому же правилу «только если громкость всё ещё наша».
     * Если живой контроллер сейчас поднимает громкость, ничего не делает:
     * его резерв должен пережить восстановление и быть возвращён позже.
     *
     * `suspend`, чтобы вызывающий (Application/сервис/BOOT_COMPLETED) мог
     * дождаться и сохранить очищенный резерв до завершения процесса.
     */
    suspend fun recoverIfPending() {
        operationMutex.withLock {
            if (shouldBoost) {
                log("Recovery пропущен: громкость поднимает живой контроллер")
                return
            }
            val stored = try {
                backupStore.load()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                log("Не удалось прочитать резерв системной громкости: ${e.message}")
                return
            }
            backupLoaded = true
            backup.clear()
            backup.putAll(stored)
            if (stored.isEmpty()) {
                log("Незавершённого подъёма системной громкости нет")
                return
            }
            log("Найден незавершённый подъём (${stored.size} поток(а)): восстанавливаю")
            if (restoreBackupNow("восстановление после сбоя")) {
                // Дожидаемся записи: BOOT_COMPLETED может завершить процесс
                // сразу после возврата из ресивера.
                saveBackupSnapshot(backup.toMap())
            }
        }
    }

    // ------------------------------------------------------------------
    // Внутренняя механика
    // ------------------------------------------------------------------

    private suspend fun applyTargetIfNeeded(request: Long, fraction: Float) {
        operationMutex.withLock {
            if (!backupLoaded) {
                val stored = try {
                    backupStore.load()
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    log("Не удалось прочитать резерв системной громкости: ${e.message}")
                    return
                }
                backup.clear()
                backup.putAll(stored)
                backupLoaded = true
            }
            if (!shouldBoost || revision != request) {
                log("Подъём громкости отменён: звук уже не играет")
                return
            }
            if (targetStreams.isEmpty()) {
                log("Нет потоков для подъёма системной громкости")
                return
            }

            val next = backup.toMutableMap()
            val observed = linkedMapOf<Int, Int>()
            for (stream in targetStreams) {
                val max = try {
                    backend.getMaxVolume(stream)
                } catch (e: Exception) {
                    log("Поток $stream недоступен (max): ${e.message}")
                    continue
                }
                if (max <= 0) {
                    log("Поток $stream: максимальный индекс 0 — пропуск")
                    continue
                }
                val current = try {
                    backend.getVolume(stream)
                } catch (e: Exception) {
                    log("Поток $stream недоступен (volume): ${e.message}")
                    continue
                }
                val target = (max * fraction).roundToInt().coerceIn(if (fraction > 0f) 1 else 0, max)
                val existing = backup[stream]
                // Музыка → микрозвук → музыка остаются одной цепочкой восстановления.
                val original = if (existing != null && (current == existing.target || current == existing.previousTarget)) {
                    existing.original
                } else current
                next[stream] = VolumeBackupEntry(original, target)
                observed[stream] = current
            }
            if (observed.isEmpty()) return
            // До завершения записи в памяти остаётся фактически установленная цель.
            // Поэтому stop/выключение во время suspend вернёт исходный уровень.
            // Если процесс прервётся между записью и setVolume, на устройстве
            // ещё может быть прежняя цель. Для восстановления учитываем обе.
            val pending = next.mapValues { (stream, entry) ->
                val old = observed[stream]
                if (old != null && old != entry.original && old != entry.target) {
                    entry.copy(previousTarget = old)
                } else entry
            }
            if (pending != backup && !saveBackupSnapshot(pending)) {
                log("Изменение отменено: исходная громкость не сохранена")
                return
            }
            if (!shouldBoost || request != revision) {
                saveBackupSnapshot(backup.toMap())
                return
            }
            for ((stream, before) in observed) {
                val entry = next.getValue(stream)
                try {
                    if (backend.getVolume(stream) != before) {
                        log("Поток $stream: громкость изменена вручную, пропуск")
                        backup.remove(stream)
                        continue
                    }
                    if (before == entry.target) {
                        backup[stream] = entry
                        continue
                    }
                    // Если Android отклонил запись исключением, прежний резерв остаётся
                    // действующим. До подтверждения учитываем и предыдущую цель.
                    backend.setVolume(stream, entry.target)
                    backup[stream] = pending.getValue(stream)
                    unconfirmed[stream] = before
                    val actual = backend.getVolume(stream)
                    if (actual != before) {
                        backup[stream] = entry.copy(target = actual)
                        unconfirmed.remove(stream)
                    }
                    log("Поток $stream: цель ${entry.target}, факт $actual")
                } catch (e: Exception) {
                    log("Не удалось изменить громкость потока $stream: ${e.message}")
                }
            }
            // Если плеер ещё не открыл AudioTrack или callback пришёл до записи резерва,
            // повторяем несколько раз с короткой задержкой, пока система не примет запись.
            if (unconfirmed.isNotEmpty()) scope.launch {
                for (waitMs in RETRY_DELAYS_MS) {
                    delay(waitMs)
                    if (request != revision || !shouldBoost || unconfirmed.isEmpty()) break
                    retryUnconfirmed("отложенная проверка")
                }
            }
            if (backup != pending) saveBackupSnapshot(backup.toMap())
        }
    }

    /**
     * Синхронное восстановление по правилу «только если текущий уровень всё
     * ещё равен нашему target». Возвращает true, если резерв изменился и его
     * нужно сохранить.
     */
    private fun restoreBackupNow(reason: String): Boolean {
        if (!backupLoaded) {
            log("Восстановление пропущено: резерв ещё не загружен")
            return false
        }
        if (backup.isEmpty()) return false

        var changed = false
        for ((stream, entry) in backup.toMap()) {
            val current = try {
                backend.getVolume(stream)
            } catch (e: Exception) {
                log("Не удалось прочитать громкость потока $stream: ${e.message}")
                continue
            }
            if (current == entry.original) {
                backup.remove(stream)
                changed = true
                log("Поток $stream: исходная громкость ${entry.original} уже активна ($reason)")
                continue
            }
            if (current != entry.target && current != entry.previousTarget) {
                log(
                    "Поток $stream: пользователь изменил громкость " +
                        "($current вместо ${entry.target}); не перезаписываю"
                )
                backup.remove(stream)
                changed = true
                continue
            }
            try {
                backend.setVolume(stream, entry.original)
                var after = backend.getVolume(stream)
                if (after != entry.original) {
                    backend.setVolume(stream, entry.original)
                    after = backend.getVolume(stream)
                }
                if (after != entry.original) {
                    if (after != current) {
                        backup[stream] = entry.copy(target = after, previousTarget = entry.target)
                        changed = true
                    }
                    log(
                        "Поток $stream: возврат к ${entry.original} не подтверждён " +
                            "(факт $after), сохраняю резерв"
                    )
                    continue
                }
            } catch (e: Exception) {
                log("Не удалось вернуть громкость потока $stream: ${e.message}")
                continue
            }
            backup.remove(stream)
            changed = true
            log("Поток $stream: возвращена исходная громкость ${entry.original} ($reason)")
        }
        return changed
    }

    private suspend fun saveBackupSnapshot(snapshot: Map<Int, VolumeBackupEntry>): Boolean =
        persistMutex.withLock {
            try {
                backupStore.save(snapshot)
                true
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                log("Не удалось сохранить резерв системной громкости: ${e.message}")
                false
            }
        }

    private fun persistAsync() {
        if (!backupLoaded) return
        val snapshot = backup.toMap()
        scope.launch { saveBackupSnapshot(snapshot) }
    }

    private companion object {
        val RETRY_DELAYS_MS = longArrayOf(200L, 400L, 800L)
        val RESTORE_RETRY_DELAYS_MS = longArrayOf(150L, 350L, 800L, 1500L)
    }
}
