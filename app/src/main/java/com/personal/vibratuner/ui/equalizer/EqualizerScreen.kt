package com.personal.vibratuner.ui.equalizer

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.Hearing
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Speaker
import androidx.compose.material.icons.filled.Speed
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.personal.vibratuner.R
import com.personal.vibratuner.audio.eq.EqualizerMath
import com.personal.vibratuner.theme.AppTheme
import com.personal.vibratuner.ui.components.AppCard
import com.personal.vibratuner.ui.components.appSliderColors
import java.util.Locale
import kotlin.math.abs

/**
 * Экран «Эквалайзер» (часть 4): только чтение/запись `EqualizerRepository`.
 * Движок воспроизведения реагирует на Flow репозитория сам, второго пути
 * управления звуком здесь нет.
 *
 * Состояние экрана — проекция [EqualizerScreenState] из [EqualizerViewModel.settings];
 * локальный черновик протяжки и отложенная запись живут в [EqualizerEditor].
 * Экран целиком прокручивается, поэтому работает на маленьком телефоне и при
 * крупном системном шрифте.
 */
@Composable
fun EqualizerScreen(
    contentPadding: PaddingValues,
    modifier: Modifier = Modifier,
    viewModel: EqualizerViewModel = viewModel()
) {
    val dimens = AppTheme.dimens
    val settings by viewModel.settings.collectAsStateWithLifecycle()
    val bandRange by viewModel.bandRange.collectAsStateWithLifecycle()
    val locale = LocalConfiguration.current.locales[0] ?: Locale.getDefault()
    val dbUnit = stringResource(R.string.equalizer_value_db)
    val state = remember(settings, bandRange, dbUnit, locale) {
        equalizerScreenState(settings, bandRange, dbUnit, locale)
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .consumeWindowInsets(contentPadding)
            .verticalScroll(rememberScrollState())
            .padding(contentPadding)
            .padding(dimens.spacingMd)
    ) {
        Text(
            text = stringResource(R.string.equalizer_title),
            style = MaterialTheme.typography.headlineLarge,
            color = MaterialTheme.colorScheme.onBackground
        )

        Spacer(modifier = Modifier.height(dimens.spacingMd))

        EqualizerHeaderCard(
            enabled = settings.enabled,
            onEnabledChanged = viewModel::onEnabledChanged
        )

        Spacer(modifier = Modifier.height(dimens.spacingSm))

        EqualizerPresetRow(
            state = state,
            onPresetSelected = viewModel::onPresetSelected
        )

        Spacer(modifier = Modifier.height(dimens.spacingSm))

        EqualizerControlCard(
            icon = Icons.Default.Speaker,
            title = stringResource(R.string.equalizer_bass_title),
            valueLabel = state.bassLabel,
            sliderValue = settings.bassPercent.toFloat(),
            slider = EqualizerSliders.BASS,
            enabled = state.controlsEnabled,
            onValueChange = viewModel::onBassChanged,
            onValueChangeFinished = viewModel::onSliderChangeFinished,
            onReset = { viewModel.onReset(EqualizerControl.BASS) }
        )

        Spacer(modifier = Modifier.height(dimens.spacingSm))

        EqualizerControlCard(
            icon = Icons.Default.Hearing,
            title = stringResource(R.string.equalizer_treble_title),
            valueLabel = state.trebleLabel,
            sliderValue = settings.treblePercent.toFloat(),
            slider = EqualizerSliders.TREBLE,
            enabled = state.controlsEnabled,
            onValueChange = viewModel::onTrebleChanged,
            onValueChangeFinished = viewModel::onSliderChangeFinished,
            onReset = { viewModel.onReset(EqualizerControl.TREBLE) }
        )

        Spacer(modifier = Modifier.height(dimens.spacingSm))

        EqualizerControlCard(
            icon = Icons.AutoMirrored.Filled.VolumeUp,
            title = stringResource(R.string.equalizer_overboost_title),
            valueLabel = state.overboostLabel,
            sliderValue = settings.overboostPercent.toFloat(),
            slider = EqualizerSliders.OVERBOOST,
            enabled = state.controlsEnabled,
            onValueChange = viewModel::onOverboostChanged,
            onValueChangeFinished = viewModel::onSliderChangeFinished,
            onReset = { viewModel.onReset(EqualizerControl.OVERBOOST) }
        )

        Spacer(modifier = Modifier.height(dimens.spacingSm))

        EqualizerControlCard(
            icon = Icons.Default.Speed,
            title = stringResource(R.string.equalizer_speed_title),
            valueLabel = state.speedLabel,
            sliderValue = EqualizerMath.sliderFromSpeed(settings.speed),
            slider = EqualizerSliders.SPEED,
            enabled = state.controlsEnabled,
            onValueChange = viewModel::onSpeedSliderChanged,
            onValueChangeFinished = viewModel::onSliderChangeFinished,
            onReset = { viewModel.onReset(EqualizerControl.SPEED) }
        )

        Spacer(modifier = Modifier.height(dimens.spacingSm))

        EqualizerControlCard(
            icon = Icons.Default.GraphicEq,
            title = stringResource(R.string.equalizer_echo_title),
            valueLabel = if (settings.echoDelayMs == 0) stringResource(R.string.equalizer_echo_off)
                else EqualizerFormat.echoDelay(settings.echoDelayMs, stringResource(R.string.equalizer_value_ms)),
            sliderValue = settings.echoDelayMs.toFloat(),
            slider = EqualizerSliders.ECHO_DELAY,
            enabled = state.controlsEnabled,
            onValueChange = viewModel::onEchoDelayChanged,
            onValueChangeFinished = viewModel::onSliderChangeFinished,
            onReset = { viewModel.onReset(EqualizerControl.ECHO_DELAY) }
        )

        Spacer(modifier = Modifier.height(dimens.spacingMd))
    }
}

