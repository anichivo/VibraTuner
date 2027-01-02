package com.personal.vibratuner.ui.music

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.pager.PagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Save
import androidx.compose.material.icons.filled.Shuffle
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.personal.vibratuner.R
import com.personal.vibratuner.audio.generator.GeneratorPreset
import com.personal.vibratuner.audio.generator.GeneratorSettings
import com.personal.vibratuner.audio.generator.LIVE_GENERATOR_URI
import com.personal.vibratuner.audio.generator.Rhythm
import com.personal.vibratuner.audio.generator.Signal
import com.personal.vibratuner.data.local.db.TrackEntity
import com.personal.vibratuner.data.local.db.TrackSource
import com.personal.vibratuner.data.local.generated.GeneratedTrack
import com.personal.vibratuner.theme.AppTheme
import com.personal.vibratuner.ui.components.AppCard
import com.personal.vibratuner.ui.components.AppConfirmDialog
import com.personal.vibratuner.ui.components.AppMenuItem
import com.personal.vibratuner.ui.components.AppOutlinedButton
import com.personal.vibratuner.ui.components.AppOverflowMenuButton
import com.personal.vibratuner.ui.components.AppPrimaryButton
import com.personal.vibratuner.ui.components.CompactLabels
import com.personal.vibratuner.ui.components.EmptyStateView
import com.personal.vibratuner.ui.components.MusicPageHeader
import com.personal.vibratuner.ui.components.TrackPlaybackIndicator
import com.personal.vibratuner.ui.components.formatTrackSubtitle
import com.personal.vibratuner.ui.components.rememberRelativeTimeNowMs
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

private val SignalDisplayOrder = listOf(Signal.LOW, Signal.SUB, Signal.HIGH, Signal.NOISE)

private val Signal.label get() = when (this) {
    Signal.LOW -> R.string.generator_low
    Signal.HIGH -> R.string.generator_high
    Signal.SUB -> R.string.generator_sub
    Signal.NOISE -> R.string.generator_noise
}

private val Rhythm.label get() = when (this) {
    Rhythm.GROOVE -> R.string.generator_groove
    Rhythm.BEATS -> R.string.generator_beats
    Rhythm.HITS -> R.string.generator_hits
    Rhythm.RANDOM -> R.string.generator_random
    Rhythm.CONTINUOUS -> R.string.generator_continuous
}

private val GeneratorPreset.label get() = when (this) {
    GeneratorPreset.PULSE -> R.string.generator_pulse
    GeneratorPreset.DEEP -> R.string.generator_deep
    GeneratorPreset.RUSH -> R.string.generator_rush
    GeneratorPreset.CHAOS -> R.string.generator_chaos
    GeneratorPreset.DRONE -> R.string.generator_drone
    GeneratorPreset.TONE -> R.string.generator_tone
}

@Composable
private fun trackName(settings: GeneratorSettings): String = with(settings) {
    val sound = stringResource(signal.label)
    val tone = if (signal == Signal.NOISE) sound else stringResource(
        R.string.generator_tone_name, sound, stringResource(R.string.generator_hz, hz)
    )
    val pattern = when (rhythm) {
        Rhythm.CONTINUOUS -> return tone
        Rhythm.RANDOM -> stringResource(R.string.generator_random_name, minGapMs, maxGapMs)
        Rhythm.GROOVE -> stringResource(R.string.generator_groove_name, bpm)
        else -> stringResource(
            R.string.generator_tone_name, stringResource(rhythm.label),
            stringResource(R.string.generator_bpm, bpm)
        )
    }
    stringResource(R.string.generator_rhythm_name, tone, pattern)
}

internal fun generatedTracksNewestFirst(tracks: List<TrackEntity>): List<TrackEntity> =
    tracks.filter { it.source == TrackSource.GENERATED.value }
        .sortedWith(compareByDescending<TrackEntity> { it.dateAdded }.thenByDescending { it.id })

