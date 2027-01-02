package com.personal.vibratuner.ui.settings

import android.text.format.Formatter
import androidx.activity.compose.BackHandler
import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.personal.vibratuner.R
import com.personal.vibratuner.core.platform.PlatformCompat
import com.personal.vibratuner.data.youtube.PLUGIN_PACKAGE
import com.personal.vibratuner.theme.AppTheme
import com.personal.vibratuner.ui.components.AppCard
import com.personal.vibratuner.ui.components.AppConfirmDialog
import com.personal.vibratuner.ui.components.AppOutlinedButton
import kotlinx.coroutines.delay

private sealed interface StorageConfirmAction {
    data class DeletePlaylist(val item: StoragePlaylistItem) : StorageConfirmAction
    data object DeleteAllPlaylists : StorageConfirmAction
    data class DeleteTrack(val item: StorageTrackItem) : StorageConfirmAction
    data object DeleteOtherCatalog : StorageConfirmAction
    data object DeleteAllTracks : StorageConfirmAction
    data class DeleteYouTube(val item: StorageYouTubeItem) : StorageConfirmAction
    data object DeleteOtherYouTube : StorageConfirmAction
    data object DeleteAllYouTube : StorageConfirmAction
}

@Composable
fun StorageScreen(
    contentPadding: PaddingValues,
    onBack: () -> Unit,
    onShowSnackbar: (String) -> Unit,
    modifier: Modifier = Modifier,
    viewModel: StorageViewModel = viewModel()
) {
    val context = LocalContext.current
    val resources = LocalResources.current
    val dimens = AppTheme.dimens
    val lifecycleOwner = LocalLifecycleOwner.current
    val state by viewModel.state.collectAsStateWithLifecycle()
    val messageEvent by viewModel.messageEvent.collectAsStateWithLifecycle()
    var confirmAction by remember { mutableStateOf<StorageConfirmAction?>(null) }
    var openPluginFailed by remember { mutableStateOf(false) }
    var showLoadingIndicator by remember { mutableStateOf(false) }

    LaunchedEffect(state.isLoading) {
        if (state.isLoading) {
            delay(150L)
            showLoadingIndicator = true
        } else {
            showLoadingIndicator = false
        }
    }

    LaunchedEffect(lifecycleOwner, viewModel) {
        lifecycleOwner.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            viewModel.refresh()
        }
    }

    LaunchedEffect(messageEvent?.eventId) {
        val event = messageEvent ?: return@LaunchedEffect
        viewModel.consumeMessage()
        onShowSnackbar(resources.getString(event.messageRes))
    }

    BackHandler(onBack = onBack)

    fun formatSize(bytes: Long): String = Formatter.formatShortFileSize(context, bytes.coerceAtLeast(0L))

    Column(
        modifier = modifier
            .fillMaxSize()
            .consumeWindowInsets(contentPadding)
            .verticalScroll(rememberScrollState())
            .padding(contentPadding)
            .padding(dimens.spacingMd)
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.fillMaxWidth()
        ) {
            IconButton(onClick = onBack) {
                Icon(
                    imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                    contentDescription = stringResource(R.string.action_back),
                    tint = MaterialTheme.colorScheme.onBackground
                )
            }
            Text(
                text = stringResource(R.string.storage_title),
                style = MaterialTheme.typography.headlineLarge,
                color = MaterialTheme.colorScheme.onBackground
            )
        }

        Spacer(modifier = Modifier.height(dimens.spacingMd))

        if (state.isLoading) {
            if (showLoadingIndicator) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(dimens.spacingXl),
                    contentAlignment = Alignment.Center
                ) {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(dimens.spacingSm)
                    ) {
                        CircularProgressIndicator(
                            color = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(dimens.iconSizeLg)
                        )
                        Text(
                            text = stringResource(R.string.storage_loading),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }
            return@Column
        }

        // Общая сводка занятой памяти
        AppCard(modifier = Modifier.fillMaxWidth()) {
            Text(
                text = stringResource(R.string.storage_total_label),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Spacer(modifier = Modifier.height(dimens.spacingXs))
            Text(
                text = formatSize(state.totalBytes),
                style = MaterialTheme.typography.headlineMedium,
                color = MaterialTheme.colorScheme.primary
            )
            Spacer(modifier = Modifier.height(dimens.spacingSm))
            SummaryBreakdownRow(
                label = stringResource(R.string.storage_playlists_section),
                value = formatSize(state.catalogUniqueBytes)
            )
            SummaryBreakdownRow(
                label = stringResource(R.string.storage_youtube_section),
                value = formatSize(state.youtubeUniqueBytes)
            )
            if (state.pluginInstalled) {
                SummaryBreakdownRow(
                    label = stringResource(R.string.storage_plugin_section),
                    value = state.pluginSizeBytes?.let(::formatSize)
                        ?: stringResource(R.string.storage_plugin_installed_unknown)
                )
            }
            SummaryBreakdownRow(
                label = stringResource(R.string.storage_cache_section),
                value = formatSize(state.cacheBytes)
            )
        }

        // 1. Плагин YouTube
        StorageSectionHeader(R.string.storage_plugin_section)
        AppCard(modifier = Modifier.fillMaxWidth()) {
            if (state.pluginInstalled) {
                Text(
                    text = state.pluginSizeBytes?.let {
                        stringResource(R.string.storage_plugin_installed, formatSize(it))
                    } ?: stringResource(R.string.storage_plugin_installed_unknown),
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onSurface
                )
                Spacer(modifier = Modifier.height(dimens.spacingXs))
                Text(
                    text = stringResource(R.string.storage_plugin_note),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(modifier = Modifier.height(dimens.spacingSm))
                AppOutlinedButton(
                    text = stringResource(R.string.youtube_manage_plugin),
                    onClick = {
                        openPluginFailed = !PlatformCompat.openPackageDetailsSettings(context, PLUGIN_PACKAGE)
                    },
                    enabled = !state.isBusy,
                    modifier = Modifier.fillMaxWidth()
                )
                if (openPluginFailed) {
                    Spacer(modifier = Modifier.height(dimens.spacingXs))
                    Text(
                        text = stringResource(R.string.link_open_failed),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error
                    )
                }
            } else {
                Text(
                    text = stringResource(R.string.storage_plugin_missing),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }

        // 2. Скачанные плейлисты
        StorageSectionHeader(R.string.storage_playlists_section)
        AppCard(modifier = Modifier.fillMaxWidth()) {
            if (state.playlists.isEmpty()) {
                Text(
                    text = stringResource(R.string.storage_playlists_empty),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            } else {
                state.playlists.forEachIndexed { index, playlist ->
                    if (index > 0) {
                        HorizontalDivider(
                            color = MaterialTheme.colorScheme.outline,
                            modifier = Modifier.padding(vertical = dimens.spacingXs)
                        )
                    }
                    val trackCountText = pluralStringResource(
                        R.plurals.playlist_track_count,
                        playlist.downloadedTrackCount,
                        playlist.downloadedTrackCount
                    )
                    StorageDeletableRow(
                        title = playlist.title,
                        subtitle = stringResource(
                            R.string.storage_playlist_meta,
                            trackCountText,
                            formatSize(playlist.sizeBytes)
                        ),
                        enabled = !state.isBusy,
                        onDelete = { confirmAction = StorageConfirmAction.DeletePlaylist(playlist) }
                    )
                }
                if (state.playlists.size > 1) {
                    Spacer(modifier = Modifier.height(dimens.spacingSm))
                    AppOutlinedButton(
                        text = stringResource(R.string.storage_delete_all_playlists),
                        icon = Icons.Default.Delete,
                        enabled = !state.isBusy,
                        onClick = { confirmAction = StorageConfirmAction.DeleteAllPlaylists },
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            }
        }

        // 3. Отдельные скачанные треки каталога
        StorageSectionHeader(R.string.storage_tracks_section)
        AppCard(modifier = Modifier.fillMaxWidth()) {
            val hasStandalone = state.standaloneTracks.isNotEmpty()
            val hasOther = state.otherCatalogFilesCount > 0
            if (!hasStandalone && !hasOther) {
                Text(
                    text = stringResource(R.string.storage_tracks_empty),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            } else {
                state.standaloneTracks.forEachIndexed { index, track ->
                    if (index > 0) {
                        HorizontalDivider(
                            color = MaterialTheme.colorScheme.outline,
                            modifier = Modifier.padding(vertical = dimens.spacingXs)
                        )
                    }
                    StorageDeletableRow(
                        title = track.title,
                        subtitle = formatSize(track.sizeBytes),
                        enabled = !state.isBusy,
                        onDelete = { confirmAction = StorageConfirmAction.DeleteTrack(track) }
                    )
                }
                if (hasOther) {
                    if (hasStandalone) {
                        HorizontalDivider(
                            color = MaterialTheme.colorScheme.outline,
                            modifier = Modifier.padding(vertical = dimens.spacingXs)
                        )
                    }
                    val countText = pluralStringResource(
                        R.plurals.playlist_track_count,
                        state.otherCatalogFilesCount,
                        state.otherCatalogFilesCount
                    )
                    StorageDeletableRow(
                        title = stringResource(R.string.storage_other_downloads),
                        subtitle = stringResource(
                            R.string.storage_playlist_meta,
                            countText,
                            formatSize(state.otherCatalogBytes)
                        ),
                        enabled = !state.isBusy,
                        onDelete = { confirmAction = StorageConfirmAction.DeleteOtherCatalog }
                    )
                }
                if (state.standaloneTracks.size + (if (hasOther) 1 else 0) > 1) {
                    Spacer(modifier = Modifier.height(dimens.spacingSm))
                    AppOutlinedButton(
                        text = stringResource(R.string.storage_delete_all_tracks),
                        icon = Icons.Default.Delete,
                        enabled = !state.isBusy,
                        onClick = { confirmAction = StorageConfirmAction.DeleteAllTracks },
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            }
        }

        // 4. Треки с YouTube
        StorageSectionHeader(R.string.storage_youtube_section)
        AppCard(modifier = Modifier.fillMaxWidth()) {
            val hasYouTube = state.youtubeTracks.isNotEmpty()
            val hasOtherYouTube = state.otherYouTubeFilesCount > 0
            if (!hasYouTube && !hasOtherYouTube) {
                Text(
                    text = stringResource(R.string.storage_youtube_empty),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            } else {
                state.youtubeTracks.forEachIndexed { index, track ->
                    if (index > 0) {
                        HorizontalDivider(
                            color = MaterialTheme.colorScheme.outline,
                            modifier = Modifier.padding(vertical = dimens.spacingXs)
                        )
                    }
                    StorageDeletableRow(
                        title = track.title,
                        subtitle = formatSize(track.sizeBytes),
                        enabled = !state.isBusy,
                        onDelete = { confirmAction = StorageConfirmAction.DeleteYouTube(track) }
                    )
                }
                if (hasOtherYouTube) {
                    if (hasYouTube) {
                        HorizontalDivider(
                            color = MaterialTheme.colorScheme.outline,
                            modifier = Modifier.padding(vertical = dimens.spacingXs)
                        )
                    }
                    val countText = pluralStringResource(
                        R.plurals.playlist_track_count,
                        state.otherYouTubeFilesCount,
                        state.otherYouTubeFilesCount
                    )
                    StorageDeletableRow(
                        title = stringResource(R.string.storage_other_youtube_files),
                        subtitle = stringResource(
                            R.string.storage_playlist_meta,
                            countText,
                            formatSize(state.otherYouTubeBytes)
                        ),
                        enabled = !state.isBusy,
                        onDelete = { confirmAction = StorageConfirmAction.DeleteOtherYouTube }
                    )
                }
                if (state.youtubeTracks.size + (if (hasOtherYouTube) 1 else 0) > 1) {
                    Spacer(modifier = Modifier.height(dimens.spacingSm))
                    AppOutlinedButton(
                        text = stringResource(R.string.storage_delete_all_youtube),
                        icon = Icons.Default.Delete,
                        enabled = !state.isBusy,
                        onClick = { confirmAction = StorageConfirmAction.DeleteAllYouTube },
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            }
        }

        // 5. Кеш приложения
        StorageSectionHeader(R.string.storage_cache_section)
        AppCard(modifier = Modifier.fillMaxWidth()) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = formatSize(state.cacheBytes),
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    Text(
                        text = stringResource(R.string.storage_cache_desc),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
            Spacer(modifier = Modifier.height(dimens.spacingSm))
            AppOutlinedButton(
                text = stringResource(R.string.storage_cache_clear),
                enabled = !state.isBusy && state.cacheBytes > 0L,
                onClick = viewModel::clearCache,
                modifier = Modifier.fillMaxWidth()
            )
        }
    }

    val pending = confirmAction
    if (pending != null) {
        val (title, message, onConfirm) = when (pending) {
            is StorageConfirmAction.DeletePlaylist -> Triple(
                stringResource(R.string.storage_delete_playlist_title),
                stringResource(
                    R.string.storage_delete_playlist_message,
                    pending.item.title,
                    formatSize(pending.item.sizeBytes)
                ),
                { viewModel.deletePlaylistDownloads(pending.item) }
            )

            StorageConfirmAction.DeleteAllPlaylists -> Triple(
                stringResource(R.string.storage_delete_playlist_title),
                stringResource(
                    R.string.storage_delete_all_playlists_message,
                    formatSize(state.playlistsUniqueBytes)
                ),
                viewModel::deleteAllPlaylistsDownloads
            )

            is StorageConfirmAction.DeleteTrack -> Triple(
                stringResource(R.string.storage_delete_track_title),
                stringResource(
                    R.string.storage_delete_track_message,
                    pending.item.title,
                    formatSize(pending.item.sizeBytes)
                ),
                { viewModel.deleteStandaloneTrackDownload(pending.item) }
            )

            StorageConfirmAction.DeleteOtherCatalog -> Triple(
                stringResource(R.string.storage_delete_track_title),
                stringResource(
                    R.string.storage_delete_all_tracks_message,
                    formatSize(state.otherCatalogBytes)
                ),
                viewModel::deleteOtherCatalogFiles
            )

            StorageConfirmAction.DeleteAllTracks -> Triple(
                stringResource(R.string.storage_delete_track_title),
                stringResource(
                    R.string.storage_delete_all_tracks_message,
                    formatSize(
                        state.standaloneTracks.sumOf { it.sizeBytes } + state.otherCatalogBytes
                    )
                ),
                viewModel::deleteAllStandaloneAndOtherTracks
            )

            is StorageConfirmAction.DeleteYouTube -> Triple(
                stringResource(R.string.storage_delete_youtube_title),
                stringResource(
                    R.string.storage_delete_youtube_message,
                    pending.item.title,
                    formatSize(pending.item.sizeBytes)
                ),
                { viewModel.deleteYouTubeTrack(pending.item) }
            )

            StorageConfirmAction.DeleteOtherYouTube -> Triple(
                stringResource(R.string.storage_delete_youtube_title),
                stringResource(
                    R.string.storage_delete_all_youtube_message,
                    formatSize(state.otherYouTubeBytes)
                ),
                viewModel::deleteOtherYouTubeFiles
            )

            StorageConfirmAction.DeleteAllYouTube -> Triple(
                stringResource(R.string.storage_delete_youtube_title),
                stringResource(
                    R.string.storage_delete_all_youtube_message,
                    formatSize(state.youtubeUniqueBytes)
                ),
                viewModel::deleteAllYouTube
            )
        }
        AppConfirmDialog(
            title = title,
            message = message,
            confirmLabel = stringResource(R.string.download_delete_confirm),
            onConfirm = {
                confirmAction = null
                onConfirm()
            },
            onDismiss = { confirmAction = null }
        )
    }
}

@Composable
private fun StorageSectionHeader(@StringRes title: Int) {
    val dimens = AppTheme.dimens
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = dimens.spacingSm)
            .heightIn(min = dimens.minTouchTarget),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = stringResource(title),
            style = MaterialTheme.typography.titleLarge,
            color = MaterialTheme.colorScheme.primary,
            modifier = Modifier.padding(vertical = dimens.spacingSm)
        )
    }
}

@Composable
private fun SummaryBreakdownRow(label: String, value: String) {
    val dimens = AppTheme.dimens
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = dimens.spacingXs),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.weight(1f),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
        Spacer(modifier = Modifier.width(dimens.spacingSm))
        Text(
            text = value,
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.onSurface
        )
    }
}

@Composable
private fun StorageDeletableRow(
    title: String,
    subtitle: String,
    enabled: Boolean,
    onDelete: () -> Unit
) {
    val dimens = AppTheme.dimens
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = dimens.minTouchTarget),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
        Spacer(modifier = Modifier.width(dimens.spacingXs))
        IconButton(
            onClick = onDelete,
            enabled = enabled
        ) {
            Icon(
                imageVector = Icons.Default.Delete,
                contentDescription = stringResource(R.string.storage_delete_item_cd, title),
                tint = MaterialTheme.colorScheme.onErrorContainer,
                modifier = Modifier.size(dimens.iconSizeSm)
            )
        }
    }
}
