package com.jcm.vetterment.features.components

import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.OffsetDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * One display format for dates and times across the app, so every screen shows
 * "Dec 6, 2026" and "2:30 PM" instead of raw database values. Display only:
 * sorting, filtering and saving keep using the stored ISO strings.
 * Unparseable values fall back to the raw text so nothing disappears.
 */
object DisplayFormat {
    private val CLINIC_ZONE: ZoneId = ZoneId.of("Asia/Manila")
    private val DATE = DateTimeFormatter.ofPattern("MMM d, yyyy", Locale.ENGLISH)
    private val TIME = DateTimeFormatter.ofPattern("h:mm a", Locale.ENGLISH)

    /** "2026-12-06" or a timestamp -> "Dec 6, 2026". */
    fun date(value: String?): String {
        val raw = value?.trim().orEmpty()
        if (raw.isEmpty()) return ""
        timestamp(raw)?.let { return it.toLocalDate().format(DATE) }
        return runCatching { LocalDate.parse(raw.take(10)).format(DATE) }.getOrDefault(raw)
    }

    /** "14:30:00" or "14:30" -> "2:30 PM". */
    fun time(value: String?): String {
        val raw = value?.trim().orEmpty()
        if (raw.isEmpty()) return ""
        return runCatching { LocalTime.parse(raw.take(8).padEnd(5, '0')).format(TIME) }
            .recoverCatching { LocalTime.parse(raw.take(5)).format(TIME) }
            .getOrDefault(raw)
    }

    /** "08:00:00" to "17:00:00" -> "8:00 AM – 5:00 PM". */
    fun timeRange(start: String?, end: String?): String = "${time(start)} – ${time(end)}"

    /** A stored timestamp -> "Dec 6, 2026, 4:15 PM" in clinic time. */
    fun dateTime(value: String?): String {
        val raw = value?.trim().orEmpty()
        if (raw.isEmpty()) return ""
        val local = timestamp(raw) ?: return date(raw)
        return "${local.toLocalDate().format(DATE)}, ${local.toLocalTime().format(TIME)}"
    }

    /** "NO_SHOW" -> "No show", "CONSULTATION" -> "Consultation". */
    fun label(value: String?): String =
        value.orEmpty().replace('_', ' ').lowercase().replaceFirstChar { it.titlecase() }

    private fun timestamp(raw: String): LocalDateTime? {
        if (raw.length <= 10) return null
        val iso = raw.replace(' ', 'T')
        return runCatching { OffsetDateTime.parse(iso).atZoneSameInstant(CLINIC_ZONE).toLocalDateTime() }
            .recoverCatching {
                // Supabase may send "+00" without minutes.
                OffsetDateTime.parse(iso.replace(Regex("([+-]\\d{2})$"), "$1:00"))
                    .atZoneSameInstant(CLINIC_ZONE).toLocalDateTime()
            }
            .recoverCatching { LocalDateTime.parse(iso) }
            .getOrNull()
    }
}