@Composable
internal fun GeneratorPage(
    listState: LazyListState,
    pagerState: PagerState,
    contentPadding: PaddingValues,
    viewModel: MusicViewModel
) {
    val settings by viewModel.generatorSettings.collectAsStateWithLifecycle()
    val saving by viewModel.generatorSaving.collectAsStateWithLifecycle()
    val editingTrackId by viewModel.editingGeneratedTrackId.collectAsStateWithLifecycle()
    val generatedTracks by viewModel.generatedTracks.collectAsStateWithLifecycle()
    val activePlayback by viewModel.activeTrackPlayback.collectAsStateWithLifecycle(ActiveTrackPlayback())
    val isGeneratorVisible by remember(pagerState) {
        derivedStateOf { pagerState.currentPage == MusicTab.GENERATOR.ordinal }
    }
    val nowMs = rememberRelativeTimeNowMs(enabled = isGeneratorVisible && generatedTracks.isNotEmpty())
    val playing = activePlayback.uri == LIVE_GENERATOR_URI && activePlayback.isPlaying
    val editingTrack = remember(generatedTracks, editingTrackId) {
        generatedTracks.firstOrNull { it.id == editingTrackId }
    }
    var showSettings by rememberSaveable { mutableStateOf(false) }
    var deleteTarget by remember { mutableStateOf<TrackEntity?>(null) }
    val scope = rememberCoroutineScope()
    val title = trackName(settings)
    val dimens = AppTheme.dimens
    val layoutDirection = LocalLayoutDirection.current
    val horizontalStart = contentPadding.calculateStartPadding(layoutDirection)
    val horizontalEnd = contentPadding.calculateEndPadding(layoutDirection)
    val change = viewModel::changeGenerator

    Column(
        modifier = Modifier
            .fillMaxSize()
            .clipToBounds()
            .background(MaterialTheme.colorScheme.background)
    ) {
        // Закреплённый баннер режима редактирования: всегда остаётся на виду при
        // прокрутке настроек и списка треков, чтобы состояние было очевидно.
        AnimatedVisibility(
            visible = editingTrack != null,
            enter = fadeIn() + expandVertically(),
            exit = fadeOut() + shrinkVertically()
        ) {
            if (editingTrack != null) {
                Column(
                    modifier = Modifier.padding(
                        start = horizontalStart,
                        end = horizontalEnd
                    )
                ) {
                    EditingTrackBanner(
                        title = editingTrack.title,
                        onClose = viewModel::clearEditingGeneratedTrack
                    )
                    Spacer(Modifier.height(dimens.spacingSm))
                }
            }
        }

        LazyColumn(
            state = listState,
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f),
            contentPadding = PaddingValues(
                start = horizontalStart,
                end = horizontalEnd,
                bottom = contentPadding.calculateBottomPadding() + dimens.spacingMd
            ),
            verticalArrangement = Arrangement.spacedBy(dimens.spacingSm)
        ) {
            item(key = "generator_title", contentType = "section_title") {
                MusicPageHeader(R.string.generator_sound)
            }
            item(key = "sound", contentType = "sound_card") {
                AppCard(
                    modifier = Modifier.fillMaxWidth(),
                    borderColor = if (editingTrack != null) MaterialTheme.colorScheme.primary
                        else MaterialTheme.colorScheme.outline
                ) {
                    SoundControls(
                        settings = settings,
                        playing = playing,
                        onTogglePlay = viewModel::toggleGenerator,
                        onSettings = { showSettings = true },
                        change = change
                    )
                    Spacer(Modifier.height(dimens.spacingSm))
                    if (editingTrack != null) {
                        AppPrimaryButton(
                            text = stringResource(R.string.generator_save_changes),
                            icon = Icons.Default.Save,
                            onClick = { viewModel.updateGeneratedTrack(editingTrack, settings, title) },
                            enabled = !saving,
                            modifier = Modifier.fillMaxWidth()
                        )
                        Spacer(Modifier.height(dimens.spacingSm))
                        AppOutlinedButton(
                            text = stringResource(R.string.generator_save_as_new),
                            onClick = { viewModel.saveGeneratedTrack(settings, title) },
                            enabled = !saving,
                            modifier = Modifier.fillMaxWidth()
                        )
                    } else {
                        AppOutlinedButton(
                            text = stringResource(R.string.generator_save),
                            icon = Icons.Default.Save,
                            onClick = { viewModel.saveGeneratedTrack(settings, title) },
                            enabled = !saving,
                            modifier = Modifier.fillMaxWidth()
                        )
                    }
                }
            }

            if (generatedTracks.isEmpty()) {
                item(key = "generated_tracks_empty", contentType = "empty_state") {
                    EmptyStateView(
                        icon = Icons.Default.GraphicEq,
                        title = stringResource(R.string.playlist_generated_name),
                        description = stringResource(R.string.generator_saved_tracks_empty)
                    )
                }
            } else {
                item(key = "generated_tracks_header", contentType = "section_title") {
                    MusicPageHeader(R.string.playlist_generated_name)
                }
                items(
                    items = generatedTracks,
                    key = { "generated_${it.id}" },
                    contentType = { "generated_track_row" }
                ) { track ->
                    val isActive = activePlayback.uri == track.uri
                    val isEditing = track.id == editingTrackId
                    val editable = remember(track.uri) { GeneratedTrack.settings(track.uri) != null }
                    GeneratedTrackRow(
                        track = track,
                        nowMs = nowMs,
                        isActive = isActive,
                        isPlaying = isActive && activePlayback.isPlaying && isGeneratorVisible,
                        isEditing = isEditing,
                        editable = editable,
                        onPlayToggle = { viewModel.onTrackRowClick(track) },
                        onSelectForEdit = {
                            viewModel.selectGeneratedTrack(track)
                            scope.launch { listState.scrollToItem(0) }
                        },
                        onExitEdit = viewModel::clearEditingGeneratedTrack,
                        onDeleteClick = { deleteTarget = track }
                    )
                }
            }
        }
    }

    if (showSettings) {
        GeneratorSettingsSheet(
            settings = settings,
            playing = playing,
            change = change,
            onTogglePlay = viewModel::toggleGenerator,
            onDismiss = { showSettings = false }
        )
    }

    val trackToDelete = deleteTarget
    if (trackToDelete != null) {
        AppConfirmDialog(
            title = stringResource(R.string.track_delete_title),
            message = stringResource(R.string.generator_delete_message, trackToDelete.title),
            confirmLabel = stringResource(R.string.action_delete_track),
            onConfirm = {
                deleteTarget = null
                viewModel.onDeleteTrack(trackToDelete)
            },
            onDismiss = { deleteTarget = null }
        )
    }
}

