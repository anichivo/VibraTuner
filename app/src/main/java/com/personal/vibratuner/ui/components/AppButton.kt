package com.personal.vibratuner.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Density
import com.personal.vibratuner.theme.AppTheme

@Composable
fun AppPrimaryButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    icon: ImageVector? = null,
    enabled: Boolean = true,
    contentPadding: PaddingValues = ButtonDefaults.ContentPadding
) {
    val dimens = AppTheme.dimens
    // Нажатое состояние акцентной кнопки — Accent pressed (#C6613F) из темы.
    val interactionSource = remember { MutableInteractionSource() }
    val isPressed by interactionSource.collectIsPressedAsState()
    Button(
        onClick = onClick,
        modifier = modifier.defaultMinSize(minHeight = dimens.minTouchTarget),
        shape = RoundedCornerShape(dimens.radiusPill),
        enabled = enabled,
        interactionSource = interactionSource,
        contentPadding = contentPadding,
        colors = ButtonDefaults.buttonColors(
            containerColor = if (isPressed) {
                AppTheme.accentPressed
            } else {
                MaterialTheme.colorScheme.primary
            },
            contentColor = MaterialTheme.colorScheme.onPrimary,
            disabledContainerColor = MaterialTheme.colorScheme.surfaceVariant,
            disabledContentColor = MaterialTheme.colorScheme.onSurfaceVariant.copy(
                alpha = dimens.disabledContentAlpha
            )
        )
    ) {
        AppButtonContent(text, icon)
    }
}

@Composable
fun AppOutlinedButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    icon: ImageVector? = null,
    enabled: Boolean = true,
    contentPadding: PaddingValues = ButtonDefaults.ContentPadding
) {
    val dimens = AppTheme.dimens
    OutlinedButton(
        onClick = onClick,
        modifier = modifier.defaultMinSize(minHeight = dimens.minTouchTarget),
        shape = RoundedCornerShape(dimens.radiusPill),
        enabled = enabled,
        border = BorderStroke(dimens.cardBorderWidth, MaterialTheme.colorScheme.outline),
        contentPadding = contentPadding,
        colors = ButtonDefaults.outlinedButtonColors(
            contentColor = MaterialTheme.colorScheme.onSurface
        )
    ) {
        AppButtonContent(text, icon)
    }
}

@Composable
private fun AppButtonContent(text: String, icon: ImageVector?) {
    val dimens = AppTheme.dimens
    if (icon != null) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            modifier = Modifier.size(dimens.iconSizeSm)
        )
        Spacer(modifier = Modifier.width(dimens.spacingSm))
    }
    Text(
        text = text,
        textAlign = TextAlign.Center,
        style = MaterialTheme.typography.labelLarge
    )
}

/** Для коротких подписей в фиксированных панелях. Текст формы сохраняет системный масштаб. */
@Composable
internal fun CompactLabels(
    maxScale: Float = AppTheme.dimens.actionLabelMaxFontScale,
    content: @Composable () -> Unit
) {
    val density = LocalDensity.current
    CompositionLocalProvider(
        LocalDensity provides Density(density.density, density.fontScale.coerceAtMost(maxScale)),
        content = content
    )
}

/** Кнопка подтверждения переносится только целиком, не сжимаясь до нескольких букв. */
@Composable
internal fun DialogActions(
    cancelLabel: String,
    confirmLabel: String,
    onDismiss: () -> Unit,
    enabled: Boolean = true,
    modifier: Modifier = Modifier.fillMaxWidth(),
    onConfirm: () -> Unit
) {
    val dimens = AppTheme.dimens
    CompactLabels {
        val inset = if (LocalDensity.current.fontScale > 1f) dimens.spacingSm else dimens.spacingMd
        val padding = PaddingValues(horizontal = inset, vertical = dimens.spacingXs)
        FlowRow(
            modifier = modifier,
            horizontalArrangement = Arrangement.spacedBy(dimens.spacingSm, Alignment.End),
            verticalArrangement = Arrangement.spacedBy(dimens.spacingSm)
        ) {
            AppOutlinedButton(text = cancelLabel, onClick = onDismiss, contentPadding = padding)
            AppPrimaryButton(text = confirmLabel, onClick = onConfirm, enabled = enabled, contentPadding = padding)
        }
    }
}
