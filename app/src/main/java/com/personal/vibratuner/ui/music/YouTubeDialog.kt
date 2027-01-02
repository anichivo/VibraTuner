package com.personal.vibratuner.ui.music

import android.text.format.Formatter
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RangeSlider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.personal.vibratuner.R
import com.personal.vibratuner.data.youtube.Clip
import com.personal.vibratuner.data.youtube.DownloadProgress
import com.personal.vibratuner.data.youtube.EngineStatus
import com.personal.vibratuner.data.youtube.YouTubeManager
import com.personal.vibratuner.data.youtube.YouTubeUrlValidator
import com.personal.vibratuner.data.youtube.YouTubeVideo
import com.personal.vibratuner.data.youtube.youtubeTime as clock
import com.personal.vibratuner.theme.AppTheme
import com.personal.vibratuner.ui.components.AppCard
import com.personal.vibratuner.ui.components.AppOutlinedButton
import com.personal.vibratuner.ui.components.AppPrimaryButton
import com.personal.vibratuner.ui.components.appSliderColors
import com.personal.vibratuner.ui.components.dismissKeyboardOnTapOutside
import com.personal.vibratuner.ui.components.rememberDoneKeyboardActions

@Composable
internal fun YouTubeDialog(manager: YouTubeManager, onClose: () -> Unit) {
    val task by manager.task.collectAsStateWithLifecycle()
    val engine by manager.engineState.collectAsStateWithLifecycle()
    val updating = engine.status == EngineStatus.UPDATING || engine.status == EngineStatus.INITIALIZING
    val dimens = AppTheme.dimens
    val video = task.video
    var updateRequested by rememberSaveable { mutableStateOf(false) }
    var link by rememberSaveable { mutableStateOf(video?.let { "https://youtu.be/${it.id}" }.orEmpty()) }
    var start by rememberSaveable(video?.id) { mutableIntStateOf(task.clip?.start ?: 0) }
    var end by rememberSaveable(video?.id) { mutableIntStateOf(task.clip?.end ?: video?.seconds ?: 1) }
    val complete = task.saved || task.duplicate
    val close = {
        manager.cancel()
        onClose()
    }
    LaunchedEffect(link) {
        if (YouTubeUrlValidator.videoId(link) != null && !task.busy && video == null && task.error == null) {
            manager.inspect(link)
        }
    }

    AlertDialog(
        onDismissRequest = { if (task.progress != null) onClose() else close() },
        containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
        title = {
            Column(verticalArrangement = Arrangement.spacedBy(dimens.spacingXs)) {
                Text(stringResource(R.string.youtube_add), style = MaterialTheme.typography.titleLarge)
                Text(
                    stringResource(R.string.youtube_audio_only),
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.tertiary
                )
            }
        },
        text = {
            Column(
                modifier = Modifier.dismissKeyboardOnTapOutside().verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(dimens.spacingMd)
            ) {
                if (!task.busy && !complete) {
                    OutlinedTextField(
                        value = link,
                        onValueChange = {
                            link = it
                            updateRequested = false
                            manager.cancel()
                        },
                        modifier = Modifier.fillMaxWidth(),
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, imeAction = ImeAction.Done),
                        keyboardActions = rememberDoneKeyboardActions(),
                        label = { Text(stringResource(R.string.youtube_link)) }
                    )
                }
                task.error?.let { error ->
                    if (!updateRequested) {
                        Text(stringResource(error.messageRes), color = MaterialTheme.colorScheme.onErrorContainer)
                    } else {
                        Text(stringResource(engine.status.messageRes, engine.version))
                    }
                    if (task.offerUpdate) {
                        AppOutlinedButton(
                            text = stringResource(R.string.youtube_update),
                            enabled = !updating,
                            onClick = {
                                updateRequested = true
                                manager.update()
                            },
                            modifier = Modifier.fillMaxWidth()
                        )
                    }
                }
                if (video != null) {
                    Column(verticalArrangement = Arrangement.spacedBy(dimens.spacingXs)) {
                        Text(video.title, style = MaterialTheme.typography.titleMedium)
                        val shown = task.clip?.takeIf { complete || task.busy } ?: Clip(0, video.seconds)
                        val showSize = !complete && !task.busy && !video.suggestTrim
                        AudioSummary(R.string.youtube_duration, shown, if (showSize) video.estimatedBytes(shown) else null)
                    }
                }
                when {
                    task.saved -> Text(stringResource(R.string.youtube_saved))
                    task.duplicate -> Text(stringResource(R.string.youtube_duplicate))
                    task.progress != null -> Progress(checkNotNull(task.progress))
                    task.busy -> {
                        Text(stringResource(R.string.youtube_loading))
                        LinearProgressIndicator(Modifier.fillMaxWidth(), trackColor = AppTheme.controlTrack)
                    }
                    video != null -> ClipEditor(video, Clip(start, end)) {
                        start = it.start
                        end = it.end
                    }
                }
            }
        },
        confirmButton = {
            if (task.progress != null) {
                TextButton(onClick = onClose) { Text(stringResource(R.string.author_description_collapse)) }
            } else if (!task.busy) {
                val label = when {
                    complete -> R.string.dialog_done
                    task.error != null -> R.string.author_retry_action
                    video != null -> R.string.track_download_action
                    else -> R.string.youtube_inspect
                }
                AppPrimaryButton(
                    text = stringResource(label),
                    enabled = complete || (!updating && (link.isNotBlank() || video != null)),
                    onClick = {
                        updateRequested = false
                        when {
                            complete -> close()
                            video != null -> manager.download(video, Clip(start, end))
                            else -> manager.inspect(link)
                        }
                    }
                )
            }
        },
        dismissButton = {
            if (!complete) TextButton(onClick = close) { Text(stringResource(R.string.dialog_cancel)) }
        }
    )
}

