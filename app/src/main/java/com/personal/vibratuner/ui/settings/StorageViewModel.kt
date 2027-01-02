package com.personal.vibratuner.ui.settings

import android.app.Application
import android.net.Uri
import android.util.Log
import androidx.compose.runtime.Immutable
import androidx.core.net.toUri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.personal.vibratuner.R
import com.personal.vibratuner.VibraTunerApplication
import com.personal.vibratuner.core.platform.PlatformCompat
import com.personal.vibratuner.data.download.MediaStoreDownloadStore
import com.personal.vibratuner.data.download.PlaylistDownloadKeys
import com.personal.vibratuner.data.download.TrackDownloadManager
import com.personal.vibratuner.data.download.TrackDownloadStore
import com.personal.vibratuner.data.local.db.PlaylistEntity
import com.personal.vibratuner.data.local.db.TrackEntity
import com.personal.vibratuner.data.local.db.TrackSource
import com.personal.vibratuner.data.youtube.PLUGIN_PACKAGE
import com.personal.vibratuner.data.youtube.PluginStatus
import com.personal.vibratuner.service.SoundPlaybackService
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

@Immutable
data class StoragePlaylistItem(
    val key: String,
    val title: String,
    val downloadedTrackCount: Int,
    val sizeBytes: Long,
    val trackUris: List<String>
)

@Immutable
data class StorageTrackItem(
    val id: Long,
    val title: String,
    val uri: String,
    val sizeBytes: Long
)

@Immutable
data class StorageYouTubeItem(
    val track: TrackEntity,
    val title: String,
    val uri: String,
    val sizeBytes: Long
)

internal data class StorageOrphanFile(
    val sizeBytes: Long,
    val publicUri: Uri? = null,
    val privateFile: File? = null
)

@Immutable
data class StorageUiState(
    val isLoading: Boolean = true,
    val isBusy: Boolean = false,
    val pluginInstalled: Boolean = false,
    val pluginSizeBytes: Long? = null,
    val playlists: List<StoragePlaylistItem> = emptyList(),
    val playlistsUniqueBytes: Long = 0L,
    val standaloneTracks: List<StorageTrackItem> = emptyList(),
    val otherCatalogFilesCount: Int = 0,
    val otherCatalogBytes: Long = 0L,
    val catalogUniqueBytes: Long = 0L,
    val youtubeTracks: List<StorageYouTubeItem> = emptyList(),
    val otherYouTubeFilesCount: Int = 0,
    val otherYouTubeBytes: Long = 0L,
    val youtubeUniqueBytes: Long = 0L,
    val cacheBytes: Long = 0L,
    val totalBytes: Long = 0L
)

data class StorageMessageEvent(
    val eventId: Long,
    val messageRes: Int
)

/**
 * Чистый подсчёт общего объёма с дедупликацией общих файлов (например, когда
 * один трек каталога входит в несколько плейлистов или скачан отдельно).
 */
internal fun computeStorageTotalBytes(
    pluginSizeBytes: Long?,
    catalogFileBytesByKey: Map<String, Long>,
    youtubeFileBytesByKey: Map<String, Long>,
    cacheBytes: Long
): Long {
    val plugin = (pluginSizeBytes ?: 0L).coerceAtLeast(0L)
    val catalog = catalogFileBytesByKey.values.sumOf { it.coerceAtLeast(0L) }
    val youtube = youtubeFileBytesByKey.values.sumOf { it.coerceAtLeast(0L) }
    return plugin + catalog + youtube + cacheBytes.coerceAtLeast(0L)
}

class StorageViewModel(application: Application) : AndroidViewModel(application) {

    private val app = application as VibraTunerApplication
    private val youtubeStore by lazy {
        PlatformCompat.downloadsCollection()?.let { collection ->
            MediaStoreDownloadStore(app, collection, MediaStoreDownloadStore.YOUTUBE_PATH)
        }
    }

    private val _state = MutableStateFlow(StorageUiState())
    val state: StateFlow<StorageUiState> = _state.asStateFlow()

    private val _messageEvent = MutableStateFlow<StorageMessageEvent?>(null)
    val messageEvent: StateFlow<StorageMessageEvent?> = _messageEvent.asStateFlow()

    private var otherCatalogEntries: List<TrackDownloadManager.StoredFileEntry> = emptyList()
    private var otherYouTubeEntries: List<StorageOrphanFile> = emptyList()
    private var messageCounter = 0L
    private var hasLoadedOnce = false
    private var refreshJob: Job? = null

    fun consumeMessage() {
        _messageEvent.value = null
    }