/**
 * Карточка-заголовок: состояние обработки и переключатель ON/OFF. Переключатель
 * остаётся доступным всегда — иначе выключенный эквалайзер нельзя было бы
 * включить обратно.
 */
@Composable
private fun EqualizerHeaderCard(
    enabled: Boolean,
    onEnabledChanged: (Boolean) -> Unit
) {
    val dimens = AppTheme.dimens
    val switchDescription = stringResource(R.string.equalizer_switch_description)
    val switchState = stringResource(
        if (enabled) R.string.equalizer_switch_state_on else R.string.equalizer_switch_state_off
    )

    AppCard(
        modifier = Modifier.fillMaxWidth(),
        contentPadding = PaddingValues(horizontal = dimens.spacingMd, vertical = dimens.spacingSm)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = stringResource(R.string.equalizer_header_title),
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onSurface
                )
                Spacer(modifier = Modifier.height(dimens.spacingXs))
                Text(
                    text = stringResource(
                        if (enabled) R.string.equalizer_status_on
                        else R.string.equalizer_status_off
                    ),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }

            Spacer(modifier = Modifier.width(dimens.spacingMd))

            Switch(
                checked = enabled,
                onCheckedChange = onEnabledChanged,
                colors = SwitchDefaults.colors(
                    checkedThumbColor = MaterialTheme.colorScheme.onPrimary,
                    checkedTrackColor = MaterialTheme.colorScheme.primary,
                    uncheckedThumbColor = MaterialTheme.colorScheme.onSurfaceVariant,
                    uncheckedTrackColor = MaterialTheme.colorScheme.surfaceContainerHighest
                ),
                modifier = Modifier.semantics {
                    contentDescription = switchDescription
                    stateDescription = switchState
                }
            )
        }
    }
}

