package com.personal.vibratuner.ui.playlist

import android.app.Application
import android.util.Log
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.personal.vibratuner.VibraTunerApplication
import com.personal.vibratuner.audio.coordinator.PlaybackOrigin
import com.personal.vibratuner.data.download.PlaylistDownloadKeys
import com.personal.vibratuner.data.download.PlaylistDownloadState
import com.personal.vibratuner.data.local.db.PlaylistEntity
import com.personal.vibratuner.data.local.db.PlaylistTrackInput
import com.personal.vibratuner.data.local.db.TrackEntity
import com.personal.vibratuner.data.local.db.TrackSource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.ConcurrentHashMap

/**
 * Состояние экрана одного плейлиста (этап 2).
 *
 * Единый ViewModel на Activity: открываемый плейлист задаётся через [openPlaylist]
 * и сбрасывается в [closePlaylist], поэтому закрытые экраны не удерживают лишние
 * `ServiceConnection` и подписки Room. Воспроизведение запускается ЕДИНСТВЕННЫМ
 * существующим путём — [SoundPlaybackService.playQueue].
 */
@OptIn(ExperimentalCoroutinesApi::class)
class PlaylistViewModel(application: Application) : AndroidViewModel(application) {

    private val app = application as VibraTunerApplication
    private val playlists = app.playlistRepository
    private val trackDao = app.database.trackDao()

    private val selectedPlaylistId = MutableStateFlow<Long?>(null)
    @Volatile
    private var currentCatalogId: String? = null

    /** Библиотека для длительности и метаданных; порядок очереди задаёт сам плейлист. */
    private var libraryByUri: Map<String, TrackEntity> = emptyMap()

    /**
     * Длительности треков каталога из кеша манифеста (URL -> мс). Нужны, чтобы
     * строка плейлиста-копии каталога показывала длительность ДАЖЕ у ещё не
     * скачанного https-трека: в `tracks` его нет, а `duration` в манифесте есть.
     * Сеть НЕ трогается — только кеш; нет кеша/ошибка -> пустая карта.
     */
    private val catalogDurations = MutableStateFlow<Map<String, Long>>(emptyMap())

    /**
     * Длительности УЖЕ СКАЧАННЫХ файлов (URL -> мс, Stage 3) — источник для
     * треков каталога, скачанных только в составе плейлиста: самостоятельной
     * строки `tracks` у них нет, а `duration` в манифесте может отсутствовать.
     * Читается в фоне из самого файла, кешируется менеджером загрузок.
     */
    private val localDurations = MutableStateFlow<Map<String, Long>>(emptyMap())

    /**
     * Известные длительности https-треков: кеш манифеста + прочитанные из
     * скачанного файла (файл точнее — его значение перекрывает манифест).
     */
    private val knownDurations: Flow<Map<String, Long>> =
        combine(catalogDurations, localDurations) { catalog, local -> catalog + local }

    /**
     * Кеш последнего загруженного состояния по id плейлиста: при повторном
     * открытии или повороте экран сразу получает данные без пустого кадра.
     */
    private val cachedStates = ConcurrentHashMap<Long, PlaylistScreenState>()
    private val _state = MutableStateFlow(PlaylistScreenState())
    val state: StateFlow<PlaylistScreenState> = _state.asStateFlow()
    private var liveStateJob: Job? = null
    private var loadedGeneration = MutableStateFlow(0L)

    /** Очередь плейлиста — через существующий сервис (второго пути нет). */
    private val queuePlayer = PlaylistQueuePlayer(app, TAG)

