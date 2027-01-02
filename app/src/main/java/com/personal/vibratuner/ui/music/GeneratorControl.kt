package com.personal.vibratuner.ui.music

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.PressInteraction
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Remove
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Density
import com.personal.vibratuner.R
import com.personal.vibratuner.theme.AppTheme
import com.personal.vibratuner.ui.components.CompactLabels
import com.personal.vibratuner.ui.components.appSliderColors
import kotlin.math.abs
import kotlin.math.ln
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest

internal fun baseStepForRange(range: IntRange): Int {
    val span = range.last - range.first
    return when {
        span <= 20 -> 1
        span <= 80 -> 2
        span <= 600 -> 5
        span <= 6_000 -> 50
        else -> 100
    }
}

internal fun sliderStepForRange(range: IntRange): Int {
    val span = range.last - range.first
    return when {
        span <= 600 -> 1
        else -> 10
    }
}

internal fun canStepGeneratorValue(value: Int, range: IntRange, direction: Int): Boolean =
    if (direction > 0) value < range.last else value > range.first

internal fun stepGeneratorValue(
    value: Int,
    range: IntRange,
    direction: Int,
    step: Int = baseStepForRange(range)
): Int {
    val safeStep = step.coerceAtLeast(1)
    if (safeStep == 1) {
        return (value + direction).coerceIn(range)
    }
    val next = if (direction > 0) {
        (Math.floorDiv(value, safeStep) + 1) * safeStep
    } else {
        Math.floorDiv(value - 1, safeStep) * safeStep
    }
    return next.coerceIn(range)
}

internal fun repeatStepForCount(range: IntRange, count: Int): Int {
    val span = range.last - range.first
    val base = baseStepForRange(range)
    val raw = when {
        count < 4 -> base
        count < 10 -> maxOf(base * 2, span / 80)
        count < 18 -> maxOf(base * 4, span / 35)
        else -> maxOf(base * 8, span / 18)
    }
    val aligned = ((raw + base / 2) / base) * base
    return maxOf(base, aligned)
}

internal fun repeatDelayForCount(count: Int): Long = when {
    count < 4 -> 80L
    count < 10 -> 55L
    else -> 35L
}

internal fun snapGeneratorSliderValue(
    raw: Float,
    range: IntRange,
    step: Int = sliderStepForRange(range)
): Int {
    val safeStep = step.coerceAtLeast(1)
    val clamped = raw.coerceIn(range.first.toFloat(), range.last.toFloat())
    val multiple = ((clamped / safeStep).roundToInt() * safeStep).coerceIn(range)
    val candidates = intArrayOf(range.first, multiple, range.last)
    return candidates.minBy { abs(it - clamped) }
}

internal fun generatorValueFraction(value: Int, range: IntRange, logarithmic: Boolean): Float {
    val span = range.last - range.first
    if (span <= 0) return 0f
    val clamped = value.coerceIn(range)
    return if (logarithmic && range.first > 0) {
        val ratio = range.last.toFloat() / range.first
        (ln(clamped.toFloat() / range.first) / ln(ratio)).coerceIn(0f, 1f)
    } else {
        ((clamped - range.first).toFloat() / span).coerceIn(0f, 1f)
    }
}

internal fun generatorValueFromFraction(fraction: Float, range: IntRange, logarithmic: Boolean): Int {
    val clampedFraction = fraction.coerceIn(0f, 1f)
    val raw = if (logarithmic && range.first > 0) {
        val ratio = range.last.toFloat() / range.first
        range.first * ratio.pow(clampedFraction)
    } else {
        range.first + (range.last - range.first) * clampedFraction
    }
    return snapGeneratorSliderValue(raw, range)
}

