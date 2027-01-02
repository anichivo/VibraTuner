package com.personal.vibratuner.ui.player

import android.os.SystemClock
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Timer
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import com.personal.vibratuner.R
import com.personal.vibratuner.audio.PlaybackTimeFormatter
import com.personal.vibratuner.audio.SleepTimer
import com.personal.vibratuner.theme.AppTheme
import com.personal.vibratuner.ui.components.AppOutlinedButton
import com.personal.vibratuner.ui.components.formatDurationWords
import com.personal.vibratuner.ui.schedule.AlarmDuration
import com.personal.vibratuner.ui.schedule.AlarmDurationPickerSheet
import kotlinx.coroutines.delay

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun SleepTimerButton(
    timer: SleepTimer?,
    onChange: (Int?) -> Unit,
    showDialog: Boolean,
    onShowDialogChange: (Boolean) -> Unit
) {
    val dimens = AppTheme.dimens
    val title = stringResource(R.string.sleep_timer_title)
    var showPicker by rememberSaveable { mutableStateOf(false) }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    var now by remember(timer) { mutableLongStateOf(SystemClock.elapsedRealtime()) }
    LaunchedEffect(timer, lifecycle) {
        if (timer == null) return@LaunchedEffect
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            while (true) {
                now = SystemClock.elapsedRealtime()
                if (timer.remainingMs(now) == 0L) break
                delay(1_000L)
            }
        }
    }
    val countdown = timer?.let { PlaybackTimeFormatter.formatCountdown(it.remainingMs(now)) }
    Row(
        modifier = Modifier
            .clip(RoundedCornerShape(dimens.radiusPill))
            .clickable(role = Role.Button) { onShowDialogChange(true) }
            .sizeIn(minWidth = dimens.minTouchTarget, minHeight = dimens.minTouchTarget)
            .padding(horizontal = dimens.spacingSm),
        horizontalArrangement = Arrangement.spacedBy(dimens.spacingXs, Alignment.CenterHorizontally),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(
            imageVector = Icons.Default.Timer,
            contentDescription = title,
            tint = if (timer == null) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.primary,
            modifier = Modifier.size(dimens.iconSizeMd)
        )
        if (countdown != null) {
            Text(
                text = countdown,
                style = MaterialTheme.typography.labelLarge.copy(fontFeatureSettings = "tnum"),
                color = MaterialTheme.colorScheme.primary
            )
        }
    }
    if (!showDialog) return
    if (showPicker) {
        AlarmDurationPickerSheet(
            initialMinutes = timer?.minutes ?: AlarmDuration.DEFAULT_MINUTES,
            titleRes = R.string.sleep_timer_duration,
            previewDescriptionRes = R.string.sleep_timer_duration_description,
            onDismiss = { showPicker = false },
            onConfirm = { minutes ->
                onChange(minutes)
                showPicker = false
                onShowDialogChange(false)
            }
        )
        return
    }
    AlertDialog(
        onDismissRequest = { onShowDialogChange(false) },
        containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
        title = { Text(title) },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(dimens.spacingSm)
            ) {
                Text(
                    if (countdown == null) stringResource(R.string.sleep_timer_prompt)
                    else stringResource(R.string.sleep_timer_remaining, countdown)
                )
                FlowRow(
                    maxItemsInEachRow = 3,
                    horizontalArrangement = Arrangement.spacedBy(dimens.spacingSm),
                    verticalArrangement = Arrangement.spacedBy(dimens.spacingXs)
                ) {
                    SleepTimer.presets.forEach { minutes ->
                        FilterChip(
                            selected = minutes == timer?.minutes,
                            onClick = {
                                onChange(minutes)
                                onShowDialogChange(false)
                            },
                            label = {
                                Text(formatDurationWords(minutes), style = MaterialTheme.typography.labelMedium)
                            },
                            shape = RoundedCornerShape(dimens.radiusPill)
                        )
                    }
                }
                AppOutlinedButton(
                    text = stringResource(R.string.sleep_timer_custom),
                    icon = Icons.Default.Edit,
                    onClick = { showPicker = true },
                    modifier = Modifier.fillMaxWidth()
                )
            }
        },
        confirmButton = {
            TextButton(onClick = { onShowDialogChange(false) }) { Text(stringResource(R.string.dialog_cancel)) }
        },
        dismissButton = {
            if (timer != null) {
                TextButton(onClick = {
                    onChange(null)
                    onShowDialogChange(false)
                }) { Text(stringResource(R.string.sleep_timer_off)) }
            }
        }
    )
}
