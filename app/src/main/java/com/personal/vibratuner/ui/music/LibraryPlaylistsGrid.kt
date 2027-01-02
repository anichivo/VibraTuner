package com.personal.vibratuner.ui.music

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.DownloadDone
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntSize
import com.personal.vibratuner.R
import com.personal.vibratuner.data.download.PlaylistDownloadState
import com.personal.vibratuner.theme.AppTheme
import com.personal.vibratuner.ui.components.AppDeleteMenu
import com.personal.vibratuner.ui.components.CompactLabels
import com.personal.vibratuner.ui.components.PlaylistCardIcon
import com.personal.vibratuner.ui.components.PlaylistCardIconKind
import com.personal.vibratuner.ui.components.trackPressOffset
import java.io.File

/**
 * Компактная карточка плейлиста в сетке «Моей коллекции»: две колонки,
 * горизонтальная компоновка (иконка + название до двух строк + индикатор
 * скачивания без отдельного счётчика треков).
 *
 * «Любимое» — ВСЕГДА первая карточка (см. [favoritesFirst]), рядом при наличии
 * записей — «Созданные треки», дальше пользовательские плейлисты и копии каталога.
 * Долгое нажатие открывает меню «Удалить» для пользовательских и каталожных
 * плейлистов; у системных карточек меню нет.
 *
 * Прогресс скачивания рисуется тонкой полосой по нижнему краю карточки внутри
 * её границ и компактным процентом справа — высота карточки при старте и
 * завершении загрузки не меняется. При ошибке справа накладывается кнопка
 * повтора 48 dp, а текст заранее оставляет под неё место.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun PlaylistGridCard(
    title: String,
    isFavorites: Boolean,
    isGenerated: Boolean = false,
    isCatalogCopy: Boolean,
    catalogIconFile: File?,
    downloadState: PlaylistDownloadState?,
    onClick: () -> Unit,
    onDelete: (() -> Unit)?,
    onRetryDownload: (() -> Unit)?,
    modifier: Modifier = Modifier
) {
    val dimens = AppTheme.dimens
    val hapticFeedback = LocalHapticFeedback.current
    var menuExpanded by remember { mutableStateOf(false) }
    var pressOffset by remember { mutableStateOf<Offset?>(null) }
    var cardSize by remember { mutableStateOf(IntSize.Zero) }
    val iconKind = when {
        // «Любимое» всегда сердечко: каталог и запасные иконки его не подменяют.
        isFavorites -> PlaylistCardIconKind.FAVORITES
        isGenerated -> PlaylistCardIconKind.GENERATED
        isCatalogCopy -> PlaylistCardIconKind.CATALOG
        else -> PlaylistCardIconKind.USER
    }
    val width = with(LocalDensity.current) { LocalWindowInfo.current.containerSize.width.toDp() }
    val horizontalInset = if (width < dimens.compactWidthBreakpoint) {
        dimens.spacingSm
    } else {
        dimens.playlistCardHorizontalPadding
    }
    val showRetryButton = downloadState?.isFailed == true && onRetryDownload != null
    val trailingPadding = if (showRetryButton) dimens.minTouchTarget else horizontalInset
    val cardShape = RoundedCornerShape(dimens.radiusMd)
    val labelScale = (width / dimens.compactWidthBreakpoint)
        .coerceIn(1.1f, dimens.actionLabelMaxFontScale)

    Box(modifier = modifier.onSizeChanged { cardSize = it }) {
        Surface(
            modifier = Modifier
                .fillMaxWidth()
                .fillMaxHeight()
                .heightIn(min = dimens.playlistGridCardMinHeight)
                .clip(cardShape)
                .trackPressOffset { pressOffset = it }
                .combinedClickable(
                    role = Role.Button,
                    onClick = onClick,
                    onLongClick = onDelete?.let {
                        {
                            hapticFeedback.performHapticFeedback(HapticFeedbackType.LongPress)
                            menuExpanded = true
                        }
                    }
                ),
            shape = cardShape,
            color = MaterialTheme.colorScheme.surfaceContainer,
            border = BorderStroke(dimens.cardBorderWidth, MaterialTheme.colorScheme.outline)
        ) {
            val state = downloadState
            Box(
                modifier = Modifier.fillMaxWidth(),
                contentAlignment = Alignment.CenterStart
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(
                            start = horizontalInset,
                            end = trailingPadding,
                            top = dimens.playlistCardVerticalPadding,
                            bottom = dimens.playlistCardVerticalPadding
                        ),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    PlaylistCardIcon(
                        kind = iconKind,
                        iconFile = catalogIconFile,
                        modifier = Modifier.size(dimens.iconSizeMd)
                    )
                    Spacer(Modifier.width(dimens.spacingSm))
                    CompactLabels(labelScale) {
                        Text(
                            text = title,
                            style = MaterialTheme.typography.titleSmall,
                            color = MaterialTheme.colorScheme.onSurface,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f)
                        )
                    }
                    if (state != null) {
                        when {
                            state.isRunning -> {
                                val progressDesc = stringResource(
                                    R.string.playlist_download_progress,
                                    state.progressPercent
                                )
                                Spacer(Modifier.width(dimens.spacingXs))
                                CompactLabels(labelScale) {
                                    Text(
                                        text = stringResource(
                                            R.string.generator_percent,
                                            state.progressPercent
                                        ),
                                        style = MaterialTheme.typography.labelSmall.copy(
                                            fontFeatureSettings = "tnum"
                                        ),
                                        color = MaterialTheme.colorScheme.primary,
                                        maxLines = 1,
                                        softWrap = false,
                                        modifier = Modifier.semantics {
                                            contentDescription = progressDesc
                                        }
                                    )
                                }
                            }

                            state.isComplete -> {
                                Spacer(Modifier.width(dimens.spacingXs))
                                Icon(
                                    imageVector = Icons.Default.DownloadDone,
                                    contentDescription = stringResource(
                                        R.string.playlist_download_done
                                    ),
                                    tint = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier.size(dimens.iconSizeSm)
                                )
                            }
                        }
                    }
                }

                // Тонкая полоса прогресса по нижнему краю карточки: не сдвигает
                // содержимое и не меняет высоту карточки при старте/окончании загрузки.
                if (state != null && state.isRunning) {
                    val inProgressDesc = stringResource(R.string.playlist_download_in_progress)
                    LinearProgressIndicator(
                        progress = { state.progressFraction },
                        modifier = Modifier
                            .align(Alignment.BottomCenter)
                            .fillMaxWidth()
                            .height(dimens.playlistDownloadProgressHeight)
                            .semantics { contentDescription = inProgressDesc },
                        color = MaterialTheme.colorScheme.primary,
                        trackColor = AppTheme.controlTrack,
                        strokeCap = StrokeCap.Butt,
                        gapSize = dimens.playlistDownloadProgressGap,
                        drawStopIndicator = {}
                    )
                }
            }
        }

        // Ошибка нажимаемая: кнопка повтора 48 dp выровнена по правому центру
        // карточки, а текст оставляет под неё отступ и не перекрывается.
        if (showRetryButton) {
            IconButton(
                onClick = onRetryDownload,
                modifier = Modifier
                    .align(Alignment.CenterEnd)
                    .size(dimens.minTouchTarget)
            ) {
                Icon(
                    imageVector = Icons.Default.ErrorOutline,
                    contentDescription = stringResource(R.string.error_connection_common),
                    tint = MaterialTheme.colorScheme.error,
                    modifier = Modifier.size(dimens.iconSizeMd)
                )
            }
        }

        // Один пункт меню — «Удалить». Цвета и типографика из темы.
        if (onDelete != null && menuExpanded) {
            AppDeleteMenu(
                label = stringResource(R.string.playlist_delete_action),
                onDismiss = { menuExpanded = false },
                onDelete = onDelete,
                anchorOffset = pressOffset,
                anchorSize = cardSize
            )
        }
    }
}
