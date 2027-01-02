package com.personal.vibratuner.data.local.microsound

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.util.Log
import com.personal.vibratuner.R
import com.personal.vibratuner.VibraTunerApplication
import com.personal.vibratuner.audio.microsound.BuiltinMicrosoundCatalog
import com.personal.vibratuner.audio.microsound.MicrosoundCalculator
import com.personal.vibratuner.audio.microsound.MicrosoundQuietHoursConflict
import com.personal.vibratuner.audio.microsound.MicrosoundQuietHoursConflictCalculator
import com.personal.vibratuner.audio.microsound.MicrosoundWindow
import com.personal.vibratuner.audio.microsound.MicrosoundWindowCalculator
import com.personal.vibratuner.audio.microsound.PinnedMicrosoundSettings
import com.personal.vibratuner.audio.microsound.QuietHoursCalculator
import com.personal.vibratuner.audio.microsound.QuietHoursSettings
import com.personal.vibratuner.core.i18n.AppLocale
import com.personal.vibratuner.core.platform.AlarmScheduleMode
import com.personal.vibratuner.core.platform.PlatformCompat
import com.personal.vibratuner.data.local.db.MicrosoundEntity
import com.personal.vibratuner.receiver.MicrosoundReceiver
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.time.ZoneId

/**
 * Планировщик периодических микрозвуков.
 * Каждый активный микрозвук планируется независимо со своим случайным интервалом
 * через setExactAndAllowWhileIdle (или запасной setAndAllowWhileIdle).
 *
 * Здесь же планируется фейк-включение колонки: это тот же механизм случайного
 * интервала min..max, а не отдельный планировщик. Фейк не зависит от будильников
 * и перепланируется при изменении своих настроек/состояния звука и после загрузки.
 * С этапа 4 фейк подчиняется глобальным «Часам тишины» так же, как обычный
 * микрозвук: ни одно срабатывание не планируется в тишину.
 */
object MicrosoundScheduler {
    private const val TAG = "MicrosoundScheduler"
    private const val REQUEST_CODE_BASE = 4000
    private const val FAKE_PINNED_REQUEST_CODE = 3100

    /** Сериализует планирование и полное перепланирование микрозвуков. */
    private val scheduleMutex = Mutex()

    /**
     * Запланировать следующее срабатывание для конкретного микрозвука.
     */
    suspend fun scheduleNext(
        context: Context,
        microsound: MicrosoundEntity,
        fromTimestampMs: Long = System.currentTimeMillis()
    ): Long = scheduleMutex.withLock {
        scheduleNextLocked(context, microsound, fromTimestampMs)
    }

    private suspend fun scheduleNextLocked(
        context: Context,
        microsound: MicrosoundEntity,
        fromTimestampMs: Long
    ): Long {
        if (!microsound.isEnabled) {
            cancel(context, microsound.id)
            return -1L
        }

        val triggerTimeMs = computeNextTriggerTime(
            label = "Микрозвук id=${microsound.id}",
            fromTimestampMs = fromTimestampMs,
            minIntervalMinutes = microsound.minIntervalMinutes,
            maxIntervalMinutes = microsound.maxIntervalMinutes,
            window = microsound.window,
            onFullConflict = { cancel(context, microsound.id) }
        ) ?: return -1L

        val pendingIntent = createPendingIntent(context, microsound.id)
        val mode = PlatformCompat.scheduleMicrosoundAlarm(context, triggerTimeMs, pendingIntent)
        if (mode == AlarmScheduleMode.FAILED) {
            Log.e(TAG, "Микрозвук id=${microsound.id} не запланирован на $triggerTimeMs (режим: $mode)")
            return -1L
        }

        val intervalMin = ((triggerTimeMs - fromTimestampMs) / 60_000L).toInt()
        Log.i(
            TAG,
            "Микрозвук id=${microsound.id} ('${displayName(context, microsound)}') " +
                "запланирован через $intervalMin мин (режим: $mode)"
        )
        return triggerTimeMs
    }

