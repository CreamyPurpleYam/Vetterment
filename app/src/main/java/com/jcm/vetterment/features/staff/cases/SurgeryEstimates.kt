package com.jcm.vetterment.features.staff.cases

import com.jcm.vetterment.features.data_models.Case
import com.jcm.vetterment.features.data_models.CaseProgress
import java.time.Instant
import java.time.OffsetDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * Typical durations for the surgeries PetHub performs on cats and dogs. The vet
 * picks the procedure on a Surgery case; the minutes are a starting suggestion
 * the vet can change. An estimate only, not a promise to the owner.
 */
object SurgeryEstimates {
    data class Procedure(val name: String, val minutes: Int?)

    const val OTHER = "Other procedure"

    val PROCEDURES = listOf(
        Procedure("Neutering (castration)", 30),
        Procedure("Spaying (ovariohysterectomy)", 60),
        Procedure("Dental cleaning / tooth extraction", 60),
        Procedure("Lump or mass removal", 45),
        Procedure("Wound or laceration repair", 30),
        Procedure("Hernia repair", 45),
        Procedure("Eye surgery (cherry eye, entropion)", 45),
        Procedure("Bladder stone removal (cystotomy)", 60),
        Procedure("Caesarean section", 60),
        Procedure("Abdominal / foreign body surgery", 90),
        Procedure("Amputation", 90),
        Procedure("Fracture repair", 120),
        Procedure(OTHER, null)
    )

    fun defaultMinutes(type: String?): Int? = PROCEDURES.firstOrNull { it.name == type }?.minutes

    /** 30 -> "about 30 min", 90 -> "about 1 hr 30 min". */
    fun durationLabel(minutes: Int): String {
        val h = minutes / 60
        val m = minutes % 60
        val text = when {
            h == 0 -> "$m min"
            m == 0 -> if (h == 1) "1 hr" else "$h hrs"
            else -> "$h hr $m min"
        }
        return "about $text"
    }

    /**
     * When the Surgery stage started: the progress entry that moved the case to
     * SURGERY, else when the case was opened (new surgery cases start there).
     */
    fun surgeryStartedAt(case: Case, progress: List<CaseProgress>): String? =
        progress.filter { it.status == "SURGERY" }.maxByOrNull { it.recorded_at ?: "" }?.recorded_at
            ?: case.created_at

    /** "Expected to finish around 10:45 AM", or null when it can't be worked out. */
    fun expectedFinishLabel(case: Case, progress: List<CaseProgress>): String? {
        if (case.current_status != "SURGERY") return null
        val minutes = case.surgery_minutes ?: return null
        val start = parseInstant(surgeryStartedAt(case, progress)) ?: return null
        val zone = ZoneId.of("Asia/Manila")
        val fmt = DateTimeFormatter.ofPattern("h:mm a", Locale.ENGLISH)
        val started = start.atZone(zone)
        val end = started.plusMinutes(minutes.toLong())
        return "Started ${started.format(fmt)} · expected to finish around ${end.format(fmt)}"
    }

    private fun parseInstant(raw: String?): Instant? {
        val iso = raw?.trim()?.replace(' ', 'T') ?: return null
        return runCatching { OffsetDateTime.parse(iso).toInstant() }
            .recoverCatching { OffsetDateTime.parse(iso.replace(Regex("([+-]\\d{2})$"), "$1:00")).toInstant() }
            .getOrNull()
    }
}
