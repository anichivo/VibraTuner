package com.personal.vibratuner.ui.music

import android.app.Application
import android.content.ComponentName
import android.content.Intent
import android.content.ServiceConnection
import android.net.Uri
import android.os.IBinder
import android.util.Log
import androidx.compose.runtime.Immutable
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.personal.vibratuner.VibraTunerApplication
import com.personal.vibratuner.data.youtube.PluginStatus
import com.personal.vibratuner.audio.SleepTimer
import com.personal.vibratuner.audio.generator.GeneratorSettings
import com.personal.vibratuner.audio.generator.LIVE_GENERATOR_URI
import com.personal.vibratuner.data.local.generated.GeneratedTrack
import com.personal.vibratuner.audio.coordinator.PlaybackMode
import com.personal.vibratuner.audio.coordinator.PlaybackOrigin
import com.personal.vibratuner.core.platform.PlatformCompat
import com.personal.vibratuner.data.local.db.TrackEntity
import com.personal.vibratuner.data.local.db.PlaylistTrackInput
import com.personal.vibratuner.data.local.saf.SafTrackImporter
import com.personal.vibratuner.data.local.saf.TrackImportInserter
import com.personal.vibratuner.service.SoundPlaybackService
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlin.math.roundToLong

@Immutable
data class ActiveTrackPlayback(
    val uri: String? = null,
    val isPlaying: Boolean = false
)

@Immutable
data class MusicUiState(
    val tracks: List<TrackEntity> = emptyList(),
    val tracksLoaded: Boolean = false,
    val currentTrack: TrackEntity? = null,
    val isPlaying: Boolean = false,
    val alarmMusicActive: Boolean = false,
    val sleepTimer: SleepTimer? = null,
    /** Источник текущего воспроизведения (для перехода из мини-плеера). */
    val playbackOrigin: PlaybackOrigin = PlaybackOrigin.Library,
    /** Режим порядка воспроизведения из координатора: OFF / SHUFFLE / REPEAT_ONE. */
    val playbackMode: PlaybackMode = PlaybackMode.OFF,
    /** Нормализованные URI треков в «Избранном»: дешёвая проверка для ♥. */
    val favoriteUris: Set<String> = emptySet(),
    val isLoading: Boolean = false,
    val lastImportResult: ImportResult? = null,
    val showLongPressHint: Boolean = false,
    /** null — состояние ещё загружается; иначе показывалась ли подсказка фильтра «Скачанные». */
    val downloadedFilterHintShown: Boolean? = null,
    /** null — состояние ещё загружается; иначе показывался ли диалог разрешения. */
    val notificationPermissionPromptShown: Boolean? = null
)

/**
 * Position and duration are kept separately from the screen-wide state so that
 * the one-second progress ticker recomposes only the slider and its time labels.
 * pendingSeekFraction is used only while the duration is not known yet.
 */
@Immutable
data class PlaybackProgressUiState(
    val trackUri: String? = null,
    val positionMs: Long = 0L,
    val durationMs: Long = 0L,
    val pendingSeekFraction: Float? = null
) {
    /** При переключении трека прогресс сервиса может ещё относиться к предыдущему URI. */
    fun durationFor(uri: String, fallbackMs: Long): Long =
        if (trackUri == uri && durationMs > 0L) durationMs else fallbackMs.coerceAtLeast(0L)
}

/**
 * Одноразовый запрос «открыть источник играющего трека и прокрутить к нему».
 * Хранится в StateFlow до тех пор, пока целевой экран не загрузит список и не
 * обработает прокрутку — поэтому запрос не теряется при навигации и асинхронной
 * загрузке плейлиста.
 */
data class ActiveTrackFocusRequest(
    val requestId: Long,
    val origin: PlaybackOrigin,
    val trackUri: String
)

internal fun resolveFocusOrigin(
    currentTrack: TrackEntity?,
    playbackOrigin: PlaybackOrigin
): PlaybackOrigin? {
    val track = currentTrack ?: return null
    return if (track.uri == LIVE_GENERATOR_URI) PlaybackOrigin.Generator else playbackOrigin
}

