package com.personal.vibratuner.ui.components

import android.view.View
import android.view.WindowManager
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.DialogWindowProvider
import androidx.core.view.WindowCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.personal.vibratuner.R
import com.personal.vibratuner.core.platform.PlatformCompat
import com.personal.vibratuner.theme.AppTheme
import com.personal.vibratuner.ui.music.MusicViewModel

/**
 * Один элемент ОБЩЕГО выбора звука или плейлиста. Строка показывает название
 * (до двух строк), необязательную подпись (число треков у плейлиста),
 * индикатор выбора и кнопку предпрослушивания при наличии [previewUri].
 *
 * @param key стабильный ключ элемента (id трека/плейлиста, `builtin:<id>` или
 *   сохранённый URI своего файла).
 * @param title название звука или плейлиста.
 * @param subtitle необязательная вторая строка (число треков у плейлиста).
 * @param previewUri URI для предпрослушивания; `null` — кнопка предпросмотра
 *   не выводится (плейлист, «Вся библиотека», неизвестный встроенный звук).
 * @param enabled `false` — выбрать элемент нельзя (пустой плейлист).
 * @param id числовой id трека/плейлиста для сохранения выбора.
 */
@Immutable
data class SoundPickerItem(
    val key: String,
    val title: String,
    val subtitle: String? = null,
    val previewUri: String? = null,
    val enabled: Boolean = true,
    val id: Long? = null
)

/**
 * Предпрослушивание звука из общего окна выбора: состояние приходит из
 * координатора сервиса, UI своего состояния не хранит — иначе иконка
 * play/pause могла бы разойтись с реально звучащим звуком.
 */
@Stable
class SoundPreviewState(
    val playingUri: String?,
    /** Покой или музыка на паузе: прослушивание разрешено. Звук/сеанс играет — нет. */
    val available: Boolean,
    val onToggle: (uri: String, title: String) -> Unit,
    val onStop: () -> Unit
)

/**
 * Единственный контроллер предпрослушивания: связан с существующей привязкой
 * `MusicViewModel` к сервису (второй привязки и второго плеера не появляется).
 * Для встроенных микрозвуков передаётся `android.resource://`-URI, для своих
 * файлов — их content-URI: предпросмотр идёт тем же путём координатора.
 */
@Composable
fun rememberSoundPreview(model: MusicViewModel, isMicrosound: Boolean = false): SoundPreviewState {
    val playingUri by model.previewTrackUri.collectAsStateWithLifecycle()
    val available by model.previewAvailable.collectAsStateWithLifecycle()
    val onToggle = remember(model, isMicrosound) { { uri: String, title: String ->
        model.onPreviewToggle(uri, title, isMicrosound)
    } }
    val onStop = remember(model) { { model.onPreviewStop() } }
    return remember(playingUri, available, onToggle, onStop) {
        SoundPreviewState(
            playingUri = playingUri,
            available = available,
            onToggle = onToggle,
            onStop = onStop
        )
    }
}

/**
 * ОБЩЕЕ модальное окно выбора звука и плейлиста: шапка с заголовком и кнопкой
 * добавления файла с устройства, прокручиваемый список строк на всю ширину с
 * предпрослушиванием и закреплённая нижняя панель («Отмена»/«Сохранить»).
 * Используется всеми выборами звука/трека/плейлиста приложения.
 *
 * Выбор НЕ применяется сразу: нажатие на строку только отмечает её,
 * «Сохранить» отдаёт выбранный элемент через [onConfirm], «Отмена», Back
 * и тап вне окна ничего не меняют. Сохранённый вариант предвыбран и прокручен в вид.
 *
 * Предпрослушивание останавливается при любом закрытии окна, сохранении,
 * уходе приложения в фон ([LifecycleEventEffect] ON_STOP) и в конце файла
 * (событие приходит из координатора). Кнопка предпросмотра — отдельная
 * область нажатия 48 dp и выбор НЕ меняет.
 */
