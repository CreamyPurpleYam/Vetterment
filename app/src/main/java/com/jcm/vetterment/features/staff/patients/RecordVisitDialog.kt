package com.jcm.vetterment.features.staff.patients

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.jcm.vetterment.features.components.DatePickerField
import com.jcm.vetterment.features.components.SubmissionProgress
import com.jcm.vetterment.features.components.submissionDialogProperties
import com.jcm.vetterment.features.data_models.VisitDetails
import com.jcm.vetterment.supabase.clinicDate

/**
 * Record a visit (vitals, complaint, findings, diagnosis, plan), or edit the
 * visit details of an existing case ([existing] != null). Vet / head vet only —
 * the caller only shows this to vet-level roles, and the database enforces it.
 *
 * [showDate] is false for Confinement/Surgery cases, which keep their own
 * admission date and timeline.
 */
@Composable
fun RecordVisitDialog(
    petName: String,
    existing: VisitDetails? = null,
    showDate: Boolean = true,
    vitalsOnly: Boolean = false,   // triage at check-in: vitals + chief complaint only
    isSaving: Boolean,
    writeError: String = "",
    onDismiss: () -> Unit,
    onSave: (VisitDetails) -> Unit
) {
    // ─── Logic ──────────────────────────────────────────────────────────────
    var visitDate by remember { mutableStateOf(existing?.visitDate?.take(10) ?: clinicDate()) }
    var weight by remember { mutableStateOf(existing?.weightKg?.let(::plainNumber) ?: "") }
    var temperature by remember { mutableStateOf(existing?.temperatureC?.let(::plainNumber) ?: "") }
    var heartRate by remember { mutableStateOf(existing?.heartRateBpm?.toString() ?: "") }
    var respiratoryRate by remember { mutableStateOf(existing?.respiratoryRate?.toString() ?: "") }
    var complaint by remember { mutableStateOf(existing?.chiefComplaint ?: "") }
    var findings by remember { mutableStateOf(existing?.examFindings ?: "") }
    var diagnosis by remember { mutableStateOf(existing?.diagnosis ?: "") }
    var plan by remember { mutableStateOf(existing?.plan ?: "") }
    var validationError by remember { mutableStateOf("") }

    fun submit() {
        val error = validateVisit(if (showDate && !vitalsOnly) visitDate else clinicDate(), weight, temperature, heartRate, respiratoryRate,
            listOf(complaint, findings, diagnosis, plan))
        if (error != null) {
            validationError = error
            return
        }
        validationError = ""
        onSave(
            VisitDetails(
                visitDate = visitDate,
                weightKg = weight.trim().toDoubleOrNull(),
                temperatureC = temperature.trim().toDoubleOrNull(),
                heartRateBpm = heartRate.trim().toIntOrNull(),
                respiratoryRate = respiratoryRate.trim().toIntOrNull(),
                chiefComplaint = complaint.trim().ifBlank { null },
                examFindings = if (vitalsOnly) null else findings.trim().ifBlank { null },
                diagnosis = if (vitalsOnly) null else diagnosis.trim().ifBlank { null },
                plan = if (vitalsOnly) null else plan.trim().ifBlank { null }
            )
        )
    }

    // ─── UI Layer ───────────────────────────────────────────────────────────
    AlertDialog(
        onDismissRequest = { if (!isSaving) onDismiss() },
        properties = submissionDialogProperties(isSaving),
        title = { Text(when {
            vitalsOnly -> "Record Vitals"
            existing == null -> "Record Visit"
            else -> "Visit Details"
        }) },
        text = {
            Column(
                modifier = Modifier.fillMaxWidth().verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Text(
                    when {
                        vitalsOnly -> "Vitals for $petName at check-in. The veterinarian adds the " +
                            "findings, diagnosis and plan when recording the visit."
                        showDate -> "Check-up for $petName. Saved as a completed medical record; " +
                            "it does not start a treatment timeline."
                        else -> "Vitals and findings for $petName on this case."
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                if (validationError.isNotBlank() || writeError.isNotBlank()) {
                    Text(
                        validationError.ifBlank { writeError },
                        color = MaterialTheme.colorScheme.error,
                        style = MaterialTheme.typography.bodySmall
                    )
                }

                if (showDate && !vitalsOnly) {
                    DatePickerField(
                        value = visitDate,
                        label = "Visit Date",
                        onValueChange = { visitDate = it; validationError = "" },
                        allowPastDates = true,
                        allowFutureDates = false,
                        enabled = !isSaving
                    )
                }

                Text("Vitals", style = MaterialTheme.typography.labelLarge)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    NumberField(weight, { weight = it; validationError = "" }, "Weight (kg)", true,
                        !isSaving, Modifier.weight(1f))
                    NumberField(temperature, { temperature = it; validationError = "" }, "Temp (°C)", true,
                        !isSaving, Modifier.weight(1f))
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    NumberField(heartRate, { heartRate = it; validationError = "" }, "Heart rate (bpm)", false,
                        !isSaving, Modifier.weight(1f))
                    NumberField(respiratoryRate, { respiratoryRate = it; validationError = "" }, "Resp. rate (/min)", false,
                        !isSaving, Modifier.weight(1f))
                }

                NoteField(complaint, { complaint = it; validationError = "" }, "Chief Complaint", !isSaving)
                if (!vitalsOnly) {
                    NoteField(findings, { findings = it; validationError = "" }, "Exam Findings", !isSaving)
                    NoteField(diagnosis, { diagnosis = it; validationError = "" }, "Diagnosis", !isSaving)
                    NoteField(plan, { plan = it; validationError = "" }, "Plan", !isSaving)
                }
            }
        },
        confirmButton = {
            Button(onClick = ::submit, enabled = !isSaving) {
                if (isSaving) SubmissionProgress("Saving...") else Text("Save")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss, enabled = !isSaving) { Text("Cancel") }
        }
    )
}

@Composable
private fun NumberField(
    value: String,
    onChange: (String) -> Unit,
    label: String,
    decimal: Boolean,
    enabled: Boolean,
    modifier: Modifier
) {
    OutlinedTextField(
        value = value,
        onValueChange = { input ->
            onChange(input.filter { it.isDigit() || (decimal && it == '.') }.take(6))
        },
        label = { Text(label) },
        singleLine = true,
        enabled = enabled,
        keyboardOptions = KeyboardOptions(keyboardType = if (decimal) KeyboardType.Decimal else KeyboardType.Number),
        modifier = modifier
    )
}

@Composable
private fun NoteField(value: String, onChange: (String) -> Unit, label: String, enabled: Boolean) {
    OutlinedTextField(
        value = value,
        onValueChange = onChange,
        label = { Text(label) },
        enabled = enabled,
        minLines = 2,
        maxLines = 5,
        modifier = Modifier.fillMaxWidth()
    )
}

// ─── Functions ─────────────────────────────────────────────────────────────────

/** First validation problem, or null when the visit can be saved. Ranges match the SQL checks. */
private fun validateVisit(
    visitDate: String,
    weight: String,
    temperature: String,
    heartRate: String,
    respiratoryRate: String,
    notes: List<String>
): String? {
    val date = runCatching { java.time.LocalDate.parse(visitDate) }.getOrNull()
    fun bad(text: String, min: Double, max: Double): Boolean =
        text.isNotBlank() && text.trim().toDoubleOrNull()?.let { it < min || it > max } != false
    return when {
        date == null -> "Pick the visit date."
        date.isAfter(java.time.LocalDate.parse(clinicDate())) -> "The visit date cannot be in the future."
        bad(weight, 0.01, 9999.0) -> "Enter a weight greater than zero in kg."
        bad(temperature, 30.0, 45.0) -> "Enter a temperature between 30 and 45 °C."
        heartRate.isNotBlank() && heartRate.trim().toIntOrNull()?.let { it !in 1..400 } != false ->
            "Enter a heart rate between 1 and 400 bpm."
        respiratoryRate.isNotBlank() && respiratoryRate.trim().toIntOrNull()?.let { it !in 1..200 } != false ->
            "Enter a respiratory rate between 1 and 200 per minute."
        listOf(weight, temperature, heartRate, respiratoryRate).all { it.isBlank() } && notes.all { it.isBlank() } ->
            "Fill in at least one vital sign or note."
        else -> null
    }
}

/** 4.0 -> "4", 4.25 -> "4.25" (for pre-filling the form). */
private fun plainNumber(value: Double): String =
    if (value % 1.0 == 0.0) value.toLong().toString() else value.toString()

internal const val VISIT_SAVE_ERROR =
    "Unable to confirm the visit was saved. Check the medical records before retrying."

/**
 * Saves a visit: updates [case] when given, otherwise records a new simple
 * (completed, no-timeline) case. Throws with a user-facing message on failure.
 */
internal suspend fun saveVisit(
    petId: String,
    details: VisitDetails,
    case: com.jcm.vetterment.features.data_models.Case? = null,
    caseType: String = "CONSULTATION",
    appointmentId: String? = null
): com.jcm.vetterment.features.data_models.Case {
    val saved = try {
        if (case != null) com.jcm.vetterment.supabase.GetCaseData.updateVisitDetails(case, details)
        else com.jcm.vetterment.supabase.GetCaseData.recordVisitCase(petId, caseType, details, appointmentId)
    } catch (e: com.jcm.vetterment.supabase.GetCaseData.VisitDetailsNotSetUpException) {
        throw IllegalStateException(e.message)
    }
    return saved ?: throw IllegalStateException(VISIT_SAVE_ERROR)
}
