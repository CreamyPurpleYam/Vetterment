package com.jcm.vetterment.supabase

import com.jcm.vetterment.features.data_models.Prescription
import java.time.LocalDate
import java.time.LocalTime
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit

/**
 * Frequency options, default dose times and date helpers for prescriptions.
 * Used by the vet's prescribe dialog, the owner's schedule and the reminders.
 */
object PrescriptionSchedule {

    const val AS_NEEDED = "As needed"

    /** Frequency choices with the dose times suggested for each (vet can change them). */
    val FREQUENCIES: List<Pair<String, List<String>>> = listOf(
        "Once daily" to listOf("08:00"),
        "Twice daily" to listOf("08:00", "20:00"),
        "Three times daily" to listOf("08:00", "14:00", "20:00"),
        "Four times daily" to listOf("07:00", "12:00", "17:00", "22:00"),
        AS_NEEDED to emptyList()
    )

    fun defaultTimesFor(frequency: String): List<String> =
        FREQUENCIES.firstOrNull { it.first.equals(frequency, ignoreCase = true) }?.second.orEmpty()

    private val TIME_FORMAT = DateTimeFormatter.ofPattern("HH:mm")
    private val DISPLAY_TIME = DateTimeFormatter.ofPattern("h:mm a")
    private val DISPLAY_DATE = DateTimeFormatter.ofPattern("MMM d, yyyy")

    /** Parses "8:00, 20:00" into sorted, de-duplicated "HH:mm" values; null if any part is invalid. */
    fun parseTimes(text: String): List<String>? {
        val parts = text.split(',', ';', ' ').map { it.trim() }.filter { it.isNotEmpty() }
        val times = parts.map { part ->
            runCatching { LocalTime.parse(part.padStart(5, '0'), TIME_FORMAT) }.getOrNull() ?: return null
        }
        return times.distinct().sorted().map { it.format(TIME_FORMAT) }
    }

    fun localTimes(prescription: Prescription): List<LocalTime> =
        prescription.dose_times.mapNotNull { runCatching { LocalTime.parse(it.take(5), TIME_FORMAT) }.getOrNull() }.sorted()

    fun startDate(prescription: Prescription): LocalDate? =
        runCatching { LocalDate.parse(prescription.start_date.take(10)) }.getOrNull()

    /** Last day to give the medicine; null if ongoing. Computed locally so it works before the DB fills it in. */
    fun endDate(prescription: Prescription): LocalDate? =
        prescription.end_date?.let { runCatching { LocalDate.parse(it.take(10)) }.getOrNull() }
            ?: prescription.duration_days?.let { days -> startDate(prescription)?.plusDays(days - 1L) }

    /** True if the medicine should be given on [date] (active, started, not finished). */
    fun isActiveOn(prescription: Prescription, date: LocalDate = LocalDate.now()): Boolean {
        if (!prescription.is_active) return false
        val start = startDate(prescription) ?: return false
        val end = endDate(prescription)
        return !date.isBefore(start) && (end == null || !date.isAfter(end))
    }

    /** True while the course is still running or hasn't started yet. */
    fun isCurrent(prescription: Prescription, today: LocalDate = LocalDate.now()): Boolean {
        if (!prescription.is_active) return false
        val end = endDate(prescription)
        return end == null || !today.isAfter(end)
    }

    /** Status label shown on cards. */
    fun statusLabel(prescription: Prescription, today: LocalDate = LocalDate.now()): String {
        val start = startDate(prescription)
        val end = endDate(prescription)
        return when {
            !prescription.is_active -> "Stopped"
            start != null && today.isBefore(start) -> "Starts ${displayDate(start)}"
            end != null && today.isAfter(end) -> "Completed"
            end == null -> "Ongoing"
            else -> {
                val daysLeft = ChronoUnit.DAYS.between(today, end) + 1
                if (daysLeft == 1L) "Last day today" else "$daysLeft days left"
            }
        }
    }

    fun durationLabel(prescription: Prescription): String =
        prescription.duration_days?.let { if (it == 1) "1 day" else "$it days" } ?: "Until the vet stops it"

    fun dateRangeLabel(prescription: Prescription): String {
        val start = startDate(prescription)?.let { displayDate(it) } ?: prescription.start_date
        val end = endDate(prescription)?.let { displayDate(it) } ?: "ongoing"
        return "$start to $end"
    }

    fun timesLabel(prescription: Prescription): String =
        localTimes(prescription).joinToString(", ") { displayTime(it) }
            .ifBlank { if (prescription.frequency.equals(AS_NEEDED, true)) "When needed" else "No set times" }

    fun displayTime(time: LocalTime): String = time.format(DISPLAY_TIME)
    fun displayDate(date: LocalDate): String = date.format(DISPLAY_DATE)

    /** Active-today prescriptions first (by next dose time), then upcoming, then the rest by newest start. */
    fun sortForDisplay(prescriptions: List<Prescription>, today: LocalDate = LocalDate.now()): List<Prescription> =
        prescriptions.sortedWith(
            compareBy<Prescription> {
                when {
                    isActiveOn(it, today) -> 0
                    isCurrent(it, today) -> 1
                    else -> 2
                }
            }.thenByDescending { it.start_date }.thenBy { it.medicine_name.lowercase() }
        )
}
