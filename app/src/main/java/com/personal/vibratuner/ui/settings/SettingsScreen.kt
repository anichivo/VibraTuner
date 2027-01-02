package com.personal.vibratuner.ui.settings

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import androidx.annotation.StringRes
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.RadioButtonDefaults
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.personal.vibratuner.R
import com.personal.vibratuner.audio.ScheduleConnection
import com.personal.vibratuner.audio.choppy.ChoppyValidator
import com.personal.vibratuner.core.config.AppConfig
import com.personal.vibratuner.core.config.AppVersion
import com.personal.vibratuner.core.i18n.AppLanguage
import com.personal.vibratuner.core.platform.PlatformCompat
import com.personal.vibratuner.theme.AppTheme
import com.personal.vibratuner.data.youtube.EngineStatus
import com.personal.vibratuner.data.youtube.PluginStatus
import com.personal.vibratuner.data.youtube.PLUGIN_PACKAGE
import com.personal.vibratuner.ui.components.AppOutlinedButton
import com.personal.vibratuner.ui.components.AppCard
import com.personal.vibratuner.ui.components.AppWebLink
import com.personal.vibratuner.ui.components.HelpIcon
import com.personal.vibratuner.ui.components.HelpTopic
import com.personal.vibratuner.ui.components.IntervalInputField
import com.personal.vibratuner.ui.components.ScheduleBluetoothStatus
import com.personal.vibratuner.ui.components.SettingSliderRow
import com.personal.vibratuner.ui.components.appSwitchColors
import com.personal.vibratuner.ui.components.dismissKeyboardOnTapOutside
import com.personal.vibratuner.ui.components.rememberDoneKeyboardActions
import kotlin.math.roundToInt
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

