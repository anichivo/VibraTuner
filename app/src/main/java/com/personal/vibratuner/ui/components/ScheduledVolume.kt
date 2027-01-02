package com.personal.vibratuner.ui.components

import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.LayoutDirection
import com.personal.vibratuner.R
import com.personal.vibratuner.theme.AppTheme
import com.personal.vibratuner.ui.equalizer.SliderSnap
import kotlin.math.abs
import kotlin.math.roundToInt

private const val SCHEDULED_VOLUME_SNAP_THRESHOLD = 0.02f
private val ROUND_VOLUME_TICKS = (0..10).map { it / 10f }

internal fun scheduledVolumeTicks(min: Float = 0f): List<Float> {
    val start = min.coerceIn(0f, 1f)
    return buildList {
        add(start)
        ROUND_VOLUME_TICKS.forEach { tick ->
            if (tick > start + 0.0001f) add(tick)
        }
    }
}

internal fun snapScheduledVolume(value: Float, min: Float = 0f): Float {
    val start = min.coerceIn(0f, 1f)
    val range = start..1f
    val ticks = scheduledVolumeTicks(start)
    val snapped = SliderSnap.snapToTicks(
        value = value,
        ticks = ticks,
        range = range,
        thresholdFraction = SCHEDULED_VOLUME_SNAP_THRESHOLD
    )
    return ((snapped * 100f).roundToInt() / 100f).coerceIn(start, 1f)
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ScheduledVolume(
    value: Float,
    onValueChange: (Float) -> Unit,
    min: Float = 0f,
    onFinished: (() -> Unit)? = null
) {
    val dims = AppTheme.dimens
    val colors = MaterialTheme.colorScheme
    val sliderColors = appSliderColors()
    val interactions = remember { MutableInteractionSource() }
    val start = min.coerceIn(0f, 1f)
    val range = start..1f
    val tickFractions = remember(start) {
        SliderSnap.fractions(scheduledVolumeTicks(start), range)
    }
    val clamped = value.coerceIn(start, 1f)
    val label = stringResource(R.string.scheduled_volume)
    val level = stringResource(R.string.scheduled_percent, (clamped * 100).roundToInt())
    Column(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(dims.spacingSm)
        ) {
            Text(
                text = label,
                style = MaterialTheme.typography.bodyLarge,
                color = colors.onSurface,
                modifier = Modifier.weight(1f)
            )
            Text(
                text = level,
                style = MaterialTheme.typography.labelLarge.copy(fontFeatureSettings = "tnum"),
                color = colors.primary
            )
        }
        Slider(
            interactionSource = interactions,
            value = clamped,
            onValueChange = { onValueChange(snapScheduledVolume(it, start)) },
            onValueChangeFinished = onFinished,
            valueRange = range,
            colors = sliderColors,
            thumb = { SliderDefaults.Thumb(interactions, colors = sliderColors) },
            track = { state ->
                SliderDefaults.Track(
                    sliderState = state,
                    colors = sliderColors,
                    drawStopIndicator = null,
                    modifier = Modifier.drawWithContent {
                        drawContent()
                        val position = state.coercedValueAsFraction
                        val radius = dims.sliderTickSize.toPx() / 2f
                        val inset = size.height / 2f
                        if (size.width <= size.height) return@drawWithContent
                        for (fraction in tickFractions) {
                            val offset = (fraction * size.width).coerceIn(inset, size.width - inset)
                            if (abs(offset - position * size.width) <= inset + radius) continue
                            val x = if (layoutDirection == LayoutDirection.Rtl) size.width - offset else offset
                            val tickColor = if (fraction < position) colors.onPrimary else colors.onSurfaceVariant
                            drawCircle(
                                color = tickColor.copy(alpha = dims.sliderTickAlpha),
                                radius = radius,
                                center = Offset(x, center.y)
                            )
                        }
                    }
                )
            },
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = dims.minTouchTarget)
                .semantics {
                    contentDescription = label
                    stateDescription = level
                }
        )
    }
}
