package com.personal.vibratuner

import android.app.Application
import com.personal.vibratuner.core.platform.BluetoothAudioMonitor
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.content.res.Configuration
import android.util.Log
import com.personal.vibratuner.core.i18n.AppLocale
import com.personal.vibratuner.audio.volume.SystemVolumeRecovery
import com.personal.vibratuner.data.download.DownloadedDurationBackfill
import com.personal.vibratuner.core.platform.PlatformCompat
import com.personal.vibratuner.data.download.MediaStoreDownloadStore
import com.personal.vibratuner.data.download.TrackDownloadManager
import com.personal.vibratuner.data.download.TrackDownloadStore
import com.personal.vibratuner.data.local.datastore.DataStoreEqualizerSettingsStore
import com.personal.vibratuner.data.local.datastore.DataStoreSavedFolderStore
import com.personal.vibratuner.data.local.datastore.MusicPreferencesDataStore
import com.personal.vibratuner.data.local.datastore.dataStore
import com.personal.vibratuner.data.youtube.PLUGIN_PACKAGE
import com.personal.vibratuner.data.youtube.YouTubeUpdateHistory
import com.personal.vibratuner.data.youtube.AndroidYouTubeEngine
import com.personal.vibratuner.data.youtube.AndroidYouTubeLibrary
import com.personal.vibratuner.data.youtube.YouTubeManager
import com.personal.vibratuner.data.youtube.YouTubePlugin
import com.personal.vibratuner.data.youtube.PluginStatus
import kotlinx.coroutines.flow.first
import com.personal.vibratuner.data.local.db.AppDatabase
import com.personal.vibratuner.data.local.db.TrackEntity
import com.personal.vibratuner.data.local.db.TrackSource
import com.personal.vibratuner.data.local.saf.FolderImportSync
import com.personal.vibratuner.data.local.saf.SafSavedFolderScanner
import com.personal.vibratuner.data.local.saf.SafTrackImporter
import com.personal.vibratuner.data.local.saf.TrackImportInserter
import com.personal.vibratuner.data.remote.AuthorManifestRepository
import com.personal.vibratuner.data.remote.PlaylistIconCache
import com.personal.vibratuner.data.remote.PlaylistIconFiles
import com.personal.vibratuner.data.repository.EqualizerRepository
import com.personal.vibratuner.data.repository.PlaylistRepository
import com.personal.vibratuner.data.local.generated.GeneratedTrackStore
import com.personal.vibratuner.audio.generator.GeneratorPreset
import kotlinx.coroutines.flow.MutableStateFlow
import com.personal.vibratuner.data.repository.UpdateRepository
import com.personal.vibratuner.data.remote.UpdateChecker
import com.personal.vibratuner.service.SoundPlaybackService
import com.personal.vibratuner.core.config.AppConfig
import com.personal.vibratuner.core.config.AppVersion
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.io.File

class VibraTunerApplication : Application() {

    lateinit var database: AppDatabase
        private set

    /**
     * Скоуп уровня приложения: действия, которые НЕ должны отменяться при
     * закрытии экрана или уничтожении ViewModel (очистка скачанных файлов
     * удалённого плейлиста). Живёт столько же, сколько процесс.
     */
    val appScope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    internal val generatorSettings = MutableStateFlow(
        GeneratorPreset.PULSE.sound.copy(volume = 70).newVariation()
    )
    internal val generatedTracks by lazy { GeneratedTrackStore(this, database.trackDao(), appScope) }

    internal val youtubePlugin: YouTubePlugin by lazy { YouTubePlugin(this) { youtube.invalidate() } }
    internal val youtube by lazy {
        YouTubeManager(
            appScope, {
                youtubePlugin.state.value == PluginStatus.AVAILABLE && preferencesDataStore.youtubePluginEnabledFlow.first()
            },
            AndroidYouTubeEngine(this), AndroidYouTubeLibrary(this, database.trackDao()), cacheDir,
            YouTubeUpdateHistory(dataStore, installedAt = {
                runCatching { packageManager.getPackageInfo(PLUGIN_PACKAGE, 0).firstInstallTime }
                    .getOrDefault(Long.MAX_VALUE)
            })
        ) { android.util.Log.w("YouTube", it.javaClass.simpleName) }
    }

    lateinit var playlistRepository: PlaylistRepository
        private set

    lateinit var preferencesDataStore: MusicPreferencesDataStore
        private set
    val bluetoothAudio by lazy {
        BluetoothAudioMonitor(this, preferencesDataStore.scheduleBluetoothFlow, appScope)
    }

