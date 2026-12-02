package com.jcm.vetterment.features.staff.patients

import com.jcm.vetterment.features.staff.cases.PatientModelPreview
import com.jcm.vetterment.supabase.isActiveMedicalCase
import com.jcm.vetterment.supabase.medicalCaseStatusLabel
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.EventRepeat
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.navigation.NavController
import com.jcm.vetterment.features.data_models.Case
import com.jcm.vetterment.features.data_models.Pet
import com.jcm.vetterment.features.data_models.Profile
import com.jcm.vetterment.features.staff.cases.CaseStages
import com.jcm.vetterment.navigation.CaseRoutes
import com.jcm.vetterment.features.components.*
import androidx.compose.runtime.saveable.rememberSaveable
import com.jcm.vetterment.features.data_models.Roles
import com.jcm.vetterment.features.components.DatePickerField
import com.jcm.vetterment.features.components.TimePickerField
import com.jcm.vetterment.supabase.GetAppointmentData
import com.jcm.vetterment.supabase.GetCaseData
import com.jcm.vetterment.supabase.GetPetData
import com.jcm.vetterment.supabase.GetMedicationData
import com.jcm.vetterment.supabase.clinicDate
import com.jcm.vetterment.supabase.GetProfileData
import kotlinx.coroutines.launch
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material3.TextButton

@Composable
fun PetDetailsScreen(
    petId: String,
    navController: NavController
) {
    var clinicalRole by remember { mutableStateOf<String?>(null) }
    var pet by remember { mutableStateOf<Pet?>(null) }
    var owner by remember { mutableStateOf<Profile?>(null) }
    var cases by remember { mutableStateOf<List<Case>>(emptyList()) }
    var isLoading by remember { mutableStateOf(true) }
    var errorMessage by remember { mutableStateOf("") }
    var showEditDialog by remember { mutableStateOf(false) }
    var isSaving by remember { mutableStateOf(false) }
    var showFollowUpDialog by remember { mutableStateOf(false) }
    var isSchedulingFollowUp by remember { mutableStateOf(false) }
    var followUpSuccess by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    var editWriteError by remember { mutableStateOf("") }
    var followUpError by remember { mutableStateOf("") }
    BackHandler(enabled = isSaving || isSchedulingFollowUp) {}

    LaunchedEffect(petId) {
        isLoading = true
        errorMessage = ""
        try {
            clinicalRole = GetProfileData.getCurrentRole()
            val fetchedPet = GetPetData.getPetById(petId, includeInactive = true)
            if (fetchedPet == null) {
                errorMessage = "Patient not found."
            } else {
                pet = fetchedPet
                owner = GetProfileData.getProfileById(fetchedPet.owner_id)
                cases = GetCaseData.getCasesForPet(petId, reportFailure = true)
            }
        } catch (e: Exception) {
            e.printStackTrace()
            errorMessage = "Unable to load patient details."
        } finally {
            isLoading = false
        }
    }

    // Schedule follow-up — vet-initiated consultation from the pet profile
    if (showFollowUpDialog && pet != null) {
        ScheduleFollowUpDialog(
            petName = pet!!.name,
            isScheduling = isSchedulingFollowUp,
            writeError = followUpError,
            onDismiss = {
                showFollowUpDialog = false
                followUpError = ""
                followUpSuccess = false
            },
            onSchedule = { date, time, reason ->
                if (isSchedulingFollowUp) return@ScheduleFollowUpDialog
                isSchedulingFollowUp = true
                followUpError = ""
                scope.launch {
                    try {
                        val ownerId = pet?.owner_id
                        val success = !ownerId.isNullOrBlank() &&
                                GetAppointmentData.createFollowUpAppointment(
                                    petId = petId,
                                    ownerId = ownerId,
                                    date = date,
                                    time = time,
                                    reason = reason
                                ) != null
                        if (success) {
                            followUpSuccess = true
                        } else {
                            followUpError = "Unable to confirm the follow-up. Check appointments before retrying."
                        }
                    } catch (e: Exception) {
                        e.printStackTrace()
                        followUpError = "Unable to confirm the follow-up. Check appointments before retrying."
                    } finally {
                        isSchedulingFollowUp = false
                    }
                }
            }
        )
    }

    if (showEditDialog && pet != null) {
        EditPetDialog(
            pet = pet!!,
            onDismiss = { if (!isSaving) { showEditDialog = false; editWriteError = "" } },
            writeError = editWriteError,
            onSave = { updatedPet ->
                if (isSaving) return@EditPetDialog
                isSaving = true
                editWriteError = ""
                scope.launch {
                    try {
                        val result = GetPetData.updatePet(updatedPet)
                        if (result.isSuccess) {
                            pet = updatedPet
                            showEditDialog = false
                        } else {
                            editWriteError = "Unable to confirm the changes. Check the pet profile before retrying."
                        }
                    } finally {
                        isSaving = false
                    }
                }
            },
            isSaving = isSaving
        )
    }

    PetDetailsContent(
        pet = pet,
        owner = owner,
        cases = cases,
        isLoading = isLoading,
        errorMessage = errorMessage,
        onBackClick = { navController.popBackStack() },
        onCaseClick = { it.id?.let { id -> navController.navigate(CaseRoutes.caseDetails(id)) } },
        onEditClick = { showEditDialog = true },
        onCreateMedicalCase = if (Roles.isStaff(clinicalRole)) { { navController.navigate(CaseRoutes.selectCaseType(petId)) } } else null,
        onFollowUpClick = {
            followUpSuccess = false
            showFollowUpDialog = true
        }
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PetDetailsContent(
    pet: Pet?,
    owner: Profile?,
    cases: List<Case>,
    isLoading: Boolean,
    errorMessage: String,
    onBackClick: () -> Unit,
    onCaseClick: (Case) -> Unit,
    onEditClick: () -> Unit,
    onFollowUpClick: () -> Unit,
    onCreateMedicalCase: (() -> Unit)? = null
) {
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(pet?.name ?: "Patient Details") },
                navigationIcon = {
                    IconButton(onClick = onBackClick) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = "Back"
                        )
                    }
                },
                actions = {
                    if (pet != null) {
                        IconButton(onClick = onFollowUpClick) {
                            Icon(
                                imageVector = Icons.Default.EventRepeat,
                                contentDescription = "Schedule Follow-Up"
                            )
                        }
                        IconButton(onClick = onEditClick) {
                            Icon(
                                imageVector = Icons.Default.Edit,
                                contentDescription = "Edit Patient"
                            )
                        }
                    }
                }
            )
        }
    ) { innerPadding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
        ) {
            when {
                isLoading -> {
                    CircularProgressIndicator(modifier = Modifier.align(Alignment.Center))
                }
                errorMessage.isNotBlank() -> {
                    Text(
                        text = errorMessage,
                        color = MaterialTheme.colorScheme.error,
                        modifier = Modifier
                            .align(Alignment.Center)
                            .padding(24.dp)
                    )
                }
                pet != null -> {
                    PetDetailsBody(
                        pet = pet,
                        owner = owner,
                        cases = cases,
                        onCaseClick = onCaseClick,
                        onCreateMedicalCase = onCreateMedicalCase
                    )
                }
            }
        }
    }
}

