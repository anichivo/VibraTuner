package com.personal.vibratuner.ui.components

import android.content.ActivityNotFoundException
import android.util.Log
import androidx.activity.result.ActivityResultLauncher
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SliderColors
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.SwitchColors
import androidx.compose.material3.SwitchDefaults
import androidx.compose.runtime.Composable
import com.personal.vibratuner.theme.AppTheme

@Composable
internal fun appSliderColors(): SliderColors = SliderDefaults.colors(
    thumbColor = MaterialTheme.colorScheme.primary,
    activeTrackColor = MaterialTheme.colorScheme.primary,
    inactiveTrackColor = AppTheme.controlTrack
)

/** Единый набор MIME-типов аудио для SAF-выбора файлов. */
val AUDIO_DOCUMENT_MIME_TYPES: Array<String> =
    arrayOf("audio/*", "application/ogg", "application/x-flac")

/**
 * Единые контрастные цвета Switch в тёмной теме приложения: выключенный thumb
 * (`onSurfaceVariant`) всегда различим на дорожке (`surfaceContainerHighest`).
 */
@Composable
fun appSwitchColors(): SwitchColors = SwitchDefaults.colors(
    checkedThumbColor = MaterialTheme.colorScheme.onPrimary,
    checkedTrackColor = MaterialTheme.colorScheme.primary,
    uncheckedThumbColor = MaterialTheme.colorScheme.onSurfaceVariant,
    uncheckedTrackColor = MaterialTheme.colorScheme.surfaceContainerHighest,
    uncheckedBorderColor = MaterialTheme.colorScheme.outline
)

/**
 * Системный выбор файла или запрос разрешения может быть недоступен
 * в прошивке либо заблокирован политикой рабочего профиля.
 */
fun <T> ActivityResultLauncher<T>.launchSafely(input: T, tag: String) {
    try {
        launch(input)
    } catch (e: ActivityNotFoundException) {
        Log.w(tag, "Системный диалог недоступен на устройстве", e)
    } catch (e: SecurityException) {
        Log.w(tag, "Система запретила открытие диалога", e)
    }
}