    /**
     * Настройки эквалайзера (Part 1). Один репозиторий на приложение; значения
     * хранятся в том же `DataStore<Preferences>`, что и остальные настройки.
     */
    lateinit var equalizerRepository: EqualizerRepository
        private set

    /**
     * Проверка обновлений по GitHub Releases (часть 1: данные и логика, без UI).
     * Один репозиторий на приложение: его наблюдает UI («Настройки» и, с части 2,
     * нижняя навигация), стартовую проверку запускает `onCreate`.
     */
    lateinit var updateRepository: UpdateRepository
        private set

    /**
     * Автоматическое дочитывание новых файлов из сохранённой папки импорта
     * (SAF tree-URI в существующем DataStore). Один экземпляр на приложение:
     * его дергают MainActivity (старт/возврат в foreground) и экран «Звуки».
     */
    lateinit var folderImport: FolderImportSync
        private set
    val trackInserter by lazy {
        TrackImportInserter(database.trackDao()) { SafTrackImporter.readMetadata(this, it) }
    }

    /**
     * Скачивание треков добавленных плейлистов (часть 3). Один менеджер на
     * приложение: сервис берёт из него локальный файл для воспроизведения,
     * UI — состояние загрузки.
     */
    lateinit var trackDownloads: TrackDownloadManager
        private set

    /**
     * Stage 3: ленивое дозаполнение длительности уже скачанных треков из их
     * локальных файлов. Один проход при старте процесса, в фоне; UI не ждёт.
     */
    lateinit var downloadedDurationBackfill: DownloadedDurationBackfill
        private set

    /**
     * Кеш PNG-иконок каталога «От автора» (Stage 2): файлы в
     * `cacheDir/playlist_icons`, скачиваются после обновления каталога.
     * Один на приложение; UI читает StateFlow. Сервис и координатор
     * воспроизведения иконки НЕ используют.
     */
    lateinit var playlistIcons: PlaylistIconCache
        private set

    /**
     * Манифест каталога «От автора»: сеть и кеш `filesDir/author_manifest.json`.
     * Один экземпляр на приложение — его используют вкладка «Каталог», экран
     * расписания (имена плейлистов каталога) и сервис воспроизведения
     * (треки будильника-плейлиста каталога, только чтение кеша).
     */
    val authorManifest: AuthorManifestRepository by lazy {
        AuthorManifestRepository(
            manifestUrl = AppConfig.AUTHOR_MANIFEST_URL,
            cacheFile = File(filesDir, AuthorManifestRepository.CACHE_FILE_NAME)
        )
    }