/** Быстрые пресеты: горизонтально прокручиваемый ряд чипов. */
@Composable
private fun EqualizerPresetRow(
    state: EqualizerScreenState,
    onPresetSelected: (EqualizerPreset) -> Unit
) {
    val dimens = AppTheme.dimens

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(dimens.spacingSm)
    ) {
        EqualizerPreset.entries.forEach { preset ->
            val selected = preset == state.selectedPreset
            FilterChip(
                selected = selected,
                onClick = { onPresetSelected(preset) },
                enabled = state.controlsEnabled,
                label = {
                    Text(
                        text = stringResource(preset.nameRes),
                        style = MaterialTheme.typography.labelMedium
                    )
                },
                modifier = Modifier.heightIn(min = dimens.minTouchTarget),
                shape = RoundedCornerShape(dimens.radiusPill),
                colors = FilterChipDefaults.filterChipColors(
                    containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                    labelColor = MaterialTheme.colorScheme.onSurface,
                    selectedContainerColor = MaterialTheme.colorScheme.primaryContainer,
                    selectedLabelColor = MaterialTheme.colorScheme.onPrimaryContainer
                ),
                border = FilterChipDefaults.filterChipBorder(
                    enabled = state.controlsEnabled,
                    selected = selected,
                    borderColor = MaterialTheme.colorScheme.outline,
                    selectedBorderColor = MaterialTheme.colorScheme.primary,
                    borderWidth = dimens.cardBorderWidth,
                    selectedBorderWidth = dimens.cardBorderWidth
                )
            )
        }
    }
}

