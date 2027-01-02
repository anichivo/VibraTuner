package com.personal.vibratuner.ui.components

import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import com.personal.vibratuner.R
import com.personal.vibratuner.theme.AppTheme

/**
 * Индикатор состояния трека в строке списка (Part 3).
 *
 * Обычная строка показывает «♪». Активный трек (тот же [TrackEntity.uri], что
 * играет сейчас) показывает анимированный эквалайзер во время воспроизведения
 * и иконку паузы, когда музыка на паузе. Единственный источник состояния —
 * `MusicViewModel.uiState` (`serviceState` сервиса/координатора), второго
 * источника нет.
 *
 * Анимация живёт только пока строка в композиции и трек действительно играет:
 * `rememberInfiniteTransition` останавливается при уходе из композиции и
 * никогда не работает в фоне. Значения полосок читаются только в фазе отрисовки
 * (`Canvas`), без ежекадровых рекомпозиций и релейаутов.
 */
@Composable
fun TrackPlaybackIndicator(
    isActive: Boolean,
    isPlaying: Boolean,
    modifier: Modifier = Modifier
) {
    val dimens = AppTheme.dimens
    when {
        isActive && isPlaying -> EqualizerIndicator(modifier = modifier)
        isActive -> Icon(
            imageVector = Icons.Default.Pause,
            contentDescription = stringResource(R.string.track_indicator_paused),
            tint = MaterialTheme.colorScheme.primary,
            modifier = modifier.size(dimens.iconSizeMd)
        )

        else -> Icon(
            imageVector = Icons.Default.MusicNote,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = modifier.size(dimens.iconSizeMd)
        )
    }
}

/**
 * Компактный эквалайзер: три полоски разной высоты с разными периодами.
 * Только цвета и размеры темы — без хардкода. Читает кадры анимации только
 * внутри `Canvas`, поэтому не вызывает рекомпозиции 60 раз в секунду.
 */
@Composable
private fun EqualizerIndicator(modifier: Modifier = Modifier) {
    val dimens = AppTheme.dimens
    val playingDescription = stringResource(R.string.track_indicator_playing)
    val barColor = MaterialTheme.colorScheme.primary
    val transition = rememberInfiniteTransition(label = "track-equalizer")
    val f0 = transition.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 480, delayMillis = 0),
            repeatMode = RepeatMode.Reverse
        ),
        label = "track-equalizer-bar-0"
    )
    val f1 = transition.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 620, delayMillis = 120),
            repeatMode = RepeatMode.Reverse
        ),
        label = "track-equalizer-bar-1"
    )
    val f2 = transition.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 540, delayMillis = 240),
            repeatMode = RepeatMode.Reverse
        ),
        label = "track-equalizer-bar-2"
    )

    Canvas(
        modifier = modifier
            .size(dimens.iconSizeMd)
            .semantics { contentDescription = playingDescription }
    ) {
        val barWidthPx = dimens.equalizerBarWidth.toPx()
        val gapPx = dimens.spacingXs.toPx()
        val minHeightPx = dimens.equalizerBarMinHeight.toPx()
        val maxHeightPx = dimens.equalizerBarMaxHeight.toPx()
        val cornerPx = dimens.radiusSm.toPx()
        val cornerRadius = CornerRadius(cornerPx, cornerPx)

        val totalWidth = barWidthPx * 3f + gapPx * 2f
        val startX = ((size.width - totalWidth) / 2f).coerceAtLeast(0f)

        val h0 = minHeightPx + (maxHeightPx - minHeightPx) * f0.value
        val h1 = minHeightPx + (maxHeightPx - minHeightPx) * f1.value
        val h2 = minHeightPx + (maxHeightPx - minHeightPx) * f2.value

        drawRoundRect(
            color = barColor,
            topLeft = Offset(startX, (size.height - h0) / 2f),
            size = Size(barWidthPx, h0),
            cornerRadius = cornerRadius
        )
        drawRoundRect(
            color = barColor,
            topLeft = Offset(startX + barWidthPx + gapPx, (size.height - h1) / 2f),
            size = Size(barWidthPx, h1),
            cornerRadius = cornerRadius
        )
        drawRoundRect(
            color = barColor,
            topLeft = Offset(startX + (barWidthPx + gapPx) * 2f, (size.height - h2) / 2f),
            size = Size(barWidthPx, h2),
            cornerRadius = cornerRadius
        )
    }
}