@Composable
private fun PetDetailsBody(
    pet: Pet,
    owner: Profile?,
    cases: List<Case>,
    onCaseClick: (Case) -> Unit,
    onCreateMedicalCase: (() -> Unit)?
) {
    var prescriptionCases by remember(pet.id) { mutableStateOf<Set<String>>(emptySet()) }
    var loadingPrescriptions by remember(pet.id) { mutableStateOf(true) }
    var prescriptionError by remember(pet.id) { mutableStateOf("") }
    LaunchedEffect(cases) {
        loadingPrescriptions = true
        prescriptionError = ""
        try {
            prescriptionCases = GetMedicationData.activePrescriptionCaseIds(cases.mapNotNull { it.id }, clinicDate())
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (_: Exception) {
            prescriptionError = "Unable to check ongoing prescriptions."
        } finally {
            loadingPrescriptions = false
        }
    }
    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        // Species icon + name header
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = if (pet.species.uppercase() == "DOG") "🐶" else "🐱",
                style = MaterialTheme.typography.displaySmall
            )
            Spacer(modifier = Modifier.width(12.dp))
            Column {
                Text(
                    text = pet.name,
                    style = MaterialTheme.typography.headlineSmall
                )
                Text(
                    text = "${pet.species.lowercase().replaceFirstChar { it.uppercase() }}" +
                            (pet.breed?.let { " · $it" } ?: ""),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }

        HorizontalDivider()
        DetailSection(title = "Medical Records") {
            val activeCases = cases.filter { it.id != null && it.isActiveMedicalCase() }
            onCreateMedicalCase?.let { action ->
                if (activeCases.isEmpty()) {
                    Button(onClick = action, modifier = Modifier.fillMaxWidth()) { Text("Create Medical Case") }
                } else {
                    if (activeCases.size > 1) {
                        Text("Multiple active cases are on record. Review the cases below.",
                            color = MaterialTheme.colorScheme.error)
                    }
                    activeCases.forEach { record ->
                        Text("${record.case_type} · ${record.medicalCaseStatusLabel()}")
                        Button(onClick = { onCaseClick(record) }, modifier = Modifier.fillMaxWidth()) {
                            Text("View Active Medical Case")
                        }
                    }
                }
            }

            Text("Current Treatment", style = MaterialTheme.typography.titleMedium)
            val currentCases = cases.filter { record ->
                record.id != null && record.current_status != "CANCELLED" &&
                    (record.id in prescriptionCases || record.isActiveMedicalCase())
            }
            if (currentCases.isEmpty()) {
                ListStatus(loadingPrescriptions, prescriptionError, true, "No current treatment recorded.")
            } else {
                var shortcutCount by remember { mutableIntStateOf(3) }
                currentCases.take(shortcutCount).forEach { record ->
                    CaseHistoryItem(record, record.id in prescriptionCases) { onCaseClick(record) }
                }
                if (shortcutCount < currentCases.size) {
                    TextButton(onClick = { shortcutCount += 3 }) { Text("More current cases") }
                }
                if (prescriptionError.isNotEmpty()) ListStatus(false, prescriptionError, false, "")
            }

            Spacer(Modifier.height(8.dp))
            Text("Record History", style = MaterialTheme.typography.titleMedium)
            var query by rememberSaveable { mutableStateOf("") }
            var type by rememberSaveable { mutableStateOf("All types") }
            ListSearch(query, { query = it }, "Search medical records")
            ListFilters(listOf("All types") + cases.map { it.case_type }.distinct(), type) { type = it }
            val records = cases.filter {
                it.id != null && (type == "All types" || it.case_type == type) &&
                    matchesSearch(query, it.case_type, it.current_status, it.diagnosis, it.discharge_summary,
                        it.admission_date, it.created_at)
            }
            var visible by remember(query, type) { mutableIntStateOf(10) }
            ListStatus(false, "", records.isEmpty(),
                if (cases.isEmpty()) "No medical records yet." else "No medical records match these filters.")
            records.take(visible).forEach { record ->
                CaseHistoryItem(record, record.id in prescriptionCases) { onCaseClick(record) }
            }
            if (visible < records.size) TextButton(onClick = { visible += 10 }) { Text("Load more") }
        }
        pet.id?.let { PatientModelPreview(it) }

        HorizontalDivider()

        DetailSection(title = "Pet Profile") {
            DetailRow("Sex", pet.sex.lowercase().replaceFirstChar { it.uppercase() })
            DetailRow("Birth Date", pet.birth_date ?: "Not recorded")
            DetailRow("Weight", pet.weight?.let { "$it kg" } ?: "Not recorded")
            DetailRow("Status", if (pet.is_active) "Active" else "Inactive")
        }

        HorizontalDivider()

        DetailSection(title = "Medical Information") {
            DetailRow(
                "Known Allergies",
                pet.known_allergies?.takeIf { it.isNotBlank() } ?: "None recorded"
            )
            DetailRow(
                "Pre-existing Conditions",
                pet.pre_existing_conditions?.takeIf { it.isNotBlank() } ?: "None recorded"
            )
        }

        HorizontalDivider()

        DetailSection(title = "Owner") {
            if (owner != null) {
                DetailRow("Name", owner.full_name)
                DetailRow("Email", owner.email)
            } else {
                Text(
                    text = "Owner info unavailable.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }

        HorizontalDivider()

        Spacer(modifier = Modifier.height(24.dp))
    }
}

@Composable
private fun CaseHistoryItem(case: Case, activePrescription: Boolean, onClick: () -> Unit) {
    val status = when (case.current_status) {
        "DISCHARGED" -> if (case.actual_discharge_date.isNullOrBlank()) "Ready for pickup" else "Discharged"
        else -> CaseStages.displayName(case.current_status)
    }
    RecordLinkCard(
        title = case.case_type.replace('_', ' ').lowercase().replaceFirstChar { it.titlecase() },
        subtitle = case.admission_date ?: case.created_at?.take(10) ?: "Date not recorded",
        status = if (activePrescription) "$status | Ongoing prescription" else status,
        summary = listOf(case.diagnosis, case.discharge_summary, case.notes).firstOrNull { !it.isNullOrBlank() },
        onClick = onClick
    )
}

@Composable
private fun DetailSection(
    title: String,
    content: @Composable ColumnScope.() -> Unit
) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        SectionHeading(title)
        content()
    }
}

@Composable
private fun DetailRow(label: String, value: String) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.Top
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.weight(0.4f)
        )
        Text(
            text = value,
            style = MaterialTheme.typography.bodyMedium,
            modifier = Modifier.weight(0.6f)
        )
    }
}

