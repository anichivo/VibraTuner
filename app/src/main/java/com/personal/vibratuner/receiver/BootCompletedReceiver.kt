package com.personal.vibratuner.receiver

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import com.personal.vibratuner.audio.volume.SystemVolumeRecovery
import com.personal.vibratuner.data.local.alarm.AlarmScheduler
import com.personal.vibratuner.data.local.microsound.MicrosoundScheduler
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Ресивер перепланирования расписаний: загрузка устройства, обновление приложения,
 * изменение системного времени и часового пояса.
 *
 * ПРАВИЛО: ТОЛЬКО перепланирование будильников, микрозвуков и фейк-включения.
 * НИКОГДА не запускать Foreground-сервис из этого ресивера: все сигналы — точные
 * будильники AlarmManager, они придут сами.
 *
 * Часть 3: единственное узкое исключение — на BOOT_COMPLETED синхронно (через
 * goAsync) вызывается `SystemVolumeRecovery.recoverIfPending`, чтобы вернуть
 * системную громкость, оставшуюся поднятой после смерти процесса. Сервис при
 * этом НЕ запускается, расписание не меняется.
 *
 * Причина перепланирования передаётся в лог, чтобы после неудачного прогона было
 * видно, из-за чего расписание менялось; старт-время считается той же чистой
 * функцией (`AlarmCalculator` + `PinnedMicrosoundCalculator`), что и всегда.
 */
class BootCompletedReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        val action = intent.action ?: return
        if (action !in HANDLED_ACTIONS) return

        val reason = when (action) {
            Intent.ACTION_BOOT_COMPLETED,
            ACTION_QUICKBOOT_POWERON,
            ACTION_HTC_QUICKBOOT_POWERON -> "загрузка устройства"
            Intent.ACTION_MY_PACKAGE_REPLACED -> "обновление приложения"
            Intent.ACTION_TIME_CHANGED -> "изменение системного времени"
            Intent.ACTION_TIMEZONE_CHANGED ->
                "смена часового пояса (${intent.getStringExtra(EXTRA_TIME_ZONE) ?: "?"})"
            ACTION_SCHEDULE_EXACT_ALARM_PERMISSION_STATE_CHANGED ->
                "изменение разрешения точных будильников"
            else -> action
        }
        Log.i(
            TAG,
            "$action: перепланирование (причина: $reason). Сервис не запускается."
        )
        val appContext = context.applicationContext
        val pendingResult = goAsync()
        CoroutineScope(Dispatchers.IO).launch {
            try {
                val completed = withTimeoutOrNull(RECEIVER_TIMEOUT_MS) {
                    // Часть 3, ЕДИНСТВЕННОЕ разрешённое исключение из инварианта
                    // BOOT_COMPLETED: Android сохраняет системную громкость между
                    // перезагрузками, поэтому подъём, оставшийся от убитого процесса,
                    // нужно вернуть. Сервис по-прежнему НЕ запускается, расписание
                    // не меняется; goAsync дожидается записи очищенного резерва.
                    // Восстановление идёт ОТДЕЛЬНО от перепланирования: сбой одного
                    // не должен отменять другое.
                    if (isBootAction(action)) {
                        runIsolated("восстановления системной громкости после загрузки") {
                            SystemVolumeRecovery.recoverIfPending(appContext)
                        }
                    }
                    runIsolated("перепланирования будильников после $action") {
                        AlarmScheduler.rescheduleAll(appContext, reason)
                    }
                    runIsolated("перепланирования микрозвуков после $action") {
                        MicrosoundScheduler.rescheduleAll(appContext)
                    }
                    // Фейк-включение колонки живёт по своему интервалу, независимо от будильников.
                    runIsolated("перепланирования фейк-включения колонки после $action") {
                        MicrosoundScheduler.rescheduleFake(appContext)
                    }
                }
                if (completed == null) {
                    Log.w(TAG, "Перепланирование после $action превысило таймаут")
                }
            } finally {
                pendingResult.finish()
            }
        }
    }

    private suspend fun runIsolated(operation: String, block: suspend () -> Unit) {
        try {
            block()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.e(TAG, "Ошибка $operation", e)
        }
    }

    companion object {
        private const val TAG = "BootCompletedReceiver"
        private const val RECEIVER_TIMEOUT_MS = 8_000L

        /** Дополнительное поле системного броадкаста смены часового пояса. */
        private const val EXTRA_TIME_ZONE = "time-zone"
        internal const val ACTION_QUICKBOOT_POWERON = "android.intent.action.QUICKBOOT_POWERON"
        internal const val ACTION_HTC_QUICKBOOT_POWERON = "com.htc.intent.action.QUICKBOOT_POWERON"
        internal const val ACTION_SCHEDULE_EXACT_ALARM_PERMISSION_STATE_CHANGED =
            "android.app.action.SCHEDULE_EXACT_ALARM_PERMISSION_STATE_CHANGED"

        internal fun isBootAction(action: String?): Boolean =
            action == Intent.ACTION_BOOT_COMPLETED ||
                action == ACTION_QUICKBOOT_POWERON ||
                action == ACTION_HTC_QUICKBOOT_POWERON

        internal val HANDLED_ACTIONS = setOf(
            Intent.ACTION_BOOT_COMPLETED,
            ACTION_QUICKBOOT_POWERON,
            ACTION_HTC_QUICKBOOT_POWERON,
            Intent.ACTION_MY_PACKAGE_REPLACED,
            Intent.ACTION_TIME_CHANGED,
            Intent.ACTION_TIMEZONE_CHANGED,
            ACTION_SCHEDULE_EXACT_ALARM_PERMISSION_STATE_CHANGED
        )
    }
}