@Composable
internal fun YouTubeStatus(manager: YouTubeManager, onOpen: () -> Unit) {
    val task by manager.task.collectAsStateWithLifecycle()
    val progress = task.progress
    val label = when {
        progress?.preparing == true -> stringResource(R.string.youtube_preparing)
        progress != null -> stringResource(R.string.youtube_background, progress.percentLabel())
        task.error != null -> stringResource(R.string.youtube_background_error)
        task.saved || task.duplicate -> stringResource(R.string.youtube_background_done)
        else -> return
    }
    TextButton(onClick = onOpen, modifier = Modifier.fillMaxWidth()) { Text(label) }
}

@Composable
private fun AudioSummary(label: Int, clip: Clip, bytes: Long?) {
    val duration = clock(clip.length)
    val summary = if (bytes == null) duration else stringResource(
        R.string.youtube_estimate, duration, Formatter.formatShortFileSize(LocalContext.current, bytes)
    )
    FlowRow(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(AppTheme.dimens.spacingSm)
    ) {
        Text(stringResource(label), style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(summary,
            style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.tertiary)
    }
}

@Composable
private fun ClipEditor(video: YouTubeVideo, clip: Clip, onChange: (Clip) -> Unit) {
    if (!video.suggestTrim) return
    val dimens = AppTheme.dimens
    AppCard(modifier = Modifier.fillMaxWidth()) {
        Text(
            stringResource(R.string.youtube_long),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Text(
            stringResource(R.string.youtube_range, clock(clip.start), clock(clip.end)),
            modifier = Modifier.padding(top = dimens.spacingSm),
            style = MaterialTheme.typography.titleMedium
        )
        RangeSlider(
            value = clip.start.toFloat()..clip.end.toFloat(),
            valueRange = 0f..video.seconds.toFloat(),
            colors = appSliderColors(),
            onValueChange = { range -> onChange(clip.moveThumb(range, video.seconds)) }
        )
        HorizontalDivider(Modifier.padding(bottom = dimens.spacingSm))
        AudioSummary(R.string.youtube_selection, clip, video.estimatedBytes(clip))
    }
}

@Composable
private fun DownloadProgress.percentLabel() = if (percent == 0) stringResource(R.string.youtube_under_one)
    else stringResource(R.string.youtube_percent, percent)

@Composable
private fun Progress(progress: DownloadProgress) {
    if (progress.preparing) {
        Text(stringResource(R.string.youtube_preparing))
        LinearProgressIndicator(Modifier.fillMaxWidth(), trackColor = AppTheme.controlTrack)
        return
    }
    val context = LocalContext.current
    val fraction by animateFloatAsState(
        targetValue = progress.fraction,
        animationSpec = tween(durationMillis = 100, easing = LinearEasing),
        label = "YouTube download"
    )
    LinearProgressIndicator(
        progress = { fraction },
        modifier = Modifier.fillMaxWidth(),
        trackColor = AppTheme.controlTrack
    )
    Text(stringResource(
        R.string.youtube_progress, progress.percentLabel(),
        Formatter.formatShortFileSize(context, progress.bytes), Formatter.formatShortFileSize(context, progress.total)
    ))
    if (progress.eta > 0) Text(stringResource(R.string.youtube_eta, clock(progress.eta.toInt())))
}