/** Обычный ползунок Material 3. Отметки не ограничивают плавную регулировку между ними. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun EqualizerSlider(
    value: Float,
    slider: EqualizerSliderSpec,
    enabled: Boolean,
    title: String,
    stateText: String,
    onValueChange: (Float) -> Unit,
    onValueChangeFinished: () -> Unit,
    modifier: Modifier = Modifier
) {
    val interactions = remember { MutableInteractionSource() }
    val dims = AppTheme.dimens
    val colors = MaterialTheme.colorScheme
    val sliderColors = appSliderColors()
    Slider(
        interactionSource = interactions,
        value = value.coerceIn(slider.range.start, slider.range.endInclusive),
        onValueChange = { onValueChange(slider.snap(it)) },
        onValueChangeFinished = onValueChangeFinished,
        valueRange = slider.range,
        enabled = enabled,
        colors = sliderColors,
        thumb = { SliderDefaults.Thumb(interactions, colors = sliderColors, enabled = enabled) },
        track = { state ->
            SliderDefaults.Track(
                sliderState = state,
                enabled = enabled,
                colors = sliderColors,
                drawStopIndicator = null,
                modifier = Modifier.drawWithContent {
                    drawContent()
                    val position = state.coercedValueAsFraction
                    val radius = dims.sliderTickSize.toPx() / 2
                    val halfMark = dims.sliderNeutralTickHeight.toPx() / 2
                    val inset = size.height / 2
                    if (size.width <= size.height) return@drawWithContent
                    // Крайние точки — внутри скруглений, около бегунка оставляем зазор.
                    for (fraction in slider.tickFractions) {
                        val offset = (fraction * size.width).coerceIn(inset, size.width - inset)
                        if (abs(offset - position * size.width) <= inset + radius) continue
                        val x = if (layoutDirection == LayoutDirection.Rtl) size.width - offset else offset
                        val isNeutral = fraction == slider.neutralFraction && fraction > 0f
                        val alpha = when {
                            !enabled -> dims.disabledContentAlpha * dims.sliderTickAlpha
                            isNeutral -> dims.sliderNeutralTickAlpha
                            else -> dims.sliderTickAlpha
                        }
                        val color = when {
                            !enabled -> colors.onSurfaceVariant
                            fraction < position -> colors.onPrimary
                            else -> colors.onSurfaceVariant
                        }.copy(alpha = alpha)
                        if (isNeutral) {
                            drawLine(color, Offset(x, center.y - halfMark), Offset(x, center.y + halfMark),
                                radius * 2, StrokeCap.Round)
                        } else {
                            drawCircle(color, radius, Offset(x, center.y))
                        }
                    }
                }
            )
        },
        modifier = modifier.heightIn(min = dims.minTouchTarget).semantics {
            contentDescription = title
            stateDescription = stateText
        }
    )
}

@Composable
private fun EqualizerControlCard(
    icon: ImageVector,
    title: String,
    valueLabel: String,
    sliderValue: Float,
    slider: EqualizerSliderSpec,
    enabled: Boolean,
    onValueChange: (Float) -> Unit,
    onValueChangeFinished: () -> Unit,
    onReset: () -> Unit
) {
    val dimens = AppTheme.dimens
    val active = enabled && sliderValue != slider.neutral
    val accent = if (active) {
        MaterialTheme.colorScheme.primary
    } else {
        MaterialTheme.colorScheme.onSurfaceVariant
    }

    AppCard(
        modifier = Modifier.fillMaxWidth(),
        contentPadding = PaddingValues(horizontal = dimens.spacingMd, vertical = dimens.spacingSm)
    ) {
        BoxWithConstraints(Modifier.fillMaxWidth()) {
            val stacked = maxWidth < dimens.equalizerHeaderMinWidth * LocalDensity.current.fontScale
            val label: @Composable (Modifier) -> Unit = { modifier ->
                Row(modifier, verticalAlignment = Alignment.CenterVertically) {
                    Icon(icon, null, tint = accent, modifier = Modifier.size(dimens.iconSizeMd))
                    Spacer(Modifier.width(dimens.spacingSm))
                    Text(title, style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onSurface)
                }
            }
            Column {
                if (stacked) label(Modifier.fillMaxWidth())
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.End,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    if (!stacked) label(Modifier.weight(1f).padding(end = dimens.spacingSm))
                    // Ширина значения постоянна, поэтому заголовок не меняет высоту при протяжке.
                    EqualizerValue(valueLabel, enabled, Modifier.width(dimens.equalizerValueSlotWidth))
                    Spacer(Modifier.width(dimens.spacingXs))
                    EqualizerResetButton(active, stringResource(R.string.equalizer_reset_description, title), onReset)
                }
            }
        }

        EqualizerSlider(
            value = sliderValue,
            slider = slider,
            enabled = enabled,
            title = title,
            stateText = valueLabel,
            onValueChange = onValueChange,
            onValueChangeFinished = onValueChangeFinished,
            modifier = Modifier.fillMaxWidth()
        )
    }
}

@Composable
private fun EqualizerValue(label: String, enabled: Boolean, modifier: Modifier = Modifier) {
    val dimens = AppTheme.dimens
    val density = LocalDensity.current
    CompositionLocalProvider(
        LocalDensity provides Density(
            density.density,
            density.fontScale.coerceAtMost(dimens.equalizerValueMaxFontScale)
        )
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.titleMedium.copy(fontFeatureSettings = "tnum"),
            color = if (enabled) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            softWrap = false,
            overflow = TextOverflow.Ellipsis,
            textAlign = TextAlign.End,
            modifier = modifier
        )
    }
}

@Composable
private fun EqualizerResetButton(enabled: Boolean, description: String, onReset: () -> Unit) {
    val dimens = AppTheme.dimens
    IconButton(
        onClick = onReset,
        enabled = enabled,
        colors = IconButtonDefaults.iconButtonColors(
            contentColor = MaterialTheme.colorScheme.primary,
            disabledContentColor = MaterialTheme.colorScheme.onSurfaceVariant
        ),
        modifier = Modifier.size(dimens.minTouchTarget).semantics { contentDescription = description }
    ) {
        Icon(Icons.Default.Refresh, contentDescription = null, modifier = Modifier.size(dimens.iconSizeMd))
    }
}
