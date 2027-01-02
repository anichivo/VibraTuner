package com.personal.vibratuner.ui.music

import android.util.Log
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.PagerState
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material.icons.outlined.GraphicEq
import androidx.compose.material.icons.outlined.Smartphone
import androidx.compose.material.icons.outlined.SmartDisplay
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.PrimaryTabRow
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Density
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.personal.vibratuner.R
import com.personal.vibratuner.VibraTunerApplication
import com.personal.vibratuner.audio.coordinator.PlaybackOrigin
import com.personal.vibratuner.core.platform.PlatformCompat
import com.personal.vibratuner.data.download.PlaylistDownloadKeys
import com.personal.vibratuner.data.local.db.PlaylistEntity
import com.personal.vibratuner.data.local.db.PlaylistSummary
import com.personal.vibratuner.data.local.db.TrackEntity
import com.personal.vibratuner.data.local.db.TrackSource
import com.personal.vibratuner.data.youtube.PluginStatus
import com.personal.vibratuner.theme.AppTheme
import com.personal.vibratuner.theme.Transparent
import com.personal.vibratuner.ui.components.AUDIO_DOCUMENT_MIME_TYPES
import com.personal.vibratuner.ui.components.AppActionMenu
import com.personal.vibratuner.ui.components.AppConfirmDialog
import com.personal.vibratuner.ui.components.AppMenuItem
import com.personal.vibratuner.ui.components.FavoriteToggleButton
import com.personal.vibratuner.ui.components.TrackDownloadStatus
import com.personal.vibratuner.ui.components.MusicPageHeader
import com.personal.vibratuner.ui.components.TrackPlaybackIndicator
import com.personal.vibratuner.ui.components.TrackRowAction
import com.personal.vibratuner.ui.components.TrackRowContext
import com.personal.vibratuner.ui.components.TrackRowMenu
import com.personal.vibratuner.ui.components.collectDerivedStateWithLifecycle
import com.personal.vibratuner.ui.components.formatTrackSubtitle
import com.personal.vibratuner.ui.components.launchSafely
import com.personal.vibratuner.ui.components.rememberDownloadedTrackUris
import com.personal.vibratuner.ui.components.rememberRelativeTimeNowMs
import com.personal.vibratuner.ui.components.rememberSoundPreview
import com.personal.vibratuner.ui.playlist.AuthorPlaylistsViewModel
import com.personal.vibratuner.ui.playlist.PlaylistPickerHost
import com.personal.vibratuner.ui.playlist.PlaylistPickerMode
import com.personal.vibratuner.ui.playlist.PlaylistPickerRequest
import com.personal.vibratuner.ui.playlist.PlaylistsViewModel
import com.personal.vibratuner.ui.playlist.authorPlaylistsItems
import com.personal.vibratuner.ui.playlist.displayTitle
import com.personal.vibratuner.ui.playlist.toPlaylistInput
import com.personal.vibratuner.ui.schedule.AlarmEditDialog
import com.personal.vibratuner.ui.schedule.ScheduleViewModel
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch

/**
 * «Моя коллекция», «Каталог» и «Генератор». Выбранная вкладка хранится в
 * MainScreenLayout через rememberSaveable, поэтому переживает поворот
 * и переключение нижних вкладок.
 * Управление воспроизведением — в глобальном мини-плеере (MainScreenLayout);
 * большого статичного плеера на экране больше нет (Part 2).
 */
enum class MusicTab(val titleRes: Int) {
    LIBRARY(R.string.music_tab_library),
    CATALOG(R.string.music_tab_catalog),
    GENERATOR(R.string.music_tab_generator)
}

private const val TAB_SWITCH_ANIMATION_MS = 220