@Composable
private fun EditingTrackBanner(
    title: String,
    onClose: () -> Unit
) {
    val dimens = AppTheme.dimens
    val colors = MaterialTheme.colorScheme
    Surface(
        shape = RoundedCornerShape(dimens.radiusMd),
        color = colors.surfaceContainerHighest,
        border = BorderStroke(dimens.soundPickerSelectedBorderWidth, colors.primary),
        modifier = Modifier.fillMaxWidth()
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(
                    start = dimens.spacingMd,
                    end = dimens.spacingXs,
                    top = dimens.spacingXs,
                    bottom = dimens.spacingXs
                ),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(
                imageVector = Icons.Default.Edit,
                contentDescription = null,
                tint = colors.primary,
                modifier = Modifier.size(dimens.iconSizeSm)
            )
            Spacer(Modifier.width(dimens.spacingSm))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = stringResource(R.string.generator_editing_banner_title),
                    style = MaterialTheme.typography.labelMedium,
                    color = colors.primary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = title,
                    style = MaterialTheme.typography.bodyMedium,
                    color = colors.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            TextButton(
                onClick = onClose,
                modifier = Modifier.heightIn(min = dimens.minTouchTarget)
            ) {
                Text(
                    text = stringResource(R.string.generator_editing_exit),
                    style = MaterialTheme.typography.labelLarge,
                    color = colors.primary
                )
            }
        }
    }
}