    /**
     * Отменить запланированное срабатывание микрозвука по ID.
     */
    fun cancel(context: Context, microsoundId: Long) {
        cancelExisting(context, microsoundId, legacy = false)
        Log.i(TAG, "Микрозвук id=$microsoundId отменен")
    }

    /**
     * Запланировать следующее срабатывание фейк-включения колонки.
     * Возвращает время срабатывания или -1, если сигнал не запланирован.
     */
    suspend fun scheduleNextFake(
        context: Context,
        fromTimestampMs: Long = System.currentTimeMillis()
    ): Long = scheduleMutex.withLock {
        val settings = loadPinnedMicrosoundSettings()
        scheduleNextFakeLocked(context, settings, fromTimestampMs)
    }

    suspend fun scheduleNextFake(
        context: Context,
        settings: PinnedMicrosoundSettings,
        fromTimestampMs: Long = System.currentTimeMillis()
    ): Long = scheduleMutex.withLock {
        scheduleNextFakeLocked(context, settings, fromTimestampMs)
    }

    private suspend fun scheduleNextFakeLocked(
        context: Context,
        settings: PinnedMicrosoundSettings,
        fromTimestampMs: Long
    ): Long {
        if (!settings.fakeCanPlay) {
            cancelFake(context)
            Log.i(
                TAG,
                "Фейк-включение колонки не планируется: выключен звук «Включения колонки», " +
                    "звук не выбран или выключен фейк"
            )
            return -1L
        }

        val triggerTimeMs = computeNextTriggerTime(
            label = "Фейк-включение колонки",
            fromTimestampMs = fromTimestampMs,
            minIntervalMinutes = settings.fakeMinIntervalMinutes,
            maxIntervalMinutes = settings.fakeMaxIntervalMinutes,
            window = settings.fakeWindow,
            onFullConflict = { cancelFake(context) }
        ) ?: return -1L

        val pendingIntent = createFakePendingIntent(context, triggerTimeMs)
        val mode = PlatformCompat.scheduleMicrosoundAlarm(context, triggerTimeMs, pendingIntent)

        val intervalMin = ((triggerTimeMs - fromTimestampMs) / 60_000L).toInt()
        if (mode == AlarmScheduleMode.FAILED) {
            Log.e(
                TAG,
                "Фейк-включение колонки НЕ запланировано на $triggerTimeMs: точное и " +
                    "неточное планирование недоступны, следующего срабатывания не будет"
            )
            return -1L
        } else {
            Log.i(
                TAG,
                "Фейк-включение колонки запланировано на $triggerTimeMs " +
                    "(через $intervalMin мин, режим: $mode)"
            )
        }
        return triggerTimeMs
    }