@Composable
fun MusicScreen(
    contentPadding: PaddingValues,
    snackbarHostState: SnackbarHostState,
    onOpenPlaylist: (Long) -> Unit,
    onOpenAuthorPlaylist: (String) -> Unit,
    selectedTab: MusicTab,
    onTabSelected: (MusicTab) -> Unit,
    modifier: Modifier = Modifier,
    resetToLibraryToken: Int = 0,
    viewModel: MusicViewModel = viewModel(),
    playlistsViewModel: PlaylistsViewModel = viewModel(),
    authorViewModel: AuthorPlaylistsViewModel = viewModel()
) {
    val dimens = AppTheme.dimens
    val scope = rememberCoroutineScope()

    // Открытие библиотеки «Звуки»: дочитываем новые файлы из сохранённой папки
    // импорта в фоне (без дублей, существующие записи не трогаются).
    // Stage 3: адреса иконок для копий каталога читаются из кеша манифеста
    // (без сети), чтобы иконки были видны сразу после холодного старта.
    LaunchedEffect(Unit) {
        viewModel.onLibraryScreenOpened()
        authorViewModel.loadCachedIconsIfNeeded()
    }

    // Свайп синхронизирован с переключателем вкладок.
    // ЕДИНСТВЕННЫЙ источник выбранной вкладки — pagerState: MusicTabBar читает
    // `currentPage` изолированно, поэтому свайп не пересобирает все 3 страницы.
    // Состояния списков подняты сюда, чтобы прокрутка переживала свайп и поворот.
    val pagerState = rememberPagerState(
        initialPage = selectedTab.ordinal,
        pageCount = { MusicTab.entries.size }
    )
    val libraryListState = rememberLazyListState()
    val catalogListState = rememberLazyListState()
    val generatorListState = rememberLazyListState()

    var handledResetToken by rememberSaveable { mutableIntStateOf(resetToLibraryToken) }
    LaunchedEffect(resetToLibraryToken) {
        if (resetToLibraryToken != handledResetToken) {
            handledResetToken = resetToLibraryToken
            if (pagerState.currentPage != MusicTab.LIBRARY.ordinal) {
                pagerState.animateScrollToPage(
                    page = MusicTab.LIBRARY.ordinal,
                    animationSpec = tween(TAB_SWITCH_ANIMATION_MS, easing = FastOutSlowInEasing)
                )
            }
            if (libraryListState.firstVisibleItemIndex > 0 || libraryListState.firstVisibleItemScrollOffset > 0) {
                libraryListState.animateScrollToItem(0)
            }
        }
    }

    val openGenerator by viewModel.openGenerator.collectAsStateWithLifecycle()
    LaunchedEffect(openGenerator) {
        if (openGenerator) {
            pagerState.scrollToPage(MusicTab.GENERATOR.ordinal)
            generatorListState.scrollToItem(0)
            viewModel.generatorOpened()
        }
    }

    val focusRequest by viewModel.focusActiveTrack.collectAsStateWithLifecycle()
    LaunchedEffect(focusRequest?.requestId) {
        val request = focusRequest ?: return@LaunchedEffect
        when (request.origin) {
            PlaybackOrigin.Generator -> {
                if (pagerState.currentPage != MusicTab.GENERATOR.ordinal) {
                    pagerState.animateScrollToPage(
                        page = MusicTab.GENERATOR.ordinal,
                        animationSpec = tween(TAB_SWITCH_ANIMATION_MS, easing = FastOutSlowInEasing)
                    )
                }
                generatorListState.animateScrollToItem(0)
                viewModel.consumeFocusActiveTrack(request.requestId)
            }

            PlaybackOrigin.Library -> {
                if (pagerState.currentPage != MusicTab.LIBRARY.ordinal) {
                    pagerState.animateScrollToPage(
                        page = MusicTab.LIBRARY.ordinal,
                        animationSpec = tween(TAB_SWITCH_ANIMATION_MS, easing = FastOutSlowInEasing)
                    )
                }
                // Прокрутку и снятие фильтра выполняет LibraryTabPage.
            }

            is PlaybackOrigin.LocalPlaylist,
            is PlaybackOrigin.AuthorPlaylist -> Unit
        }
    }

    val latestOnTabSelected by rememberUpdatedState(onTabSelected)
    LaunchedEffect(pagerState) {
        snapshotFlow { pagerState.currentPage }
            .distinctUntilChanged()
            .collect { page ->
                latestOnTabSelected(MusicTab.entries[page])
            }
    }

    // «От автора» (этап 4): одна загрузка при фактической остановке на вкладке
    // «Каталог» (`settledPage`), чтобы пролёт мимо неё при переходе
    // «Моя коллекция» -> «Генератор» не запускал сеть посреди анимации.
    LaunchedEffect(pagerState) {
        snapshotFlow { pagerState.settledPage }
            .distinctUntilChanged()
            .collect { page ->
                if (MusicTab.entries[page] == MusicTab.CATALOG) {
                    authorViewModel.loadIfNeeded()
                }
            }
    }

    MusicScreenEventsHost(
        viewModel = viewModel,
        playlistsViewModel = playlistsViewModel,
        authorViewModel = authorViewModel,
        snackbarHostState = snackbarHostState
    )

    val layoutDirection = LocalLayoutDirection.current
    val bottomPadding = contentPadding.calculateBottomPadding()
    val pageContentPadding = remember(bottomPadding, dimens.spacingMd) {
        PaddingValues(
            start = dimens.spacingMd,
            end = dimens.spacingMd,
            bottom = bottomPadding
        )
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .padding(
                start = contentPadding.calculateStartPadding(layoutDirection),
                top = contentPadding.calculateTopPadding(),
                end = contentPadding.calculateEndPadding(layoutDirection)
            )
    ) {
        val shortWindow = with(LocalDensity.current) {
            LocalWindowInfo.current.containerSize.height.toDp() < dimens.compactHeightBreakpoint
        }
        if (!shortWindow) {
            Spacer(modifier = Modifier.height(dimens.spacingSm))
            Text(
                text = stringResource(R.string.app_name),
                style = MaterialTheme.typography.headlineLarge,
                color = MaterialTheme.colorScheme.onBackground,
                modifier = Modifier.padding(horizontal = dimens.spacingMd)
            )
            Spacer(modifier = Modifier.height(dimens.spacingMd))

        }
        MusicTabBar(
            pagerState = pagerState,
            modifier = Modifier.padding(horizontal = dimens.spacingMd),
            onTabClick = { tab ->
                scope.launch {
                    pagerState.animateScrollToPage(
                        page = tab.ordinal,
                        animationSpec = tween(TAB_SWITCH_ANIMATION_MS, easing = FastOutSlowInEasing)
                    )
                }
            }
        )
        if (!shortWindow) Spacer(modifier = Modifier.height(dimens.spacingXs))

        // Свайп между подразделами. Pager занимает всю ширину экрана, а
        // боковые поля лежат внутри каждой страницы: при перелистывании элементы
        // не обрезаются за 16 dp от края экрана и не прилипают друг к другу.
        HorizontalPager(
            state = pagerState,
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f)
                .clipToBounds()
        ) { page ->
            when (MusicTab.entries[page]) {
                MusicTab.LIBRARY -> LibraryTabPage(
                    listState = libraryListState,
                    pagerState = pagerState,
                    contentPadding = pageContentPadding,
                    snackbarHostState = snackbarHostState,
                    onOpenPlaylist = onOpenPlaylist,
                    viewModel = viewModel,
                    playlistsViewModel = playlistsViewModel,
                    authorViewModel = authorViewModel
                )

                MusicTab.CATALOG -> CatalogTabPage(
                    listState = catalogListState,
                    contentPadding = pageContentPadding,
                    onOpenAuthorPlaylist = onOpenAuthorPlaylist,
                    authorViewModel = authorViewModel
                )

                MusicTab.GENERATOR -> GeneratorPage(
                    listState = generatorListState,
                    pagerState = pagerState,
                    contentPadding = pageContentPadding,
                    viewModel = viewModel
                )
            }
        }
    }
}