    /**
     * Состояние РУЧНОЙ загрузки этого плейлиста: проверяет и ключ библиотеки, и
     * ключ каталога (если загрузку начали на экране «От автора» до добавления копии).
     */
    val downloadState: StateFlow<PlaylistDownloadState?> = combine(
        selectedPlaylistId,
        playlists.playlistsWithCounts(),
        app.trackDownloads.states
    ) { playlistId, summaries, states ->
        if (playlistId == null) return@combine null
        val libraryState = states[PlaylistDownloadKeys.libraryPlaylist(playlistId)]
        val catalogId = summaries.firstOrNull { it.id == playlistId }?.catalogId
        val catalogState = catalogId?.let { states[PlaylistDownloadKeys.catalogPlaylist(it)] }
        when {
            libraryState?.isRunning == true -> libraryState
            catalogState?.isRunning == true -> catalogState
            else -> libraryState ?: catalogState
        }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000L), null)

    init {
        queuePlayer.bind()
        resolveDownloadedDurations()
    }

    /**
     * Подготавливает данные плейлиста ДО смены экрана: дожидается первого
     * свежего снимка из SQLite и прогревает кеш скачанных файлов (в пределах
     * короткого таймаута), чтобы первый кадр экрана был сразу полным без моргания.
     */
    suspend fun preparePlaylist(playlistId: Long) {
        val generationBefore = loadedGeneration.value
        openPlaylist(playlistId)
        withTimeoutOrNull(PREPARE_TIMEOUT_MS) {
            loadedGeneration.first { it > generationBefore && _state.value.playlistId == playlistId }
            val downloadable = _state.value.tracks
                .map { it.trackUri }
                .filter(PlaylistDownloadKeys::isDownloadable)
            if (downloadable.isNotEmpty()) {
                app.trackDownloads.downloadedUris(downloadable)
            }
        }
    }

    /** Открыть экран плейлиста: переключает подписки на [playlistId]. */
    fun openPlaylist(playlistId: Long) {
        val alreadyObserving = selectedPlaylistId.value == playlistId && liveStateJob?.isActive == true
        if (!alreadyObserving) {
            selectedPlaylistId.value = playlistId
            val cached = cachedStates[playlistId]
            _state.value = cached ?: PlaylistScreenState(playlistId = playlistId, isLoading = true)
            liveStateJob?.cancel()
            liveStateJob = viewModelScope.launch {
                combine(
                    playlists.playlistsWithCounts(),
                    playlists.observePlaylistTracks(playlistId),
                    playlists.favoriteUris(),
                    trackDao.getAllTracksFlow()
                        .map { rows -> rows.associateBy { it.uri } }
                        .flowOn(Dispatchers.Default),
                    knownDurations
                ) { summaries, tracks, favoriteUris, library, durationsByUri ->
                    libraryByUri = library
                    val summary = summaries.firstOrNull { it.id == playlistId }
                    currentCatalogId = summary?.catalogId
                    PlaylistScreenState(
                        playlistId = playlistId,
                        title = summary?.name?.takeIf { it.isNotBlank() },
                        isSystem = summary?.isSystem == true ||
                            playlistId == PlaylistEntity.FAVORITES_PLAYLIST_ID,
                        readOnly = false,
                        isLoading = false,
                        isMissing = summary == null,
                        tracks = tracks.map { track ->
                            val libraryTrack = libraryByUri[track.trackUri]
                            PlaylistTrackUi(
                                trackUri = track.trackUri,
                                title = track.title,
                                artist = track.artist,
                                isFavorite = track.trackUri in favoriteUris,
                                // Длительность у локального плейлиста: сначала библиотека по
                                // тому же URI (импортированный трек), затем известные
                                // метаданные https-трека (манифест каталога, а для уже
                                // скачанного — длительность самого файла). 0 — неизвестна.
                                durationMs = libraryTrack?.durationMs
                                    ?.takeIf { it > 0L }
                                    ?: durationsByUri[track.trackUri]
                                    ?: 0L,
                                createdAtMs = if (libraryTrack?.source == TrackSource.GENERATED.value) {
                                    libraryTrack.dateAdded
                                } else {
                                    0L
                                }
                            )
                        }
                    )
                }.collect { next ->
                    if (!next.isMissing) {
                        cachedStates[playlistId] = next
                    } else {
                        cachedStates.remove(playlistId)
                    }
                    _state.value = next
                    loadedGeneration.update { it + 1L }
                }
            }
        }
        if (catalogDurations.value.isEmpty()) {
            loadCatalogDurations()
        }
    }

    /** Закрыть экран плейлиста: останавливает подписки на треки. */
    fun closePlaylist(playlistId: Long) {
        if (selectedPlaylistId.value == playlistId) {
            liveStateJob?.cancel()
            liveStateJob = null
            selectedPlaylistId.value = null
            currentCatalogId = null
            libraryByUri = emptyMap()
        }
    }

    /**
     * Читает длительности каталога из кеша манифеста в фоне. Это существующие
     * метаданные (`AuthorTrack.durationMs`), схема Room не меняется. Любая
     * ошибка даёт пустую карту: строки без длительности просто не покажут её.
     */
    private fun loadCatalogDurations() {
        viewModelScope.launch(Dispatchers.Default) {
            try {
                val cached = app.authorManifest.loadCached().orEmpty()
                catalogDurations.value = cached
                    .flatMap { it.tracks }
                    .mapNotNull { track ->
                        track.durationMs.takeIf { it > 0L }?.let { track.url to it }
                    }
                    .toMap()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "Не удалось прочитать длительности каталога из кеша: ${e.message}")
            }
        }
    }

    /**
     * Stage 3: дочитывает в фоне длительности уже скачанных файлов плейлиста.
     * Не блокирует UI; результат приходит отдельным состоянием и пересобирает
     * [state]. Перечитывается и после изменения набора файлов
     * ([com.personal.vibratuner.data.download.TrackDownloadManager.fileGeneration]),
     * поэтому скачанный на этом же экране трек сразу получает длительность.
     * Файла нет/ошибка — значение просто не добавляется, повторов нет.
     */
    private fun resolveDownloadedDurations() {
        viewModelScope.launch(Dispatchers.Default) {
            try {
                selectedPlaylistId.flatMapLatest { playlistId ->
                    if (playlistId == null) {
                        emptyFlow()
                    } else {
                        combine(
                            playlists.observePlaylistTracks(playlistId),
                            app.trackDownloads.fileGeneration
                        ) { tracks, _ -> tracks }
                    }
                }.collect { tracks ->
                    val missing = tracks
                        .map { it.trackUri }
                        .filter { PlaylistDownloadKeys.isDownloadable(it) }
                        .filter { localDurations.value[it] == null }
                    if (missing.isEmpty()) return@collect
                    val resolved = app.trackDownloads.resolveLocalDurations(missing)
                    if (resolved.isEmpty()) return@collect
                    localDurations.update { it + resolved }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "Длительности скачанных треков не прочитаны: ${e.message}")
            }
        }
    }

    /**
     * «Скачать»: догружает только отсутствующие треки (уже скачанные менеджер
     * пропускает по наличию файла). Загрузка живёт в IO-скоупе менеджера,
     * поэтому закрытие экрана её не прерывает.
     */
    fun downloadPlaylist() {
        val playlistId = selectedPlaylistId.value ?: return
        val uris = state.value.tracks.map { it.trackUri }
        if (uris.isEmpty()) {
            Log.i(TAG, "Плейлист id=$playlistId пуст: скачивать нечего")
            return
        }
        // Вызов не блокирует главный поток: сама загрузка живёт в IO-скоупе
        // менеджера. Порядок «Скачать» -> «Отменить» сохраняется, потому что
        // обе команды попадают в очередь главного диспетчера по порядку.
        viewModelScope.launch {
            try {
                app.trackDownloads.startPlaylistDownload(
                    PlaylistDownloadKeys.libraryPlaylist(playlistId),
                    uris
                )
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "Не удалось начать скачивание плейлиста id=$playlistId: ${e.message}")
            }
        }
    }

    /**
     * «Отменить загрузку»: задание останавливается, недописанный файл текущего
     * трека удаляется менеджером, уже скачанные треки остаются. Отмена не
     * отменяется вместе с ViewModel — иначе прогресс мог бы «зависнуть».
     */
    fun cancelDownload() {
        val playlistId = selectedPlaylistId.value ?: return
        val catalogId = currentCatalogId
        viewModelScope.launch {
            // Отмена не должна отменяться вместе с ViewModel: иначе задание
            // могло бы продолжить запись, а прогресс остался бы в UI.
            withContext(NonCancellable) {
                try {
                    cancelDownloadKeys(playlistId, catalogId)
                    Log.i(TAG, "Скачивание плейлиста id=$playlistId отменено")
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Log.w(
                        TAG,
                        "Не удалось отменить скачивание плейлиста id=$playlistId: ${e.message}"
                    )
                }
            }
        }
    }

    private suspend fun cancelDownloadKeys(playlistId: Long, knownCatalogId: String?) {
        app.trackDownloads.cancelPlaylist(PlaylistDownloadKeys.libraryPlaylist(playlistId))
        val catalogId = knownCatalogId ?: playlists.getPlaylistOnce(playlistId)?.catalogId
        if (catalogId != null) {
            app.trackDownloads.cancelPlaylist(PlaylistDownloadKeys.catalogPlaylist(catalogId))
        }
    }

    /** Тап по строке: весь плейлист в сохранённом порядке, начиная с выбранного трека. */
    fun onTrackClick(track: PlaylistTrackUi) {
        startPlayback(startUri = track.trackUri)
    }

    /**
     * Stage 2: «Скачать» ОДИН трек из плейлиста каталога (в том числе копии в
     * «Моей коллекции»). Тот же менеджер и то же хранилище, что у загрузки
     * плейлиста: файл адресуется по URL и не дублируется, плейлист в
     * «Мою коллекцию» не добавляется, загрузка плейлиста не запускается.
     * После успеха менеджер сохраняет самостоятельную строку библиотеки.
     */
    fun downloadTrack(track: PlaylistTrackUi) {
        app.trackDownloads.downloadTrack(track.toDownloadableTrack())
    }

    /**
     * Part 3, задача 1: «Удалить из памяти» ОДНОГО трека. Удаляется только
     * скачанный приложением файл; трек остаётся в плейлисте и библиотеке, его
     * признак «скачан» становится false (состояние выводится из файла, схемы
     * Room это не касается). Живой сервис сам остановит трек, если он играет —
     * второго пути воспроизведения нет.
     */
    fun deleteDownloadedTrack(track: PlaylistTrackUi) {
        viewModelScope.launch {
            app.trackDownloads.deleteDownloadedTrack(track.trackUri, track.title)
        }
    }

    /**
     * Part 3, задача 2: «Удалить из памяти» для ВСЕГО плейлиста. Удаляются
     * только скачанные приложением файлы (https); импортированные файлы
     * пользователя не трогаются, связи и треки плейлиста остаются, кнопка
     * возвращается в «Скачать» после обновления `fileGeneration` менеджера.
     */
    fun deleteDownloadedPlaylist() {
        val playlistId = selectedPlaylistId.value ?: return
        val catalogId = currentCatalogId
        val uris = state.value.tracks.map { it.trackUri }
        if (!PlaylistDownloadKeys.hasDownloadableTracks(uris)) return
        viewModelScope.launch {
            withContext(NonCancellable) {
                try {
                    // Незавершённая загрузка не должна вернуть удалённый файл
                    // (у копии каталога отменяем оба ключа: библиотеки и каталога).
                    cancelDownloadKeys(playlistId, catalogId)
                    app.trackDownloads.deleteDownloadedTracks(uris)
                    Log.i(
                        TAG,
                        "Скачанные файлы плейлиста id=$playlistId удалены: проверено ${uris.size}"
                    )
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Log.w(
                        TAG,
                        "Не удалось удалить скачанные файлы плейлиста id=$playlistId: ${e.message}"
                    )
                }
            }
        }
    }

    /**
     * Переименование плейлиста. Меняется ТОЛЬКО `playlists.name`: `catalogId`,
     * треки, `alarms.playlistId` и скачанные файлы привязаны к стабильному id
     * плейлиста и остаются прежними. Валидацию (trim, непустое, <= 50 символов)
     * повторяет репозиторий; системный плейлист он не даст переименовать.
     */
    fun renamePlaylist(name: String) {
        val playlistId = selectedPlaylistId.value ?: return
        viewModelScope.launch(Dispatchers.IO) {
            if (!playlists.renamePlaylist(playlistId, name)) {
                Log.w(TAG, "Плейлист id=$playlistId не переименован")
            }
        }
    }

    /** ♥ в строке: «Любимое» наполняется и очищается этой же кнопкой. */
    fun onFavoriteToggle(track: PlaylistTrackUi) {
        viewModelScope.launch(Dispatchers.IO) {
            playlists.toggleFavorite(
                PlaylistTrackInput(
                    trackUri = track.trackUri,
                    title = track.title,
                    artist = track.artist?.takeIf { it.isNotBlank() }
                )
            )
        }
    }

    /**
     * «Удалить из плейлиста»: убирается ТОЛЬКО связь, без подтверждения и без
     * файлов на диске (для «Любимого» это та же связь, что снимает ♥).
     * Если удаляется активный трек, воспроизведение не трогаем: очередь сервиса —
     * снимок, поэтому паузы/зависания не возникает; случай пишется в лог.
     */
    fun onRemoveTrack(track: PlaylistTrackUi, activeTrackUri: String? = null) {
        val playlistId = selectedPlaylistId.value ?: return
        if (activeTrackUri != null && activeTrackUri == track.trackUri) {
            Log.i(
                TAG,
                "Удаляется активный трек из плейлиста id=$playlistId: " +
                    "очередь сервиса — снимок, воспроизведение не прерывается"
            )
        }
        viewModelScope.launch(Dispatchers.IO) {
            if (!playlists.removeTrackFromPlaylist(playlistId, track.trackUri)) {
                Log.w(TAG, "Трек для удаления не найден в плейлисте id=$playlistId")
            }
        }
    }

    /**
     * Упорядоченный список треков для координатора. Треки плейлиста — снимки:
     * если трека уже нет в библиотеке, он всё равно пробуется по сохранённому URI
     * (файл мог остаться доступным); недоступный файл пропустит сам сервис с логом.
     */
    private fun buildPlayableQueue(): List<TrackEntity> {
        return state.value.tracks.mapIndexed { index, track ->
            libraryByUri[track.trackUri] ?: TrackEntity(
                // Отрицательные id — синтетические строки плейлиста, в БД их нет;
                // так они никогда не совпадут с id библиотеки в UI других экранов.
                id = -1L - index,
                uri = track.trackUri,
                title = track.title,
                artist = track.artist.orEmpty(),
                // Длительность из UI-снимка (библиотека или кеш манифеста):
                // мини-плеер и MediaMetadata получают её сразу, без ожидания плеера.
                durationMs = track.durationMs
            )
        }
    }

    private fun startPlayback(startUri: String) {
        val playlistId = selectedPlaylistId.value ?: return
        val queue = buildPlayableQueue()
        if (queue.isEmpty()) {
            Log.i(TAG, "Плейлист id=$playlistId пуст: воспроизведение не запущено")
            return
        }
        val startIndex = queue.indexOfFirst { it.uri == startUri }.coerceAtLeast(0)
        Log.i(
            TAG,
            "Запуск плейлиста id=$playlistId: треков ${queue.size}, индекс старта $startIndex"
        )
        queuePlayer.playQueue(queue, startIndex, PlaybackOrigin.LocalPlaylist(playlistId))
    }

    override fun onCleared() {
        queuePlayer.unbind()
        super.onCleared()
    }

    private companion object {
        const val TAG = "PlaylistViewModel"
        const val PREPARE_TIMEOUT_MS = 150L
    }
}