@Composable
fun SoundPickerDialog(
    title: String,
    items: List<SoundPickerItem>,
    selectedKey: String?,
    emptyText: String,
    onConfirm: (SoundPickerItem) -> Unit,
    onDismiss: () -> Unit,
    onImport: (() -> Unit)? = null,
    importedKey: String? = null,
    preview: SoundPreviewState? = null
) {
    val dimens = AppTheme.dimens
    val latestPreview by rememberUpdatedState(preview)
    val latestOnDismiss by rememberUpdatedState(onDismiss)

    // Уход в фон останавливает предпрослушивание; окно остаётся открытым.
    if (preview != null) {
        LifecycleEventEffect(Lifecycle.Event.ON_STOP) { latestPreview?.onStop() }
    }
    // Закрытие/сохранение/уход из композиции: второй проигрывающей строки нет.
    DisposableEffect(Unit) {
        onDispose { latestPreview?.onStop() }
    }

    // Несохранённый выбор. Импорт файла обновляет только черновик в окне:
    // данные вызывающего меняются исключительно по «Сохранить».
    var pendingKey by rememberSaveable(selectedKey) { mutableStateOf(selectedKey) }
    // Прокручиваем список только при открытии окна (к сохранённому варианту) и
    // после импорта нового файла — ручной тап по строке список не сдвигает.
    var scrollTargetKey by rememberSaveable(selectedKey) { mutableStateOf(selectedKey) }
    LaunchedEffect(importedKey) {
        if (importedKey != null) {
            pendingKey = importedKey
            scrollTargetKey = importedKey
        }
    }
    val pendingItem = items.firstOrNull { it.key == pendingKey && it.enabled }

    val listState = rememberLazyListState()
    LaunchedEffect(scrollTargetKey, items) {
        val target = scrollTargetKey ?: return@LaunchedEffect
        val index = items.indexOfFirst { it.key == target }
        if (index >= 0) {
            listState.scrollToItem(index)
            scrollTargetKey = null
        }
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(
            dismissOnBackPress = true,
            dismissOnClickOutside = true,
            // Полноэкранное окно с ПЕРВОГО кадра: промежуточного кадра с пустой
            // тёмной поверхностью во весь экран не бывает.
            usePlatformDefaultWidth = false,
            decorFitsSystemWindows = false
        )
    ) {
        PickerWindowChrome()
        val window = LocalWindowInfo.current.containerSize
        val short = with(LocalDensity.current) { window.height.toDp() < dimens.compactHeightBreakpoint }
        val narrow = with(LocalDensity.current) { window.width.toDp() < dimens.compactWidthBreakpoint }
        val inset = if (short || narrow) dimens.spacingSm else dimens.spacingMd
        val sectionGap = if (short) dimens.spacingSm else dimens.spacingMd

        var appeared by remember { mutableStateOf(false) }
        LaunchedEffect(Unit) { appeared = true }
        val appearProgressState = animateFloatAsState(
            targetValue = if (appeared) 1f else 0f,
            animationSpec = tween(
                durationMillis = dimens.soundPickerAppearDurationMs,
                easing = FastOutSlowInEasing
            ),
            label = "soundPickerAppear"
        )
        val initialScale = dimens.soundPickerAppearInitialScale
        val scrimColor = MaterialTheme.colorScheme.scrim

        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(scrimColor.copy(alpha = dimens.soundPickerScrimAlpha * appearProgressState.value))
                .windowInsetsPadding(WindowInsets.safeDrawing)
                // Полноэкранное окно диалога не даёт платформе поймать «внешний»
                // тап — закрываем окно тапом по пустому месту сами.
                .pointerInput(Unit) { detectTapGestures { latestOnDismiss() } }
                .padding(inset),
            contentAlignment = Alignment.Center
        ) {
            Surface(
                shape = RoundedCornerShape(dimens.radiusLg),
                color = MaterialTheme.colorScheme.surfaceContainerHigh,
                border = BorderStroke(
                    dimens.cardBorderWidth,
                    MaterialTheme.colorScheme.outline
                ),
                modifier = Modifier
                    .widthIn(max = dimens.soundPickerMaxWidth)
                    .fillMaxWidth()
                    .graphicsLayer {
                        val progress = appearProgressState.value
                        val scale = initialScale + (1f - initialScale) * progress
                        alpha = progress
                        scaleX = scale
                        scaleY = scale
                    }
                    // Поверхность поглощает тапы: они не закрывают окно.
                    .pointerInput(Unit) { detectTapGestures { } }
            ) {
                Column(modifier = Modifier.fillMaxWidth()) {
                    // Закреплённая шапка: заголовок на всю ширину и, если доступно,
                    // отдельная заметная кнопка добавления аудиофайла с устройства.
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(
                                start = inset,
                                end = inset,
                                top = inset,
                                bottom = sectionGap
                            )
                    ) {
                        Text(
                            text = title,
                            style = MaterialTheme.typography.titleLarge,
                            color = MaterialTheme.colorScheme.onSurface,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis
                        )
                        if (onImport != null) {
                            Spacer(modifier = Modifier.height(dimens.spacingSm))
                            SoundPickerImportButton(
                                label = stringResource(R.string.sound_picker_import),
                                onClick = onImport
                            )
                        }
                    }

                    HorizontalDivider(
                        thickness = dimens.cardBorderWidth,
                        color = MaterialTheme.colorScheme.outline
                    )

                    if (items.isEmpty()) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = inset, vertical = dimens.spacingLg),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                text = emptyText,
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                textAlign = TextAlign.Center
                            )
                        }
                    } else {
                        LazyColumn(
                            state = listState,
                            contentPadding = PaddingValues(
                                horizontal = inset,
                                vertical = dimens.spacingSm
                            ),
                            verticalArrangement = Arrangement.spacedBy(dimens.spacingSm),
                            modifier = Modifier
                                .fillMaxWidth()
                                .selectableGroup()
                                // Вес БЕЗ заполнения: список занимает ровно нужную высоту
                                // и не выталкивает шапку/кнопки на низких экранах и при
                                // крупном шрифте; длинный список прокручивается.
                                .weight(1f, fill = false)
                                .heightIn(max = dimens.soundPickerListMaxHeight)
                                .scrollIndicator(listState)
                        ) {
                            items(items = items, key = { it.key }) { item ->
                                SoundPickerRow(
                                    item = item,
                                    selected = item.key == pendingKey,
                                    preview = preview,
                                    onSelect = {
                                        if (item.enabled) pendingKey = item.key
                                    }
                                )
                            }
                        }
                    }

                    HorizontalDivider(
                        thickness = dimens.cardBorderWidth,
                        color = MaterialTheme.colorScheme.outline
                    )

                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = inset, vertical = dimens.spacingSm)
                    ) {
                        DialogActions(
                            cancelLabel = stringResource(R.string.sound_picker_cancel),
                            confirmLabel = stringResource(R.string.sound_picker_save),
                            onDismiss = onDismiss,
                            enabled = pendingItem != null,
                            onConfirm = { pendingItem?.let(onConfirm) }
                        )
                    }
                }
            }
        }
    }
}

