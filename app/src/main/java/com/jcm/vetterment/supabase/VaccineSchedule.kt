package com.jcm.vetterment.supabase

import com.jcm.vetterment.features.data_models.Vaccination
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit

/**
 * Standard vaccine list and booster intervals used to suggest the next due
 * date when a vet records a dose. The vet can always change the suggestion.
 * These are common defaults; PetHub's veterinarians should confirm them.
 */
object VaccineSchedule {

    const val OTHER = "Other"

    /** How the next due date is suggested for a vaccine. */
    private enum class Rule {
        /** Every 12 months. */
        ANNUAL,
        /** Every 3 weeks while the pet is under 16 weeks old, then every 12 months. */
        PUPPY_KITTEN_SERIES,
        /** Second dose 3 weeks after the first, then every 12 months. */
        TWO_DOSE_PRIMER
    }

    private data class Vaccine(val name: String, val rule: Rule)

    private val DOG_VACCINES = listOf(
        Vaccine("Rabies", Rule.ANNUAL),
        Vaccine("5-in-1 (DHPPiL)", Rule.PUPPY_KITTEN_SERIES),
        Vaccine("6-in-1", Rule.PUPPY_KITTEN_SERIES),
        Vaccine("8-in-1", Rule.PUPPY_KITTEN_SERIES),
        Vaccine("Kennel cough (Bordetella)", Rule.ANNUAL)
    )

    private val CAT_VACCINES = listOf(
        Vaccine("Rabies", Rule.ANNUAL),
        Vaccine("4-in-1 (FVRCP + Chlamydia)", Rule.PUPPY_KITTEN_SERIES),
        Vaccine("FeLV", Rule.TWO_DOSE_PRIMER)
    )

    private const val SERIES_INTERVAL_DAYS = 21L
    private const val SERIES_UNTIL_AGE_WEEKS = 16L
    const val DUE_SOON_DAYS = 30L

    /** Vaccine names offered for a species, with "Other" last. */
    fun vaccinesFor(species: String?): List<String> =
        vaccineListFor(species).map { it.name } + OTHER

    private fun vaccineListFor(species: String?): List<Vaccine> =
        when (species?.uppercase()) {
            "CAT" -> CAT_VACCINES
            else -> DOG_VACCINES
        }

    /** Dose number for a new dose: earlier doses of the same vaccine + 1. */
    fun suggestDoseNumber(vaccineName: String, history: List<Vaccination>, excludeId: String? = null): Int =
        history.count { it.id != excludeId && it.vaccine_name.equals(vaccineName, ignoreCase = true) } + 1

    /**
     * Suggested next due date (yyyy-MM-dd) for a dose given on [dateGiven],
     * or null when there is no standard interval (custom vaccine) or a date
     * cannot be read.
     */
    fun suggestNextDue(
        vaccineName: String,
        species: String?,
        birthDate: String?,
        dateGiven: String,
        doseNumber: Int
    ): String? {
        val given = parseDate(dateGiven) ?: return null
        val vaccine = vaccineListFor(species)
            .firstOrNull { it.name.equals(vaccineName, ignoreCase = true) } ?: return null

        val next = when (vaccine.rule) {
            Rule.ANNUAL -> given.plusYears(1)
            Rule.TWO_DOSE_PRIMER ->
                if (doseNumber <= 1) given.plusDays(SERIES_INTERVAL_DAYS) else given.plusYears(1)
            Rule.PUPPY_KITTEN_SERIES -> {
                val birth = parseDate(birthDate)
                val ageWeeks = birth?.let { ChronoUnit.WEEKS.between(it, given) }
                if (ageWeeks != null && ageWeeks in 0 until SERIES_UNTIL_AGE_WEEKS) {
                    given.plusDays(SERIES_INTERVAL_DAYS)
                } else {
                    given.plusYears(1)
                }
            }
        }
        return next.toString()
    }

    // ─── Status (badges and reminders) ──────────────────────────────────────

    enum class Status(val label: String) {
        OVERDUE("Overdue"),
        DUE_SOON("Due soon"),
        UP_TO_DATE("Up to date"),
        COMPLETE("Complete")
    }

    fun statusOf(dose: Vaccination, today: LocalDate = LocalDate.now()): Status {
        val due = parseDate(dose.next_due_date) ?: return Status.COMPLETE
        return when {
            due.isBefore(today) -> Status.OVERDUE
            !due.isAfter(today.plusDays(DUE_SOON_DAYS)) -> Status.DUE_SOON
            else -> Status.UP_TO_DATE
        }
    }

    /**
     * Latest dose of each vaccine (most recent date given). Only these doses
     * drive badges and reminders; older doses never trigger a reminder.
     * Sorted most urgent first, then by vaccine name.
     */
    fun latestPerVaccine(history: List<Vaccination>, today: LocalDate = LocalDate.now()): List<Vaccination> =
        history
            .groupBy { it.vaccine_name.trim().lowercase() }
            .values
            .map { doses -> doses.maxWith(compareBy<Vaccination>({ it.date_given }, { it.dose_number }, { it.created_at ?: "" })) }
            .sortedWith(compareBy<Vaccination>({ statusOf(it, today).ordinal }, { it.next_due_date ?: "9999" }, { it.vaccine_name }))

    /** Latest doses that are overdue or due soon (the reminders). */
    fun reminders(history: List<Vaccination>, today: LocalDate = LocalDate.now()): List<Vaccination> =
        latestPerVaccine(history, today).filter {
            statusOf(it, today) == Status.OVERDUE || statusOf(it, today) == Status.DUE_SOON
        }

    // ─── Dates ──────────────────────────────────────────────────────────────

    private val DISPLAY_FORMAT = DateTimeFormatter.ofPattern("MMM d, yyyy")

    fun parseDate(value: String?): LocalDate? =
        try {
            value?.trim()?.take(10)?.takeIf { it.isNotBlank() }?.let { LocalDate.parse(it) }
        } catch (e: Exception) {
            null
        }

    /** "2026-03-03" -> "Mar 3, 2026"; falls back to the raw value. */
    fun displayDate(value: String?): String =
        parseDate(value)?.format(DISPLAY_FORMAT) ?: (value ?: "")
}
