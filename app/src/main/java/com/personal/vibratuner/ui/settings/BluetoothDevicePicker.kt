package com.personal.vibratuner.ui.settings

import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AssistChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import com.personal.vibratuner.R
import com.personal.vibratuner.theme.AppTheme
import com.personal.vibratuner.ui.components.rememberDoneKeyboardActions

@Composable
internal fun BluetoothDevicePicker(
    name: String,
    connectedNames: Set<String>,
    onNameChanged: (String) -> Unit
) {
    val dimens = AppTheme.dimens
    val nameLabel = stringResource(R.string.bluetooth_name)
    Text(nameLabel, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    Spacer(modifier = Modifier.height(dimens.spacingXs))
    OutlinedTextField(
        value = name,
        onValueChange = onNameChanged,
        singleLine = true,
        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
        keyboardActions = rememberDoneKeyboardActions(),
        colors = OutlinedTextFieldDefaults.colors(
            focusedContainerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
            unfocusedContainerColor = MaterialTheme.colorScheme.surfaceContainerHigh
        ),
        modifier = Modifier.fillMaxWidth().semantics { contentDescription = nameLabel }
    )
    Spacer(modifier = Modifier.height(dimens.spacingSm))
    connectedNames.forEach { device ->
        if (!device.equals(name.trim(), ignoreCase = true)) {
            AssistChip(
                onClick = { onNameChanged(device) },
                label = { Text(device) },
                modifier = Modifier.heightIn(min = dimens.minTouchTarget)
            )
        }
    }
}
