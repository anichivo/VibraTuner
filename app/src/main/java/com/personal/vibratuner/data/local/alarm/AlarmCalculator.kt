package com.personal.vibratuner.data.local.alarm

import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId

/**
 * Чистая математическая и календарная логика расчёта времени срабатывания будильников.
 * Поддерживает однократные будильники и будильники по дням недели, включая переход через полночь.
 */
object AlarmCalculator {

    /**
     * Парсинг строки дней недели ("1,2,3,4,5") в набор DayOfWeek.
     */
    fun parseDaysOfWeek(daysStr: String): Set<DayOfWeek> {
        if (daysStr.isBlank()) return emptySet()
        return daysStr.split(",")
            .mapNotNull { it.trim().toIntOrNull() }
            .filter { it in 1..7 }
            .map { DayOfWeek.of(it) }
            .toSet()
    }

    /**
     * Форматирование набора DayOfWeek в строку вида "1,2,3,4,5".
     */
    fun formatDaysOfWeek(days: Set<DayOfWeek>): String {
        return days.map { it.value }.sorted().joinToString(",")
    }

    /**
     * Рассчитывает точное время следующего срабатывания будильника (epoch millis).
     *
     * @param hour Час (0..23)
     * @param minute Минута (0..59)
     * @param daysOfWeek Набор дней недели (пусто = однократно)
     * @param nowMillis Текущее системное время в мс
     * @param zoneId Временная зона
     */
    fun calculateNextTriggerMillis(
        hour: Int,
        minute: Int,
        daysOfWeek: Set<DayOfWeek>,
        nowMillis: Long,
        zoneId: ZoneId = ZoneId.systemDefault()
    ): Long {
        val nowInstant = Instant.ofEpochMilli(nowMillis)
        val nowDate = nowInstant.atZone(zoneId).toLocalDate()
        val targetTime = LocalTime.of(hour, minute, 0, 0)

        if (daysOfWeek.isEmpty()) {
            // Однократный будильник:
            // Если время сегодня ещё в будущем (с учётом повтора часа при переводе
            // часов назад) — сегодня; иначе — завтра.
            nextOccurrenceOnDate(nowDate, targetTime, nowInstant, zoneId)?.let {
                return it.toEpochMilli()
            }
            return LocalDateTime.of(nowDate.plusDays(1), targetTime)
                .atZone(zoneId).toInstant().toEpochMilli()
        }

        // Будильник по дням недели:
        // Ищем ближайший подходящий день недели (начиная с сегодняшнего, 0..6 дней).
        for (dayOffset in 0L..6L) {
            val candidateDate = nowDate.plusDays(dayOffset)
            if (candidateDate.dayOfWeek in daysOfWeek) {
                nextOccurrenceOnDate(candidateDate, targetTime, nowInstant, zoneId)?.let {
                    return it.toEpochMilli()
                }
            }
        }

        // Если подходящий день был только сегодня и уже прошёл — ровно через 7 дней.
        return LocalDateTime.of(nowDate.plusDays(7), targetTime)
            .atZone(zoneId).toInstant().toEpochMilli()
    }

    /**
     * Ближайший реальный момент [targetTime] на дату [date] строго после [nowInstant].
     * При осеннем переводе часов назад проверяет оба смещения (летнее и зимнее),
     * поэтому никогда не возвращает прошедший timestamp.
     */
    private fun nextOccurrenceOnDate(
        date: LocalDate,
        targetTime: LocalTime,
        nowInstant: Instant,
        zoneId: ZoneId
    ): Instant? {
        val earlier = LocalDateTime.of(date, targetTime).atZone(zoneId)
        if (earlier.toInstant().isAfter(nowInstant)) {
            return earlier.toInstant()
        }
        val later = earlier.withLaterOffsetAtOverlap()
        if (later.toInstant().isAfter(nowInstant)) {
            return later.toInstant()
        }
        return null
    }
}
