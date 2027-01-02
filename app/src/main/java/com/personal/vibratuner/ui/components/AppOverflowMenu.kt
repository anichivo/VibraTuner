package com.personal.vibratuner.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import com.personal.vibratuner.R
import com.personal.vibratuner.theme.AppTheme
import kotlin.math.roundToInt

/** Пункт меню «⋮»: готовая подпись и действие. [enabled] = false — пункт виден, но недоступен. */
data class AppMenuItem(
    val label: String,
    val onClick: () -> Unit,
    val destructive: Boolean = false,
    val enabled: Boolean = true,
    val trailingIcon: ImageVector? = null
)

/**
 * Кнопка «⋮» с выпадающим меню (действия со строкой списка).
 * Все цвета и размеры берутся из темы. Само меню строится лениво при открытии,
 * чтобы строки длинных списков не держали лишние узлы `DropdownMenu`.
 */
@Composable
fun AppOverflowMenuButton(
    items: List<AppMenuItem>,
    modifier: Modifier = Modifier,
    contentDescription: String = stringResource(R.string.action_more)
) {
    AppOverflowMenuButton(
        modifier = modifier,
        contentDescription = contentDescription,
        itemsProvider = { items }
    )
}

@Composable
fun AppOverflowMenuButton(
    modifier: Modifier = Modifier,
    contentDescription: String = stringResource(R.string.action_more),
    itemsProvider: @Composable () -> List<AppMenuItem>
) {
    val dimens = AppTheme.dimens
    var expanded by remember { mutableStateOf(false) }

    Box {
        IconButton(
            onClick = { expanded = true },
            modifier = modifier.size(dimens.minTouchTarget)
        ) {
            Icon(
                imageVector = Icons.Default.MoreVert,
                contentDescription = contentDescription,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(dimens.iconSizeSm)
            )
        }

        if (expanded) {
            AppActionMenu(itemsProvider(), onDismiss = { expanded = false })
        }
    }
}

/**
 * Запоминает координаты последнего касания в локальных координатах элемента,
 * не перехватывая жест (прокрутка, тап и долгое нажатие работают как обычно).
 */
fun Modifier.trackPressOffset(onPress: (Offset) -> Unit): Modifier =
    pointerInput(Unit) {
        awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
            onPress(down.position)
        }
    }

/**
 * Меню долгого нажатия на карточку плейлиста, сеанса или микрозвука.
 * Якорь ставится в точку касания с отступом от краёв карточки, поэтому меню
 * открывается рядом с пальцем и намеренно перекрывает карточку, не сливаясь
 * пиксель в пиксель с границами элементов.
 */
@Composable
fun AppDeleteMenu(
    label: String,
    onDismiss: () -> Unit,
    onDelete: () -> Unit,
    anchorOffset: Offset? = null,
    anchorSize: IntSize = IntSize.Zero
) {
    val dimens = AppTheme.dimens
    val edgeInsetPx = with(LocalDensity.current) { dimens.spacingMd.roundToPx() }
    val anchorX = when {
        anchorOffset != null && anchorSize.width > edgeInsetPx * 2 ->
            anchorOffset.x.roundToInt().coerceIn(edgeInsetPx, anchorSize.width - edgeInsetPx)
        anchorOffset != null -> anchorOffset.x.roundToInt().coerceAtLeast(0)
        anchorSize.width > 0 -> anchorSize.width / 2
        else -> edgeInsetPx
    }
    val anchorY = when {
        anchorOffset != null && anchorSize.height > 0 -> {
            val minY = (anchorSize.height * 0.25f).roundToInt()
            val maxY = (anchorSize.height * 0.7f).roundToInt().coerceAtLeast(minY)
            anchorOffset.y.roundToInt().coerceIn(minY, maxY)
        }
        anchorSize.height > 0 -> anchorSize.height / 2
        else -> edgeInsetPx
    }
    Box(modifier = Modifier.offset { IntOffset(anchorX, anchorY) }) {
        AppActionMenu(
            items = listOf(AppMenuItem(label, onDelete, destructive = true)),
            onDismiss = onDismiss
        )
    }
}

/** Вызывается внутри Box якоря только пока меню открыто. */
@Composable
fun AppActionMenu(items: List<AppMenuItem>, onDismiss: () -> Unit) {
    val dimens = AppTheme.dimens
    val colors = MaterialTheme.colorScheme
    DropdownMenu(
        expanded = true,
        onDismissRequest = onDismiss,
        shape = RoundedCornerShape(dimens.radiusLg),
        border = BorderStroke(dimens.cardBorderWidth, colors.outline),
        containerColor = colors.surfaceContainerHigh,
        shadowElevation = dimens.floatingPlayerElevation
    ) {
        items.forEachIndexed { index, item ->
            if (index > 0 && item.destructive && !items[index - 1].destructive) {
                HorizontalDivider(
                    modifier = Modifier.padding(horizontal = dimens.spacingLg, vertical = dimens.spacingXs),
                    color = colors.outline
                )
            }
            val textColor = when {
                !item.enabled -> colors.onSurfaceVariant
                item.destructive -> colors.onErrorContainer
                else -> colors.onSurface
            }
            DropdownMenuItem(
                modifier = Modifier
                    .padding(horizontal = dimens.spacingSm)
                    .clip(RoundedCornerShape(dimens.radiusSm))
                    .heightIn(min = dimens.minTouchTarget),
                contentPadding = PaddingValues(horizontal = dimens.spacingMd, vertical = dimens.spacingXs),
                text = { Text(item.label, style = MaterialTheme.typography.labelLarge, color = textColor) },
                trailingIcon = item.trailingIcon?.let { icon ->
                    {
                        Icon(
                            imageVector = icon,
                            contentDescription = null,
                            tint = colors.onSurfaceVariant,
                            modifier = Modifier.size(dimens.iconSizeSm)
                        )
                    }
                },
                enabled = item.enabled,
                onClick = {
                    onDismiss()
                    item.onClick()
                }
            )
        }
    }
}
