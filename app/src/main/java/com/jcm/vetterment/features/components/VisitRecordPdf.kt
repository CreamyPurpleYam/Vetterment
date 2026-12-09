package com.jcm.vetterment.features.components

import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.graphics.pdf.PdfDocument
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.FileProvider
import com.jcm.vetterment.features.data_models.Case
import com.jcm.vetterment.features.data_models.Pet
import com.jcm.vetterment.features.data_models.Prescription
import com.jcm.vetterment.features.data_models.hasVisitDetails
import com.jcm.vetterment.supabase.GetPetData
import com.jcm.vetterment.supabase.GetPrescriptionData
import com.jcm.vetterment.supabase.GetProfileData
import com.jcm.vetterment.supabase.clinicDate
import java.io.File
import java.time.LocalDate
import java.time.Period
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

// ─── Logic ────────────────────────────────────────────────────────────────────

/**
 * A finished visit the vet has written up: the record is closed (completed, or
 * discharged) and has vitals, findings, a diagnosis or a plan. Triage vitals
 * taken at check-in live on the appointment, never on a case, so a visit the
 * vet hasn't done yet is never printable.
 */
fun Case.isPrintableVisitRecord(): Boolean =
    current_status in setOf("COMPLETED", "DISCHARGED") &&
        (hasVisitDetails() || !diagnosis.isNullOrBlank() || !treatment_plan.isNullOrBlank())

/**
 * "Print / Share PDF" for a completed visit record. Builds a one-page PDF on
 * the phone and opens the share sheet (print, save to Files, send).
 */
@Composable
fun PrintVisitRecordButton(case: Case, pet: Pet?, modifier: Modifier = Modifier) {
    if (!case.isPrintableVisitRecord()) return
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf("") }

    OutlinedButton(
        onClick = {
            if (busy) return@OutlinedButton
            busy = true
            error = ""
            scope.launch {
                try {
                    shareVisitRecordPdf(context, case, pet)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    e.printStackTrace()
                    error = "Unable to create the PDF. Try again."
                } finally {
                    busy = false
                }
            }
        },
        enabled = !busy,
        modifier = modifier
    ) {
        if (busy) SubmissionProgress("Preparing PDF...") else Text("Print / Share PDF")
    }
    if (error.isNotBlank()) {
        Text(error, color = androidx.compose.material3.MaterialTheme.colorScheme.error)
    }
}

/** Loads the names and prescriptions the record needs, writes the PDF and opens the share sheet. */
private suspend fun shareVisitRecordPdf(context: Context, case: Case, knownPet: Pet?) {
    val pet = knownPet ?: GetPetData.getPetById(case.pet_id, includeInactive = true)
    val ownerName = pet?.owner_id?.let { GetProfileData.getProfileById(it)?.full_name }
    val vetName = case.assigned_vet_id?.let { GetProfileData.getProfileById(it)?.full_name }
    val prescriptions = case.id?.let { id ->
        runCatching { GetPrescriptionData.getPrescriptionsForCase(id) }.getOrDefault(emptyList())
    }.orEmpty().filter { it.is_active && it.stopped_at == null }

    val file = withContext(Dispatchers.IO) {
        val dir = File(context.cacheDir, "visit-records").apply { mkdirs() }
        val name = "visit-record-${(pet?.name ?: "pet").replace(Regex("[^A-Za-z0-9]+"), "-")}-" +
            "${visitDateOf(case)}.pdf"
        File(dir, name).also { writeVisitRecordPdf(it, case, pet, ownerName, vetName, prescriptions) }
    }

    val uri = FileProvider.getUriForFile(context, "${context.packageName}.patientphotos", file)
    val send = Intent(Intent.ACTION_SEND).apply {
        type = "application/pdf"
        putExtra(Intent.EXTRA_STREAM, uri)
        putExtra(Intent.EXTRA_SUBJECT, "VETterment visit record – ${pet?.name ?: "patient"}")
        clipData = ClipData.newRawUri(file.name, uri)
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }
    context.startActivity(Intent.createChooser(send, "Print or share visit record").apply {
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    })
}

// ─── Functions ────────────────────────────────────────────────────────────────

private const val PAGE_WIDTH = 595   // A4 at 72 dpi
private const val PAGE_HEIGHT = 842
private const val MARGIN = 40f

private fun visitDateOf(case: Case): String =
    (case.admission_date ?: case.created_at)?.take(10) ?: clinicDate()

