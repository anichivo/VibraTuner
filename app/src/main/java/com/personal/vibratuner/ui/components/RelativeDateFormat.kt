package com.personal.vibratuner.ui.components

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringArrayResource
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import com.personal.vibratuner.R
import kotlinx.coroutines.delay
import java.time.Instant
import java.time.ZoneId
import java.util.Locale

/**
 * Чистое представление относительной даты создания трека (без Android-ресурсов),
 * покрытое JVM-тестами: «сейчас», «минуту назад», «5 минут назад», «час назад»,
 * «2 часа назад», «сегодня 09:15», «вчера 17:02», «14 дек 17:02», «14 дек 2025».
 */
sealed interface RelativeDateLabel {
    data object JustNow : RelativeDateLabel
    data object OneMinuteAgo : RelativeDateLabel
    data class MinutesAgo(val minutes: Int) : RelativeDateLabel
    data object OneHourAgo : RelativeDateLabel
    data class HoursAgo(val hours: Int) : RelativeDateLabel
    data class TodayAt(val hour: Int, val minute: Int) : RelativeDateLabel
    data class YesterdayAt(val hour: Int, val minute: Int) : RelativeDateLabel
    data class DateAt(
        val day: Int,
        /** 0-based индекс месяца (0 = январь .. 11 = декабрь). */
        val monthIndex: Int,
        val hour: Int,
        val minute: Int
    ) : RelativeDateLabel

    data class DateWithYear(
        val day: Int,
        /** 0-based индекс месяца (0 = январь .. 11 = декабрь). */
        val monthIndex: Int,
        val year: Int
    ) : RelativeDateLabel
}

private const val MINUTE_MS = 60_000L
private const val HOUR_MS = 3_600_000L
private const val MAX_RELATIVE_HOURS = 5

/**
 * Чистое правило выбора формы подписи даты создания.
 * Возвращает `null`, если [timestampMs] <= 0.
 */
fun relativeDateLabel(
    timestampMs: Long,
    nowMs: Long,
    zone: ZoneId = ZoneId.systemDefault()
): RelativeDateLabel? {
    if (timestampMs <= 0L) return null
    val diffMs = nowMs - timestampMs
    if (diffMs in -MINUTE_MS until MINUTE_MS) {
        return RelativeDateLabel.JustNow
    }
    if (diffMs in MINUTE_MS until HOUR_MS) {
        val minutes = (diffMs / MINUTE_MS).toInt()
        return if (minutes == 1) {
            RelativeDateLabel.OneMinuteAgo
        } else {
            RelativeDateLabel.MinutesAgo(minutes)
        }
    }

    val created = Instant.ofEpochMilli(timestampMs).atZone(zone)
    val now = Instant.ofEpochMilli(nowMs).atZone(zone)
    val createdDate = created.toLocalDate()
    val today = now.toLocalDate()

    if (diffMs >= HOUR_MS && createdDate == today) {
        val hours = (diffMs / HOUR_MS).toInt()
        return when {
            hours == 1 -> RelativeDateLabel.OneHourAgo
            hours <= MAX_RELATIVE_HOURS -> RelativeDateLabel.HoursAgo(hours)
            else -> RelativeDateLabel.TodayAt(created.hour, created.minute)
        }
    }

    if (createdDate == today.minusDays(1)) {
        return RelativeDateLabel.YesterdayAt(created.hour, created.minute)
    }

    if (createdDate.year == today.year) {
        return RelativeDateLabel.DateAt(
            day = createdDate.dayOfMonth,
            monthIndex = createdDate.monthValue - 1,
            hour = created.hour,
            minute = created.minute
        )
    }

    return RelativeDateLabel.DateWithYear(
        day = createdDate.dayOfMonth,
        monthIndex = createdDate.monthValue - 1,
        year = createdDate.year
    )
}

internal fun formatClockTime(hour: Int, minute: Int): String =
    String.format(Locale.ROOT, "%02d:%02d", hour, minute)

/**
 * Читаемая русская подпись даты создания трека для UI.
 * Строки и склонения берутся только из `strings.xml`.
 */
@Composable
fun formatRelativeCreationDate(timestampMs: Long, nowMs: Long): String? {
    val label = relativeDateLabel(timestampMs, nowMs) ?: return null
    return when (label) {
        RelativeDateLabel.JustNow -> stringResource(R.string.relative_time_just_now)
        RelativeDateLabel.OneMinuteAgo -> stringResource(R.string.relative_time_one_minute_ago)
        is RelativeDateLabel.MinutesAgo -> pluralStringResource(
            R.plurals.relative_time_minutes_ago,
            label.minutes,
            label.minutes
        )

        RelativeDateLabel.OneHourAgo -> stringResource(R.string.relative_time_one_hour_ago)
        is RelativeDateLabel.HoursAgo -> pluralStringResource(
            R.plurals.relative_time_hours_ago,
            label.hours,
            label.hours
        )

        is RelativeDateLabel.TodayAt -> stringResource(
            R.string.relative_time_today_at,
            formatClockTime(label.hour, label.minute)
        )

        is RelativeDateLabel.YesterdayAt -> stringResource(
            R.string.relative_time_yesterday_at,
            formatClockTime(label.hour, label.minute)
        )

        is RelativeDateLabel.DateAt -> {
            val months = stringArrayResource(R.array.relative_time_months_short)
            val month = months.getOrElse(label.monthIndex) { "" }
            stringResource(
                R.string.relative_time_date_at,
                label.day,
                month,
                formatClockTime(label.hour, label.minute)
            )
        }

        is RelativeDateLabel.DateWithYear -> {
            val months = stringArrayResource(R.array.relative_time_months_short)
            val month = months.getOrElse(label.monthIndex) { "" }
            stringResource(
                R.string.relative_time_date_with_year,
                label.day,
                month,
                label.year
            )
        }
    }
}

/**
 * Обновляет текущее время раз в 30 секунд, пока экран видим (`STARTED`),
 * чтобы «сейчас» плавно сменялось на «минуту назад» и далее.
 */
@Composable
fun rememberRelativeTimeNowMs(enabled: Boolean = true): Long {
    var nowMs by remember { mutableLongStateOf(System.currentTimeMillis()) }
    val lifecycleOwner = LocalLifecycleOwner.current
    LaunchedEffect(lifecycleOwner, enabled) {
        if (!enabled) return@LaunchedEffect
        lifecycleOwner.lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            while (true) {
                nowMs = System.currentTimeMillis()
                delay(30_000L)
            }
        }
    }
    return nowMs
}