    /** Прогрев при открытии «Настроек»: если снимок ещё не готов, считаем заранее в фоне. */
    fun refreshIfNeeded() {
        if (!hasLoadedOnce && refreshJob?.isActive != true) {
            refresh()
        }
    }

    /**
     * Дожидается первого снимка (в пределах короткого таймаута), чтобы экран
     * «Память» открылся сразу с данными без вспышки индикатора загрузки.
     */
    suspend fun prepareForDisplay() {
        if (hasLoadedOnce) {
            refresh()
            return
        }
        refreshIfNeeded()
        withTimeoutOrNull(PREPARE_TIMEOUT_MS) {
            _state.first { !it.isLoading }
        }
    }

    fun refresh() {
        if (refreshJob?.isActive == true) return
        refreshJob = viewModelScope.launch {
            if (!hasLoadedOnce) {
                _state.update { it.copy(isLoading = true) }
            }
            val loaded = withContext(Dispatchers.IO) { loadSnapshot() }
            otherCatalogEntries = loaded.otherCatalogEntries
            otherYouTubeEntries = loaded.otherYouTubeEntries
            hasLoadedOnce = true
            _state.value = loaded.uiState
        }
    }

    fun deletePlaylistDownloads(item: StoragePlaylistItem) {
        runAction(R.string.storage_deleted_snackbar) {
            app.trackDownloads.deleteDownloadedTracks(item.trackUris)
        }
    }

    fun deleteAllPlaylistsDownloads() {
        val uris = _state.value.playlists.flatMap { it.trackUris }.distinct()
        if (uris.isEmpty()) return
        runAction(R.string.storage_deleted_snackbar) {
            app.trackDownloads.deleteDownloadedTracks(uris)
        }
    }

    fun deleteStandaloneTrackDownload(item: StorageTrackItem) {
        runAction(R.string.storage_deleted_snackbar) {
            app.trackDownloads.deleteDownloadedTracks(listOf(item.uri))
        }
    }

    fun deleteOtherCatalogFiles() {
        val entries = otherCatalogEntries
        if (entries.isEmpty()) return
        runAction(R.string.storage_deleted_snackbar) {
            app.trackDownloads.deleteStoredFiles(entries)
        }
    }

    fun deleteAllStandaloneAndOtherTracks() {
        val uris = _state.value.standaloneTracks.map { it.uri }
        val orphans = otherCatalogEntries
        if (uris.isEmpty() && orphans.isEmpty()) return
        runAction(R.string.storage_deleted_snackbar) {
            if (uris.isNotEmpty()) app.trackDownloads.deleteDownloadedTracks(uris)
            if (orphans.isNotEmpty()) app.trackDownloads.deleteStoredFiles(orphans)
        }
    }

    fun deleteYouTubeTrack(item: StorageYouTubeItem) {
        runAction(R.string.storage_deleted_snackbar) {
            deleteYouTubeTracksInternal(listOf(item), emptyList())
        }
    }

    fun deleteOtherYouTubeFiles() {
        val orphans = otherYouTubeEntries
        if (orphans.isEmpty()) return
        runAction(R.string.storage_deleted_snackbar) {
            deleteYouTubeTracksInternal(emptyList(), orphans)
        }
    }

    fun deleteAllYouTube() {
        val tracks = _state.value.youtubeTracks
        val orphans = otherYouTubeEntries
        if (tracks.isEmpty() && orphans.isEmpty()) return
        runAction(R.string.storage_deleted_snackbar) {
            deleteYouTubeTracksInternal(tracks, orphans)
        }
    }

    fun clearCache() {
        runAction(R.string.storage_cache_cleared_snackbar) {
            withContext(NonCancellable + Dispatchers.IO) {
                app.playlistIcons.clear()
                app.cacheDir.listFiles()?.forEach { child ->
                    runCatching { child.deleteRecursively() }
                        .onFailure { Log.w(TAG, "Не удалось удалить кеш ${child.name}: ${it.message}") }
                }
            }
        }
    }

