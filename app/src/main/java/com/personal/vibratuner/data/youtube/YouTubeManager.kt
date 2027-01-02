package com.personal.vibratuner.data.youtube

import com.personal.vibratuner.R
import java.io.File
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.transformLatest
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

internal enum class EngineStatus(val messageRes: Int) {
    IDLE(R.string.youtube_initializing),
    INITIALIZING(R.string.youtube_initializing),
    READY(R.string.youtube_ready),
    UPDATING(R.string.youtube_updating),
    UPDATED(R.string.youtube_updated),
    CURRENT(R.string.youtube_current),
    INIT_ERROR(R.string.youtube_init_error),
    UPDATE_ERROR(R.string.youtube_update_error)
}
internal data class EngineState(val status: EngineStatus = EngineStatus.IDLE, val version: String = "")

internal data class YouTubeTask(
    val video: YouTubeVideo? = null,
    val clip: Clip? = null,
    val busy: Boolean = false,
    val progress: DownloadProgress? = null,
    val error: YouTubeError? = null,
    val offerUpdate: Boolean = false,
    val saved: Boolean = false,
    val duplicate: Boolean = false
)

internal interface YouTubeLibrary {
    suspend fun reuse(video: YouTubeVideo, clip: Clip): Boolean
    suspend fun save(video: YouTubeVideo, clip: Clip, file: File)
}

internal class YouTubeManager(
    private val scope: CoroutineScope,
    private val enabled: suspend () -> Boolean,
    private val engine: YouTubeEngine,
    private val library: YouTubeLibrary,
    private val cacheDir: File,
    private val history: YouTubeUpdateHistory = YouTubeUpdateHistory(),
    private val log: (Exception) -> Unit
) {
    private val mutex = Mutex()
    private var maintenance: Job? = null
    private val state = MutableStateFlow(EngineState())
    val engineState = state.asStateFlow()

    // При возврате в настройки читаем метку заново. На открытом экране ждём до конца суток.
    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    val updateAllowed = engineState.transformLatest { engine ->
        if (engine.version.isBlank() || engine.status == EngineStatus.UPDATING) {
            emit(false)
            return@transformLatest
        }
        val remaining = history.remainingMillis()
        if (remaining > 0L) {
            emit(false)
            delay(remaining)
        }
        emit(true)
    }.flowOn(Dispatchers.IO)

    private val current = MutableStateFlow(YouTubeTask())
    val task = current.asStateFlow()
    private var active: Job? = null
    private var processId: String? = null

    private suspend fun prepare(): Boolean {
        if (!enabled()) return false
        if (state.value.version.isNotEmpty()) return true
        val preparing = EngineState(EngineStatus.INITIALIZING)
        state.value = preparing
        try {
            val version = engine.version()
            return state.compareAndSet(preparing, EngineState(EngineStatus.READY, version))
        } catch (e: CancellationException) {
            state.compareAndSet(preparing, EngineState())
            throw e
        } catch (e: Exception) {
            state.compareAndSet(preparing, EngineState(EngineStatus.INIT_ERROR))
            log(e)
            return false
        }
    }

    fun initialize() = maintain(update = false)
    fun update() = maintain(update = true)

    @Synchronized
    private fun maintain(update: Boolean): Job {
        maintenance?.takeIf { it.isActive && (!update || state.value.status == EngineStatus.UPDATING) }?.let { return it }
        return scope.launch(Dispatchers.IO) {
            mutex.withLock {
                if (!prepare() || !update || history.remainingMillis() > 0L) return@withLock
                val updating = state.value.copy(status = EngineStatus.UPDATING)
                state.value = updating
                try {
                    val result = engine.update()
                    ensureActive()
                    if (result.status == EngineStatus.UPDATED || result.status == EngineStatus.CURRENT) {
                        history.confirm()
                        current.update { it.copy(offerUpdate = false) }
                    }
                    state.compareAndSet(updating, result)
                } catch (e: CancellationException) {
                    state.compareAndSet(updating, EngineState())
                    throw e
                } catch (e: Exception) {
                    log(e)
                    state.compareAndSet(updating, updating.copy(status = EngineStatus.UPDATE_ERROR))
                }
            }
        }.also { maintenance = it }
    }

    @Synchronized
    fun invalidate() {
        cancel()
        maintenance?.cancel()
        maintenance = null
        state.value = EngineState()
    }

    fun inspect(input: String) {
        val id = YouTubeUrlValidator.videoId(input)
        if (id == null) {
            current.value = YouTubeTask(error = YouTubeError.URL)
            return
        }
        start(YouTubeTask()) {
            YouTubeTask(video = engine.getInfo(id))
        }
    }

    fun download(video: YouTubeVideo, clip: Clip) {
        val initialProgress = DownloadProgress(0, video.estimatedBytes(clip), 0, 0)
        start(YouTubeTask(video, clip, progress = initialProgress)) { process ->
            if (library.reuse(video, clip)) return@start YouTubeTask(video, clip, duplicate = true)
            val dir = File(cacheDir, "youtube_tmp/$process")
            try {
                if (!dir.mkdirs()) throw StorageException(java.io.IOException("Cannot create temporary directory"))
                val file = engine.download(video, clip, dir) { progress ->
                    synchronized(this) {
                        if (processId == process) current.value = current.value.copy(progress = progress)
                    }
                }
                currentCoroutineContext().ensureActive()
                library.save(video, clip, file)
                YouTubeTask(video, clip, saved = true)
            } finally {
                if (!dir.deleteRecursively()) log(IllegalStateException("Temporary directory cleanup failed"))
            }
        }
    }

    @Synchronized
    private fun start(initial: YouTubeTask, work: suspend (String) -> YouTubeTask) {
        if (processId != null) return
        val id = UUID.randomUUID().toString()
        processId = id
        current.value = initial.copy(busy = true)
        active = scope.launch(Dispatchers.IO, start = CoroutineStart.LAZY) {
            val result = try {
                mutex.withLock {
                    // INFO и DOWNLOAD сами инициализируют движок. --version нужен только настройкам.
                    if (!enabled()) return@withLock YouTubeTask(error = YouTubeError.ENGINE)
                    ensureActive()
                    work(id)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                log(e)
                val error = when (e) {
                    is StorageException -> YouTubeError.STORAGE
                    is IncompleteAudio -> YouTubeError.INCOMPLETE
                    is EngineUnavailable -> YouTubeError.ENGINE
                    else -> YouTubeError.classify(e.message.orEmpty())
                }
                YouTubeTask(initial.video, initial.clip, error = error,
                    offerUpdate = error.offerUpdate && history.remainingMillis() == 0L)
            }
            synchronized(this@YouTubeManager) {
                if (processId == id) {
                    current.value = result
                    processId = null
                }
            }
        }.also { it.start() }
    }

    @Synchronized
    fun cancel() {
        processId = null
        active?.cancel()
        active = null
        current.value = YouTubeTask()
    }
}

internal class StorageException(cause: Exception) : Exception(cause)