    /**
     * Общий порядок расчёта следующего срабатывания для обычного микрозвука и фейка:
     * случайный интервал min..max -> обрезка окном микрозвука -> глобальные «Часы тишины».
     * Возвращает `null`, если окно целиком лежит в тишине (старый сигнал отменён).
     */
    private suspend fun computeNextTriggerTime(
        label: String,
        fromTimestampMs: Long,
        minIntervalMinutes: Int,
        maxIntervalMinutes: Int,
        window: MicrosoundWindow?,
        onFullConflict: () -> Unit
    ): Long? {
        val zoneId = ZoneId.systemDefault()
        val quietHours = loadQuietHoursSettings()
        val rawTriggerMs = MicrosoundCalculator.calculateNextTriggerTime(
            nowEpochMs = fromTimestampMs,
            minMinutes = minIntervalMinutes,
            maxMinutes = maxIntervalMinutes
        )

        // Этап 4: глобальные «Часы тишины» ВСЕГДА важнее собственного окна.
        // Окно, целиком лежащее в тишине, не даст ни одного срабатывания,
        // пока настройки не изменятся: сигнал не ставим вовсе.
        if (window != null &&
            MicrosoundQuietHoursConflictCalculator.conflict(quietHours, window) ==
            MicrosoundQuietHoursConflict.FULL
        ) {
            onFullConflict()
            Log.i(
                TAG,
                "$label: окно работы ${window.startMinuteOfDay}-${window.endMinuteOfDay} " +
                    "целиком попадает в часы тишины — сигнал не планируется до изменения настроек"
            )
            return null
        }

        // Собственное окно работы: время вне окна переносится на начало следующего окна.
        val windowedTriggerMs = MicrosoundWindowCalculator.clipToWindow(
            candidateEpochMs = rawTriggerMs,
            window = window,
            zoneId = zoneId
        )
        if (windowedTriggerMs != rawTriggerMs) {
            Log.i(
                TAG,
                "$label: время $rawTriggerMs вне окна работы " +
                    "(${window?.startMinuteOfDay}-${window?.endMinuteOfDay}), " +
                    "перенесено на начало следующего окна $windowedTriggerMs"
            )
        }

        // Глобальные «Часы тишины»: с окном — ближайший реально играемый момент,
        // без окна — конец тишины плюс случайный интервал min..max.
        val triggerTimeMs = if (window != null) {
            MicrosoundQuietHoursConflictCalculator.nextPlayableEpochMs(
                candidateEpochMs = windowedTriggerMs,
                quietHours = quietHours,
                window = window,
                zoneId = zoneId
            ) ?: run {
                onFullConflict()
                Log.e(
                    TAG,
                    "$label: внутри окна нет момента вне часов тишины — " +
                        "сигнал не планируется до изменения настроек"
                )
                return null
            }
        } else {
            QuietHoursCalculator.shiftIfWithinQuietHours(
                triggerEpochMs = windowedTriggerMs,
                settings = quietHours,
                minIntervalMinutes = minIntervalMinutes,
                maxIntervalMinutes = maxIntervalMinutes,
                zoneId = zoneId
            )
        }
        if (triggerTimeMs != windowedTriggerMs) {
            Log.i(
                TAG,
                "$label: время попало в часы тишины, сдвинуто с $windowedTriggerMs на $triggerTimeMs"
            )
        }
        return triggerTimeMs
    }

    /** Отменить запланированное срабатывание фейк-включения колонки. */
    fun cancelFake(context: Context) {
        try {
            val intent = Intent(context, MicrosoundReceiver::class.java).apply {
                action = MicrosoundReceiver.ACTION_FIRE_FAKE_PINNED_MICROSOUND
            }
            val pendingIntent = PendingIntent.getBroadcast(
                context,
                FAKE_PINNED_REQUEST_CODE,
                intent,
                PendingIntent.FLAG_NO_CREATE or PendingIntent.FLAG_IMMUTABLE
            )
            if (pendingIntent != null) {
                PlatformCompat.cancelAlarmSafely(context, pendingIntent)
            }
        } catch (e: Exception) {
            Log.w(TAG, "Ошибка отмены фейк-включения колонки: ${e.message}", e)
        }
    }

    /**
     * Перепланировать фейк по текущим настройкам «Включения колонки»
     * (включение/выключение, звук, усиление, интервалы фейка). Вызывается после
     * изменения настроек и после загрузки.
     */
    suspend fun rescheduleFake(context: Context) {
        try {
            scheduleNextFake(context)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.e(TAG, "Ошибка перепланирования фейк-включения колонки: ${e.message}", e)
        }
    }