@Composable
internal fun GeneratorControl(
    label: String,
    valueLabel: String,
    value: Int,
    range: IntRange,
    minLabel: String,
    maxLabel: String,
    logarithmic: Boolean = false,
    onChange: (Int) -> Unit
) {
    var expanded by rememberSaveable { mutableStateOf(false) }
    val dimens = AppTheme.dimens
    val fraction = generatorValueFraction(value, range, logarithmic)

    val stepper: @Composable (Modifier) -> Unit = { modifier ->
        Surface(
            modifier = modifier,
            shape = RoundedCornerShape(dimens.radiusMd),
            color = MaterialTheme.colorScheme.surfaceContainerHigh,
            border = BorderStroke(dimens.cardBorderWidth, MaterialTheme.colorScheme.outline)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                RepeatButton(label, value, range, -1, onChange)
                StepperDivider()
                ValueSlot(
                    modifier = Modifier.weight(1f),
                    label = label,
                    valueLabel = valueLabel,
                    fraction = fraction,
                    onClick = { expanded = true }
                )
                StepperDivider()
                RepeatButton(label, value, range, 1, onChange)
            }
        }
    }
    // У всех регуляторов одной секции общая ось независимо от длины подписи.
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val stepperWidth = dimens.minTouchTarget * 2 + dimens.generatorValueSlotWidth + dimens.cardBorderWidth * 2
        val labelWidth = dimens.generatorControlLabelWidth * LocalDensity.current.fontScale
        if (maxWidth < stepperWidth + labelWidth) {
            Column(verticalArrangement = Arrangement.spacedBy(dimens.spacingXs)) {
                Text(label, style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurface)
                stepper(Modifier.fillMaxWidth())
            }
        } else {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(dimens.spacingSm)
            ) {
                Text(label, Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge,
                    color = MaterialTheme.colorScheme.onSurface)
                stepper(Modifier.width(stepperWidth))
            }
        }
    }

    // У ползунка собственное окно, чтобы горизонтальный жест не конкурировал со свайпом pager.
    if (!expanded) return
    AlertDialog(
        containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
        onDismissRequest = { expanded = false },
        title = {
            Text(
                text = label,
                style = MaterialTheme.typography.titleLarge,
                color = MaterialTheme.colorScheme.onSurface
            )
        },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(dimens.spacingMd)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    RepeatButton(label, value, range, -1, onChange)
                    val type = MaterialTheme.typography
                    BasicText(
                        text = valueLabel,
                        style = type.headlineMedium.copy(
                            fontFeatureSettings = "tnum",
                            color = MaterialTheme.colorScheme.primary,
                            textAlign = TextAlign.Center
                        ),
                        maxLines = 1,
                        softWrap = false,
                        autoSize = TextAutoSize.StepBased(type.labelSmall.fontSize, type.headlineMedium.fontSize),
                        modifier = Modifier.weight(1f)
                    )
                    RepeatButton(label, value, range, 1, onChange)
                }
                Column(verticalArrangement = Arrangement.spacedBy(dimens.spacingXs)) {
                    Slider(
                        modifier = Modifier
                            .fillMaxWidth()
                            .semantics {
                                contentDescription = label
                                stateDescription = valueLabel
                            },
                        value = fraction,
                        onValueChange = {
                            val next = generatorValueFromFraction(it, range, logarithmic)
                            if (next != value) onChange(next)
                        },
                        colors = appSliderColors()
                    )
                    CompactLabels {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Text(
                                text = minLabel,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            Text(
                                text = maxLabel,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = { expanded = false }) {
                Text(stringResource(R.string.dialog_done))
            }
        }
    )
}

