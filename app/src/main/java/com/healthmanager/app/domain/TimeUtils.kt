package com.healthmanager.app.domain

import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.OffsetDateTime
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit

object TimeUtils {
    val ISO_SECONDS: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ssXXX")
    val ISO_MS: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss.SSSXXX")
    val DISPLAY: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm")
    val DISPLAY_TIME: DateTimeFormatter = DateTimeFormatter.ofPattern("HH:mm")
    val DISPLAY_DATE: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyy-MM-dd")
    val DISPLAY_MD: DateTimeFormatter = DateTimeFormatter.ofPattern("MM-dd")
    val DISPLAY_MMDD_HHMM: DateTimeFormatter = DateTimeFormatter.ofPattern("MM-dd HH:mm")
    val FILE_STAMP: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyyMMdd_HHmm")

    fun nowMs(): Long = System.currentTimeMillis()

    fun nowLocal(): LocalDateTime = LocalDateTime.now().truncatedTo(ChronoUnit.MINUTES)

    fun nowIsoMinute(): String =
        OffsetDateTime.now().withSecond(0).withNano(0).format(ISO_SECONDS)

    fun offsetAtMillis(ms: Long): OffsetDateTime =
        Instant.ofEpochMilli(ms).atZone(ZoneId.systemDefault()).toOffsetDateTime()

    fun isoSeconds(ms: Long): String = offsetAtMillis(ms).withNano(0).format(ISO_SECONDS)

    fun isoMillis(ms: Long): String {
        val odt = offsetAtMillis(ms).withNano(((ms % 1000).toInt() * 1_000_000).coerceAtLeast(0))
        return odt.format(ISO_MS)
    }

    fun formatDisplay(ms: Long): String =
        Instant.ofEpochMilli(ms).atZone(ZoneId.systemDefault()).format(DISPLAY)

    fun formatTime(ms: Long): String =
        Instant.ofEpochMilli(ms).atZone(ZoneId.systemDefault()).format(DISPLAY_TIME)

    fun formatDate(ms: Long): String =
        Instant.ofEpochMilli(ms).atZone(ZoneId.systemDefault()).format(DISPLAY_DATE)

    fun formatDate(date: LocalDate): String = date.format(DISPLAY_DATE)

    fun formatMd(date: LocalDate): String = date.format(DISPLAY_MD)

    fun parseIso(value: String?): OffsetDateTime? {
        if (value.isNullOrBlank()) return null
        return runCatching { OffsetDateTime.parse(value.trim()) }.getOrNull()
            ?: runCatching {
                Instant.parse(value.trim()).atZone(ZoneId.systemDefault()).toOffsetDateTime()
            }.getOrNull()
    }

    fun parseInstant(value: String?): Instant? = parseIso(value)?.toInstant()

    fun parseIsoMillis(value: String?): Long? = parseInstant(value)?.toEpochMilli()

    fun localDate(ms: Long): LocalDate =
        Instant.ofEpochMilli(ms).atZone(ZoneId.systemDefault()).toLocalDate()

    fun startOfDayMs(date: LocalDate): Long =
        date.atStartOfDay(ZoneId.systemDefault()).toInstant().toEpochMilli()

    fun endOfDayMs(date: LocalDate): Long =
        date.plusDays(1).atStartOfDay(ZoneId.systemDefault()).toInstant().toEpochMilli() - 1

    fun today(): LocalDate = LocalDate.now()

    fun tomorrowStartMs(now: LocalDate = today()): Long =
        now.plusDays(1).atStartOfDay(ZoneId.systemDefault()).toInstant().toEpochMilli()

    fun greetingDate(): String {
        val today = LocalDate.now()
        val week = when (today.dayOfWeek) {
            DayOfWeek.MONDAY -> "周一"
            DayOfWeek.TUESDAY -> "周二"
            DayOfWeek.WEDNESDAY -> "周三"
            DayOfWeek.THURSDAY -> "周四"
            DayOfWeek.FRIDAY -> "周五"
            DayOfWeek.SATURDAY -> "周六"
            DayOfWeek.SUNDAY -> "周日"
        }
        return "${today.year}年${today.monthValue}月${today.dayOfMonth}日 · $week"
    }

    fun formatLocalDateTime(date: LocalDate, time: LocalTime): String =
        date.atTime(time).atZone(ZoneId.systemDefault()).toOffsetDateTime()
            .withSecond(0).withNano(0).format(ISO_SECONDS)

    fun localDateTimeFromIso(iso: String?): LocalDateTime? =
        parseIso(iso)?.atZoneSameInstant(ZoneId.systemDefault())?.toLocalDateTime()

    fun zonedNow(): ZonedDateTime = ZonedDateTime.now()
}