/**
 * Полноширинная кнопка добавления своего аудиофайла из памяти устройства:
 * всегда закреплена в шапке окна, не сжимается до одинокого «+» на крупном шрифте
 * и визуально не спорит с основной акцентной кнопкой «Сохранить» внизу.
 */
@Composable
private fun SoundPickerImportButton(
    label: String,
    onClick: () -> Unit
) {
    val dimens = AppTheme.dimens
    val shape = RoundedCornerShape(dimens.radiusMd)
    Surface(
        shape = shape,
        color = MaterialTheme.colorScheme.surfaceContainer,
        border = BorderStroke(
            dimens.cardBorderWidth,
            MaterialTheme.colorScheme.outline
        ),
        modifier = Modifier
            .fillMaxWidth()
            .clip(shape)
            .clickable(role = Role.Button, onClick = onClick)
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.Center,
            modifier = Modifier
                .fillMaxWidth()
                .defaultMinSize(minHeight = dimens.minTouchTarget)
                .padding(horizontal = dimens.spacingMd, vertical = dimens.spacingSm)
        ) {
            Icon(
                imageVector = Icons.Default.Add,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(dimens.iconSizeSm)
            )
            Spacer(modifier = Modifier.width(dimens.spacingSm))
            Text(
                text = label,
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.primary,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

/**
 * Полноширинная строка выбора: слева индикатор выбора (круг с галочкой),
 * по центру название (до двух строк) и необязательная подпись, справа кнопка
 * предпрослушивания (только у элементов с [SoundPickerItem.previewUri]).
 * Смена состояния плавная (150 мс) и без сдвига разметки.
 */
@Composable
private fun SoundPickerRow(
    item: SoundPickerItem,
    selected: Boolean,
    preview: SoundPreviewState?,
    onSelect: () -> Unit
) {
    val dimens = AppTheme.dimens
    val colors = MaterialTheme.colorScheme
    val isPreviewing = preview != null &&
        item.previewUri != null &&
        preview.playingUri == item.previewUri
    val showPreviewButton = preview != null && item.previewUri != null

    val borderColor by animateColorAsState(
        targetValue = when {
            selected -> colors.primary
            isPreviewing -> colors.tertiary
            else -> colors.outline
        },
        animationSpec = tween(durationMillis = dimens.soundPickerSelectionAnimationMs),
        label = "soundPickerBorderColor"
    )
    val containerColor by animateColorAsState(
        targetValue = if (selected) {
            colors.surfaceContainerHighest
        } else {
            colors.surfaceContainer
        },
        animationSpec = tween(durationMillis = dimens.soundPickerSelectionAnimationMs),
        label = "soundPickerContainerColor"
    )
    val titleColor = if (item.enabled) {
        colors.onSurface
    } else {
        colors.onSurfaceVariant.copy(alpha = dimens.disabledContentAlpha)
    }
    val subtitleColor = if (item.enabled) {
        colors.onSurfaceVariant
    } else {
        colors.onSurfaceVariant.copy(alpha = dimens.disabledContentAlpha)
    }

    val shape = RoundedCornerShape(dimens.radiusMd)
    Surface(
        shape = shape,
        color = containerColor,
        border = BorderStroke(
            if (selected) dimens.soundPickerSelectedBorderWidth else dimens.cardBorderWidth,
            borderColor
        ),
        modifier = Modifier
            .fillMaxWidth()
            .clip(shape)
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier
                // Выбор — тап по строке; состояние выбора доступно
                // экранному диктору (selectable + selected).
                .selectable(
                    selected = selected,
                    enabled = item.enabled,
                    role = Role.RadioButton,
                    onClick = onSelect
                )
                .fillMaxWidth()
                .defaultMinSize(minHeight = dimens.soundPickerRowMinHeight)
                .padding(
                    start = dimens.spacingMd,
                    end = if (showPreviewButton) dimens.spacingXs else dimens.spacingMd,
                    top = dimens.spacingSm,
                    bottom = dimens.spacingSm
                )
        ) {
            SelectionRadioIndicator(
                selected = selected,
                enabled = item.enabled
            )

            Spacer(modifier = Modifier.width(dimens.spacingMd))

            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = item.title,
                    style = MaterialTheme.typography.bodyLarge.copy(
                        fontWeight = if (selected) FontWeight.Medium else FontWeight.Normal
                    ),
                    color = titleColor,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
                if (item.subtitle != null) {
                    Spacer(modifier = Modifier.height(dimens.spacingXs))
                    Text(
                        text = item.subtitle,
                        style = MaterialTheme.typography.bodyMedium,
                        color = subtitleColor,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }

            if (showPreviewButton) {
                val activePreview = preview!!
                val previewUri = item.previewUri!!
                Spacer(modifier = Modifier.width(dimens.spacingXs))
                PreviewPlayButton(
                    isPreviewing = isPreviewing,
                    enabled = activePreview.available || isPreviewing,
                    selectedRow = selected,
                    onClick = {
                        if (isPreviewing) {
                            activePreview.onStop()
                        } else {
                            activePreview.onToggle(previewUri, item.title)
                        }
                    }
                )
            }
        }
    }
}

@Composable
private fun SelectionRadioIndicator(
    selected: Boolean,
    enabled: Boolean
) {
    val dimens = AppTheme.dimens
    val colors = MaterialTheme.colorScheme
    val fill by animateColorAsState(
        targetValue = if (selected) colors.primary else Color.Transparent,
        animationSpec = tween(durationMillis = dimens.soundPickerSelectionAnimationMs),
        label = "soundPickerRadioFill"
    )
    val ringColor by animateColorAsState(
        targetValue = when {
            selected -> colors.primary
            enabled -> colors.onSurfaceVariant
            else -> colors.onSurfaceVariant.copy(alpha = dimens.disabledContentAlpha)
        },
        animationSpec = tween(durationMillis = dimens.soundPickerSelectionAnimationMs),
        label = "soundPickerRadioRing"
    )

    Surface(
        shape = CircleShape,
        color = fill,
        border = BorderStroke(dimens.soundPickerRadioBorderWidth, ringColor),
        modifier = Modifier.size(dimens.soundPickerRadioSize)
    ) {
        Box(contentAlignment = Alignment.Center) {
            if (selected) {
                Icon(
                    imageVector = Icons.Default.Check,
                    contentDescription = null,
                    tint = colors.onPrimary,
                    modifier = Modifier.size(dimens.soundPickerRadioCheckSize)
                )
            }
        }
    }
}

@Composable
private fun PreviewPlayButton(
    isPreviewing: Boolean,
    enabled: Boolean,
    selectedRow: Boolean,
    onClick: () -> Unit
) {
    val dimens = AppTheme.dimens
    val colors = MaterialTheme.colorScheme
    val badgeColor by animateColorAsState(
        targetValue = when {
            isPreviewing -> colors.primary
            !enabled -> colors.surfaceContainerHigh.copy(alpha = dimens.disabledContentAlpha)
            selectedRow -> colors.surfaceContainerHigh
            else -> colors.surfaceContainerHighest
        },
        animationSpec = tween(durationMillis = dimens.soundPickerSelectionAnimationMs),
        label = "soundPickerPreviewContainer"
    )
    val iconColor by animateColorAsState(
        targetValue = when {
            isPreviewing -> colors.onPrimary
            enabled -> colors.onSurface
            else -> colors.onSurfaceVariant.copy(alpha = dimens.disabledContentAlpha)
        },
        animationSpec = tween(durationMillis = dimens.soundPickerSelectionAnimationMs),
        label = "soundPickerPreviewIcon"
    )

    // Внешняя область нажатия 48 dp: легко попасть пальцем и не перепутать с выбором строки.
    IconButton(
        enabled = enabled,
        onClick = onClick,
        modifier = Modifier.size(dimens.minTouchTarget)
    ) {
        Surface(
            shape = CircleShape,
            color = badgeColor,
            modifier = Modifier.size(dimens.soundPickerPreviewButtonSize)
        ) {
            Box(contentAlignment = Alignment.Center) {
                Icon(
                    imageVector = if (isPreviewing) Icons.Default.Pause else Icons.Default.PlayArrow,
                    contentDescription = stringResource(
                        if (isPreviewing) {
                            R.string.sound_picker_preview_pause
                        } else {
                            R.string.sound_picker_preview_play
                        }
                    ),
                    tint = iconColor,
                    modifier = Modifier.size(dimens.iconSizeSm)
                )
            }
        }
    }
}

/**
 * Настройка окна выбора: окно открывается ПОВЕРХ редактора или экрана, поэтому
 * системное затемнение и системная анимация окна отключены (иначе экран на кадр
 * темнеет до появления содержимого). Плавное затемнение рисуется в Compose
 * синхронно с появлением карточки.
 */
@Composable
private fun PickerWindowChrome() {
    val view = LocalView.current
    SideEffect {
        val window = view.findDialogWindow() ?: return@SideEffect
        window.clearFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
        window.setDimAmount(0f)
        window.setWindowAnimations(0)
        PlatformCompat.configureEdgeToEdgeDialogWindow(window)
        WindowCompat.getInsetsController(window, view).apply {
            isAppearanceLightStatusBars = false
            isAppearanceLightNavigationBars = false
        }
    }
}

/** Окно Compose-диалога: им является `DialogLayout` (реализует `DialogWindowProvider`). */
internal fun View.findDialogWindow(): android.view.Window? {
    var current: Any? = this
    while (current != null) {
        if (current is DialogWindowProvider) return current.window
        current = (current as? View)?.parent
    }
    return null
}