@Composable
private fun ValueSlot(
    modifier: Modifier,
    label: String,
    valueLabel: String,
    fraction: Float,
    onClick: () -> Unit
) {
    val dimens = AppTheme.dimens
    val openSliderLabel = stringResource(R.string.generator_open_slider)
    val density = LocalDensity.current
    val trackColor = AppTheme.controlTrack
    val activeColor = MaterialTheme.colorScheme.primary
    val clampedFraction = fraction.coerceIn(0f, 1f)

    Box(
        modifier = modifier
            .heightIn(min = dimens.minTouchTarget)
            .clickable(
                role = Role.Button,
                onClickLabel = openSliderLabel,
                onClick = onClick
            )
            .semantics {
                contentDescription = label
                stateDescription = valueLabel
            }
            .padding(horizontal = dimens.spacingXs, vertical = dimens.spacingXs),
        contentAlignment = Alignment.Center
    ) {
        CompositionLocalProvider(
            LocalDensity provides Density(
                density.density,
                density.fontScale.coerceAtMost(dimens.generatorValueMaxFontScale)
            )
        ) {
            Text(
                text = valueLabel,
                style = MaterialTheme.typography.labelLarge.copy(fontFeatureSettings = "tnum"),
                color = MaterialTheme.colorScheme.tertiary,
                maxLines = 1,
                softWrap = false,
                overflow = TextOverflow.Ellipsis,
                textAlign = TextAlign.Center,
                modifier = Modifier.padding(bottom = dimens.spacingXs)
            )
        }
        Canvas(
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .padding(horizontal = dimens.spacingXs)
                .height(dimens.generatorValueBarHeight)
        ) {
            val radius = size.height / 2f
            val corner = CornerRadius(radius, radius)
            drawRoundRect(
                color = trackColor,
                topLeft = Offset.Zero,
                size = size,
                cornerRadius = corner
            )
            val activeWidth = size.width * clampedFraction
            if (activeWidth > 0f) {
                drawRoundRect(
                    color = activeColor,
                    topLeft = Offset.Zero,
                    size = Size(activeWidth, size.height),
                    cornerRadius = corner
                )
            }
        }
    }
}

@Composable
private fun StepperDivider() {
    val dimens = AppTheme.dimens
    Box(
        modifier = Modifier
            .width(dimens.cardBorderWidth)
            .height(dimens.generatorStepperDividerHeight)
            .background(MaterialTheme.colorScheme.outline)
    )
}

@Composable
private fun RepeatButton(
    label: String,
    value: Int,
    range: IntRange,
    direction: Int,
    onChange: (Int) -> Unit
) {
    val dimens = AppTheme.dimens
    val source = remember { MutableInteractionSource() }
    val enabled = canStepGeneratorValue(value, range, direction)
    val change by rememberUpdatedState(onChange)
    val current by rememberUpdatedState(value)
    var repeated by remember { mutableStateOf(false) }

    // Сохраняем обычные клики клавиатуры и TalkBack. Отмена жеста при прокрутке
    // и отпускание пальца прерывают задержку через collectLatest.
    LaunchedEffect(source, enabled, range) {
        repeated = false
        if (!enabled) return@LaunchedEffect
        source.interactions.collectLatest { event ->
            if (event is PressInteraction.Cancel) repeated = false
            if (event !is PressInteraction.Press) return@collectLatest
            repeated = false
            delay(250)
            var count = 0
            while (canStepGeneratorValue(current, range, direction)) {
                val step = repeatStepForCount(range, count)
                repeated = true
                change(stepGeneratorValue(current, range, direction, step))
                count++
                delay(repeatDelayForCount(count))
            }
        }
    }

    IconButton(
        onClick = {
            if (!repeated) onChange(stepGeneratorValue(value, range, direction))
            repeated = false
        },
        modifier = Modifier.size(dimens.minTouchTarget),
        interactionSource = source,
        enabled = enabled,
        colors = IconButtonDefaults.iconButtonColors(
            contentColor = MaterialTheme.colorScheme.onSurface,
            disabledContentColor = MaterialTheme.colorScheme.onSurfaceVariant.copy(
                alpha = dimens.disabledContentAlpha
            )
        )
    ) {
        Icon(
            imageVector = if (direction > 0) Icons.Default.Add else Icons.Default.Remove,
            contentDescription = stringResource(
                if (direction > 0) R.string.generator_more else R.string.generator_less,
                label
            ),
            modifier = Modifier.size(dimens.iconSizeSm)
        )
    }
}