@Composable
fun SettingsScreen(
    contentPadding: PaddingValues,
    onShowSnackbar: (String) -> Unit,
    modifier: Modifier = Modifier,
    viewModel: SettingsViewModel = viewModel(),
    storageViewModel: StorageViewModel = viewModel()
) {
    var showReliability by rememberSaveable { mutableStateOf(false) }
    var showStorage by rememberSaveable { mutableStateOf(false) }
    val scrollState = rememberScrollState()
    val scope = rememberCoroutineScope()
    var openStorageJob by remember { mutableStateOf<Job?>(null) }

    // Прогреваем подсчёт памяти в фоне при входе в «Настройки», чтобы
    // открытие экрана «Память» не моргало индикатором загрузки.
    LaunchedEffect(storageViewModel) {
        storageViewModel.refreshIfNeeded()
    }

    if (showReliability) {
        ReliabilityScreen(
            contentPadding = contentPadding,
            onBack = { showReliability = false },
            modifier = modifier,
            viewModel = viewModel
        )
        return
    }

    if (showStorage) {
        StorageScreen(
            contentPadding = contentPadding,
            onBack = { showStorage = false },
            onShowSnackbar = onShowSnackbar,
            modifier = modifier,
            viewModel = storageViewModel
        )
        return
    }

    val dimens = AppTheme.dimens
    val context = LocalContext.current
    // Версия читается в рантайме (PackageManager): BuildConfig выключен, а
    // версия НИКОГДА не хардкодится в интерфейсе.
    val appVersion = remember(context) { AppVersion.currentName(context) }
    val volumeRampSec by viewModel.volumeRampDurationSec.collectAsStateWithLifecycle()
    val scheduledFromMax by viewModel.scheduledFromMax.collectAsStateWithLifecycle()
    val choppyEnabled by viewModel.choppyEnabled.collectAsStateWithLifecycle()
    val choppyPlayMin by viewModel.choppyPlayMinutes.collectAsStateWithLifecycle()
    val choppyPauseMin by viewModel.choppyPauseMinutes.collectAsStateWithLifecycle()
    // Проверка обновлений (часть 2): состояние — только из UpdateRepository
    // через SettingsViewModel, сеть из UI не выполняется.
    val autoUpdateCheckEnabled by viewModel.autoUpdateCheckEnabled.collectAsStateWithLifecycle()
    val updateAvailable by viewModel.updateAvailable.collectAsStateWithLifecycle()
    val latestVersionName by viewModel.latestVersionName.collectAsStateWithLifecycle()
    val latestReleaseUrl by viewModel.latestReleaseUrl.collectAsStateWithLifecycle()
    val appLanguage by viewModel.appLanguage.collectAsStateWithLifecycle()

    var localRampSec by remember { mutableIntStateOf(volumeRampSec) }
    LaunchedEffect(volumeRampSec) {
        localRampSec = volumeRampSec
    }

    var playInput by rememberSaveable { mutableStateOf(choppyPlayMin.toString()) }
    var pauseInput by rememberSaveable { mutableStateOf(choppyPauseMin.toString()) }
    LaunchedEffect(choppyPlayMin) {
        if (playInput.toIntOrNull() != choppyPlayMin) {
            playInput = choppyPlayMin.toString()
        }
    }
    LaunchedEffect(choppyPauseMin) {
        if (pauseInput.toIntOrNull() != choppyPauseMin) {
            pauseInput = choppyPauseMin.toString()
        }
    }

    // «Готово» на числовой клавиатуре снимает фокус и прячет клавиатуру.
    val doneActions = rememberDoneKeyboardActions()

    Column(
        modifier = modifier
            .fillMaxSize()
            .dismissKeyboardOnTapOutside()
            .consumeWindowInsets(contentPadding)
            .imePadding()
            .verticalScroll(scrollState)
            .padding(contentPadding)
            .padding(dimens.spacingMd)
    ) {
        Text(
            text = stringResource(R.string.settings_title),
            style = MaterialTheme.typography.headlineLarge,
            color = MaterialTheme.colorScheme.onBackground
        )

        // 1. Нарастание громкости будильника
        SettingsSectionHeader(R.string.settings_ramp_section)

        val maxRamp = SettingsViewModel.MAX_VOLUME_RAMP_SEC.toFloat()
        SettingSliderRow(
            title = stringResource(R.string.settings_ramp_duration),
            description = stringResource(R.string.settings_ramp_desc),
            valueText = if (localRampSec > 0) {
                stringResource(R.string.settings_seconds_format, localRampSec)
            } else {
                stringResource(R.string.settings_ramp_disabled)
            },
            value = (localRampSec / maxRamp).coerceIn(0f, 1f),
            valueRange = 0f..1f,
            onValueChange = { progress ->
                localRampSec = (progress * maxRamp).roundToInt()
                    .coerceIn(0, SettingsViewModel.MAX_VOLUME_RAMP_SEC)
            },
            onValueChangeFinished = {
                viewModel.onVolumeRampDurationChanged(localRampSec)
            }
        )

        Spacer(modifier = Modifier.height(dimens.spacingSm))

        AppCard(modifier = Modifier.fillMaxWidth()) {
            SettingsSwitchRow(
                title = stringResource(R.string.scheduled_mode_switch),
                checked = scheduledFromMax,
                onCheckedChange = viewModel::onScheduledFromMaxChanged
            )

            Spacer(modifier = Modifier.height(dimens.spacingXs))

            Text(
                text = stringResource(R.string.scheduled_mode_desc),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }

        // 2. Прерывистая музыка
        SettingsSectionHeader(R.string.settings_choppy_section, HelpTopic.INTERMITTENT_MUSIC)

        AppCard(modifier = Modifier.fillMaxWidth()) {
            Column {
                SettingsSwitchRow(
                    title = stringResource(R.string.settings_choppy_enable),
                    checked = choppyEnabled,
                    onCheckedChange = { viewModel.onChoppyEnabledChanged(it) }
                )

                Spacer(modifier = Modifier.height(dimens.spacingMd))

                // Подписи полей вынесены НАД рамкой: длинные русские тексты
                // («Интервал музыки X (мин)») не помещаются в вырез верхней
                // границы OutlinedTextField и пересекали её. Поля стоят в ОДНОМ
                // ряду с равным весом, поэтому подпись может переноситься на
                // две строки при крупном системном шрифте и никогда не наезжает
                // на рамку и не обрезается: подписи обеих полей занимают не
                // меньше двух строк (minLines), иначе поля разъезжались бы по
                // вертикали, когда одна подпись в одну строку, другая в две.
                // Ограничения «пауза короче интервала» больше нет (часть 2
                // фидбека): сохраняются любые значения, проверяется только
                // техническая разумность — оба числа введены и больше нуля.
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(dimens.spacingSm),
                    verticalAlignment = Alignment.Bottom
                ) {
                    IntervalInputField(
                        label = stringResource(R.string.settings_choppy_play_interval),
                        value = playInput,
                        onValueChange = { raw ->
                            val filtered = raw.filter { it in '0'..'9' }.take(3)
                            playInput = filtered
                            val p = filtered.toIntOrNull() ?: 0
                            val pa = pauseInput.toIntOrNull() ?: 0
                            if (ChoppyValidator.validate(p, pa)) {
                                viewModel.onChoppyIntervalsChanged(p, pa)
                            }
                        },
                        keyboardActions = doneActions,
                        modifier = Modifier.weight(1f)
                    )

                    IntervalInputField(
                        label = stringResource(R.string.settings_choppy_pause_interval),
                        value = pauseInput,
                        onValueChange = { raw ->
                            val filtered = raw.filter { it in '0'..'9' }.take(3)
                            pauseInput = filtered
                            val p = playInput.toIntOrNull() ?: 0
                            val pa = filtered.toIntOrNull() ?: 0
                            if (ChoppyValidator.validate(p, pa)) {
                                viewModel.onChoppyIntervalsChanged(p, pa)
                            }
                        },
                        keyboardActions = doneActions,
                        modifier = Modifier.weight(1f)
                    )
                }

                Spacer(modifier = Modifier.height(dimens.spacingSm))

                // Ошибки ввода нет: подпись всегда описывает ДЕЙСТВУЮЩИЕ значения
                // (пока поле правится, в силе остаются последние сохранённые).
                Text(
                    text = stringResource(R.string.settings_choppy_desc, choppyPlayMin, choppyPauseMin),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }

        val connection by viewModel.bluetoothConnection.collectAsStateWithLifecycle()
        connection?.let {
            BluetoothSettings(it, viewModel::onBluetoothEnabledChanged, viewModel::onBluetoothNameChanged)
        }

        SettingsSectionHeader(R.string.youtube_section)
        YouTubeSettings(viewModel)

        // Память
        SettingsSectionHeader(R.string.settings_storage_section)

        AppCard(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(dimens.radiusMd))
                .clickable(role = Role.Button) {
                    openStorageJob?.cancel()
                    openStorageJob = scope.launch {
                        storageViewModel.prepareForDisplay()
                        showStorage = true
                    }
                }
        ) {
            Text(
                text = stringResource(R.string.settings_storage_btn),
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurface
            )
            Text(
                text = stringResource(R.string.settings_storage_desc),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }

        // Экран «Надёжность» (над «Обновления»)
        SettingsSectionHeader(R.string.settings_reliability_section)

        AppCard(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(dimens.radiusMd))
                .clickable(role = Role.Button) { showReliability = true }
        ) {
            Text(
                text = stringResource(R.string.settings_reliability_btn),
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurface
            )
            Text(
                text = stringResource(R.string.settings_reliability_desc),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }

        // Проверка обновлений: единственный переключатель. Включение сразу
        // запускает ОДНУ проверку в UpdateRepository — сеть из UI не идёт.
        SettingsSectionHeader(R.string.settings_updates_section)

        AppCard(modifier = Modifier.fillMaxWidth()) {
            SettingsSwitchRow(
                title = stringResource(R.string.settings_auto_update_check),
                checked = autoUpdateCheckEnabled,
                onCheckedChange = { viewModel.onAutoUpdateCheckEnabledChanged(it) }
            )

            Spacer(modifier = Modifier.height(dimens.spacingXs))

            Text(
                text = stringResource(R.string.settings_auto_update_check_desc),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }

        LanguageSettings(
            selected = appLanguage,
            onSelected = { language ->
                if (viewModel.onAppLanguageChanged(language)) {
                    context.findActivity()?.recreate()
                }
            }
        )

        // 6. «О приложении»: предупреждение о тестировании, ссылки (Telegram,
        // сайт, репозиторий GitHub), уведомление о новой версии и текущая версия
        // в самом низу. Статические тексты и адреса живут в help_texts.xml,
        // ссылки GitHub — в AppConfig, версия — в AppVersion.
        SettingsSectionHeader(R.string.help_about_title)

        AppCard(modifier = Modifier.fillMaxWidth()) {
            Column(verticalArrangement = Arrangement.spacedBy(dimens.spacingSm)) {
                Text(
                    text = stringResource(R.string.help_about_test_warning),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )

                AppWebLink(
                    text = stringResource(R.string.help_link_telegram_label),
                    url = stringResource(R.string.help_link_telegram_url)
                )

                AppWebLink(
                    text = stringResource(R.string.help_link_website_label),
                    url = stringResource(R.string.help_link_website_url)
                )

                AppWebLink(
                    text = stringResource(R.string.help_link_github_label),
                    url = AppConfig.GITHUB_REPOSITORY_URL
                )

                // Обновление: строка и ссылка на релиз показываются ТОЛЬКО при
                // включённом переключателе и релизе новее установленной версии.
                // «Всё актуально», changelog и кнопки проверки здесь нет.
                val newVersion = latestVersionName
                if (updateAvailable && !newVersion.isNullOrBlank()) {
                    Text(
                        text = stringResource(
                            R.string.settings_update_available_format,
                            newVersion
                        ),
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.primary
                    )

                    AppWebLink(
                        text = stringResource(R.string.settings_update_download_action),
                        // Акцентная ссылка: адрес берётся из UpdateRepository
                        // (html_url релиза, иначе страница релизов AppConfig).
                        url = latestReleaseUrl
                    )
                }

                if (!appVersion.isNullOrBlank()) {
                    Text(
                        text = stringResource(R.string.help_about_version_format, appVersion),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }
    }
}

@Composable
private fun YouTubeSettings(viewModel: SettingsViewModel) {
    val plugin by viewModel.youtubePlugin.collectAsStateWithLifecycle()
    val context = LocalContext.current
    var failed by remember(plugin) { mutableStateOf(false) }
    val enabled by viewModel.youtubeEnabled.collectAsStateWithLifecycle()
    val dimens = AppTheme.dimens
    AppCard(modifier = Modifier.fillMaxWidth()) {
        if (plugin != PluginStatus.AVAILABLE) {
            Text(
                stringResource(if (plugin == PluginStatus.MISSING) R.string.youtube_install else R.string.youtube_incompatible),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Spacer(Modifier.height(dimens.spacingSm))
            AppWebLink(
                text = stringResource(R.string.youtube_download_plugin),
                url = AppConfig.YOUTUBE_PLUGIN_RELEASE_URL,
                outlinedButton = true
            )
            return@AppCard
        }
        SettingsSwitchRow(stringResource(R.string.youtube_enabled), enabled, viewModel::setYouTubeEnabled)
        Text(
            stringResource(R.string.youtube_description),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        if (enabled) {
            val manager = viewModel.youtube
            val engine by manager.engineState.collectAsStateWithLifecycle()
            val task by manager.task.collectAsStateWithLifecycle()
            val updateAllowed by manager.updateAllowed.collectAsStateWithLifecycle(initialValue = false)
            LaunchedEffect(manager, engine.status) {
                if (engine.status == EngineStatus.IDLE) manager.initialize()
            }
            val retry = engine.status == EngineStatus.INIT_ERROR
            Spacer(Modifier.height(dimens.spacingMd))
            Text(
                stringResource(engine.status.messageRes, engine.version),
                style = MaterialTheme.typography.bodyMedium,
                color = if (retry || engine.status == EngineStatus.UPDATE_ERROR) MaterialTheme.colorScheme.error
                    else MaterialTheme.colorScheme.onSurface
            )
            Spacer(Modifier.height(dimens.spacingSm))
            AppOutlinedButton(
                text = stringResource(if (retry) R.string.author_retry_action else R.string.youtube_update),
                onClick = { if (retry) manager.initialize() else manager.update() },
                enabled = !task.busy && (retry || updateAllowed && engine.status != EngineStatus.UPDATING),
                modifier = Modifier.fillMaxWidth()
            )
        }
        Spacer(Modifier.height(dimens.spacingSm))
        AppOutlinedButton(
            text = stringResource(R.string.youtube_manage_plugin),
            onClick = {
                failed = !PlatformCompat.openPackageDetailsSettings(context, PLUGIN_PACKAGE)
            },
            modifier = Modifier.fillMaxWidth()
        )
        if (failed) Text(stringResource(R.string.link_open_failed), color = MaterialTheme.colorScheme.error)
    }
}

@Composable
private fun SettingsSectionHeader(@StringRes title: Int, help: HelpTopic? = null) {
    val dimens = AppTheme.dimens
    Row(
        modifier = Modifier.fillMaxWidth()
            .padding(top = dimens.spacingSm)
            .heightIn(min = dimens.minTouchTarget),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = stringResource(title),
            style = MaterialTheme.typography.titleLarge,
            color = MaterialTheme.colorScheme.primary,
            modifier = Modifier.weight(1f, fill = false).padding(vertical = dimens.spacingSm)
        )
        if (help != null) HelpIcon(topic = help)
    }
}

@Composable
private fun BluetoothSettings(
    connection: ScheduleConnection,
    onEnabledChanged: (Boolean) -> Unit,
    onNameChanged: (String) -> Unit
) {
    val dimens = AppTheme.dimens
    val rule = connection.settings
    SettingsSectionHeader(R.string.bluetooth_section)
    AppCard(modifier = Modifier.fillMaxWidth()) {
        SettingsSwitchRow(
            title = stringResource(R.string.bluetooth_switch),
            checked = rule.enabled,
            onCheckedChange = onEnabledChanged
        )
        Text(
            text = stringResource(R.string.bluetooth_description),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        if (rule.enabled) {
            var name by rememberSaveable { mutableStateOf(rule.deviceName) }
            fun edit(value: String) {
                name = value
                onNameChanged(value)
            }
            Spacer(modifier = Modifier.height(dimens.spacingSm))
            BluetoothDevicePicker(name, connection.connectedNames, ::edit)
            ScheduleBluetoothStatus(connection)
        }
    }
}

/**
 * Строка настройки с переключателем — единый вид тумблеров «Настроек»
 * (прерывистая музыка, автопроверка обновлений). Цвета — только из темы:
 * включённый переключатель акцентный, выключенный не сливается с карточкой.
 */
@Composable
private fun SettingsSwitchRow(
    title: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier.fillMaxWidth()
    ) {
        Text(
            text = title,
            style = MaterialTheme.typography.titleMedium,
            color = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.weight(1f)
        )

        Switch(
            checked = checked,
            onCheckedChange = onCheckedChange,
            colors = appSwitchColors()
        )
    }
}

@Composable
private fun LanguageSettings(
    selected: AppLanguage,
    onSelected: (AppLanguage) -> Unit
) {
    val dimens = AppTheme.dimens
    var showDialog by rememberSaveable { mutableStateOf(false) }
    val options = remember {
        listOf(
            AppLanguage.SYSTEM to R.string.settings_language_system,
            AppLanguage.RUSSIAN to R.string.settings_language_russian,
            AppLanguage.ENGLISH to R.string.settings_language_english
        )
    }
    val selectedLabelRes = options.firstOrNull { it.first == selected }?.second
        ?: R.string.settings_language_system

    SettingsSectionHeader(R.string.settings_language_section)
    AppCard(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(dimens.radiusMd))
            .clickable(role = Role.Button) { showDialog = true }
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = stringResource(selectedLabelRes),
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onSurface
                )
                Text(
                    text = stringResource(R.string.settings_language_desc),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            Spacer(modifier = Modifier.width(dimens.spacingSm))
            Icon(
                imageVector = Icons.Default.ArrowDropDown,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(dimens.iconSizeMd)
            )
        }
    }

    if (showDialog) {
        AlertDialog(
            onDismissRequest = { showDialog = false },
            containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
            title = {
                Text(
                    text = stringResource(R.string.settings_language_section),
                    style = MaterialTheme.typography.titleLarge,
                    color = MaterialTheme.colorScheme.onSurface
                )
            },
            text = {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .verticalScroll(rememberScrollState())
                        .selectableGroup()
                ) {
                    options.forEach { (language, labelRes) ->
                        val isSelected = language == selected
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(dimens.radiusSm))
                                .selectable(
                                    selected = isSelected,
                                    role = Role.RadioButton,
                                    onClick = {
                                        showDialog = false
                                        onSelected(language)
                                    }
                                )
                                .heightIn(min = dimens.minTouchTarget)
                                .padding(horizontal = dimens.spacingXs),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            RadioButton(
                                selected = isSelected,
                                onClick = null,
                                colors = RadioButtonDefaults.colors(
                                    selectedColor = MaterialTheme.colorScheme.primary,
                                    unselectedColor = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            )
                            Spacer(modifier = Modifier.width(dimens.spacingSm))
                            Text(
                                text = stringResource(labelRes),
                                style = MaterialTheme.typography.bodyLarge,
                                color = MaterialTheme.colorScheme.onSurface
                            )
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { showDialog = false }) {
                    Text(
                        text = stringResource(R.string.btn_cancel),
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        )
    }
}

private tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}

/**
 * Числовое поле с подписью НАД рамкой. В отличие от «плавающей» метки
 * `OutlinedTextField`, подпись здесь не участвует в вырезе верхней границы,
 * поэтому не может её пересечь ни на узком экране, ни при крупном системном
 * шрифте: при нехватке ширины она переносится на следующую строку.
 * Все размеры и цвета — только из темы.
 */
