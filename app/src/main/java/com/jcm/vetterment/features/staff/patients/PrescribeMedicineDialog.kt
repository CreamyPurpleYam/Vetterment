package com.jcm.vetterment.features.staff.patients

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.jcm.vetterment.features.components.DatePickerField
import com.jcm.vetterment.features.components.ListFilters
import com.jcm.vetterment.features.components.SubmissionProgress
import com.jcm.vetterment.features.components.submissionDialogProperties
import com.jcm.vetterment.features.data_models.Prescription
import com.jcm.vetterment.supabase.PrescriptionSchedule
import java.time.LocalDate

/**
 * Prescribe a medicine, or edit one ([existing] != null).
 * Vet / head vet only — callers only show this to vet-level roles, and RLS
 * enforces it on the database.
 *
 * Dose times are suggested from the frequency; the vet can change them. They
 * drive the owner's schedule and in-app reminders.
 */
@Composable
fun PrescribeMedicineDialog(
    petId: String,
    petName: String,
    caseId: String? = null,
    existing: Prescription? = null,
    isSaving: Boolean,
    writeError: String = "",
    onDismiss: () -> Unit,
    onSave: (Prescription) -> Unit
) {
    // ─── Logic ──────────────────────────────────────────────────────────────
    val frequencies = PrescriptionSchedule.FREQUENCIES.map { it.first }
    var medicine by remember { mutableStateOf(existing?.medicine_name ?: "") }
    var dose by remember { mutableStateOf(existing?.dose ?: "") }
    var frequency by remember {
        mutableStateOf(existing?.frequency?.let { f -> frequencies.firstOrNull { it.equals(f, true) } ?: f } ?: frequencies.first())
    }
    var timesText by remember {
        mutableStateOf((existing?.dose_times ?: PrescriptionSchedule.defaultTimesFor(frequencies.first())).joinToString(", "))
    }
    var ongoing by remember { mutableStateOf(existing != null && existing.duration_days == null) }
    var durationText by remember { mutableStateOf(existing?.duration_days?.toString() ?: "7") }
    var startDate by remember { mutableStateOf(existing?.start_date?.take(10) ?: LocalDate.now().toString()) }
    var instructions by remember { mutableStateOf(existing?.instructions ?: "") }
    var validationError by remember { mutableStateOf("") }
    val asNeeded = frequency.equals(PrescriptionSchedule.AS_NEEDED, ignoreCase = true)

    fun submit() {
        val times = if (asNeeded) emptyList() else PrescriptionSchedule.parseTimes(timesText)
        val days = durationText.trim().toIntOrNull()
        validationError = when {
            medicine.isBlank() -> "Enter the medicine name."
            dose.isBlank() -> "Enter the dose."
            times == null -> "Enter dose times like 08:00, 20:00 (24-hour)."
            !asNeeded && times.isEmpty() -> "Enter at least one dose time."
            !ongoing && (days == null || days !in 1..365) -> "Duration must be 1 to 365 days."
            startDate.isBlank() -> "Pick a start date."
            else -> ""
        }
        if (validationError.isNotEmpty() || times == null) return
        onSave(
            (existing ?: Prescription(pet_id = petId, case_id = caseId, medicine_name = "", dose = "", frequency = "", start_date = ""))
                .copy(
                    medicine_name = medicine.trim(),
                    dose = dose.trim(),
                    frequency = frequency,
                    dose_times = times,
                    duration_days = if (ongoing) null else days,
                    start_date = startDate.trim(),
                    end_date = null,
                    instructions = instructions.trim().ifBlank { null }
                )
        )
    }

    // ─── UI Layer ───────────────────────────────────────────────────────────
    AlertDialog(
        onDismissRequest = { if (!isSaving) onDismiss() },
        properties = submissionDialogProperties(isSaving),
        title = { Text(if (existing == null) "Prescribe Medicine" else "Edit Prescription") },
        text = {
            Column(
                modifier = Modifier.fillMaxWidth().verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Text("For $petName", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                if (validationError.isNotBlank() || writeError.isNotBlank()) {
                    Text(validationError.ifBlank { writeError }, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                }
                OutlinedTextField(
                    value = medicine, onValueChange = { medicine = it; validationError = "" },
                    label = { Text("Medicine *") }, singleLine = true, enabled = !isSaving,
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = dose, onValueChange = { dose = it; validationError = "" },
                    label = { Text("Dose *") }, placeholder = { Text("e.g. 250 mg, 1 tablet") },
                    singleLine = true, enabled = !isSaving, modifier = Modifier.fillMaxWidth()
                )
                Text("Frequency", style = MaterialTheme.typography.labelMedium)
                ListFilters(frequencies, frequency) { selected ->
                    if (isSaving) return@ListFilters
                    frequency = selected
                    timesText = PrescriptionSchedule.defaultTimesFor(selected).joinToString(", ")
                    validationError = ""
                }
                if (!asNeeded) {
                    OutlinedTextField(
                        value = timesText, onValueChange = { timesText = it; validationError = "" },
                        label = { Text("Dose times (24-hour)") }, placeholder = { Text("08:00, 20:00") },
                        supportingText = { Text("The owner is reminded at these times.") },
                        singleLine = true, enabled = !isSaving, modifier = Modifier.fillMaxWidth()
                    )
                }
                DatePickerField(
                    startDate, "Start date", onValueChange = { startDate = it; validationError = "" },
                    allowPastDates = true, enabled = !isSaving
                )
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(checked = ongoing, onCheckedChange = { ongoing = it; validationError = "" }, enabled = !isSaving)
                    Text("Until stopped (no set duration)", style = MaterialTheme.typography.bodyMedium)
                }
                if (!ongoing) {
                    OutlinedTextField(
                        value = durationText,
                        onValueChange = { durationText = it.filter(Char::isDigit).take(3); validationError = "" },
                        label = { Text("Duration (days)") }, singleLine = true, enabled = !isSaving,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        modifier = Modifier.fillMaxWidth()
                    )
                }
                OutlinedTextField(
                    value = instructions, onValueChange = { instructions = it },
                    label = { Text("Instructions (optional)") }, placeholder = { Text("e.g. Give with food") },
                    minLines = 2, maxLines = 4, enabled = !isSaving, modifier = Modifier.fillMaxWidth()
                )
            }
        },
        confirmButton = {
            Button(onClick = { if (!isSaving) submit() }, enabled = !isSaving) {
                if (isSaving) SubmissionProgress("Saving...") else Text(if (existing == null) "Prescribe" else "Save")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss, enabled = !isSaving) { Text("Cancel") }
        }
    )
}
