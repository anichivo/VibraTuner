package com.personal.vibratuner.core.platform

import android.annotation.SuppressLint
import android.app.Activity
import android.app.AlarmManager
import android.app.Notification
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.graphics.Color
import android.media.AudioDeviceInfo
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.provider.MediaStore
import android.util.Log
import android.view.View
import android.view.Window
import android.view.WindowManager
import android.view.animation.DecelerateInterpolator
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import androidx.core.net.toUri
import androidx.core.view.doOnPreDraw
import java.io.File

/**
 * Единая точка ветвления логики по версиям Android (API 28–37).
 * Все проверки Build.VERSION.SDK_INT обязаны находиться здесь.
 */
object PlatformCompat {
    private const val TAG = "PlatformCompat"
    private const val LAUNCH_FADE_MS = 220L

    fun fadeInOnLaunch(activity: Activity) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            activity.splashScreen.setOnExitAnimationListener { splash ->
                splash.animate().alpha(0f).setDuration(LAUNCH_FADE_MS)
                    .setInterpolator(DecelerateInterpolator())
                    .withEndAction { splash.remove() }
                    .start()
            }
        } else {
            // До Android 12 стартовое окно исчезает само при первом кадре.
            val content = activity.findViewById<View>(android.R.id.content)
            content.alpha = 0f
            content.doOnPreDraw {
                content.animate().alpha(1f).setDuration(LAUNCH_FADE_MS)
                    .setInterpolator(DecelerateInterpolator()).start()
            }
        }
    }

    /** До Android 10 общая папка потребовала бы разрешение на запись во всё хранилище. */
    fun downloadsCollection(): Uri? =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            MediaStore.Downloads.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
        } else null

    @Suppress("DEPRECATION")
    fun includePendingDownloads(collection: Uri, args: Bundle): Uri {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            args.putInt(MediaStore.QUERY_ARG_MATCH_PENDING, MediaStore.MATCH_INCLUDE)
        } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            return MediaStore.setIncludePending(collection)
        }
        return collection
    }

    @Suppress("DEPRECATION")
    fun packageVersionName(context: Context): String? = try {
        val pm = context.packageManager
        val info = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            pm.getPackageInfo(context.packageName, PackageManager.PackageInfoFlags.of(0L))
        } else {
            pm.getPackageInfo(context.packageName, 0)
        }
        info.versionName
    } catch (e: Exception) {
        Log.w(TAG, "Не удалось прочитать версию приложения", e)
        null
    }

    /**
     * Размер установленного пакета (APK, сплиты и распакованные нативные библиотеки).
     * Возвращает `null`, если пакет не установлен или недоступен.
     */
    @Suppress("DEPRECATION")
    fun packageInstalledSizeBytes(context: Context, packageName: String): Long? = try {
        val pm = context.packageManager
        val appInfo = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            pm.getApplicationInfo(packageName, PackageManager.ApplicationInfoFlags.of(0L))
        } else {
            pm.getApplicationInfo(packageName, 0)
        }
        var total = 0L
        val countedPaths = HashSet<String>()
        fun addFile(path: String?) {
            if (path.isNullOrBlank() || !countedPaths.add(path)) return
            val file = File(path)
            if (file.isFile) total += file.length().coerceAtLeast(0L)
        }
        addFile(appInfo.sourceDir)
        appInfo.splitSourceDirs?.forEach(::addFile)
        val nativeDir = appInfo.nativeLibraryDir?.let(::File)
        if (nativeDir != null && nativeDir.isDirectory) {
            nativeDir.walkTopDown().forEach { entry ->
                if (entry.isFile && countedPaths.add(entry.absolutePath)) {
                    total += entry.length().coerceAtLeast(0L)
                }
            }
        }
        total.takeIf { it > 0L }
    } catch (_: PackageManager.NameNotFoundException) {
        null
    } catch (e: Exception) {
        Log.w(TAG, "Не удалось определить размер пакета $packageName", e)
        null
    }

    /** Открывает системные настройки указанного пакета (для удаления плагина). */
    fun openPackageDetailsSettings(context: Context, packageName: String): Boolean = try {
        val intent = Intent(
            android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
            Uri.fromParts("package", packageName, null)
        )
        startSettingsActivity(context, intent)
        true
    } catch (e: Exception) {
        Log.w(TAG, "Не удалось открыть настройки пакета $packageName", e)
        false
    }

    /**
     * Кратковременный PARTIAL_WAKE_LOCK с жёстким таймаутом (например, на время
     * 10-секундной тишины «Включения колонки» перед будильником, когда AudioTrack
     * не активен и CPU может уснуть при выключенном экране).
     */
    fun acquireTimedWakeLock(context: Context, tag: String, timeoutMs: Long): PowerManager.WakeLock? {
        if (timeoutMs <= 0L) return null
        return try {
            val pm = context.getSystemService(Context.POWER_SERVICE) as? PowerManager ?: return null
            pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, tag).apply {
                setReferenceCounted(false)
                acquire(timeoutMs)
            }
        } catch (e: Exception) {
            Log.w(TAG, "Не удалось получить WakeLock ($tag): ${e.message}")
            null
        }
    }

    fun releaseWakeLockSafely(wakeLock: PowerManager.WakeLock?) {
        if (wakeLock == null) return
        try {
            if (wakeLock.isHeld) wakeLock.release()
        } catch (e: Exception) {
            Log.w(TAG, "Ошибка освобождения WakeLock: ${e.message}")
        }
    }

    /** Оба поля участвуют в сравнении PendingIntent, в отличие от extras. */
    fun setAlarmIdentity(intent: Intent, identity: String?) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            intent.identifier = identity
        } else {
            intent.data = identity?.toUri()
        }
    }

    fun bindServiceSafely(context: Context, intent: Intent, connection: ServiceConnection): Boolean {
        return try {
            context.bindService(intent, connection, Context.BIND_AUTO_CREATE).also { connected ->
                if (!connected) Log.w(TAG, "Система отклонила подключение к сервису")
            }
        } catch (e: RuntimeException) {
            Log.w(TAG, "Не удалось подключиться к сервису", e)
            false
        }
    }

    /**
     * Разрешение на уведомления требуется только начиная с Android 13 (API 33).
     */
    fun notificationPermission(): String? =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            android.Manifest.permission.POST_NOTIFICATIONS
        } else null

    /**
     * Проверка наличия разрешения POST_NOTIFICATIONS.
     * На Android 12 (API 31-32) разрешения в манифесте нет, поэтому возвращаем true.
     */
    fun hasNotificationPermission(context: Context): Boolean {
        val permission = notificationPermission() ?: return true
        return try {
            ContextCompat.checkSelfPermission(context, permission) == PackageManager.PERMISSION_GRANTED
        } catch (e: RuntimeException) {
            Log.w(TAG, "Не удалось проверить разрешение уведомлений", e)
            false
        }
    }

    // Состояние канала не влияет на запрос POST_NOTIFICATIONS при первом запуске.
    fun notificationsEnabled(context: Context, channelId: String): Boolean? = try {
        val manager = context.getSystemService(NotificationManager::class.java)
        manager?.let {
            it.areNotificationsEnabled() &&
                it.getNotificationChannel(channelId)?.importance != NotificationManager.IMPORTANCE_NONE
        }
    } catch (e: RuntimeException) {
        Log.w(TAG, "Не удалось проверить канал уведомлений", e)
        null
    }

    /**
     * Проверка возможности установки точных будильников (API 31+).
     */
    fun canScheduleExactAlarms(context: Context): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return true
        return try {
            context.getSystemService(AlarmManager::class.java)?.canScheduleExactAlarms() == true
        } catch (e: Exception) {
            Log.w(TAG, "Ошибка проверки canScheduleExactAlarms", e)
            false
        }
    }

    /**
     * На Android 13+ (API 33+) точные будильники предоставляются автоматически через USE_EXACT_ALARM.
     * На Android 12/12L (API 31-32) используется SCHEDULE_EXACT_ALARM и пользователь может его отозвать.
     */
    fun isExactAlarmFixedBySystem(): Boolean {
        return Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU
    }

    /**
     * Чистая функция выбора режима планирования микрозвуков:
     * точный (EXACT) при наличии разрешения или запасной неточный (INEXACT).
     */
    fun determineMicrosoundScheduleMode(canScheduleExact: Boolean): AlarmScheduleMode {
        return if (canScheduleExact) AlarmScheduleMode.EXACT else AlarmScheduleMode.INEXACT
    }

    /**
     * Проверка, отключена ли оптимизация батареи для нашего приложения.
     */
    fun isIgnoringBatteryOptimizations(context: Context): Boolean {
        return try {
            val powerManager = context.getSystemService(Context.POWER_SERVICE) as? android.os.PowerManager
            powerManager?.isIgnoringBatteryOptimizations(context.packageName) ?: false
        } catch (e: Exception) {
            Log.w(TAG, "Ошибка проверки оптимизации батареи", e)
            false
        }
    }

    /**
     * Переход в настройки точных будильников (актуально для Android 12/12L).
     */
    fun openExactAlarmSettings(context: Context) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return
        try {
            val intent = Intent(android.provider.Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM).apply {
                data = "package:${context.packageName}".toUri()
            }
            startSettingsActivity(context, intent)
        } catch (e: Exception) {
            Log.w(TAG, "Не удалось открыть ACTION_REQUEST_SCHEDULE_EXACT_ALARM", e)
            openAppDetailsSettings(context)
        }
    }

    /**
     * Переход в настройки уведомлений приложения (на Android 13+).
     */
    fun openNotificationSettings(context: Context) {
        try {
            val intent = Intent(android.provider.Settings.ACTION_APP_NOTIFICATION_SETTINGS).apply {
                putExtra(android.provider.Settings.EXTRA_APP_PACKAGE, context.packageName)
            }
            startSettingsActivity(context, intent)
        } catch (e: Exception) {
            Log.w(TAG, "Не удалось открыть настройки уведомлений", e)
            openAppDetailsSettings(context)
        }
    }

    /**
     * Переход в настройки оптимизации батареи с безопасным откатом к карточке
     * приложения на урезанных/нестандартных OEM-оболочках.
     */
    fun openBatteryOptimizationSettings(context: Context) {
        try {
            val intent = Intent(android.provider.Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)
            startSettingsActivity(context, intent)
        } catch (e: Exception) {
            Log.w(TAG, "Не удалось открыть ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS", e)
            openAppDetailsSettings(context)
        }
    }

    private fun openAppDetailsSettings(context: Context) {
        try {
            val intent = Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
                data = "package:${context.packageName}".toUri()
            }
            startSettingsActivity(context, intent)
        } catch (e: Exception) {
            Log.e(TAG, "Не удалось открыть ACTION_APPLICATION_DETAILS_SETTINGS", e)
        }
    }

    private fun startSettingsActivity(context: Context, intent: Intent) {
        if (context !is Activity) {
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        context.startActivity(intent)
    }

    /**
     * Безопасная установка сигнала сеанса без системного `setAlarmClock`
     * (чтобы в строке состояния на всех версиях Android не появлялась иконка будильника).
     *
     * Сначала снимает прежнюю регистрацию для этого `PendingIntent` (включая старый
     * `setAlarmClock` после обновления приложения), затем ставит `setExactAndAllowWhileIdle`,
     * а при отсутствии разрешения на точные будильники (Android 12) — запасной `setAndAllowWhileIdle`.
     */
    fun scheduleSessionAlarm(
        context: Context,
        triggerTimeMillis: Long,
        operation: android.app.PendingIntent
    ): AlarmScheduleMode = scheduleWakeupAlarm(
        context = context,
        triggerTimeMillis = triggerTimeMillis,
        operation = operation,
        cancelExisting = true
    )

    /**
     * Безопасная отмена будильника через AlarmManager.
     */
    fun cancelAlarmSafely(context: Context, operation: android.app.PendingIntent) {
        val alarmManager = context.getSystemService(Context.ALARM_SERVICE) as? AlarmManager ?: return
        try {
            alarmManager.cancel(operation)
            operation.cancel()
        } catch (e: Exception) {
            Log.w(TAG, "Ошибка отмены будильника: ${e.message}", e)
        }
    }

    /**
     * Безопасный запуск Foreground Service для воспроизведения аудио.
     * Обернут в try/catch от ForegroundServiceStartNotAllowedException и SecurityException.
     * Возвращает true, если запуск успешно запрошен.
     */
    fun startForegroundServiceSafely(context: Context, intent: Intent): Boolean {
        return try {
            ContextCompat.startForegroundService(context, intent)
            true
        } catch (e: Exception) {
            // Включает ForegroundServiceStartNotAllowedException на Android 12+
            Log.e(TAG, "Отказ запуска Foreground Service: ${e.message}", e)
            false
        }
    }

    /**
     * Вызов ServiceCompat.startForeground с явным указанием типа FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK.
     * Возвращает true, если перевод в foreground выполнен успешно.
     */
    fun startForegroundMediaPlayback(
        service: Service,
        notificationId: Int,
        notification: Notification
    ): Boolean {
        val serviceType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK
        } else 0
        return try {
            ServiceCompat.startForeground(service, notificationId, notification, serviceType)
            true
        } catch (e: Exception) {
            Log.e(TAG, "Ошибка startForegroundMediaPlayback: ${e.message}", e)
            false
        }
    }

    /**
     * Планирование микрозвука (в том числе старта последовательности «Включение
     * колонки» и фейк-включения) через AlarmManager:
     * - Проверка canScheduleExactAlarms()
     * - При наличии точного режима: setExactAndAllowWhileIdle
     * - При отсутствии разрешения, SecurityException или любой другой ошибке:
     *   обязательный запасной setAndAllowWhileIdle (неточный) с записью в лог;
     * - Если не удалось запланировать и неточный сигнал — [AlarmScheduleMode.FAILED].
     *
     * НИКОГДА не бросает исключений: отказ в разрешении не должен ронять вызов.
     */
    fun scheduleMicrosoundAlarm(
        context: Context,
        triggerTimeMillis: Long,
        operation: android.app.PendingIntent
    ): AlarmScheduleMode = scheduleWakeupAlarm(
        context = context,
        triggerTimeMillis = triggerTimeMillis,
        operation = operation,
        cancelExisting = false
    )

    private fun scheduleWakeupAlarm(
        context: Context,
        triggerTimeMillis: Long,
        operation: android.app.PendingIntent,
        cancelExisting: Boolean
    ): AlarmScheduleMode {
        val alarmManager = context.getSystemService(Context.ALARM_SERVICE) as? AlarmManager
        if (alarmManager == null) {
            Log.e(TAG, "AlarmManager недоступен: сигнал на $triggerTimeMillis не запланирован")
            return AlarmScheduleMode.FAILED
        }

        if (cancelExisting) {
            try {
                alarmManager.cancel(operation)
            } catch (e: Exception) {
                Log.w(TAG, "Не удалось снять прежний сигнал перед переустановкой: ${e.message}")
            }
        }

        val canExact = canScheduleExactAlarms(context)
        Log.i(
            TAG,
            "Планирование сигнала на $triggerTimeMillis: canScheduleExactAlarms=$canExact"
        )
        if (determineMicrosoundScheduleMode(canExact) == AlarmScheduleMode.INEXACT) {
            Log.w(
                TAG,
                "Разрешение на точные будильники отсутствует, " +
                    "планирование сигнала на $triggerTimeMillis в неточном режиме"
            )
            return scheduleInexactSafely(alarmManager, triggerTimeMillis, operation)
        }

        return try {
            alarmManager.setExactAndAllowWhileIdle(
                AlarmManager.RTC_WAKEUP,
                triggerTimeMillis,
                operation
            )
            AlarmScheduleMode.EXACT
        } catch (e: SecurityException) {
            Log.w(
                TAG,
                "SecurityException при setExactAndAllowWhileIdle, используем setAndAllowWhileIdle",
                e
            )
            scheduleInexactSafely(alarmManager, triggerTimeMillis, operation)
        } catch (e: Exception) {
            Log.e(TAG, "Ошибка точного планирования сигнала: ${e.message}", e)
            scheduleInexactSafely(alarmManager, triggerTimeMillis, operation)
        }
    }

    /** Запасной неточный режим: вызывается на ЛЮБОМ отказе точного планирования. */
    private fun scheduleInexactSafely(
        alarmManager: AlarmManager,
        triggerTimeMillis: Long,
        operation: android.app.PendingIntent
    ): AlarmScheduleMode {
        return try {
            alarmManager.setAndAllowWhileIdle(
                AlarmManager.RTC_WAKEUP,
                triggerTimeMillis,
                operation
            )
            AlarmScheduleMode.INEXACT
        } catch (e: Exception) {
            Log.e(TAG, "Ошибка неточного планирования сигнала: ${e.message}", e)
            AlarmScheduleMode.FAILED
        }
    }

    /**
     * Запрос кратковременного аудиофокуса (AUDIOFOCUS_GAIN_TRANSIENT)
     * перед воспроизведением микрозвука вне музыкальной сессии.
     * Возвращает созданный AudioFocusRequest (API 26+) для последующего освобождения.
     */
    fun requestTransientAudioFocus(
        context: Context,
        listener: android.media.AudioManager.OnAudioFocusChangeListener
    ): android.media.AudioFocusRequest? {
        val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as? android.media.AudioManager
            ?: return null
        return try {
            val playbackAttributes = android.media.AudioAttributes.Builder()
                .setUsage(android.media.AudioAttributes.USAGE_MEDIA)
                .setContentType(android.media.AudioAttributes.CONTENT_TYPE_MUSIC)
                .build()

            val focusRequest = android.media.AudioFocusRequest.Builder(android.media.AudioManager.AUDIOFOCUS_GAIN_TRANSIENT)
                .setAudioAttributes(playbackAttributes)
                .setOnAudioFocusChangeListener(listener)
                .build()

            val result = audioManager.requestAudioFocus(focusRequest)
            if (result != android.media.AudioManager.AUDIOFOCUS_REQUEST_GRANTED) {
                Log.w(
                    TAG,
                    "Кратковременный аудиофокус не получен (результат $result), " +
                        "продолжаем воспроизведение по правилам"
                )
            } else {
                Log.i(TAG, "Кратковременный аудиофокус получен")
            }
            focusRequest
        } catch (e: Exception) {
            Log.e(TAG, "Ошибка запроса аудиофокуса: ${e.message}", e)
            null
        }
    }

    /**
     * Освобождение кратковременного аудиофокуса.
     */
    fun abandonTransientAudioFocus(
        context: Context,
        focusRequest: android.media.AudioFocusRequest?
    ) {
        if (focusRequest == null) return
        val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as? android.media.AudioManager
            ?: return
        try {
            audioManager.abandonAudioFocusRequest(focusRequest)
        } catch (e: Exception) {
            Log.w(TAG, "Ошибка освобождения аудиофокуса: ${e.message}", e)
        }
    }

    /**
     * Является ли аудиовыход Bluetooth-устройством (классический A2DP/SCO,
     * BLE Audio / Hearing Aid и Auracast / BLE Broadcast на Android 13+).
     */
    fun isBluetoothAudioOutput(device: AudioDeviceInfo): Boolean =
        isBluetoothAudioOutputType(device.type, Build.VERSION.SDK_INT)

    @SuppressLint("InlinedApi")
    internal fun isBluetoothAudioOutputType(
        deviceType: Int,
        sdkInt: Int = Build.VERSION.SDK_INT
    ): Boolean {
        return when (deviceType) {
            AudioDeviceInfo.TYPE_BLUETOOTH_A2DP,
            AudioDeviceInfo.TYPE_BLUETOOTH_SCO,
            AudioDeviceInfo.TYPE_HEARING_AID -> true
            AudioDeviceInfo.TYPE_BLE_HEADSET,
            AudioDeviceInfo.TYPE_BLE_SPEAKER -> sdkInt >= Build.VERSION_CODES.S
            else -> sdkInt >= Build.VERSION_CODES.TIRAMISU &&
                deviceType == AudioDeviceInfo.TYPE_BLE_BROADCAST
        }
    }

    /**
     * Отключение принудительного контрастного scrim на системной панели навигации (API 29+)
     * и разрешение отрисовки в области выреза экрана (SHORT_EDGES на API 28–29,
     * ALWAYS на API 30+), чтобы на Android 9–17 и оболочках OneUI / HyperOS / ColorOS
     * не появлялись чёрные полосы по краям.
     */
    fun disableNavigationBarContrastEnforced(window: Window) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            window.isStatusBarContrastEnforced = false
            window.isNavigationBarContrastEnforced = false
        }
        val targetCutoutMode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
        } else {
            WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
        }
        val attrs = window.attributes
        if (attrs.layoutInDisplayCutoutMode != targetCutoutMode) {
            attrs.layoutInDisplayCutoutMode = targetCutoutMode
            window.attributes = attrs
        }
    }

    /**
     * Настройка edge-to-edge для полноэкранного окна диалога (`decorFitsSystemWindows = false`):
     * на Android 9–14 делает системные панели прозрачными (чтобы тема диалога не
     * рисовала сплошную полосу под статус-баром), на Android 10+ отключает системный scrim.
     */
    @Suppress("DEPRECATION")
    fun configureEdgeToEdgeDialogWindow(window: Window) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.VANILLA_ICE_CREAM) {
            window.statusBarColor = Color.TRANSPARENT
            window.navigationBarColor = Color.TRANSPARENT
        }
        disableNavigationBarContrastEnforced(window)
    }
}

enum class AlarmScheduleMode {
    EXACT,
    INEXACT,

    /** Не удалось запланировать ни точно, ни неточно (сигнала не будет). */
    FAILED
}