/**
 * Изолированный переключатель вкладок: только он читает `pagerState.currentPage`
 * во время свайпа, поэтому страницы pager не рекомпонуются при перелистывании.
 */
@Composable
private fun MusicTabBar(
    pagerState: PagerState,
    onTabClick: (MusicTab) -> Unit,
    modifier: Modifier = Modifier
) {
    val dimens = AppTheme.dimens
    val selectedTabIndex = pagerState.currentPage.coerceIn(0, MusicTab.entries.lastIndex)
    val currentTab = MusicTab.entries[selectedTabIndex]

    PrimaryTabRow(
        selectedTabIndex = selectedTabIndex,
        modifier = modifier,
        containerColor = Transparent,
        contentColor = MaterialTheme.colorScheme.onSurface,
        indicator = {
            Box(
                modifier = Modifier
                    .tabIndicatorOffset(
                        selectedTabIndex = selectedTabIndex,
                        matchContentSize = true
                    )
                    .fillMaxWidth()
                    .height(dimens.tabIndicatorHeight)
                    .background(
                        color = MaterialTheme.colorScheme.primary,
                        shape = RoundedCornerShape(dimens.radiusPill)
                    )
            )
        }
    ) {
        MusicTab.entries.forEach { tab ->
            Tab(
                selected = tab == currentTab,
                onClick = { onTabClick(tab) },
                modifier = Modifier.heightIn(min = dimens.minTouchTarget),
                content = {
                    val density = LocalDensity.current
                    val scale = density.fontScale.coerceAtMost(dimens.navLabelMaxFontScale)
                    CompositionLocalProvider(LocalDensity provides Density(density.density, scale)) {
                        Text(
                            text = stringResource(tab.titleRes),
                            modifier = Modifier.padding(vertical = dimens.spacingXs),
                            textAlign = TextAlign.Center,
                            style = MaterialTheme.typography.titleSmall
                        )
                    }
                },
                selectedContentColor = MaterialTheme.colorScheme.primary,
                unselectedContentColor = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

/**
 * Изолированные одноразовые события экрана «Звуки» (Snackbar импорта, удаления
 * плейлиста, добавления из каталога, запрос разрешения POST_NOTIFICATIONS):
 * вынесены из тела `MusicScreen`, чтобы их подписки не пересобирали pager.
 */
@Composable
private fun MusicScreenEventsHost(
    viewModel: MusicViewModel,
    playlistsViewModel: PlaylistsViewModel,
    authorViewModel: AuthorPlaylistsViewModel,
    snackbarHostState: SnackbarHostState
) {
    val context = LocalContext.current
    val importAndNotif by viewModel.uiState.collectDerivedStateWithLifecycle {
        it.lastImportResult to it.notificationPermissionPromptShown
    }
    val playlistDeleteEvent by playlistsViewModel.deleteEvent.collectAsStateWithLifecycle()
    val authorCopyEvent by authorViewModel.copyEvent.collectAsStateWithLifecycle()
    val welcomeShown by viewModel.welcomeShown.collectAsStateWithLifecycle()
    val termsAccepted by viewModel.termsAccepted.collectAsStateWithLifecycle()

    val playlistDeletedMessage = stringResource(R.string.playlist_deleted_snackbar)
    val authorCopiedSnackbarFormat = stringResource(R.string.author_copied_snackbar)
    val authorCopyFailedMessage = stringResource(R.string.author_copy_failed_snackbar)

    LaunchedEffect(authorCopyEvent?.eventId) {
        val event = authorCopyEvent ?: return@LaunchedEffect
        try {
            snackbarHostState.showSnackbar(
                message = if (event.success) {
                    authorCopiedSnackbarFormat.format(event.playlistName)
                } else {
                    authorCopyFailedMessage
                },
                duration = SnackbarDuration.Short
            )
        } finally {
            authorViewModel.consumeCopyEvent()
        }
    }

    LaunchedEffect(playlistDeleteEvent?.eventId) {
        if (playlistDeleteEvent == null) return@LaunchedEffect
        try {
            snackbarHostState.showSnackbar(
                message = playlistDeletedMessage,
                duration = SnackbarDuration.Short
            )
        } finally {
            playlistsViewModel.consumeDeleteEvent()
        }
    }

    val importResult = importAndNotif.first
    val snackbarMessage = importResult?.let { result ->
        val addedText = pluralStringResource(R.plurals.import_added_plural, result.added, result.added)
        if (result.skipped > 0) {
            val skippedText =
                pluralStringResource(R.plurals.import_skipped_plural, result.skipped, result.skipped)
            stringResource(R.string.import_result_format, addedText, skippedText)
        } else {
            addedText
        }
    }
    LaunchedEffect(importResult?.eventId) {
        if (snackbarMessage != null) {
            try {
                snackbarHostState.showSnackbar(
                    message = snackbarMessage,
                    duration = SnackbarDuration.Short
                )
            } finally {
                viewModel.consumeImportResult()
            }
        }
    }

    // Запрос разрешения POST_NOTIFICATIONS (Android 13+). Показывается ОДИН раз:
    // при отказе звук работает, включить разрешение можно на экране «Надёжность».
    var showNotificationPermissionRationale by remember { mutableStateOf(false) }
    val notificationPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (!granted) {
            Log.i(
                "MusicScreen",
                "Разрешение на уведомления не выдано: звук работает без уведомления"
            )
        }
    }
    val dismissNotificationPermissionPrompt = {
        showNotificationPermissionRationale = false
        viewModel.onNotificationPermissionPromptHandled()
    }

    val notificationPromptShown = importAndNotif.second
    LaunchedEffect(notificationPromptShown, welcomeShown, termsAccepted) {
        if (welcomeShown == true &&
            termsAccepted == true &&
            notificationPromptShown == false &&
            !PlatformCompat.hasNotificationPermission(context)
        ) {
            showNotificationPermissionRationale = true
        }
    }

    if (showNotificationPermissionRationale) {
        AlertDialog(
            onDismissRequest = dismissNotificationPermissionPrompt,
            title = {
                Text(
                    text = stringResource(R.string.notification_permission_title),
                    style = MaterialTheme.typography.titleMedium
                )
            },
            text = {
                Text(
                    text = stringResource(R.string.notification_permission_desc),
                    style = MaterialTheme.typography.bodyMedium
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        dismissNotificationPermissionPrompt()
                        PlatformCompat.notificationPermission()?.let {
                            notificationPermissionLauncher.launchSafely(it, "MusicScreen")
                        }
                    }
                ) {
                    Text(
                        text = stringResource(R.string.btn_allow),
                        color = MaterialTheme.colorScheme.primary
                    )
                }
            },
            dismissButton = {
                TextButton(onClick = dismissNotificationPermissionPrompt) {
                    Text(
                        text = stringResource(R.string.btn_cancel),
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            },
            containerColor = MaterialTheme.colorScheme.surfaceContainerHigh
        )
    }
}

@Composable
private fun LibraryTabPage(
    listState: LazyListState,
    pagerState: PagerState,
    contentPadding: PaddingValues,
    snackbarHostState: SnackbarHostState,
    onOpenPlaylist: (Long) -> Unit,
    viewModel: MusicViewModel,
    playlistsViewModel: PlaylistsViewModel,
    authorViewModel: AuthorPlaylistsViewModel
) {
    val context = LocalContext.current
    val dimens = AppTheme.dimens
    val scope = rememberCoroutineScope()
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val favoriteUris = uiState.favoriteUris
    val playlists by playlistsViewModel.playlistList.collectAsStateWithLifecycle()
    val downloadStates by playlistsViewModel.downloadStates.collectAsStateWithLifecycle()
    val catalogIconUrls by authorViewModel.catalogIconUrls.collectAsStateWithLifecycle()
    val catalogIconFiles by authorViewModel.iconFiles.collectAsStateWithLifecycle()

    val isLibraryVisible by remember(pagerState) {
        derivedStateOf { pagerState.currentPage == MusicTab.LIBRARY.ordinal }
    }

    // Локальные content:// и синтетические URI никогда не бывают файлами каталога:
    // фильтруем до https://, чтобы не запускать фоновые проверки на локальной медиатеке.
    val libraryTrackUris = remember(uiState.tracks) {
        uiState.tracks.mapNotNull { track -> track.uri.takeIf(PlaylistDownloadKeys::isDownloadable) }
    }
    val downloadedLibraryUris = rememberDownloadedTrackUris(
        downloads = (context.applicationContext as VibraTunerApplication).trackDownloads,
        urls = libraryTrackUris
    )

    val orderedPlaylists = remember(playlists) { favoritesFirst(playlists) }
    val playlistRows = remember(orderedPlaylists) { orderedPlaylists.chunked(2) }
    val alarmCreatedMessage = stringResource(R.string.alarm_created_snackbar)

    var playlistDeleteTarget by remember { mutableStateOf<PlaylistSummary?>(null) }
    var pickerRequest by remember { mutableStateOf<PlaylistPickerRequest?>(null) }
    var deleteTarget by remember { mutableStateOf<TrackEntity?>(null) }
    var showAddAudioMenu by remember { mutableStateOf(false) }
    val pluginSetting by viewModel.youtubeEnabled.collectAsStateWithLifecycle()
    val pluginStatus by viewModel.youtubePlugin.collectAsStateWithLifecycle()
    val youtubeEnabled = pluginSetting == true
    val youtubeInstallMessage = stringResource(R.string.youtube_plugin_required_install)
    val youtubeEnableMessage = stringResource(R.string.youtube_plugin_required_enable)
    var showYouTube by rememberSaveable { mutableStateOf(false) }
    val showYouTubeFilter = youtubeEnabled || remember(uiState.tracks) {
        uiState.tracks.any(LibraryTrackFilter.YOUTUBE::matches)
    }
    if (showYouTube && youtubeEnabled) {
        YouTubeDialog(viewModel.youtube) { showYouTube = false }
    }
    var showAlarmEditor by remember { mutableStateOf(false) }
    var alarmEditorTrackId by remember { mutableStateOf<Long?>(null) }

    LaunchedEffect(isLibraryVisible) {
        if (!isLibraryVisible) showAddAudioMenu = false
    }

    var selectedTrackFilter by rememberSaveable { mutableStateOf(LibraryTrackFilter.ALL) }
    LaunchedEffect(showYouTubeFilter, uiState.tracksLoaded, pluginSetting) {
        if (pluginSetting == false && uiState.tracksLoaded && !showYouTubeFilter &&
            selectedTrackFilter == LibraryTrackFilter.YOUTUBE
        ) {
            selectedTrackFilter = LibraryTrackFilter.ALL
        }
    }
    // Короткая выдача не должна заставлять LazyColumn откатываться к началу.
    // Резервируем место до первого измерения, затем оставляем только недостающую высоту.
    var filterSpacePx by rememberSaveable { mutableIntStateOf(0) }
    var showDownloadedFilterHint by remember { mutableStateOf(false) }
    var downloadedFilterHintRequested by remember { mutableStateOf(false) }
    val filteredTracks = remember(uiState.tracks, selectedTrackFilter) {
        filterLibraryTracks(uiState.tracks, selectedTrackFilter)
    }
    val hasGeneratedTracks = remember(filteredTracks) {
        filteredTracks.any { it.source == TrackSource.GENERATED.value }
    }
    val nowMs = rememberRelativeTimeNowMs(enabled = isLibraryVisible && hasGeneratedTracks)
    val downloadedFilterHintShown = uiState.downloadedFilterHintShown
    LaunchedEffect(selectedTrackFilter, downloadedFilterHintShown) {
        if (selectedTrackFilter != LibraryTrackFilter.DOWNLOADED) {
            showDownloadedFilterHint = false
            downloadedFilterHintRequested = false
            return@LaunchedEffect
        }
        if (downloadedFilterHintRequested || downloadedFilterHintShown == null) {
            return@LaunchedEffect
        }
        downloadedFilterHintRequested = true
        if (!downloadedFilterHintShown) {
            showDownloadedFilterHint = true
            viewModel.onDownloadedFilterHintShown()
        }
    }

    // Тап по названию в мини-плеере для библиотечного трека: если активный фильтр
    // скрывает трек, переключаем на «Все», затем прокручиваем список к треку.
    // Запрос снимаем ПОСЛЕ завершения прокрутки, чтобы не отменить анимацию.
    val focusRequest by viewModel.focusActiveTrack.collectAsStateWithLifecycle()
    val matchingFocus = focusRequest?.takeIf { it.origin == PlaybackOrigin.Library }
    val latestTracksState by rememberUpdatedState(uiState)
    val latestPlaylists by rememberUpdatedState(playlists)
    val latestDownloadedHintVisible by rememberUpdatedState(showDownloadedFilterHint)
    LaunchedEffect(matchingFocus?.requestId, isLibraryVisible, selectedTrackFilter) {
        val request = matchingFocus ?: return@LaunchedEffect
        if (!isLibraryVisible) return@LaunchedEffect
        val targetUri = request.trackUri
        val visibleTracks = filterLibraryTracks(latestTracksState.tracks, selectedTrackFilter)
        val trackIndex = visibleTracks.indexOfFirst { it.uri == targetUri }
        if (trackIndex < 0 &&
            selectedTrackFilter != LibraryTrackFilter.ALL &&
            latestTracksState.tracks.any { it.uri == targetUri }
        ) {
            filterSpacePx = 0
            selectedTrackFilter = LibraryTrackFilter.ALL
            return@LaunchedEffect
        }
        try {
            if (trackIndex >= 0) {
                listState.animateScrollToItem(
                    libraryTracksStartIndex(
                        uiState = latestTracksState,
                        playlistCount = latestPlaylists.size,
                        filter = selectedTrackFilter,
                        visibleTrackCount = visibleTracks.size,
                        downloadedHintVisible = latestDownloadedHintVisible
                    ) + trackIndex
                )
            }
        } finally {
            viewModel.consumeFocusActiveTrack(request.requestId)
        }
    }

    val filePickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenMultipleDocuments()
    ) { uris ->
        if (uris.isNotEmpty()) {
            viewModel.onAddFiles(uris)
        }
    }

    val folderPickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocumentTree()
    ) { treeUri ->
        if (treeUri != null) {
            viewModel.onAddFolder(treeUri)
        }
    }

    LazyColumn(
        state = listState,
        modifier = Modifier
            .fillMaxSize()
            .clipToBounds()
            .background(MaterialTheme.colorScheme.background),
        contentPadding = contentPadding,
        verticalArrangement = Arrangement.spacedBy(dimens.spacingSm)
    ) {
        item(key = "library_playlists_title", contentType = "section_title") {
            MusicPageHeader(R.string.library_playlists_title)
        }

        items(
            items = playlistRows,
            key = { row -> row.joinToString("_") { it.id.toString() } },
            contentType = { "playlist_row" }
        ) { row ->
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(IntrinsicSize.Max),
                horizontalArrangement = Arrangement.spacedBy(dimens.spacingSm)
            ) {
                row.forEach { playlist ->
                    val isSystem = playlist.isSystem ||
                        playlist.id == PlaylistEntity.FAVORITES_PLAYLIST_ID
                    val catalogIconUrl = playlist.catalogId?.let(catalogIconUrls::get)
                    PlaylistGridCard(
                        title = playlist.displayTitle(),
                        isFavorites = playlist.id == PlaylistEntity.FAVORITES_PLAYLIST_ID,
                        isGenerated = playlist.id == PlaylistEntity.GENERATED_PLAYLIST_ID,
                        isCatalogCopy = !isSystem && playlist.catalogId != null,
                        catalogIconFile = catalogIconUrl?.let(catalogIconFiles::get),
                        downloadState = if (isSystem) null else downloadStates[playlist.id],
                        onClick = { onOpenPlaylist(playlist.id) },
                        onDelete = if (isSystem) null else ({ playlistDeleteTarget = playlist }),
                        onRetryDownload = if (isSystem) null else ({ playlistsViewModel.retryDownload(playlist.id) }),
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxHeight()
                    )
                }
                if (row.size == 1) {
                    Spacer(modifier = Modifier.weight(1f))
                }
            }
        }

        item(key = "library_tracks_header", contentType = "tracks_header") {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .defaultMinSize(minHeight = dimens.minTouchTarget),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = stringResource(R.string.library_tracks_title),
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.weight(1f)
                )
                Box {
                    TextButton(
                        onClick = { showAddAudioMenu = true },
                        modifier = Modifier.defaultMinSize(
                            minHeight = dimens.minTouchTarget
                        )
                    ) {
                        Text(
                            text = stringResource(R.string.library_files_add),
                            style = MaterialTheme.typography.labelLarge
                        )
                    }
                    if (showAddAudioMenu) {
                        AppActionMenu(
                            onDismiss = { showAddAudioMenu = false },
                            items = listOf(
                                AppMenuItem(
                                    label = stringResource(R.string.btn_choose_files),
                                    onClick = {
                                        filePickerLauncher.launchSafely(AUDIO_DOCUMENT_MIME_TYPES, "MusicScreen")
                                    }
                                ),
                                AppMenuItem(
                                    label = stringResource(R.string.btn_choose_folder),
                                    onClick = { folderPickerLauncher.launchSafely(null, "MusicScreen") }
                                ),
                                AppMenuItem(
                                    label = stringResource(R.string.youtube_add),
                                    trailingIcon = if (youtubeEnabled) null else Icons.Default.Lock,
                                    onClick = {
                                        if (youtubeEnabled) {
                                            val manager = viewModel.youtube
                                            if (!manager.task.value.busy) manager.cancel()
                                            showYouTube = true
                                        } else {
                                            val message = if (pluginStatus == PluginStatus.AVAILABLE) {
                                                youtubeEnableMessage
                                            } else {
                                                youtubeInstallMessage
                                            }
                                            scope.launch {
                                                snackbarHostState.showSnackbar(
                                                    message = message,
                                                    duration = SnackbarDuration.Short
                                                )
                                            }
                                        }
                                    }
                                )
                            )
                        )
                    }
                }
            }
        }

        item(key = "library_track_filters", contentType = "track_filters") {
            // Сохраняем высоту списка под диалогом, пока появляется его окно.
            if (youtubeEnabled) {
                YouTubeStatus(viewModel.youtube) { showYouTube = true }
            }
            val visibleFilters = remember(showYouTubeFilter) {
                LibraryTrackFilter.entries.filter {
                    it != LibraryTrackFilter.YOUTUBE || showYouTubeFilter
                }
            }
            LibraryFilterRow(
                filters = visibleFilters,
                selectedFilter = selectedTrackFilter,
                onSelectFilter = { filter ->
                    if (filter != selectedTrackFilter) {
                        filterSpacePx = if (listState.canScrollBackward) {
                            listState.layoutInfo.viewportSize.height
                        } else {
                            0
                        }
                        selectedTrackFilter = filter
                    }
                }
            )
        }

        if (selectedTrackFilter == LibraryTrackFilter.DOWNLOADED && showDownloadedFilterHint) {
            item(key = "library_downloaded_filter_hint", contentType = "hint") {
                Text(
                    text = stringResource(R.string.library_filter_downloaded_hint),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }

        if (uiState.isLoading) {
            item(key = "library_loading", contentType = "loading") {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(dimens.spacingMd),
                    contentAlignment = Alignment.Center
                ) {
                    CircularProgressIndicator(
                        color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(dimens.iconSizeLg)
                    )
                }
            }
        }

        if (filteredTracks.isNotEmpty() && uiState.showLongPressHint) {
            item(key = "library_long_press_hint", contentType = "hint") {
                Text(
                    text = stringResource(R.string.music_long_press_hint),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(modifier = Modifier.height(dimens.spacingSm))
            }
        }

        items(
            items = filteredTracks,
            key = { it.id },
            contentType = { "track_row" }
        ) { track ->
            val isActive = uiState.currentTrack?.uri == track.uri
            TrackItemRow(
                track = track,
                nowMs = nowMs,
                isActive = isActive,
                isPlaying = isActive && uiState.isPlaying && isLibraryVisible,
                isFavorite = track.uri in favoriteUris,
                source = if (selectedTrackFilter == LibraryTrackFilter.ALL) {
                    TrackSource.fromValue(track.source)
                } else {
                    null
                },
                onClick = { viewModel.onTrackRowClick(track) },
                onLongClick = {
                    viewModel.onLongPressHintUsed()
                    alarmEditorTrackId = track.id
                    showAlarmEditor = true
                },
                onFavoriteClick = { viewModel.onFavoriteToggle(track) },
                downloadStatus = if (track.uri in downloadedLibraryUris) {
                    TrackDownloadStatus.Downloaded
                } else {
                    TrackDownloadStatus.Unavailable
                },
                onMenuAction = { action ->
                    when (action) {
                        TrackRowAction.EDIT_GENERATED -> viewModel.editGeneratedTrack(track.uri)
                        TrackRowAction.ADD_TO_PLAYLIST -> {
                            pickerRequest = PlaylistPickerRequest(
                                mode = PlaylistPickerMode.ADD,
                                track = track.toPlaylistInput()
                            )
                        }

                        TrackRowAction.DELETE_TRACK -> deleteTarget = track

                        TrackRowAction.DELETE_DOWNLOADED ->
                            viewModel.onDeleteDownloadedTrack(track)

                        TrackRowAction.MOVE_TO_PLAYLIST,
                        TrackRowAction.REMOVE_FROM_PLAYLIST,
                        TrackRowAction.DOWNLOAD_TRACK -> Unit
                    }
                }
            )
        }

        if (filteredTracks.isEmpty() && !uiState.isLoading) {
            item(key = "library_tracks_empty", contentType = "empty_text") {
                Text(
                    text = stringResource(selectedTrackFilter.emptyTextRes),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }

        val spacerKey = "library_bottom_spacer_$selectedTrackFilter"
        item(key = spacerKey, contentType = "spacer") {
            val minimum = dimens.spacingXl
            val reserve = with(LocalDensity.current) { filterSpacePx.toDp() }
            Spacer(modifier = Modifier.height(maxOf(minimum, reserve)))
            if (reserve > minimum) {
                LaunchedEffect(listState, spacerKey) {
                    snapshotFlow { listState.layoutInfo }.collect { layout ->
                        val spacer = layout.visibleItemsInfo.lastOrNull { it.key == spacerKey }
                            ?: return@collect
                        // Если до конца дошли прокруткой длинной выдачи, запас уже не нужен.
                        val available = if (layout.visibleItemsInfo.any { it.key == "library_track_filters" }) {
                            layout.viewportEndOffset - layout.afterContentPadding - spacer.offset
                        } else {
                            0
                        }
                        filterSpacePx = minOf(filterSpacePx, available.coerceAtLeast(0))
                    }
                }
            }
        }
    }

    if (showAlarmEditor) {
        val scheduleViewModel: ScheduleViewModel = viewModel()
        val soundPreview = rememberSoundPreview(viewModel)
        AlarmEditDialog(
            initialAlarm = null,
            tracks = uiState.tracks,
            playlists = playlists,
            initialTrackId = alarmEditorTrackId,
            preview = soundPreview,
            onImportFiles = viewModel::onAddFiles,
            onDismiss = { showAlarmEditor = false },
            onSave = { draft ->
                scheduleViewModel.saveAlarm(id = 0, draft = draft)
                showAlarmEditor = false
                scope.launch {
                    snackbarHostState.showSnackbar(
                        message = alarmCreatedMessage,
                        duration = SnackbarDuration.Short
                    )
                }
            }
        )
    }

    PlaylistPickerHost(
        request = pickerRequest,
        snackbarHostState = snackbarHostState,
        onDismiss = { pickerRequest = null }
    )

    val trackToDelete = deleteTarget
    if (trackToDelete != null) {
        AppConfirmDialog(
            title = stringResource(R.string.track_delete_title),
            message = stringResource(
                if (trackToDelete.source == TrackSource.GENERATED.value) R.string.generator_delete_message
                else R.string.track_delete_message,
                trackToDelete.title
            ),
            confirmLabel = stringResource(R.string.action_delete_track),
            onConfirm = {
                deleteTarget = null
                viewModel.onDeleteTrack(trackToDelete)
            },
            onDismiss = { deleteTarget = null }
        )
    }

    val playlistToDelete = playlistDeleteTarget
    if (playlistToDelete != null) {
        val alarmUsage by playlistsViewModel.alarmUsage.collectAsStateWithLifecycle()
        val usedByAlarms = (alarmUsage[playlistToDelete.id] ?: 0) > 0
        AppConfirmDialog(
            title = stringResource(R.string.playlist_delete_title),
            message = if (usedByAlarms) {
                stringResource(R.string.playlist_delete_message_alarms, playlistToDelete.name)
            } else {
                stringResource(R.string.playlist_delete_message, playlistToDelete.name)
            },
            confirmLabel = stringResource(R.string.playlist_delete_action),
            onConfirm = {
                playlistDeleteTarget = null
                playlistsViewModel.deletePlaylist(playlistToDelete.id)
            },
            onDismiss = { playlistDeleteTarget = null }
        )
    }
}

@Composable
private fun CatalogTabPage(
    listState: LazyListState,
    contentPadding: PaddingValues,
    onOpenAuthorPlaylist: (String) -> Unit,
    authorViewModel: AuthorPlaylistsViewModel
) {
    val dimens = AppTheme.dimens
    val authorState by authorViewModel.state.collectAsStateWithLifecycle()
    val authorAddedIds by authorViewModel.addedPlaylistIds.collectAsStateWithLifecycle()
    val catalogIconFiles by authorViewModel.iconFiles.collectAsStateWithLifecycle()

    LazyColumn(
        state = listState,
        modifier = Modifier
            .fillMaxSize()
            .clipToBounds()
            .background(MaterialTheme.colorScheme.background),
        contentPadding = contentPadding,
        verticalArrangement = Arrangement.spacedBy(dimens.spacingSm)
    ) {
        authorPlaylistsItems(
            state = authorState,
            addedPlaylistIds = authorAddedIds,
            iconFiles = catalogIconFiles,
            onRefresh = authorViewModel::refresh,
            onOpenPlaylist = { onOpenAuthorPlaylist(it.id) },
            onAddPlaylist = authorViewModel::addPlaylistToLibrary
        )

        item(key = "catalog_bottom_spacer", contentType = "spacer") {
            Spacer(modifier = Modifier.height(dimens.spacingXl))
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun TrackItemRow(
    track: TrackEntity,
    nowMs: Long,
    isActive: Boolean,
    isPlaying: Boolean,
    isFavorite: Boolean,
    /** Stage 3: происхождение трека; null — иконку не показывать (фильтры). */
    source: TrackSource?,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
    onFavoriteClick: () -> Unit,
    /** Part 3: «скачан приложением» (файл есть) — по нему пункт «Удалить из памяти». */
    downloadStatus: TrackDownloadStatus,
    onMenuAction: (TrackRowAction) -> Unit,
    modifier: Modifier = Modifier
) {
    val dimens = AppTheme.dimens

    val shape = RoundedCornerShape(dimens.radiusMd)
    Surface(
        modifier = modifier
            .fillMaxWidth()
            .clip(shape)
            .combinedClickable(
                onClick = onClick,
                onLongClick = onLongClick
            ),
        shape = shape,
        color = if (isActive) MaterialTheme.colorScheme.surfaceContainerHighest else MaterialTheme.colorScheme.surfaceContainer,
        border = BorderStroke(
            width = dimens.cardBorderWidth,
            color = if (isActive) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline
        )
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(dimens.spacingMd),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(
                modifier = Modifier
                    .size(dimens.trackIconContainerSize),
                contentAlignment = Alignment.Center
            ) {
                TrackPlaybackIndicator(
                    isActive = isActive,
                    isPlaying = isPlaying
                )
            }

            Spacer(modifier = Modifier.width(dimens.spacingSm))

            Column(
                modifier = Modifier.weight(1f)
            ) {
                Text(
                    text = track.title,
                    style = MaterialTheme.typography.titleMedium,
                    color = if (isActive) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                val subtitleText = formatTrackSubtitle(
                    durationMs = track.durationMs,
                    createdAtMs = if (track.source == TrackSource.GENERATED.value) track.dateAdded else 0L,
                    nowMs = nowMs
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    if (source != null) {
                        Icon(
                            imageVector = when (source) {
                                TrackSource.DOWNLOADED -> Icons.Outlined.Download
                                TrackSource.IMPORTED -> Icons.Outlined.Smartphone
                                TrackSource.YOUTUBE -> Icons.Outlined.SmartDisplay
                                TrackSource.GENERATED -> Icons.Outlined.GraphicEq
                            },
                            contentDescription = stringResource(
                                when (source) {
                                    TrackSource.DOWNLOADED -> R.string.track_source_downloaded
                                    TrackSource.IMPORTED -> R.string.track_source_imported
                                    TrackSource.YOUTUBE -> R.string.library_filter_youtube
                                    TrackSource.GENERATED -> R.string.music_tab_generator
                                }
                            ),
                            tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(
                                alpha = dimens.trackSourceIconAlpha
                            ),
                            modifier = Modifier.size(dimens.trackSourceIconSize)
                        )
                        Spacer(modifier = Modifier.width(dimens.spacingXs))
                    }
                    if (subtitleText != null) {
                        Text(
                            text = subtitleText,
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f)
                        )
                    }
                }
            }

            Spacer(modifier = Modifier.width(dimens.spacingXs))

            FavoriteToggleButton(
                isFavorite = isFavorite,
                onToggle = onFavoriteClick
            )

            TrackRowMenu(
                context = TrackRowContext.Library,
                generated = track.source == TrackSource.GENERATED.value,
                downloadStatus = downloadStatus,
                onAction = onMenuAction
            )
        }
    }
}

@Composable
private fun LibraryFilterRow(
    filters: List<LibraryTrackFilter>,
    selectedFilter: LibraryTrackFilter,
    onSelectFilter: (LibraryTrackFilter) -> Unit
) {
    val dimens = AppTheme.dimens
    val colors = MaterialTheme.colorScheme
    val density = LocalDensity.current
    val textMeasurer = rememberTextMeasurer()
    val baseStyle = MaterialTheme.typography.bodyMedium
    val labels = filters.map { stringResource(it.labelRes) }

    BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
        val metrics = remember(
            constraints.maxWidth,
            labels,
            baseStyle,
            density.density,
            density.fontScale
        ) {
            val labelWidths = labels.map { text ->
                textMeasurer.measure(
                    text = text,
                    style = baseStyle,
                    maxLines = 1,
                    softWrap = false
                ).size.width
            }
            with(density) {
                computeFilterChipRowMetrics(
                    availableWidthPx = constraints.maxWidth,
                    labelWidthsPx = labelWidths,
                    gapPx = dimens.spacingXs.roundToPx(),
                    borderWidthPx = dimens.cardBorderWidth.roundToPx(),
                    preferredPaddingPx = dimens.filterChipHorizontalPadding.roundToPx(),
                    minPaddingPx = dimens.filterChipMinHorizontalPadding.roundToPx()
                )
            }
        }
        val horizontalPadding = with(density) { metrics.horizontalPaddingPx.toDp() }
        val chipTextStyle = remember(baseStyle, metrics.fontScaleFactor) {
            if (metrics.fontScaleFactor >= 0.999f) {
                baseStyle
            } else {
                baseStyle.copy(fontSize = baseStyle.fontSize * metrics.fontScaleFactor)
            }
        }
        val chipShape = RoundedCornerShape(dimens.radiusPill)

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(dimens.spacingXs),
            verticalAlignment = Alignment.CenterVertically
        ) {
            filters.forEachIndexed { index, filter ->
                val selected = filter == selectedFilter
                Box(
                    modifier = Modifier
                        .heightIn(min = dimens.minTouchTarget)
                        .clip(chipShape)
                        .selectable(
                            selected = selected,
                            role = Role.Tab,
                            onClick = { onSelectFilter(filter) }
                        ),
                    contentAlignment = Alignment.Center
                ) {
                    Surface(
                        modifier = Modifier.height(dimens.filterChipHeight),
                        shape = chipShape,
                        color = if (selected) colors.primaryContainer else colors.surfaceContainerHigh,
                        border = BorderStroke(
                            width = dimens.cardBorderWidth,
                            color = if (selected) colors.primary else colors.outline
                        )
                    ) {
                        Box(
                            modifier = Modifier.padding(horizontal = horizontalPadding),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                text = labels[index],
                                style = chipTextStyle,
                                color = if (selected) colors.onPrimaryContainer else colors.onSurface,
                                maxLines = 1,
                                softWrap = false,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                }
            }
        }
    }
}

/**
 * Индекс первого трека в списке «Моей медиатеки»: заголовок экрана и
 * переключатель вкладок вынесены над pager, поэтому выше треков идут заголовок
 * «Плейлисты», ряды карточек сетки (по две), строка «Треки» с кнопкой
 * «+ Добавить», ряд фильтров, одноразовая подсказка фильтра «Скачанные» и
 * необязательные служебные строки (загрузка, подсказка о долгом нажатии).
 * Нужен только для прокрутки к играющему треку из мини-плеера — порядок
 * элементов должен совпадать с порядком `item { }`/`items` в странице pager.
 */
private fun libraryTracksStartIndex(
    uiState: MusicUiState,
    playlistCount: Int,
    filter: LibraryTrackFilter,
    visibleTrackCount: Int,
    downloadedHintVisible: Boolean
): Int {
    var index = 1 // заголовок «Плейлисты»
    index += (playlistCount + 1) / 2 // ряды карточек сетки (по две)
    index += 1 // строка «Треки» с кнопкой «+ Добавить»
    index += 1 // ряд фильтров
    if (filter == LibraryTrackFilter.DOWNLOADED && downloadedHintVisible) index += 1
    if (uiState.isLoading) index += 1
    if (visibleTrackCount > 0 && uiState.showLongPressHint) index += 1
    return index
}