/**
 * Результат добавления файлов: сколько записей вставлено и сколько пропущено
 * как уже существующие (дубли по каноническому ключу файла, см. [TrackIdentity]).
 */
data class ImportResult(
    val added: Int,
    val skipped: Int,
    val eventId: Long = System.nanoTime()
)

class MusicViewModel(application: Application) : AndroidViewModel(application) {

    private val app = application as VibraTunerApplication
    internal val youtube get() = app.youtube
    internal val youtubePlugin get() = app.youtubePlugin.state
    val youtubeEnabled: StateFlow<Boolean?> = combine(
        app.preferencesDataStore.youtubePluginEnabledFlow,
        app.youtubePlugin.state
    ) { enabled, status -> enabled && status == PluginStatus.AVAILABLE }
        .distinctUntilChanged()
        .stateIn(viewModelScope, SharingStarted.Eagerly, null)
    private val trackDao = app.database.trackDao()
    private val playlists = app.playlistRepository
    private val preferences = app.preferencesDataStore

    val generatorSettings = app.generatorSettings.asStateFlow()
    val generatorSaving = app.generatedTracks.saving
    val generatorSaveResult = app.generatedTracks.result
    private val _editingGeneratedTrackId = MutableStateFlow<Long?>(null)
    val editingGeneratedTrackId = _editingGeneratedTrackId.asStateFlow()
    private val _openGenerator = MutableStateFlow(false)
    val openGenerator = _openGenerator.asStateFlow()

    fun changeGenerator(settings: GeneratorSettings) {
        app.generatorSettings.value = settings
    }

    fun editGeneratedTrack(uri: String) {
        val settings = GeneratedTrack.settings(uri) ?: return
        _editingGeneratedTrackId.value = _uiState.value.tracks.firstOrNull { it.uri == uri }?.id
        changeGenerator(settings)
        _openGenerator.value = true
    }

    fun selectGeneratedTrack(track: TrackEntity) {
        val settings = GeneratedTrack.settings(track.uri) ?: return
        _editingGeneratedTrackId.value = track.id
        changeGenerator(settings)
    }

    fun clearEditingGeneratedTrack() {
        _editingGeneratedTrackId.value = null
    }

    fun generatorOpened() { _openGenerator.value = false }

    fun toggleGenerator() {
        val state = uiState.value
        when {
            state.currentTrack?.uri != LIVE_GENERATOR_URI ->
                ensureServiceStarted(SoundPlaybackService.ACTION_PLAY_GENERATOR)
            state.isPlaying -> playbackService?.stopGenerator()
            else -> onPlayPauseClick()
        }
    }

    fun saveGeneratedTrack(settings: GeneratorSettings, title: String) {
        app.generatedTracks.save(settings, title)
    }

    fun updateGeneratedTrack(track: TrackEntity, settings: GeneratorSettings, title: String) {
        app.generatedTracks.update(track, settings, title)
    }

    fun consumeGeneratorResult() = app.generatedTracks.consumeResult()

    /** Единая точка вставки импортированных треков (см. [TrackImportInserter]). */
    private val trackInserter = app.trackInserter

    private val _uiState = MutableStateFlow(MusicUiState())
    val uiState: StateFlow<MusicUiState> = _uiState.asStateFlow()

    /** Узкий срез активного трека: экраны плейлистов не перерисовываются от таймера сна, ♥ и фильтров. */
    val activeTrackPlayback: Flow<ActiveTrackPlayback> = _uiState
        .map { ActiveTrackPlayback(uri = it.currentTrack?.uri, isPlaying = it.isPlaying) }
        .distinctUntilChanged()

