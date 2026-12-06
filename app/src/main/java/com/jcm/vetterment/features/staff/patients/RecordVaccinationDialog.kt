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
import com.jcm.vetterment.features.components.submissionDialogProperties
import com.jcm.vetterment.features.data_models.Pet
import com.jcm.vetterment.features.data_models.Vaccination
import com.jcm.vetterment.supabase.VaccineSchedule
import java.time.LocalDate

/**
 * Record a new vaccine dose, or edit an existing one ([existing] != null).
 * Vet / head vet only — the caller only shows this to vet-level roles, and RLS
 * enforces it on the database.
 *
 * Dose number and next due date are suggested from the pet's history and the
 * standard intervals in VaccineSchedule; the vet can change both.
 */
@Composable
fun RecordVaccinationDialog(
    pet: Pet,
    history: List<Vaccination>,
    existing: Vaccination? = null,
    isSaving: Boolean,
    writeError: String = "",
    onDismiss: () -> Unit,
    onSave: (Vaccination) -> Unit
) {
    // ─── Logic ──────────────────────────────────────────────────────────────
    val options = remember(pet.species) { VaccineSchedule.vaccinesFor(pet.species) }
    val existingIsStandard = existing != null && existing.vaccine_name in options

    var choice by remember {
        mutableStateOf(
            when {
                existing == null -> options.first()
                existingIsStandard -> existing.vaccine_name
                else -> VaccineSchedule.OTHER
            }
        )
    }
    var customName by remember { mutableStateOf(if (existing != null && !existingIsStandard) existing.vaccine_name else "") }
    var dateGiven by remember { mutableStateOf(existing?.date_given?.take(10) ?: LocalDate.now().toString()) }
    var doseText by remember { mutableStateOf((existing?.dose_number ?: 1).toString()) }
    var nextDue by remember { mutableStateOf(existing?.next_due_date?.take(10) ?: "") }
    var noFurtherDose by remember { mutableStateOf(existing != null && existing.next_due_date == null) }
    var batch by remember { mutableStateOf(existing?.batch_number ?: "") }
    var manufacturer by remember { mutableStateOf(existing?.manufacturer ?: "") }
    var notes by remember { mutableStateOf(existing?.notes ?: "") }
    var validationError by remember { mutableStateOf("") }

    val vaccineName = if (choice == VaccineSchedule.OTHER) customName.trim() else choice

    // Re-suggest dose number and next due date whenever the vaccine or date
    // given changes (skipped on first open when editing, to keep saved values).
    var initialized by remember { mutableStateOf(existing != null) }
    LaunchedEffect(vaccineName, dateGiven) {
        if (initialized) {
            initialized = false
            return@LaunchedEffect
        }
        val dose = VaccineSchedule.suggestDoseNumber(vaccineName, history, excludeId = existing?.id)
        doseText = dose.toString()
        val suggested = VaccineSchedule.suggestNextDue(vaccineName, pet.species, pet.birth_date, dateGiven, dose)
        nextDue = suggested ?: ""
        noFurtherDose = false
    }

    // ─── UI Layer ───────────────────────────────────────────────────────────
    AlertDialog(
        onDismissRequest = { if (!isSaving) onDismiss() },
        properties = submissionDialogProperties(isSaving),
        title = { Text(if (existing == null) "Record Vaccination" else "Edit Vaccination") },
        text = {
            Column(
                modifier = Modifier.fillMaxWidth().verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                if (validationError.isNotBlank() || writeError.isNotBlank()) {
                    Text(
                        validationError.ifBlank { writeError },
                        color = MaterialTheme.colorScheme.error,
                        style = MaterialTheme.typography.bodySmall
                    )
                }

                Text("Vaccine", style = MaterialTheme.typography.labelLarge)
                ListFilters(options, choice) { choice = it; validationError = "" }
                if (choice == VaccineSchedule.OTHER) {
                    OutlinedTextField(
                        value = customName,
                        onValueChange = { customName = it; validationError = "" },
                        label = { Text("Vaccine name") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                }

                DatePickerField(
                    value = dateGiven,
                    label = "Date Given",
                    onValueChange = { dateGiven = it; validationError = "" },
                    allowPastDates = true,
                    allowFutureDates = false
                )

                OutlinedTextField(
                    value = doseText,
                    onValueChange = { value -> doseText = value.filter { it.isDigit() }.take(2); validationError = "" },
                    label = { Text("Dose Number") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    modifier = Modifier.fillMaxWidth()
                )

                Row(verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(checked = noFurtherDose, onCheckedChange = { noFurtherDose = it; validationError = "" })
                    Text("No further dose needed", style = MaterialTheme.typography.bodyMedium)
                }
                if (!noFurtherDose) {
                    DatePickerField(
                        value = nextDue,
                        label = "Next Due Date",
                        onValueChange = { nextDue = it; validationError = "" },
                        minimumDate = { (VaccineSchedule.parseDate(dateGiven) ?: LocalDate.now()).plusDays(1) }
                    )
                    Text(
                        if (choice == VaccineSchedule.OTHER) "No standard interval for custom vaccines. Pick the next due date."
                        else "Suggested from the standard interval. You can change it.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }

                OutlinedTextField(
                    value = batch,
                    onValueChange = { batch = it },
                    label = { Text("Batch / Lot Number") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = manufacturer,
                    onValueChange = { manufacturer = it },
                    label = { Text("Manufacturer (optional)") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = notes,
                    onValueChange = { notes = it },
                    label = { Text("Notes (optional)") },
                    modifier = Modifier.fillMaxWidth(),
                    minLines = 2,
                    maxLines = 4
                )
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    val dose = doseText.toIntOrNull()
                    val given = VaccineSchedule.parseDate(dateGiven)
                    val due = VaccineSchedule.parseDate(nextDue)
                    validationError = when {
                        vaccineName.isBlank() -> "Please enter the vaccine name."
                        given == null -> "Please pick the date given."
                        given.isAfter(LocalDate.now()) -> "Date given cannot be in the future."
                        dose == null || dose < 1 -> "Dose number must be 1 or more."
                        !noFurtherDose && due == null -> "Please pick the next due date, or tick No further dose needed."
                        !noFurtherDose && due != null && !due.isAfter(given) -> "Next due date must be after the date given."
                        batch.isBlank() -> "Please enter the batch / lot number."
                        else -> ""
                    }
                    if (validationError.isEmpty() && given != null && dose != null) {
                        onSave(
                            Vaccination(
                                id = existing?.id,
                                pet_id = pet.id ?: existing?.pet_id ?: "",
                                vaccine_name = vaccineName,
                                dose_number = dose,
                                date_given = given.toString(),
                                next_due_date = if (noFurtherDose) null else due?.toString(),
                                batch_number = batch.trim(),
                                manufacturer = manufacturer.trim().takeIf { it.isNotBlank() },
                                administered_by = existing?.administered_by,
                                notes = notes.trim().takeIf { it.isNotBlank() }
                            )
                        )
                    }
                },
                enabled = !isSaving
            ) {
                if (isSaving) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(16.dp),
                        strokeWidth = 2.dp,
                        color = MaterialTheme.colorScheme.onPrimary
                    )
                } else {
                    Text("Save")
                }
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss, enabled = !isSaving) { Text("Cancel") }
        }
    )
}