// ─── Edit Pet Dialog for Staff ─────────────────────────────────────────────────

@Composable
fun EditPetDialog(
    pet: Pet,
    onDismiss: () -> Unit,
    onSave: (Pet) -> Unit,
    writeError: String = "",
    isSaving: Boolean
) {
    var name by remember { mutableStateOf(pet.name) }
    var nickname by remember { mutableStateOf(pet.nickname ?: "") }
    var species by remember { mutableStateOf(pet.species) }
    var breed by remember { mutableStateOf(pet.breed ?: "") }
    var sex by remember { mutableStateOf(pet.sex) }
    var birthDate by remember { mutableStateOf(pet.birth_date ?: "") }
    var weightText by remember { mutableStateOf(pet.weight?.toString() ?: "") }
    var knownAllergies by remember { mutableStateOf(pet.known_allergies ?: "") }
    var preExistingConditions by remember { mutableStateOf(pet.pre_existing_conditions ?: "") }
    var photoUrl by remember { mutableStateOf(pet.photo_url ?: "") }
    var isActive by remember { mutableStateOf(pet.is_active) }
    var validationError by remember { mutableStateOf("") }

    AlertDialog(
        onDismissRequest = { if (!isSaving) onDismiss() },
        properties = submissionDialogProperties(isSaving),
        title = { Text("Edit Patient Information") },
        text = {
            Column(
                modifier = Modifier.fillMaxWidth().verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                if (validationError.isNotBlank() || writeError.isNotBlank()) {
                    Text(validationError.ifBlank { writeError }, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                }

                // Pet Name
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it; validationError = "" },
                    label = { Text("Pet Name *") },
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true
                )

                // Nickname
                OutlinedTextField(
                    value = nickname,
                    onValueChange = { nickname = it },
                    label = { Text("Nickname") },
                    placeholder = { Text("e.g. Coco") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )

                // Species
                Text("Species", style = MaterialTheme.typography.labelMedium)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(
                        selected = species == "DOG",
                        onClick = { species = "DOG" },
                        label = { Text("Dog 🐶") }
                    )
                    FilterChip(
                        selected = species == "CAT",
                        onClick = { species = "CAT" },
                        label = { Text("Cat 🐱") }
                    )
                }

                // Sex
                Text("Sex", style = MaterialTheme.typography.labelMedium)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(
                        selected = sex == "MALE",
                        onClick = { sex = "MALE" },
                        label = { Text("Male") }
                    )
                    FilterChip(
                        selected = sex == "FEMALE",
                        onClick = { sex = "FEMALE" },
                        label = { Text("Female") }
                    )
                    FilterChip(
                        selected = sex == "UNKNOWN",
                        onClick = { sex = "UNKNOWN" },
                        label = { Text("Unknown") }
                    )
                }

                // Breed
                BreedField(species, breed, { breed = it }, enabled = !isSaving)

                // Birth Date
                DatePickerField(birthDate, "Birthdate", onValueChange = { birthDate = it },
                    allowPastDates = true, allowFutureDates = false, enabled = !isSaving)

                // Weight
                OutlinedTextField(
                    value = weightText,
                    onValueChange = { weightText = it },
                    label = { Text("Weight (kg)") },
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal)
                )

                // Photo URL
                OutlinedTextField(
                    value = photoUrl,
                    onValueChange = { photoUrl = it },
                    label = { Text("Photo URL / Emoji") },
                    placeholder = { Text("e.g. 🐶 or https://...") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )

                // Known Allergies (editable by staff)
                OutlinedTextField(
                    value = knownAllergies,
                    onValueChange = { knownAllergies = it },
                    label = { Text("Known Allergies") },
                    modifier = Modifier.fillMaxWidth(),
                    minLines = 2,
                    maxLines = 4
                )

                // Pre-existing Conditions (editable by staff)
                OutlinedTextField(
                    value = preExistingConditions,
                    onValueChange = { preExistingConditions = it },
                    label = { Text("Pre-existing Conditions") },
                    modifier = Modifier.fillMaxWidth(),
                    minLines = 2,
                    maxLines = 4
                )

                // Active status
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.End
                ) {
                    androidx.compose.material3.Switch(
                        checked = isActive,
                        onCheckedChange = { isActive = it }
                    )
                    Text("Active Patient", style = MaterialTheme.typography.bodyMedium)
                }
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    if (name.isBlank()) {
                        validationError = "Pet name cannot be empty."
                        return@Button
                    }
                    if (!validOptionalWeight(weightText) || !validOptionalBirthDate(birthDate)) {
                        validationError = "Enter a valid birthdate and a weight greater than zero."
                        return@Button
                    }
                    validationError = ""
                    val parsedWeight = weightText.toDoubleOrNull()
                    val updatedPet = pet.copy(
                        name = name.trim(),
                        nickname = nickname.trim().takeIf { it.isNotBlank() },
                        species = species,
                        breed = breed.trim().takeIf { it.isNotBlank() },
                        sex = sex,
                        birth_date = birthDate.trim().takeIf { it.isNotBlank() },
                        weight = parsedWeight,
                        known_allergies = knownAllergies.trim().takeIf { it.isNotBlank() },
                        pre_existing_conditions = preExistingConditions.trim().takeIf { it.isNotBlank() },
                        photo_url = photoUrl.trim().takeIf { it.isNotBlank() },
                        is_active = isActive
                    )
                    onSave(updatedPet)
                },
                enabled = !isSaving
            ) {
                if (isSaving) {
                    CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp, color = MaterialTheme.colorScheme.onPrimary)
                } else {
                    Text("Save")
                }
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss, enabled = !isSaving) {
                Text("Cancel")
            }
        }
    )
}

