package com.personal.vibratuner.ui.schedule

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.personal.vibratuner.R
import com.personal.vibratuner.theme.AppTheme
import com.personal.vibratuner.ui.components.dismissKeyboardOnTapOutside
import com.personal.vibratuner.ui.settings.BluetoothDevicePicker

@Composable
internal fun FirstSessionBluetoothDialog(viewModel: ScheduleViewModel = viewModel()) {
    val offer by viewModel.suggestedBluetoothName.collectAsStateWithLifecycle()
    val initialName = offer ?: return
    var name by rememberSaveable { mutableStateOf(initialName) }
    val devices by viewModel.connectedDevices.collectAsStateWithLifecycle(initialValue = emptySet())

    AlertDialog(
        onDismissRequest = viewModel::dismissBluetoothOffer,
        modifier = Modifier.dismissKeyboardOnTapOutside(),
        containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
        title = { Text(stringResource(R.string.bluetooth_offer_title), style = MaterialTheme.typography.titleLarge) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Text(
                    stringResource(R.string.bluetooth_offer_body),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(Modifier.height(AppTheme.dimens.spacingMd))
                BluetoothDevicePicker(name, devices) { name = it }
            }
        },
        confirmButton = {
            TextButton(enabled = name.isNotBlank(), onClick = { viewModel.enableBluetooth(name) }) {
                Text(stringResource(R.string.bluetooth_offer_enable))
            }
        },
        dismissButton = {
            TextButton(onClick = viewModel::dismissBluetoothOffer) {
                Text(stringResource(R.string.btn_cancel), color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    )
}