/** Writes the visit record to [file]. Starts a new page only if a block would not fit. */
private fun writeVisitRecordPdf(
    file: File,
    case: Case,
    pet: Pet?,
    ownerName: String?,
    vetName: String?,
    prescriptions: List<Prescription>
) {
    val document = PdfDocument()
    val contentWidth = (PAGE_WIDTH - 2 * MARGIN).toInt()
    val title = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { textSize = 20f; typeface = Typeface.DEFAULT_BOLD; color = Color.rgb(25, 80, 120) }
    val heading = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { textSize = 12.5f; typeface = Typeface.DEFAULT_BOLD; color = Color.rgb(25, 80, 120) }
    val body = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { textSize = 10.5f; color = Color.BLACK }
    val muted = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { textSize = 9f; color = Color.DKGRAY }
    val rule = Paint().apply { color = Color.LTGRAY; strokeWidth = 1f }

    var pageNumber = 1
    var page = document.startPage(PdfDocument.PageInfo.Builder(PAGE_WIDTH, PAGE_HEIGHT, pageNumber).create())
    var y = MARGIN

    fun block(text: String, paint: TextPaint, spaceAfter: Float = 4f) {
        val layout = StaticLayout.Builder.obtain(text, 0, text.length, paint, contentWidth)
            .setAlignment(Layout.Alignment.ALIGN_NORMAL).build()
        if (y + layout.height > PAGE_HEIGHT - MARGIN) {
            document.finishPage(page)
            pageNumber++
            page = document.startPage(PdfDocument.PageInfo.Builder(PAGE_WIDTH, PAGE_HEIGHT, pageNumber).create())
            y = MARGIN
        }
        page.canvas.save()
        page.canvas.translate(MARGIN, y)
        layout.draw(page.canvas)
        page.canvas.restore()
        y += layout.height + spaceAfter
    }

    fun section(name: String) {
        y += 6f
        block(name, heading, 2f)
        page.canvas.drawLine(MARGIN, y, PAGE_WIDTH - MARGIN, y, rule)
        y += 4f
    }

    fun row(label: String, value: String?) {
        value?.takeIf { it.isNotBlank() }?.let { block("$label: $it", body, 2f) }
    }

    // Header
    block("VETterment", title, 0f)
    block("PetHub Veterinary Clinic · Visit record", muted, 8f)
    page.canvas.drawLine(MARGIN, y, PAGE_WIDTH - MARGIN, y, rule)
    y += 6f

    section("Patient")
    row("Name", pet?.name)
    row("Species", pet?.species?.let { DisplayFormat.label(it) })
    row("Breed", pet?.breed)
    row("Sex", pet?.sex?.let { DisplayFormat.label(it) })
    row("Birthdate / age", pet?.birth_date?.let { birth -> "${DisplayFormat.date(birth)}${ageText(birth)?.let { " ($it)" } ?: ""}" })
    row("Weight", (case.weight_kg ?: pet?.weight)?.let { "${plain(it)} kg" })
    row("Owner", ownerName)

    section("Visit")
    row("Visit date", DisplayFormat.date(visitDateOf(case)))
    row("Record type", DisplayFormat.label(case.case_type))
    row("Veterinarian", vetName?.let { "Dr. $it" })

    section("Vitals")
    val vitals = listOfNotNull(
        case.weight_kg?.let { "Weight ${plain(it)} kg" },
        case.temperature_c?.let { "Temperature ${plain(it)} °C" },
        case.heart_rate_bpm?.let { "Heart rate $it bpm" },
        case.respiratory_rate?.let { "Breathing rate $it /min" }
    )
    block(if (vitals.isEmpty()) "Not recorded." else vitals.joinToString("   ·   "), body)

    section("Chief complaint"); block(case.chief_complaint?.takeIf { it.isNotBlank() } ?: "Not recorded.", body)
    section("Exam findings"); block(case.exam_findings?.takeIf { it.isNotBlank() } ?: "Not recorded.", body)
    section("Diagnosis"); block(case.diagnosis?.takeIf { it.isNotBlank() } ?: "Not recorded.", body)
    section("Plan"); block(case.treatment_plan?.takeIf { it.isNotBlank() } ?: "Not recorded.", body)

    section("Prescriptions")
    if (prescriptions.isEmpty()) {
        block("No active prescriptions from this visit.", body)
    } else {
        prescriptions.forEach { p ->
            val duration = p.duration_days?.let { "for $it day${if (it == 1) "" else "s"}" } ?: "until stopped by the vet"
            block("• ${p.medicine_name} — ${p.dose}, ${p.frequency}, $duration (from ${DisplayFormat.date(p.start_date)})", body, 1f)
            p.instructions?.takeIf { it.isNotBlank() }?.let { block("   $it", muted) }
        }
    }

    y += 10f
    block(
        "Printed ${DisplayFormat.date(clinicDate())}. This record summarizes the veterinarian's findings for the " +
            "pet owner. Additional charges and the final bill are handled at the clinic.",
        muted
    )

    document.finishPage(page)
    file.outputStream().use { document.writeTo(it) }
    document.close()
}

private fun plain(value: Double): String =
    if (value % 1.0 == 0.0) value.toLong().toString() else value.toString()

/** "3 years 2 months" from a yyyy-MM-dd birthdate, or null. */
private fun ageText(birthDate: String): String? {
    val birth = runCatching { LocalDate.parse(birthDate.take(10)) }.getOrNull() ?: return null
    val age = Period.between(birth, LocalDate.parse(clinicDate()))
    if (age.isNegative) return null
    return when {
        age.years > 0 -> "${age.years} year${if (age.years == 1) "" else "s"}" +
            if (age.months > 0) " ${age.months} month${if (age.months == 1) "" else "s"}" else ""
        age.months > 0 -> "${age.months} month${if (age.months == 1) "" else "s"}"
        else -> "${age.days} day${if (age.days == 1) "" else "s"}"
    }
}