    override fun onCreate() {
        super.onCreate()
        instance = this
        AppLocale.applyDefaultLocale(this)
        // Old monolithic builds extracted ~150 MB here. Do not touch files/youtube,
        // MediaStore, the database or DataStore. Files.walk does not follow symlinks.
        appScope.launch(Dispatchers.IO) {
            val legacy = File(noBackupFilesDir, "youtubedl-android").toPath()
            if (java.nio.file.Files.exists(legacy)) {
                runCatching {
                    java.nio.file.Files.walk(legacy).use { paths ->
                        paths.sorted(Comparator.reverseOrder()).forEach(java.nio.file.Files::deleteIfExists)
                    }
                }.onFailure { Log.w("YouTube", "Legacy engine cleanup failed", it) }
            }
        }
        database = AppDatabase.getInstance(this)
        playlistRepository = PlaylistRepository(
            database.playlistDao(), database.alarmDao(), database.trackDao().getAllTracksFlow()
        )
        preferencesDataStore = MusicPreferencesDataStore(this)
        equalizerRepository = EqualizerRepository(DataStoreEqualizerSettingsStore(this))
        // Часть 1 проверки обновлений: данные GitHub Releases в существующем
        // DataStore. WorkManager в проекте нет, поэтому «раз в сутки» проверяется
        // при старте процесса (один раз); сервис, AlarmManager и BOOT_COMPLETED
        // в этом не участвуют.
        updateRepository = UpdateRepository(
            preferences = preferencesDataStore,
            checker = UpdateChecker(),
            installedVersionName = { AppVersion.currentName(this) },
            scope = appScope
        )
        trackDownloads = TrackDownloadManager(
            store = TrackDownloadStore(File(filesDir, TrackDownloadStore.DIRECTORY_NAME)),
            publicStore = PlatformCompat.downloadsCollection()?.let { MediaStoreDownloadStore(this, it) },
            // Stage 2: трек, скачанный по ОДНОМУ, становится самостоятельной
            // строкой библиотеки. URI — тот же https-адрес, поэтому файл не
            // дублируется, а воспроизведение находит локальную копию по URL.
            // Дубликат по уникальному URI игнорируется (id = -1).
            onTrackDownloaded = { track ->
                val dao = database.trackDao()
                val ids = dao.insertTracks(
                    listOf(
                        TrackEntity(
                            uri = track.url,
                            title = track.title,
                            artist = track.artist.orEmpty(),
                            durationMs = track.durationMs,
                            source = TrackSource.DOWNLOADED.value
                        )
                    )
                )
                if (ids.firstOrNull() == -1L) {
                    // Stage 3: строка уже есть (повторная загрузка). Длительность
                    // дозаполняется, если её не было: повторный файл не создаёт дубль.
                    if (track.durationMs > 0L) {
                        dao.updateDurationIfMissing(track.url, track.durationMs)
                    }
                    Log.i(TAG, "Скачанный трек уже есть в библиотеке: ${track.url}")
                }
            },
            // Part 3: файлы скачанных треков удалены из памяти. Если играет
            // именно этот трек, живой сервис остановит его существующим путём
            // координатора; сервис НЕ запускается, второго пути нет.
            onDownloadedFilesDeleted = { uris ->
                SoundPlaybackService.notifyDownloadedFilesDeleted(uris)
            }
        )
        playlistIcons = PlaylistIconCache(File(cacheDir, PlaylistIconFiles.DIRECTORY_NAME))
        // Stage 3: ленивое дозаполнение длительности уже скачанных треков.
        // Один проход в фоне при старте процесса; ошибки только логируются.
        downloadedDurationBackfill = DownloadedDurationBackfill(
            trackDao = database.trackDao(),
            durationMsOf = { url -> trackDownloads.localDurationMs(url) },
            logger = { message, error ->
                if (error != null) Log.w(TAG, message, error) else Log.i(TAG, message)
            }
        )
        appScope.launch(Dispatchers.IO) {
            if (!AppLocale.hasCachedLanguage(this@VibraTunerApplication)) {
                val stored = preferencesDataStore.appLanguageFlow.first()
                AppLocale.saveLanguage(this@VibraTunerApplication, stored)
                refreshNotificationChannel()
            }
            // Короткая отсрочка разгружает холодный старт от фонового IO и сети,
            // чтобы первые кадры UI и чтение БД шли без конкуренции за ресурсы.
            delay(STARTUP_BACKGROUND_WORK_DELAY_MS)
            updateRepository.checkOnAppStartIfDue()
            try {
                downloadedDurationBackfill.runOnce()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "Дозаполнение длительностей прервано: ${e.message}")
            }
        }
        folderImport = FolderImportSync(
            savedFolder = DataStoreSavedFolderStore(preferencesDataStore),
            scanner = SafSavedFolderScanner(this),
            inserter = trackInserter,
            logger = { message, error ->
                if (error != null) {
                    Log.w(TAG, message, error)
                } else {
                    Log.i(TAG, message)
                }
            }
        )
        refreshNotificationChannel()
        // Часть 3: если предыдущий процесс умер, не вернув системную громкость,
        // восстанавливаем сохранённый исходный уровень при старте приложения.
        // Живой сервисный контроллер создаётся позже и продолжит подъём сам.
        SystemVolumeRecovery.recoverIfPendingInBackground(this)
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        AppLocale.applyDefaultLocale(this)
        refreshNotificationChannel()
        SoundPlaybackService.refreshNotification()
    }

    internal fun refreshNotificationChannel() {
        val localized = AppLocale.localizedContext(this)
        val name = localized.getString(R.string.notification_channel_name)
        val descriptionText = localized.getString(R.string.notification_channel_desc)
        // Единственный канал воспроизведения: тихий, без звука, вибрации и бейджа.
        // IMPORTANCE_LOW не показывает heads-up. Поведение канала нельзя изменить
        // после создания, поэтому «тихие» флаги задаются сразу при установке.
        val importance = NotificationManager.IMPORTANCE_LOW
        val channel = NotificationChannel(CHANNEL_ID, name, importance).apply {
            description = descriptionText
            setSound(null, null)
            enableVibration(false)
            enableLights(false)
            setShowBadge(false)
        }
        val notificationManager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        notificationManager.createNotificationChannel(channel)
    }

    companion object {
        const val CHANNEL_ID = "sound_playback_channel"

        /** Тег логов приложения (сохранение скачанных треков в библиотеку). */
        private const val TAG = "VibraTunerApplication"

        /** Отсрочка некритичных фоновых проверок после холодного старта. */
        private const val STARTUP_BACKGROUND_WORK_DELAY_MS = 1_500L

        lateinit var instance: VibraTunerApplication
            private set
    }
}