    // Сортировка зависит только от библиотеки, а не от настроек и состояния плеера.
    val generatedTracks = trackDao.getAllTracksFlow()
        .map(::generatedTracksNewestFirst)
        .flowOn(Dispatchers.Default)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000L), emptyList())

    private val _playbackProgress = MutableStateFlow(PlaybackProgressUiState())
    val playbackProgress: StateFlow<PlaybackProgressUiState> = _playbackProgress.asStateFlow()

    /**
     * Запрос «перейти туда, откуда играет текущий трек, и сфокусироваться на нём».
     * Потребляется целевым экраном (библиотека, плейлист, каталог или генератор)
     * после открытия и готовности списка.
     */
    private val _focusActiveTrack = MutableStateFlow<ActiveTrackFocusRequest?>(null)
    val focusActiveTrack: StateFlow<ActiveTrackFocusRequest?> = _focusActiveTrack.asStateFlow()
    private var focusRequestCounter = 0L

    /**
     * URI трека, который сейчас предпроигрывается из окна выбора мелодии
     * (Stage 2), либо `null`. Значение приходит ТОЛЬКО из координатора сервиса —
     * своего состояния предпрослушивания UI не хранит.
     */
    private val _previewTrackUri = MutableStateFlow<String?>(null)
    val previewTrackUri: StateFlow<String?> = _previewTrackUri.asStateFlow()

    /**
     * Можно ли сейчас начать предпрослушивание (покой или музыка на паузе).
     * Играет музыка/микрозвук/сеанс — кнопка в строке выбора недоступна.
     */
    private val _previewAvailable = MutableStateFlow(true)
    val previewAvailable: StateFlow<Boolean> = _previewAvailable.asStateFlow()

    /**
     * Версия события «сбой соединения при воспроизведении сетевого потока»
     * (Part 3). Растёт в сервисе только по результату
     * [com.personal.vibratuner.core.network.ConnectionErrorClassifier]; UI
     * показывает одно сообщение на каждое новое значение.
     */
    private val _connectionErrorVersion = MutableStateFlow(0L)
    val connectionErrorVersion: StateFlow<Long> = _connectionErrorVersion.asStateFlow()

    /**
     * Приветственный диалог первого запуска (тексты — `help_texts.xml`):
     * `null` — флаг ещё не прочитан из DataStore, `false` — диалог ещё не
     * показывался, `true` — уже закрыт. Отдельный Flow, а не поле [MusicUiState]:
     * корневой `MainScreenLayout` читает его и НЕ должен перерисовываться на
     * каждое изменение большого состояния экрана «Звуки».
     */
    private val _welcomeShown = MutableStateFlow<Boolean?>(null)
    val welcomeShown: StateFlow<Boolean?> = _welcomeShown.asStateFlow()

    /**
     * Правила первого запуска (тексты — `help_texts.xml`): `null` — флаг ещё не
     * прочитан из DataStore, `false` — правила ещё не приняты (окно обязательное),
     * `true` — приняты. Отдельный Flow по той же причине, что [welcomeShown].
     */
    private val _termsAccepted = MutableStateFlow<Boolean?>(null)
    val termsAccepted: StateFlow<Boolean?> = _termsAccepted.asStateFlow()

    private var playbackService: SoundPlaybackService? = null
    private var bindRequested = false

    private val serviceConnection = object : ServiceConnection {
        private val subscriptions = mutableListOf<Job>()

        private fun cancelSubscriptions() {
            subscriptions.forEach { it.cancel() }
            subscriptions.clear()
        }

        override fun onServiceConnected(name: ComponentName?, service: IBinder?) {
            if (!bindRequested) return
            cancelSubscriptions()
            val binder = service as? SoundPlaybackService.LocalBinder
            playbackService = binder?.getService()

            // Подписка на состояние сервиса
            subscriptions += viewModelScope.launch {
                playbackService?.serviceState?.collect { serviceState ->
                    val newTrackUri = serviceState.currentTrack?.uri
                    val trackChanged = _uiState.value.currentTrack?.uri != newTrackUri
                    _uiState.update {
                        it.copy(
                            currentTrack = serviceState.currentTrack,
                            isPlaying = serviceState.isPlaying,
                            alarmMusicActive = serviceState.alarmMusicActive,
                            sleepTimer = serviceState.sleepTimer,
                            playbackOrigin = serviceState.playbackOrigin
                        )
                    }
                    if (trackChanged) {
                        // Never leave the previous track's position on the new track.
                        _playbackProgress.value = PlaybackProgressUiState(
                            trackUri = newTrackUri,
                            durationMs = serviceState.currentTrack?.durationMs
                                ?.takeIf { it > 0L } ?: 0L
                        )
                    }
                    refreshPlaybackPosition()
                }
            }

            // Режим порядка живёт в координаторе: UI только наблюдает за ним.
            subscriptions += viewModelScope.launch {
                playbackService?.playbackMode?.collect { mode ->
                    _uiState.update { it.copy(playbackMode = mode) }
                }
            }

            // Предпрослушивание из окна выбора мелодии: состояние — из координатора.
            subscriptions += viewModelScope.launch {
                playbackService?.previewTrackUri?.collect { uri ->
                    _previewTrackUri.value = uri
                }
            }
            subscriptions += viewModelScope.launch {
                playbackService?.previewAvailable?.collect { available ->
                    _previewAvailable.value = available
                }
            }

            // Part 3: сбой соединения при воспроизведении сетевого потока —
            // версия события из того же сервиса, второго источника нет.
            subscriptions += viewModelScope.launch {
                playbackService?.connectionErrorVersion?.collect { version ->
                    _connectionErrorVersion.value = version
                }
            }
        }

        override fun onServiceDisconnected(name: ComponentName?) {
            cancelSubscriptions()
            playbackService = null
            _previewTrackUri.value = null
            _previewAvailable.value = true
            _playbackProgress.value = PlaybackProgressUiState()
            _uiState.update {
                it.copy(
                    currentTrack = null, isPlaying = false, playbackMode = PlaybackMode.OFF,
                    sleepTimer = null, alarmMusicActive = false,
                    playbackOrigin = PlaybackOrigin.Library
                )
            }
        }
    }

    init {
        // Подписка на треки из Room
        viewModelScope.launch {
            trackDao.getAllTracksFlow().collect { trackList ->
                _uiState.update { it.copy(tracks = trackList, tracksLoaded = true) }
            }
        }

        // ♥ в списке: набор избранных URI обновляется после каждого переключения
        viewModelScope.launch {
            playlists.favoriteUris().collect { favoriteUris ->
                _uiState.update { it.copy(favoriteUris = favoriteUris) }
            }
        }

        // Флаги подсказок и первого запуска объединены в один поток, чтобы
        // холодный старт обновлял UI атомарно без каскадных рекомпозиций.
        viewModelScope.launch {
            combine(
                preferences.alarmLongPressHintShownFlow,
                preferences.notificationPermissionPromptShownFlow,
                preferences.downloadedFilterHintShownFlow
            ) { longPressShown, notifPromptShown, downloadedHintShown ->
                Triple(longPressShown, notifPromptShown, downloadedHintShown)
            }.distinctUntilChanged().collect { (longPressShown, notifPromptShown, downloadedHintShown) ->
                _uiState.update {
                    it.copy(
                        showLongPressHint = !longPressShown,
                        notificationPermissionPromptShown = notifPromptShown,
                        downloadedFilterHintShown = downloadedHintShown
                    )
                }
            }
        }

        // Приветственный диалог и принятие правил первого запуска
        viewModelScope.launch {
            combine(
                preferences.welcomeShownFlow,
                preferences.termsAcceptedFlow
            ) { welcomeShown, termsAccepted ->
                welcomeShown to termsAccepted
            }.distinctUntilChanged().collect { (welcomeShown, termsAccepted) ->
                _welcomeShown.value = welcomeShown
                _termsAccepted.value = termsAccepted
            }
        }

        bindPlaybackService()
    }

    private fun bindPlaybackService() {
        val intent = Intent(app, SoundPlaybackService::class.java)
        // Даже если экран закрыт до onServiceConnected, регистрацию нужно снять.
        bindRequested = PlatformCompat.bindServiceSafely(app, intent, serviceConnection)
    }

    private fun ensureServiceStarted(action: String, trackId: Long = -1L) {
        if (!bindRequested) bindPlaybackService()
        val intent = SoundPlaybackService.startServiceIntent(app, action, trackId)
        PlatformCompat.startForegroundServiceSafely(app, intent)
    }

    private fun onTrackClick(track: TrackEntity) {
        val service = playbackService
        if (service == null) {
            ensureServiceStarted(SoundPlaybackService.ACTION_PLAY, track.id)
        } else {
            // Как и у плейлиста, команда только поднимает foreground.
            // Сам трек передаём один раз, через уже подключённый сервис.
            ensureServiceStarted(SoundPlaybackService.ACTION_PLAY_QUEUE)
            service.playTrack(track)
        }
    }

    /**
     * Тап по строке трека (Part 3): активный трек переключает Play <-> Pause
     * существующей командой координатора, остальные строки запускают трек как
     * раньше. Активность определяется по стабильному `TrackEntity.uri` —
     * тому же значению, что у строк плейлистов.
     */
    fun onTrackRowClick(track: TrackEntity) {
        val activeUri = _uiState.value.currentTrack?.uri
        if (activeUri != null && activeUri == track.uri) {
            onPlayPauseClick()
        } else {
            onTrackClick(track)
        }
    }

    /** Тап по названию в мини-плеере: открыть источник трека и сфокусироваться на нём. */
    fun onMiniPlayerBodyClick() {
        val state = _uiState.value
        val track = state.currentTrack ?: return
        val origin = resolveFocusOrigin(track, state.playbackOrigin) ?: return
        _focusActiveTrack.value = ActiveTrackFocusRequest(
            requestId = ++focusRequestCounter,
            origin = origin,
            trackUri = track.uri
        )
    }

    fun consumeFocusActiveTrack(requestId: Long) {
        if (_focusActiveTrack.value?.requestId == requestId) {
            _focusActiveTrack.value = null
        }
    }

    fun clearFocusActiveTrack() {
        _focusActiveTrack.value = null
    }

    fun onPlayPauseClick() {
        val service = playbackService
        if (_uiState.value.isPlaying) {
            service?.pause() ?: ensureServiceStarted(SoundPlaybackService.ACTION_PAUSE)
        } else {
            val current = _uiState.value.currentTrack
            if (current != null) {
                if (service != null) {
                    // Переводим привязанный сервис в started-foreground, чтобы закрытие
                    // MainActivity не уничтожило воспроизведение после восстановления сессии.
                    ensureServiceStarted(SoundPlaybackService.ACTION_PLAY_QUEUE)
                    service.resume()
                } else {
                    ensureServiceStarted(SoundPlaybackService.ACTION_PLAY, current.id)
                }
            } else if (_uiState.value.tracks.isNotEmpty()) {
                val first = _uiState.value.tracks.first()
                onTrackClick(first)
            }
        }
    }

    fun onNextClick() {
        val service = playbackService
        if (service != null) {
            ensureServiceStarted(SoundPlaybackService.ACTION_PLAY_QUEUE)
            service.next()
        } else {
            ensureServiceStarted(SoundPlaybackService.ACTION_NEXT)
        }
    }

    /**
     * Предпрослушивание звука из ОБЩЕГО окна выбора (трек, встроенный микрозвук
     * или свой файл): команда уходит в существующий координатор сервиса тем же
     * путём, что и раньше. Если сервис ещё не привязан (практически невозможно —
     * привязка живёт с Activity), пишем в лог и ничего не ломаем: окно остаётся
     * без звука, второй путь воспроизведения не создаётся.
     */
    fun onPreviewToggle(uri: String, title: String, isMicrosound: Boolean) {
        val service = playbackService
        if (service == null) {
            Log.i(TAG, "Предпрослушивание недоступно: сервис ещё не подключён")
            return
        }
        if (uri.isBlank()) return
        service.togglePreview(TrackEntity(uri = uri, title = title), isMicrosound)
    }

    /** Остановить предпрослушивание (закрытие окна выбора, выбор трека, уход в фон). */
    fun onPreviewStop() {
        playbackService?.stopPreview()
    }

    /**
     * «Предыдущий» (этап 3): решение о перезапуске/переходе по истории принимает
     * координатор, UI только отправляет команду.
     */
    fun onPreviousClick() {
        val service = playbackService
        if (service != null) {
            ensureServiceStarted(SoundPlaybackService.ACTION_PLAY_QUEUE)
            service.previous()
        } else {
            ensureServiceStarted(SoundPlaybackService.ACTION_PREVIOUS)
        }
    }

    fun onSleepTimerChanged(minutes: Int?) {
        playbackService?.setSleepTimer(minutes)
    }

    /** Одна кнопка режима: OFF -> SHUFFLE -> REPEAT_ONE -> OFF (состояние у координатора). */
    fun onPlaybackModeClick() {
        playbackService?.cyclePlaybackMode()
            ?: ensureServiceStarted(SoundPlaybackService.ACTION_CYCLE_PLAYBACK_MODE)
    }

    /**
     * Updates only the leaf progress state. Called by the slider's lifecycle-aware
     * ticker; it never touches track metadata or the rest of the music screen.
     */
    fun refreshPlaybackPosition() {
        // Во время предпрослушивания в окне выбора мелодии позиция плеера
        // относится к другому треку — полоса мини-плеера её не показывает.
        if (_previewTrackUri.value != null) return
        val track = _uiState.value.currentTrack
        if (track == null) {
            if (_playbackProgress.value.trackUri != null) {
                _playbackProgress.value = PlaybackProgressUiState()
            }
            return
        }

        val snapshot = playbackService?.getPlaybackPosition() ?: return
        val currentProgress = _playbackProgress.value
        val sameTrack = currentProgress.trackUri == track.uri
        val duration = snapshot.durationMs.takeIf { it > 0L }
            ?: track.durationMs.takeIf { it > 0L }
            ?: currentProgress.durationMs.takeIf { sameTrack && it > 0L }
            ?: 0L

        // ExoPlayer can briefly report zeros while it is buffering after a seek.
        // Keep the last known position instead of flashing back to the start.
        val snapshotLooksTransient = sameTrack &&
            snapshot.durationMs <= 0L &&
            snapshot.positionMs == 0L &&
            currentProgress.durationMs > 0L &&
            currentProgress.positionMs > 0L
        var position = if (snapshotLooksTransient) {
            currentProgress.positionMs
        } else {
            snapshot.positionMs.coerceAtLeast(0L)
        }
        if (duration > 0L) {
            position = position.coerceIn(0L, duration)
        }

        val pendingFraction = currentProgress.pendingSeekFraction.takeIf { sameTrack }
        if (pendingFraction != null && duration > 0L) {
            val target = (duration * pendingFraction.toDouble()).roundToLong()
                .coerceIn(0L, duration)
            if (playbackService?.seekTo(target) == true) {
                _playbackProgress.value = PlaybackProgressUiState(
                    trackUri = track.uri,
                    positionMs = target,
                    durationMs = duration,
                    pendingSeekFraction = null
                )
                return
            }
        }

        val next = PlaybackProgressUiState(
            trackUri = track.uri,
            positionMs = position,
            durationMs = duration,
            pendingSeekFraction = pendingFraction
        )
        if (next != currentProgress) {
            _playbackProgress.value = next
        }
    }

    /**
     * A slider gesture is converted to one seek only when the gesture finishes.
     * If duration is still unknown, the fraction is remembered and applied as
     * soon as the duration becomes available. Seek never starts playback.
     */
    fun onSeekFraction(fraction: Float) {
        val track = _uiState.value.currentTrack ?: return
        val safeFraction = fraction.coerceIn(0f, 1f)
        val currentProgress = _playbackProgress.value
        val sameTrack = currentProgress.trackUri == track.uri
        val duration = currentProgress.durationMs.takeIf {
            sameTrack && it > 0L
        } ?: track.durationMs.takeIf { it > 0L } ?: 0L
        val progressForTrack = if (sameTrack) {
            currentProgress.copy(durationMs = duration)
        } else {
            PlaybackProgressUiState(trackUri = track.uri, durationMs = duration)
        }

        if (duration > 0L) {
            val target = (duration * safeFraction.toDouble()).roundToLong()
                .coerceIn(0L, duration)
            // Update the UI only when the coordinator accepted the seek.
            if (playbackService?.seekTo(target) == true) {
                _playbackProgress.value = progressForTrack.copy(
                    positionMs = target,
                    pendingSeekFraction = null
                )
            }
        } else {
            _playbackProgress.value = progressForTrack.copy(
                positionMs = 0L,
                pendingSeekFraction = safeFraction
            )
        }
    }

    fun onDeleteTrack(track: TrackEntity) {
        viewModelScope.launch(Dispatchers.IO) {
            // Удаление записи БД не прерывает воспроизведение: сервис/координатор
            // держат снимок трека. Случай активного трека только логируем — файл
            // пользователя и текущая очередь не трогаются.
            if (_uiState.value.currentTrack?.id == track.id) {
                Log.i(
                    TAG,
                    "Удаляется текущий трек id=${track.id}: воспроизведение не прерывается"
                )
            }
            try {
                trackDao.deleteTrack(track)
                app.generatedTracks.deleteFile(track)
                if (_editingGeneratedTrackId.value == track.id) {
                    _editingGeneratedTrackId.value = null
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e(TAG, "Не удалось удалить трек id=${track.id}", e)
            }
        }
    }

    /**
     * Part 3, задача 1: «Удалить из памяти» — удалить ТОЛЬКО скачанный
     * приложением файл трека библиотеки. Строка `tracks` и связи плейлистов
     * остаются (трек просто снова играет из сети); импортированные файлы
     * пользователя не затрагиваются. Без подтверждения и без диалога.
     */
    fun onDeleteDownloadedTrack(track: TrackEntity) {
        viewModelScope.launch {
            app.trackDownloads.deleteDownloadedTrack(track.uri, track.title)
        }
    }

    /** ♥: добавляет трек в «Избранное» или убирает его оттуда. Ряд не запускает музыку. */
    fun onFavoriteToggle(track: TrackEntity) {
        viewModelScope.launch(Dispatchers.IO) {
            playlists.toggleFavorite(
                PlaylistTrackInput(
                    trackUri = track.uri,
                    title = track.title,
                    artist = track.artist.takeIf { it.isNotBlank() }
                )
            )
        }
    }

    /** Долгое нажатие использовано: подсказка больше не показывается. */
    fun onLongPressHintUsed() {
        if (!_uiState.value.showLongPressHint) return
        viewModelScope.launch {
            preferences.setAlarmLongPressHintShown()
        }
    }

    /**
     * Диалог запроса разрешения на уведомления больше не показываем:
     * при отказе звук работает, а включить разрешение можно на экране «Надёжность».
     */
    fun onNotificationPermissionPromptHandled() {
        viewModelScope.launch {
            preferences.setNotificationPermissionPromptShown()
        }
    }

    /**
     * Приветственный диалог первого запуска закрыт любым способом (кнопка,
     * системный Back, тап вне диалога): сразу пишем флаг DataStore, поэтому
     * после поворота и перезапуска приложения диалог больше не показывается.
     */
    fun onWelcomeDialogDismissed() {
        if (_welcomeShown.value == true) return
        viewModelScope.launch {
            preferences.setWelcomeShown()
        }
    }

    /**
     * Правила первого запуска приняты кнопкой «Принять»: сразу пишем флаг
     * DataStore, поэтому после поворота и перезапуска окно больше не показывается.
     */
    fun onTermsAccepted() {
        if (_termsAccepted.value == true) return
        viewModelScope.launch {
            preferences.setTermsAccepted()
        }
    }

    /** Подсказка в фильтре «Скачанные» показана: больше никогда не показываем. */
    fun onDownloadedFilterHintShown() {
        if (_uiState.value.downloadedFilterHintShown == true) return
        viewModelScope.launch {
            preferences.setDownloadedFilterHintShown()
        }
    }

    fun onAddFiles(uris: List<Uri>) {
        if (uris.isEmpty()) return
        viewModelScope.launch(Dispatchers.IO) {
            _uiState.update { it.copy(isLoading = true) }
            try {
                val newTracks = mutableListOf<TrackEntity>()
                for (uri in uris) {
                    SafTrackImporter.persistReadAccess(app, uri)
                    newTracks.add(TrackEntity(uri = uri.toString(), title = ""))
                }
                val result = insertTracksAndCount(newTracks)
                _uiState.update { it.copy(lastImportResult = result) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "Не удалось импортировать выбранные файлы: ${e.message}", e)
            } finally {
                _uiState.update { it.copy(isLoading = false) }
            }
        }
    }

    fun onAddFolder(folderUri: Uri) {
        viewModelScope.launch(Dispatchers.IO) {
            _uiState.update { it.copy(isLoading = true) }
            try {
                // Persistable-доступ забираем ОДИН раз и проверяем, что он сохранён:
                // иначе после перезапуска автосканирование не сможет открыть папку.
                val permissionSaved = SafTrackImporter.takePersistablePermission(app, folderUri)
                val scannedTracks = SafTrackImporter.scanFolderRecursively(
                    app,
                    folderUri,
                    takePermission = false
                )
                val result = insertTracksAndCount(scannedTracks)
                if (permissionSaved) {
                    // Папка запоминается для автоматического дочитывания новых файлов
                    // на старте, при возврате в foreground и открытии библиотеки.
                    app.folderImport.rememberFolder(folderUri.toString())
                } else {
                    Log.w(
                        TAG,
                        "Папка не сохранена для автоимпорта: persistable-доступ не выдан"
                    )
                }
                app.folderImport.markScannedNow()
                _uiState.update { it.copy(lastImportResult = result) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "Не удалось импортировать папку: ${e.message}", e)
            } finally {
                _uiState.update { it.copy(isLoading = false) }
            }
        }
    }

    /**
     * Открытие экрана «Звуки»/библиотеки: дочитываем новые файлы из ранее
     * выбранной папки. Сканирование идёт в фоновом скоупе приложения и
     * схлопывается с вызовами на старте/возврате в foreground.
     */
    fun onLibraryScreenOpened() {
        app.folderImport.requestRescan("library_screen")
    }

    /**
     * ЕДИНАЯ точка импорта для обеих SAF-веток («Выбрать файлы» и «Выбрать папку
     * целиком») и автосканирования сохранённой папки: перед вставкой проверяет,
     * нет ли трека уже в БД или выше в этой же пачке, по каноническому ключу
     * `TrackIdentity` — document id, а не строке URI, поэтому tree-URI и
     * документ-URI одного файла дают один ключ.
     * Дубли по URI дополнительно игнорирует DAO (OnConflictStrategy.IGNORE),
     * -1 в возвращённых id означает пропуск.
     */
    private suspend fun insertTracksAndCount(tracks: List<TrackEntity>): ImportResult? {
        val result = trackInserter.insertNew(tracks) ?: return null
        return ImportResult(added = result.added, skipped = result.skipped)
    }

    fun consumeImportResult() {
        _uiState.update { it.copy(lastImportResult = null) }
    }

    override fun onCleared() {
        if (bindRequested) {
            try {
                app.unbindService(serviceConnection)
            } catch (e: Exception) {
                Log.w(TAG, "Не удалось отключиться от сервиса", e)
            }
            bindRequested = false
        }
        playbackService = null
        super.onCleared()
    }

    private companion object {
        const val TAG = "MusicViewModel"
    }
}