@Composable
private fun GeneratedTrackRow(
    track: TrackEntity,
    nowMs: Long,
    isActive: Boolean,
    isPlaying: Boolean,
    isEditing: Boolean,
    editable: Boolean,
    onPlayToggle: () -> Unit,
    onSelectForEdit: () -> Unit,
    onExitEdit: () -> Unit,
    onDeleteClick: () -> Unit
) {
    val dimens = AppTheme.dimens
    val colors = MaterialTheme.colorScheme
    val shape = RoundedCornerShape(dimens.radiusMd)
    val subtitle = formatTrackSubtitle(track.durationMs, track.dateAdded, nowMs)
    val editMenuLabel = stringResource(
        if (isEditing) R.string.generator_editing_exit_menu else R.string.generator_menu_edit
    )
    val deleteMenuLabel = stringResource(R.string.action_delete_track)

    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .clip(shape)
            .clickable(
                role = Role.Button,
                onClick = onPlayToggle
            ),
        shape = shape,
        color = if (isActive || isEditing) colors.surfaceContainerHighest else colors.surfaceContainer,
        border = BorderStroke(
            width = if (isEditing) dimens.soundPickerSelectedBorderWidth else dimens.cardBorderWidth,
            color = if (isActive || isEditing) colors.primary else colors.outline
        )
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(
                    start = dimens.spacingMd,
                    end = dimens.spacingXs,
                    top = dimens.spacingSm,
                    bottom = dimens.spacingSm
                ),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(
                modifier = Modifier.size(dimens.trackIconContainerSize),
                contentAlignment = Alignment.Center
            ) {
                TrackPlaybackIndicator(
                    isActive = isActive,
                    isPlaying = isPlaying
                )
            }
            Spacer(Modifier.width(dimens.spacingSm))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = track.title,
                    style = MaterialTheme.typography.titleMedium,
                    color = if (isActive) colors.primary else colors.onSurface,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
                if (subtitle != null) {
                    Text(
                        text = subtitle,
                        style = MaterialTheme.typography.bodyMedium,
                        color = colors.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                if (isEditing) {
                    Text(
                        text = stringResource(R.string.generator_track_selected),
                        style = MaterialTheme.typography.labelSmall,
                        color = colors.primary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
            AppOverflowMenuButton(
                contentDescription = stringResource(R.string.action_track_menu),
                itemsProvider = {
                    buildList {
                        if (editable) {
                            add(
                                AppMenuItem(
                                    label = editMenuLabel,
                                    onClick = if (isEditing) onExitEdit else onSelectForEdit
                                )
                            )
                        }
                        add(
                            AppMenuItem(
                                label = deleteMenuLabel,
                                destructive = true,
                                onClick = onDeleteClick
                            )
                        )
                    }
                }
            )
        }
    }
}

@Composable
private fun SoundControls(
    settings: GeneratorSettings,
    playing: Boolean,
    onTogglePlay: () -> Unit,
    onSettings: () -> Unit,
    change: (GeneratorSettings) -> Unit
) = with(settings) {
    val dims = AppTheme.dimens
    var randomized by remember { mutableStateOf<GeneratorSettings?>(null) }
    val scale = remember { Animatable(1f) }
    val onRandomize: () -> Unit = {
        val next = settings.randomize()
        change(next)
        randomized = next
    }
    LaunchedEffect(randomized) {
        if (randomized == null) return@LaunchedEffect
        scale.snapTo(0.95f)
        scale.animateTo(1f, tween(220))
        delay(700)
        randomized = null
    }
    val ready = randomized == settings
    val shuffleIcon = if (ready) Icons.Default.Check else Icons.Default.Shuffle
    val confirmation = stringResource(R.string.generator_randomized)
    val feedback = Modifier.graphicsLayer {
        scaleX = scale.value
        scaleY = scale.value
    }.semantics {
        liveRegion = LiveRegionMode.Polite
        if (ready) stateDescription = confirmation
    }
    Choices(SignalDisplayOrder, signal, { it.label }) {
        if (it != signal) {
            change(copy(signal = it, hz = it.initialHz))
        }
    }
    Spacer(Modifier.height(dims.spacingMd))
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val stacked = maxWidth < dims.generatorModesMinWidth * LocalDensity.current.fontScale
        if (stacked) {
            Column(verticalArrangement = Arrangement.spacedBy(dims.spacingSm)) {
                AppOutlinedButton(
                    text = stringResource(R.string.generator_shuffle),
                    icon = shuffleIcon,
                    modifier = Modifier.fillMaxWidth().then(feedback),
                    onClick = onRandomize
                )
                AppOutlinedButton(
                    text = stringResource(R.string.generator_settings),
                    icon = Icons.Default.Tune,
                    modifier = Modifier.fillMaxWidth(),
                    onClick = onSettings
                )
            }
        } else {
            Row(
                Modifier.fillMaxWidth().height(IntrinsicSize.Min),
                horizontalArrangement = Arrangement.spacedBy(dims.spacingSm)
            ) {
                GenerationAction(
                    text = stringResource(R.string.generator_shuffle_tile),
                    icon = shuffleIcon,
                    modifier = Modifier.weight(1f).then(feedback),
                    onClick = onRandomize
                )
                GenerationAction(
                    text = stringResource(R.string.generator_settings_tile),
                    icon = Icons.Default.Tune,
                    modifier = Modifier.weight(1f),
                    onClick = onSettings
                )
            }
        }
    }
    Spacer(Modifier.height(dims.spacingMd))
    AppPrimaryButton(
        text = stringResource(if (playing) R.string.generator_stop else R.string.generator_listen),
        icon = if (playing) Icons.Default.Stop else Icons.Default.PlayArrow,
        modifier = Modifier.fillMaxWidth(),
        onClick = onTogglePlay
    )
}

@Composable
private fun GenerationAction(text: String, icon: ImageVector, modifier: Modifier, onClick: () -> Unit) {
    val dims = AppTheme.dimens
    val colors = MaterialTheme.colorScheme
    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(dims.radiusMd),
        color = colors.surfaceContainerHighest,
        modifier = modifier.fillMaxHeight().heightIn(min = dims.minTouchTarget)
    ) {
        Column(
            modifier = Modifier.padding(dims.spacingSm),
            verticalArrangement = Arrangement.spacedBy(dims.spacingXs, Alignment.CenterVertically),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Icon(icon, null, Modifier.size(dims.iconSizeMd), tint = colors.primary)
            Text(text, style = MaterialTheme.typography.labelLarge, textAlign = TextAlign.Center)
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun GeneratorSettingsSheet(
    settings: GeneratorSettings,
    playing: Boolean,
    change: (GeneratorSettings) -> Unit,
    onTogglePlay: () -> Unit,
    onDismiss: () -> Unit
) = with(settings) {
    val dimens = AppTheme.dimens
    val scroll = rememberScrollState()
    val density = LocalDensity.current
    var minContentHeight by remember { mutableStateOf(Dp.Unspecified) }
    // Укоротившийся список не должен сбрасывать прокрутку под нажатой кнопкой.
    val select: (GeneratorSettings) -> Unit = {
        minContentHeight = with(density) { (scroll.viewportSize + scroll.value).toDp() }
        change(it)
    }
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
        contentWindowInsets = { WindowInsets.navigationBars.union(WindowInsets.displayCutout) }
    ) {
        Column(Modifier.fillMaxHeight(dimens.generatorSheetHeightFraction)) {
            Column(
                Modifier.fillMaxWidth().weight(1f)
                    .verticalScroll(scroll).heightIn(min = minContentHeight)
                    .padding(horizontal = dimens.spacingMd),
                verticalArrangement = Arrangement.spacedBy(dimens.spacingSm)
            ) {
                Text(stringResource(R.string.generator_settings), style = MaterialTheme.typography.titleLarge)
                PresetsCard(settings, select)
                AppCard(Modifier.fillMaxWidth()) {
                    Text(stringResource(R.string.generator_rhythm), style = MaterialTheme.typography.titleMedium)
                    Spacer(Modifier.height(dimens.spacingSm))
                    RhythmChoices(selected = rhythm) { select(copy(rhythm = it)) }
                }
                if (signal != Signal.NOISE) {
                    AppCard(Modifier.fillMaxWidth()) { ToneControls(settings, change) }
                }
                if (rhythm != Rhythm.CONTINUOUS) RhythmCard(settings, change)
            }
            CompactLabels {
                Row(
                    Modifier.fillMaxWidth().padding(dimens.spacingMd),
                    horizontalArrangement = Arrangement.spacedBy(dimens.spacingSm)
                ) {
                    val buttonPadding = PaddingValues(dimens.spacingSm)
                    AppOutlinedButton(
                        text = stringResource(if (playing) R.string.generator_stop else R.string.generator_listen),
                        icon = when {
                            density.fontScale > 1.5f -> null
                            playing -> Icons.Default.Stop
                            else -> Icons.Default.PlayArrow
                        },
                        contentPadding = buttonPadding,
                        onClick = onTogglePlay,
                        modifier = Modifier.weight(1f)
                    )
                    AppPrimaryButton(
                        text = stringResource(R.string.dialog_done), onClick = onDismiss,
                        contentPadding = buttonPadding,
                        modifier = Modifier.weight(1f)
                    )
                }
            }
        }
    }
}

@Composable
private fun ToneControls(settings: GeneratorSettings, change: (GeneratorSettings) -> Unit) = with(settings) {
    val dimens = AppTheme.dimens
    Column(verticalArrangement = Arrangement.spacedBy(dimens.spacingSm)) {
        GeneratorControl(
            label = stringResource(R.string.generator_frequency),
            valueLabel = stringResource(R.string.generator_hz, hz),
            value = hz,
            range = signal.range,
            minLabel = stringResource(R.string.generator_hz, signal.range.first),
            maxLabel = stringResource(R.string.generator_hz, signal.range.last),
            logarithmic = signal == Signal.HIGH
        ) { change(copy(hz = it)) }
        if (signal.isBass) {
            GeneratorControl(
                label = stringResource(R.string.generator_motion),
                valueLabel = if (motion == 0) stringResource(R.string.generator_fixed)
                else stringResource(R.string.generator_semitones, motion),
                value = motion,
                range = GeneratorSettings.MOTION,
                minLabel = stringResource(R.string.generator_fixed),
                maxLabel = stringResource(R.string.generator_semitones, GeneratorSettings.MOTION.last)
            ) { change(copy(motion = it)) }
        }
    }
}

@Composable
private fun PresetsCard(settings: GeneratorSettings, change: (GeneratorSettings) -> Unit) {
    val dimens = AppTheme.dimens
    val selectedPreset = remember(settings) {
        GeneratorPreset.entries.find { it.matches(settings) }
    }
    AppCard(Modifier.fillMaxWidth()) {
        Text(
            text = stringResource(R.string.generator_presets),
            style = MaterialTheme.typography.titleMedium,
            color = MaterialTheme.colorScheme.onSurface
        )
        Spacer(Modifier.height(dimens.spacingSm))
        Choices(
            options = GeneratorPreset.entries,
            selected = selectedPreset,
            label = { it.label },
            columns = 3
        ) { change(it.applyTo(settings)) }
    }
}

@Composable
private fun RhythmCard(settings: GeneratorSettings, change: (GeneratorSettings) -> Unit) = with(settings) {
    val dimens = AppTheme.dimens
    AppCard(Modifier.fillMaxWidth()) {
        Column(verticalArrangement = Arrangement.spacedBy(dimens.spacingSm)) {
            when (rhythm) {
                Rhythm.RANDOM -> {
                    GeneratorControl(
                        label = stringResource(R.string.generator_min_gap),
                        valueLabel = stringResource(R.string.generator_ms, minGapMs),
                        value = minGapMs,
                        range = GeneratorSettings.GAP,
                        minLabel = stringResource(R.string.generator_ms, GeneratorSettings.GAP.first),
                        maxLabel = stringResource(R.string.generator_ms, GeneratorSettings.GAP.last),
                        logarithmic = true
                    ) { change(copy(minGapMs = it, maxGapMs = maxOf(it, maxGapMs))) }
                    GeneratorControl(
                        label = stringResource(R.string.generator_max_gap),
                        valueLabel = stringResource(R.string.generator_ms, maxGapMs),
                        value = maxGapMs,
                        range = GeneratorSettings.GAP,
                        minLabel = stringResource(R.string.generator_ms, GeneratorSettings.GAP.first),
                        maxLabel = stringResource(R.string.generator_ms, GeneratorSettings.GAP.last),
                        logarithmic = true
                    ) { change(copy(maxGapMs = it, minGapMs = minOf(it, minGapMs))) }
                }
                else -> GeneratorControl(
                    label = stringResource(R.string.generator_tempo),
                    valueLabel = stringResource(R.string.generator_bpm, bpm),
                    value = bpm,
                    range = GeneratorSettings.TEMPO,
                    minLabel = stringResource(R.string.generator_bpm, GeneratorSettings.TEMPO.first),
                    maxLabel = stringResource(R.string.generator_bpm, GeneratorSettings.TEMPO.last)
                ) { change(copy(bpm = it)) }
            }
            PercentControl(R.string.generator_length, length, GeneratorSettings.LENGTH) {
                change(copy(length = it))
            }
            if (rhythm == Rhythm.GROOVE) {
                PercentControl(R.string.generator_variety, variety) { change(copy(variety = it)) }
                PercentControl(R.string.generator_drums, percussion) { change(copy(percussion = it)) }
            }
        }
    }
}

@Composable
private fun RhythmChoices(selected: Rhythm, onSelect: (Rhythm) -> Unit) {
    val dims = AppTheme.dimens
    val scale = LocalDensity.current.fontScale
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val rows = when {
            maxWidth < dims.generatorModesMinWidth * scale -> Rhythm.entries.map { listOf(it) }
            maxWidth < dims.generatorRhythmRowWidth * scale -> listOf(
                listOf(Rhythm.GROOVE, Rhythm.BEATS),
                listOf(Rhythm.HITS, Rhythm.RANDOM),
                listOf(Rhythm.CONTINUOUS)
            )
            else -> listOf(
                listOf(Rhythm.GROOVE, Rhythm.BEATS, Rhythm.HITS),
                listOf(Rhythm.RANDOM, Rhythm.CONTINUOUS)
            )
        }
        Column(verticalArrangement = Arrangement.spacedBy(dims.spacingSm)) {
            rows.forEach { group ->
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(dims.spacingSm)) {
                    group.forEach { option ->
                        Choice(
                            text = stringResource(option.label),
                            selected = selected == option,
                            modifier = Modifier.weight(1f)
                        ) { onSelect(option) }
                    }
                }
            }
        }
    }
}

