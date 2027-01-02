package com.personal.vibratuner.ui.components

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.time.ZoneId
import java.time.ZonedDateTime

class RelativeDateFormatTest {

    private val zone = ZoneId.of("Europe/Moscow")

    private fun epochMs(
        year: Int,
        month: Int,
        day: Int,
        hour: Int,
        minute: Int,
        second: Int = 0
    ): Long = ZonedDateTime.of(year, month, day, hour, minute, second, 0, zone)
        .toInstant()
        .toEpochMilli()

    @Test
    fun returnsNullForMissingTimestamp() {
        val now = epochMs(2026, 12, 30, 19, 20)
        assertNull(relativeDateLabel(0L, now, zone))
        assertNull(relativeDateLabel(-100L, now, zone))
    }

    @Test
    fun formatsJustNowAndMinutesAgo() {
        val now = epochMs(2026, 12, 30, 19, 20, 30)
        assertEquals(RelativeDateLabel.JustNow, relativeDateLabel(now, now, zone))
        assertEquals(RelativeDateLabel.JustNow, relativeDateLabel(now - 59_000L, now, zone))
        assertEquals(RelativeDateLabel.JustNow, relativeDateLabel(now + 10_000L, now, zone))

        assertEquals(RelativeDateLabel.OneMinuteAgo, relativeDateLabel(now - 60_000L, now, zone))
        assertEquals(RelativeDateLabel.OneMinuteAgo, relativeDateLabel(now - 119_000L, now, zone))
        assertEquals(RelativeDateLabel.MinutesAgo(5), relativeDateLabel(now - 5 * 60_000L, now, zone))
        assertEquals(RelativeDateLabel.MinutesAgo(40), relativeDateLabel(now - 40 * 60_000L, now, zone))
        assertEquals(RelativeDateLabel.MinutesAgo(59), relativeDateLabel(now - 59 * 60_000L, now, zone))
    }

    @Test
    fun minutesAgoWorksAcrossMidnight() {
        val created = epochMs(2026, 12, 29, 23, 55)
        val now = epochMs(2026, 12, 30, 0, 10)
        assertEquals(RelativeDateLabel.MinutesAgo(15), relativeDateLabel(created, now, zone))
    }

    @Test
    fun formatsHoursAgoAndTodayAt() {
        val now = epochMs(2026, 12, 30, 19, 20)
        assertEquals(
            RelativeDateLabel.OneHourAgo,
            relativeDateLabel(epochMs(2026, 12, 30, 18, 10), now, zone)
        )
        assertEquals(
            RelativeDateLabel.HoursAgo(2),
            relativeDateLabel(epochMs(2026, 12, 30, 17, 15), now, zone)
        )
        assertEquals(
            RelativeDateLabel.HoursAgo(5),
            relativeDateLabel(epochMs(2026, 12, 30, 14, 0), now, zone)
        )
        assertEquals(
            RelativeDateLabel.TodayAt(9, 15),
            relativeDateLabel(epochMs(2026, 12, 30, 9, 15), now, zone)
        )
    }

    @Test
    fun formatsYesterdaySameYearAndPreviousYear() {
        val now = epochMs(2026, 12, 30, 19, 20)
        assertEquals(
            RelativeDateLabel.YesterdayAt(17, 2),
            relativeDateLabel(epochMs(2026, 12, 29, 17, 2), now, zone)
        )
        assertEquals(
            RelativeDateLabel.DateAt(day = 14, monthIndex = 11, hour = 17, minute = 2),
            relativeDateLabel(epochMs(2026, 12, 14, 17, 2), now, zone)
        )
        assertEquals(
            RelativeDateLabel.DateWithYear(day = 14, monthIndex = 11, year = 2025),
            relativeDateLabel(epochMs(2025, 12, 14, 17, 2), now, zone)
        )
    }

    @Test
    fun formatsClockTimeWithZeroPadding() {
        assertEquals("00:00", formatClockTime(0, 0))
        assertEquals("09:05", formatClockTime(9, 5))
        assertEquals("17:02", formatClockTime(17, 2))
    }
}