// ─── Schedule Follow-Up Dialog for Staff ───────────────────────────────────────

@Composable
fun ScheduleFollowUpDialog(
    petName: String,
    isScheduling: Boolean,
    writeError: String = "",
    onDismiss: () -> Unit,
    onSchedule: (date: String, time: String, reason: String) -> Unit
) {
    var date by remember { mutableStateOf("") }
    var time by remember { mutableStateOf("") }
    var reason by remember { mutableStateOf("") }
    var validationError by remember { mutableStateOf("") }

    AlertDialog(
        onDismissRequest = { if (!isScheduling) onDismiss() },
        properties = submissionDialogProperties(isScheduling),
        title = { Text("Schedule Follow-Up") },
        text = {
            Column(
                modifier = Modifier.fillMaxWidth().verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Text(
                    text = "Follow-up checkup for $petName. This is a consultation " +
                            "only — it does not create a treatment timeline.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )

                if (validationError.isNotBlank() || writeError.isNotBlank()) {
                    Text(validationError.ifBlank { writeError }, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                }

                DatePickerField(
                    value = date,
                    label = "Follow-up Date",
                    onValueChange = { date = it; validationError = "" }
                )

                TimePickerField(
                    value = time,
                    label = "Follow-up Time",
                    onValueChange = { time = it; validationError = "" }
                )

                OutlinedTextField(
                    value = reason,
                    onValueChange = { reason = it },
                    label = { Text("Reason (optional)") },
                    modifier = Modifier.fillMaxWidth(),
                    minLines = 2,
                    maxLines = 4
                )
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    when {
                        date.isBlank() -> validationError = "Please pick a date."
                        time.isBlank() -> validationError = "Please pick a time."
                        else -> onSchedule(date, time, reason)
                    }
                },
                enabled = !isScheduling
            ) {
                if (isScheduling) {
                    CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp, color = MaterialTheme.colorScheme.onPrimary)
                } else {
                    Text("Schedule")
                }
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss, enabled = !isScheduling) {
                Text("Cancel")
            }
        }
    )
}