@Composable
private fun PercentControl(
    title: Int,
    value: Int,
    range: IntRange = GeneratorSettings.PERCENT,
    onChange: (Int) -> Unit
) {
    GeneratorControl(
        label = stringResource(title),
        valueLabel = stringResource(R.string.generator_percent, value),
        value = value,
        range = range,
        minLabel = stringResource(R.string.generator_percent, range.first),
        maxLabel = stringResource(R.string.generator_percent, range.last),
        onChange = onChange
    )
}

@Composable
private fun <T> Choices(
    options: List<T>,
    selected: T?,
    label: (T) -> Int,
    columns: Int = 2,
    onSelect: (T) -> Unit
) {
    val dims = AppTheme.dimens
    val scale = LocalDensity.current.fontScale
    val count = if (scale > 1.5f) 1 else if (scale > 1.15f) 2 else columns
    Column(verticalArrangement = Arrangement.spacedBy(dims.spacingSm)) {
        options.chunked(count).forEach { group ->
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(dims.spacingSm)) {
                group.forEach { option ->
                    Choice(
                        text = stringResource(label(option)),
                        selected = selected == option,
                        modifier = Modifier.weight(1f)
                    ) { onSelect(option) }
                }
            }
        }
    }
}

@Composable
private fun Choice(text: String, selected: Boolean, modifier: Modifier, onClick: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val dims = AppTheme.dimens
    Surface(
        selected = selected,
        onClick = onClick,
        shape = RoundedCornerShape(dims.radiusMd),
        modifier = modifier,
        color = if (selected) colors.surfaceContainerHighest else colors.surfaceContainerHigh,
        contentColor = if (selected) colors.tertiary else colors.onSurface,
        border = BorderStroke(
            dims.cardBorderWidth,
            if (selected) colors.primary else colors.outline
        )
    ) {
        Row(
            modifier = Modifier
                .heightIn(min = dims.minTouchTarget)
                .padding(horizontal = dims.spacingSm),
            horizontalArrangement = Arrangement.Center,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = text,
                style = MaterialTheme.typography.labelLarge,
                textAlign = TextAlign.Center
            )
        }
    }
}