    /**
     * Перепланировать все активные микрозвуки (например, после перезагрузки или изменения настроек).
     */
    suspend fun rescheduleAll(context: Context) {
        scheduleMutex.withLock {
            try {
                val dao = VibraTunerApplication.instance.database.microsoundDao()
                val enabledList = dao.getEnabledMicrosounds()
                Log.i(TAG, "Перепланирование активных микрозвуков: ${enabledList.size} шт.")
                for (microsound in enabledList) {
                    // После обновления старые сигналы ещё не имеют identifier.
                    // Отменяем их только при полном перепланировании: до обновления
                    // один requestCode мог принадлежать нескольким записям.
                    cancelExisting(context, microsound.id, legacy = true)
                    val current = dao.getMicrosoundById(microsound.id)
                    if (current != null && current.isEnabled) {
                        scheduleNextLocked(context, current, System.currentTimeMillis())
                    } else {
                        cancelExisting(context, microsound.id, legacy = false)
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e(TAG, "Ошибка перепланирования микрозвуков: ${e.message}", e)
            }
        }
    }

    private suspend fun loadQuietHoursSettings(): QuietHoursSettings {
        return try {
            VibraTunerApplication.instance.preferencesDataStore.quietHoursFlow.first()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.e(TAG, "Не удалось прочитать часы тишины, микрозвук планируется без сдвига", e)
            QuietHoursSettings()
        }
    }

    private suspend fun loadPinnedMicrosoundSettings(): PinnedMicrosoundSettings {
        return try {
            VibraTunerApplication.instance.preferencesDataStore.pinnedMicrosoundFlow.first()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.e(TAG, "Не удалось прочитать настройки «Включения колонки»", e)
            PinnedMicrosoundSettings()
        }
    }

    /**
     * PendingIntent фейка не содержит URI/gain: в момент срабатывания читаются
     * текущие настройки «Включения колонки» (фейк играет ЕГО звук), поэтому
     * смена звука не требует копирования данных. Ожидаемое время срабатывания
     * кладётся только для диагностики (extras не входят в идентичность
     * PendingIntent, отмена находит его так же).
     */
    private fun createFakePendingIntent(context: Context, expectedTriggerMs: Long): PendingIntent {
        val intent = Intent(context, MicrosoundReceiver::class.java).apply {
            action = MicrosoundReceiver.ACTION_FIRE_FAKE_PINNED_MICROSOUND
            putExtra(MicrosoundReceiver.EXTRA_EXPECTED_TRIGGER_MS, expectedTriggerMs)
        }
        return PendingIntent.getBroadcast(
            context,
            FAKE_PINNED_REQUEST_CODE,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }

    internal fun requestCode(id: Long): Int = REQUEST_CODE_BASE + (id % 5000).toInt()

    // В отличие от extras, identifier участвует в сравнении PendingIntent.
    internal fun identifier(id: Long): String = "microsound:$id"

    private fun alarmIntent(context: Context, id: Long): Intent =
        Intent(context, MicrosoundReceiver::class.java).apply {
            action = MicrosoundReceiver.ACTION_FIRE_MICROSOUND
            PlatformCompat.setAlarmIdentity(this, MicrosoundScheduler.identifier(id))
            putExtra(MicrosoundReceiver.EXTRA_MICROSOUND_ID, id)
        }

    private fun createPendingIntent(context: Context, microsoundId: Long): PendingIntent =
        PendingIntent.getBroadcast(
            context,
            requestCode(microsoundId),
            alarmIntent(context, microsoundId),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

    private fun cancelExisting(context: Context, id: Long, legacy: Boolean) {
        val intent = alarmIntent(context, id)
        if (legacy) PlatformCompat.setAlarmIdentity(intent, null)
        val existing = PendingIntent.getBroadcast(
            context,
            requestCode(id),
            intent,
            PendingIntent.FLAG_NO_CREATE or PendingIntent.FLAG_IMMUTABLE
        ) ?: return
        PlatformCompat.cancelAlarmSafely(context, existing)
    }

    /**
     * Отображаемое имя микрозвука для уведомления: у встроенного — строка из
     * каталога (strings.xml), у своего файла — прежнее сохранённое название.
     */
    internal fun displayName(context: Context, microsound: MicrosoundEntity): String {
        if (!BuiltinMicrosoundCatalog.hasBuiltinPrefix(microsound.uri)) {
            return microsound.toSoundSource().displayName
        }
        val builtin = BuiltinMicrosoundCatalog.findByStored(microsound.uri)
        return AppLocale.localizedContext(context).getString(
            builtin?.nameRes ?: R.string.microsounds_builtin_unknown
        )
    }
}