    private fun runAction(successMessageRes: Int, block: suspend () -> Unit) {
        if (_state.value.isBusy) return
        viewModelScope.launch {
            _state.update { it.copy(isBusy = true) }
            try {
                block()
                val loaded = withContext(Dispatchers.IO) { loadSnapshot() }
                otherCatalogEntries = loaded.otherCatalogEntries
                otherYouTubeEntries = loaded.otherYouTubeEntries
                _state.value = loaded.uiState
                _messageEvent.value = StorageMessageEvent(++messageCounter, successMessageRes)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "Ошибка очистки памяти: ${e.message}")
                _state.update { it.copy(isBusy = false) }
            }
        }
    }

    private suspend fun deleteYouTubeTracksInternal(
        items: List<StorageYouTubeItem>,
        orphans: List<StorageOrphanFile>
    ) = withContext(NonCancellable + Dispatchers.IO) {
        val urisToStop = items.mapTo(mutableSetOf()) { it.uri }
        if (urisToStop.isNotEmpty()) {
            SoundPlaybackService.notifyDownloadedFilesDeleted(urisToStop)
        }
        val dao = app.database.trackDao()
        items.forEach { item ->
            runCatching { deleteUriOrFile(item.uri) }
                .onFailure { Log.w(TAG, "Не удалось удалить файл YouTube ${item.title}: ${it.message}") }
            runCatching { dao.deleteTrack(item.track) }
                .onFailure { Log.w(TAG, "Не удалось удалить запись YouTube ${item.title}: ${it.message}") }
        }
        orphans.forEach { orphan ->
            runCatching {
                orphan.publicUri?.let { uri ->
                    if (youtubeStore?.deleteByUri(uri) != true) {
                        app.contentResolver.delete(uri, null, null)
                    }
                }
                orphan.privateFile?.let { file -> if (file.exists()) file.delete() }
            }.onFailure { Log.w(TAG, "Не удалось удалить прочий файл YouTube: ${it.message}") }
        }
    }

    private fun deleteUriOrFile(uriString: String) {
        val uri = uriString.toUri()
        if (uri.scheme == "file") {
            uri.path?.let { path ->
                val file = File(path)
                val parent = file.parentFile
                if (file.exists()) file.delete()
                if (parent != null && parent.isDirectory && parent.listFiles().isNullOrEmpty() &&
                    parent.parentFile?.name == "youtube"
                ) {
                    parent.delete()
                }
            }
        } else {
            if (youtubeStore?.deleteByUri(uri) != true) {
                app.contentResolver.delete(uri, null, null)
            }
        }
    }

    private data class LoadedStorage(
        val uiState: StorageUiState,
        val otherCatalogEntries: List<TrackDownloadManager.StoredFileEntry>,
        val otherYouTubeEntries: List<StorageOrphanFile>
    )

    private suspend fun loadSnapshot(): LoadedStorage {
        app.youtubePlugin.refresh()
        val pluginInstalled = app.youtubePlugin.state.value != PluginStatus.MISSING
        val pluginSizeBytes = if (pluginInstalled) {
            PlatformCompat.packageInstalledSizeBytes(app, PLUGIN_PACKAGE)
        } else {
            null
        }

        val allStoredCatalog = app.trackDownloads.listStoredFiles()
        // Устаревшие YouTube-файлы из Download/VibraTuner/ (префикс yt_) относим к YouTube, а не к каталогу.
        val legacyYouTubeInRoot = ArrayList<TrackDownloadManager.StoredFileEntry>()
        val catalogFiles = ArrayList<TrackDownloadManager.StoredFileEntry>()
        allStoredCatalog.forEach { entry ->
            if (entry.displayName.startsWith("yt_")) {
                legacyYouTubeInRoot += entry
            } else {
                catalogFiles += entry
            }
        }

        val catalogBytesByKey = LinkedHashMap<String, Long>()
        catalogFiles.forEach { entry ->
            catalogBytesByKey[entry.uniqueKey()] = entry.sizeBytes.coerceAtLeast(0L)
        }

        fun matchingCatalogEntries(url: String): List<TrackDownloadManager.StoredFileEntry> {
            val expected = TrackDownloadStore.fileNameFor(url) ?: return emptyList()
            return catalogFiles.filter { TrackDownloadStore.isSameFileName(it.displayName, expected) }
        }

        val matchedCatalogKeys = HashSet<String>()
        val playlistMatchedKeys = HashSet<String>()
        val playlistItems = ArrayList<StoragePlaylistItem>()

        // 1. Локальные несистемные плейлисты
        val summaries = app.playlistRepository.playlistsWithCounts().first()
        val addedCatalogIds = summaries.mapNotNull { it.catalogId }.toSet()
        summaries
            .filter { !it.isSystem && it.id != PlaylistEntity.FAVORITES_PLAYLIST_ID && it.id != PlaylistEntity.GENERATED_PLAYLIST_ID }
            .forEach { summary ->
                val tracks = app.playlistRepository.getTracksOnce(summary.id)
                val downloadableUris = tracks
                    .map { it.trackUri }
                    .filter(PlaylistDownloadKeys::isDownloadable)
                    .distinct()
                if (downloadableUris.isEmpty()) return@forEach
                val uniqueForPlaylist = LinkedHashMap<String, Long>()
                var downloadedTracks = 0
                downloadableUris.forEach { url ->
                    val matches = matchingCatalogEntries(url)
                    if (matches.isNotEmpty()) {
                        downloadedTracks++
                        matches.forEach { entry ->
                            val key = entry.uniqueKey()
                            uniqueForPlaylist[key] = entry.sizeBytes
                            matchedCatalogKeys += key
                            playlistMatchedKeys += key
                        }
                    }
                }
                if (downloadedTracks > 0) {
                    playlistItems += StoragePlaylistItem(
                        key = "local_${summary.id}",
                        title = summary.name,
                        downloadedTrackCount = downloadedTracks,
                        sizeBytes = uniqueForPlaylist.values.sum(),
                        trackUris = downloadableUris
                    )
                }
            }

        // 2. Плейлисты из кеша каталога, если их скачали ранее без добавления «к себе»
        app.authorManifest.loadCached().orEmpty()
            .filter { it.id !in addedCatalogIds }
            .forEach { manifestPlaylist ->
                val urls = manifestPlaylist.tracks
                    .map { it.url }
                    .filter(PlaylistDownloadKeys::isDownloadable)
                    .distinct()
                if (urls.isEmpty()) return@forEach
                val uniqueForPlaylist = LinkedHashMap<String, Long>()
                var downloadedTracks = 0
                urls.forEach { url ->
                    val matches = matchingCatalogEntries(url)
                    if (matches.isNotEmpty()) {
                        downloadedTracks++
                        matches.forEach { entry ->
                            val key = entry.uniqueKey()
                            uniqueForPlaylist[key] = entry.sizeBytes
                            matchedCatalogKeys += key
                            playlistMatchedKeys += key
                        }
                    }
                }
                if (downloadedTracks > 0) {
                    playlistItems += StoragePlaylistItem(
                        key = "catalog_${manifestPlaylist.id}",
                        title = manifestPlaylist.name,
                        downloadedTrackCount = downloadedTracks,
                        sizeBytes = uniqueForPlaylist.values.sum(),
                        trackUris = urls
                    )
                }
            }
        playlistItems.sortByDescending { it.sizeBytes }

        // 3. Самостоятельные скачанные треки каталога
        val allTracks = app.database.trackDao().getAllTracks()
        val standaloneItems = ArrayList<StorageTrackItem>()
        allTracks
            .filter { TrackSource.fromValue(it.source) == TrackSource.DOWNLOADED }
            .forEach { track ->
                val matches = matchingCatalogEntries(track.uri)
                if (matches.isNotEmpty()) {
                    val unique = LinkedHashMap<String, Long>()
                    matches.forEach { entry ->
                        val key = entry.uniqueKey()
                        unique[key] = entry.sizeBytes
                        matchedCatalogKeys += key
                    }
                    standaloneItems += StorageTrackItem(
                        id = track.id,
                        title = track.title,
                        uri = track.uri,
                        sizeBytes = unique.values.sum()
                    )
                }
            }
        standaloneItems.sortByDescending { it.sizeBytes }

        val otherCatalog = catalogFiles.filter { it.uniqueKey() !in matchedCatalogKeys }
        val otherCatalogBytes = otherCatalog.sumOf { it.sizeBytes.coerceAtLeast(0L) }
        val playlistsUniqueBytes = playlistMatchedKeys.sumOf { catalogBytesByKey[it] ?: 0L }
        val catalogUniqueBytes = catalogBytesByKey.values.sum()

        // 4. Треки с YouTube и файлы в папке YouTube
        val youtubeBytesByKey = LinkedHashMap<String, Long>()
        val publicYouTubeByUri = LinkedHashMap<String, MediaStoreDownloadStore.PublishedFile>()
        youtubeStore?.listPublishedFiles()?.forEach { file ->
            val key = file.uri.toString()
            publicYouTubeByUri[key] = file
            youtubeBytesByKey[key] = file.sizeBytes.coerceAtLeast(0L)
        }
        val legacyYouTubeByUri = LinkedHashMap<String, TrackDownloadManager.StoredFileEntry>()
        legacyYouTubeInRoot.forEach { entry ->
            val key = entry.publicUri?.toString() ?: entry.privateFile?.let { Uri.fromFile(it).toString() } ?: return@forEach
            legacyYouTubeByUri[key] = entry
            youtubeBytesByKey[key] = entry.sizeBytes.coerceAtLeast(0L)
        }
        val privateYouTubeByUri = LinkedHashMap<String, File>()
        val youtubeDir = File(app.filesDir, "youtube")
        if (youtubeDir.isDirectory) {
            youtubeDir.walkTopDown().forEach { file ->
                if (file.isFile && file.extension != "part" && file.length() > 0L) {
                    val key = Uri.fromFile(file).toString()
                    privateYouTubeByUri[key] = file
                    youtubeBytesByKey[key] = file.length()
                }
            }
        }

        val matchedYouTubeKeys = HashSet<String>()
        val youtubeItems = ArrayList<StorageYouTubeItem>()
        allTracks
            .filter { TrackSource.fromValue(it.source) == TrackSource.YOUTUBE }
            .forEach { track ->
                val knownSize = youtubeBytesByKey[track.uri]
                val size = knownSize ?: measureUriSizeBytes(track.uri)
                if (knownSize != null) {
                    matchedYouTubeKeys += track.uri
                } else if (size > 0L) {
                    youtubeBytesByKey[track.uri] = size
                    matchedYouTubeKeys += track.uri
                }
                if (size > 0L) {
                    youtubeItems += StorageYouTubeItem(
                        track = track,
                        title = track.title,
                        uri = track.uri,
                        sizeBytes = size
                    )
                }
            }
        youtubeItems.sortByDescending { it.sizeBytes }

        val otherYouTube = ArrayList<StorageOrphanFile>()
        publicYouTubeByUri.forEach { (key, file) ->
            if (key !in matchedYouTubeKeys) {
                otherYouTube += StorageOrphanFile(sizeBytes = file.sizeBytes, publicUri = file.uri)
            }
        }
        legacyYouTubeByUri.forEach { (key, entry) ->
            if (key !in matchedYouTubeKeys) {
                otherYouTube += StorageOrphanFile(
                    sizeBytes = entry.sizeBytes,
                    publicUri = entry.publicUri,
                    privateFile = entry.privateFile
                )
            }
        }
        privateYouTubeByUri.forEach { (key, file) ->
            if (key !in matchedYouTubeKeys) {
                otherYouTube += StorageOrphanFile(sizeBytes = file.length(), privateFile = file)
            }
        }
        val otherYouTubeBytes = otherYouTube.sumOf { it.sizeBytes.coerceAtLeast(0L) }
        val youtubeUniqueBytes = youtubeBytesByKey.values.sum()

        // 5. Кеш приложения
        val cacheBytes = directorySizeBytes(app.cacheDir)

        val totalBytes = computeStorageTotalBytes(
            pluginSizeBytes = pluginSizeBytes,
            catalogFileBytesByKey = catalogBytesByKey,
            youtubeFileBytesByKey = youtubeBytesByKey,
            cacheBytes = cacheBytes
        )

        return LoadedStorage(
            uiState = StorageUiState(
                isLoading = false,
                isBusy = false,
                pluginInstalled = pluginInstalled,
                pluginSizeBytes = pluginSizeBytes,
                playlists = playlistItems,
                playlistsUniqueBytes = playlistsUniqueBytes,
                standaloneTracks = standaloneItems,
                otherCatalogFilesCount = otherCatalog.size,
                otherCatalogBytes = otherCatalogBytes,
                catalogUniqueBytes = catalogUniqueBytes,
                youtubeTracks = youtubeItems,
                otherYouTubeFilesCount = otherYouTube.size,
                otherYouTubeBytes = otherYouTubeBytes,
                youtubeUniqueBytes = youtubeUniqueBytes,
                cacheBytes = cacheBytes,
                totalBytes = totalBytes
            ),
            otherCatalogEntries = otherCatalog,
            otherYouTubeEntries = otherYouTube
        )
    }

    private fun measureUriSizeBytes(uriString: String): Long = try {
        val uri = uriString.toUri()
        if (uri.scheme == "file") {
            uri.path?.let { File(it).takeIf(File::isFile)?.length() } ?: 0L
        } else {
            app.contentResolver.openAssetFileDescriptor(uri, "r")?.use { afd ->
                afd.length.coerceAtLeast(0L)
            } ?: 0L
        }
    } catch (_: Exception) {
        0L
    }

    private fun directorySizeBytes(dir: File): Long {
        if (!dir.exists()) return 0L
        var total = 0L
        runCatching {
            dir.walkTopDown().forEach { file ->
                if (file.isFile) total += file.length().coerceAtLeast(0L)
            }
        }
        return total
    }

    private fun TrackDownloadManager.StoredFileEntry.uniqueKey(): String =
        publicUri?.toString() ?: privateFile?.absolutePath ?: displayName

    private companion object {
        const val TAG = "StorageViewModel"
        const val PREPARE_TIMEOUT_MS = 150L
    }
}
