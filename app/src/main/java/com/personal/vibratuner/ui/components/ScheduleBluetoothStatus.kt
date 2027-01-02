package com.personal.vibratuner.ui.components

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import com.personal.vibratuner.R
import com.personal.vibratuner.audio.ScheduleConnection

@Composable
fun ScheduleBluetoothStatus(connection: ScheduleConnection) {
    val name = connection.settings.deviceName
    Text(
        text = when {
            name.isBlank() -> stringResource(R.string.bluetooth_empty)
            connection.allowed -> stringResource(R.string.bluetooth_connected, name)
            else -> stringResource(R.string.bluetooth_missing, name)
        },
        style = MaterialTheme.typography.bodyMedium,
        color = if (connection.allowed) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.tertiary
    )
}
