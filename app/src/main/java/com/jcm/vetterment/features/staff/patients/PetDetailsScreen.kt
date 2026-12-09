package com.jcm.vetterment.features.staff.patients

import com.jcm.vetterment.features.staff.cases.PatientModelPreview
import com.jcm.vetterment.supabase.isActiveMedicalCase
import com.jcm.vetterment.supabase.canBeChangedBy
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
import com.jcm.vetterment.supabase.DAILY_LIMIT_FULL_MESSAGE
import com.jcm.vetterment.supabase.DailyLimitReachedException
import com.jcm.vetterment.supabase.GetAppointmentData
import com.jcm.vetterment.supabase.GetCaseData
import com.jcm.vetterment.supabase.GetPetData
import com.jcm.vetterment.supabase.GetPrescriptionData
import com.jcm.vetterment.supabase.PrescriptionSchedule
import com.jcm.vetterment.features.data_models.Prescription
import com.jcm.vetterment.supabase.clinicDate
import com.jcm.vetterment.supabase.GetProfileData
import kotlinx.coroutines.launch
import androidx.compose.material.icons.filled.Edit
import com.jcm.vetterment.features.data_models.Vaccination
import com.jcm.vetterment.supabase.GetVaccinationData
import com.jcm.vetterment.supabase.VaccineSchedule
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
    val scope = rememberCoroutineScope()
    val context = androidx.compose.ui.platform.LocalContext.current
    var editWriteError by remember { mutableStateOf("") }
    var followUpError by remember { mutableStateOf("") }
    var vaccinations by remember { mutableStateOf<List<Vaccination>>(emptyList()) }
    var vaccinationVetNames by remember { mutableStateOf<Map<String, String>>(emptyMap()) }
    var loadingVaccinations by remember { mutableStateOf(true) }
    var vaccinationError by remember { mutableStateOf("") }
    var showVaccinationDialog by remember { mutableStateOf(false) }
    var editingVaccination by remember { mutableStateOf<Vaccination?>(null) }
    var isSavingVaccination by remember { mutableStateOf(false) }
    var vaccinationWriteError by remember { mutableStateOf("") }
    var prescriptions by remember { mutableStateOf<List<Prescription>>(emptyList()) }
    var prescriptionVetNames by remember { mutableStateOf<Map<String, String>>(emptyMap()) }
    var loadingPrescriptions by remember { mutableStateOf(true) }
    var prescriptionError by remember { mutableStateOf("") }
    var showPrescribeDialog by remember { mutableStateOf(false) }
    var editingPrescription by remember { mutableStateOf<Prescription?>(null) }
    var prescriptionToStop by remember { mutableStateOf<Prescription?>(null) }
    var isSavingPrescription by remember { mutableStateOf(false) }
    var prescriptionWriteError by remember { mutableStateOf("") }
    var showVisitDialog by remember { mutableStateOf(false) }
    var isSavingVisit by remember { mutableStateOf(false) }
    var visitWriteError by remember { mutableStateOf("") }
    var currentProfile by remember { mutableStateOf<Profile?>(null) }
    var caseVetNames by remember { mutableStateOf<Map<String, String>>(emptyMap()) }
    BackHandler(enabled = isSaving || isSchedulingFollowUp || isSavingVaccination || isSavingPrescription || isSavingVisit) {}

    LaunchedEffect(petId) {
        isLoading = true
        errorMessage = ""
        try {
            currentProfile = GetProfileData.getCurrentProfile()
            clinicalRole = currentProfile?.role ?: GetProfileData.getCurrentRole()
            val fetchedPet = GetPetData.getPetById(petId, includeInactive = true)
            if (fetchedPet == null) {
                errorMessage = "Patient not found."
            } else {
                pet = fetchedPet
                owner = GetProfileData.getProfileById(fetchedPet.owner_id)
                cases = GetCaseData.getCasesForPet(petId, reportFailure = true)
                caseVetNames = loadVetNames(cases.mapNotNull { it.assigned_vet_id })
            }
        } catch (e: Exception) {
            e.printStackTrace()
            errorMessage = "Unable to load patient details."
        } finally {
            isLoading = false
        }
    }

    // Vaccinations load separately so a failure here doesn't hide the rest of the profile.
    LaunchedEffect(petId) {
        loadingVaccinations = true
        vaccinationError = ""
        try {
            vaccinations = GetVaccinationData.getVaccinationsForPet(petId, reportFailure = true)
            vaccinationVetNames = loadVetNames(vaccinations.mapNotNull { it.administered_by })
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (_: Exception) {
            vaccinationError = "Unable to load vaccinations."
        } finally {
            loadingVaccinations = false
        }
    }

    // Prescriptions load separately so a failure here doesn't hide the rest of the profile.
    LaunchedEffect(petId) {
        loadingPrescriptions = true
        prescriptionError = ""
        try {
            prescriptions = GetPrescriptionData.getPrescriptionsForPet(petId, reportFailure = true)
            prescriptionVetNames = loadVetNames(prescriptions.mapNotNull { it.prescribed_by })
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (_: Exception) {
            prescriptionError = "Unable to load prescriptions."
        } finally {
            loadingPrescriptions = false
        }
    }

    // Record a visit — vet and head vet only. Saved as a completed case with
    // no timeline, so it never counts as active care or blocks a new case.
    if (showVisitDialog && pet != null) {
        RecordVisitDialog(
            petName = pet!!.name,
            isSaving = isSavingVisit,
            writeError = visitWriteError,
            onDismiss = {
                if (!isSavingVisit) {
                    showVisitDialog = false
                    visitWriteError = ""
                }
            },
            onSave = { details ->
                if (isSavingVisit) return@RecordVisitDialog
                isSavingVisit = true
                visitWriteError = ""
                scope.launch {
                    try {
                        val saved = saveVisit(petId, details)
                        cases = listOf(saved) + cases.filter { it.id != saved.id }
                        showVisitDialog = false
                        // The server copies the latest weighed visit to the pet's weight.
                        if (details.weightKg != null) {
                            GetPetData.getPetById(petId, includeInactive = true)?.let { pet = it }
                        }
                    } catch (e: kotlinx.coroutines.CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        visitWriteError = e.message ?: VISIT_SAVE_ERROR
                    } finally {
                        isSavingVisit = false
                    }
                }
            }
        )
    }

    // Prescribe / edit a medicine — vet and head vet only
    if (showPrescribeDialog && pet != null) {
        PrescribeMedicineDialog(
            petId = petId,
            petName = pet!!.name,
            // Link the prescription to the active medical case when there is exactly one.
            caseId = cases.filter { it.id != null && it.isActiveMedicalCase() }.singleOrNull()?.id,
            existing = editingPrescription,
            isSaving = isSavingPrescription,
            writeError = prescriptionWriteError,
            onDismiss = {
                if (!isSavingPrescription) {
                    showPrescribeDialog = false
                    editingPrescription = null
                    prescriptionWriteError = ""
                }
            },
            onSave = { prescription ->
                if (isSavingPrescription) return@PrescribeMedicineDialog
                isSavingPrescription = true
                prescriptionWriteError = ""
                scope.launch {
                    try {
                        val saved = savePrescription(prescription)
                        prescriptions = listOf(saved) + prescriptions.filter { it.id != saved.id }
                        prescriptionVetNames = loadVetNames(prescriptions.mapNotNull { it.prescribed_by })
                        showPrescribeDialog = false
                        editingPrescription = null
                    } catch (e: kotlinx.coroutines.CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        prescriptionWriteError = e.message ?: PRESCRIPTION_SAVE_ERROR
                    } finally {
                        isSavingPrescription = false
                    }
                }
            }
        )
    }

    prescriptionToStop?.let { toStop ->
        StopPrescriptionDialog(
            prescription = toStop,
            isStopping = isSavingPrescription,
            error = prescriptionWriteError,
            onDismiss = { if (!isSavingPrescription) { prescriptionToStop = null; prescriptionWriteError = "" } },
            onConfirm = {
                if (isSavingPrescription) return@StopPrescriptionDialog
                isSavingPrescription = true
                prescriptionWriteError = ""
                scope.launch {
                    try {
                        val stopped = toStop.id?.let { stopPrescription(it) }
                        if (stopped != null) {
                            prescriptions = prescriptions.map { if (it.id == stopped.id) stopped else it }
                            prescriptionToStop = null
                        } else {
                            prescriptionWriteError = PRESCRIPTION_SAVE_ERROR
                        }
                    } catch (e: kotlinx.coroutines.CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        prescriptionWriteError = e.message ?: PRESCRIPTION_SAVE_ERROR
                    } finally {
                        isSavingPrescription = false
                    }
                }
            }
        )
    }

    // Record / edit a vaccination — vet and head vet only
    if (showVaccinationDialog && pet != null) {
        RecordVaccinationDialog(
            pet = pet!!,
            history = vaccinations,
            existing = editingVaccination,
            isSaving = isSavingVaccination,
            writeError = vaccinationWriteError,
            onDismiss = {
                if (!isSavingVaccination) {
                    showVaccinationDialog = false
                    editingVaccination = null
                    vaccinationWriteError = ""
                }
            },
            onSave = { dose ->
                if (isSavingVaccination) return@RecordVaccinationDialog
                isSavingVaccination = true
                vaccinationWriteError = ""
                scope.launch {
                    try {
                        val saved = if (dose.id == null) GetVaccinationData.addVaccination(dose)
                        else GetVaccinationData.updateVaccination(dose)
                        if (saved != null) {
                            vaccinations = listOf(saved) + vaccinations.filter { it.id != saved.id }
                            vaccinationVetNames = loadVetNames(vaccinations.mapNotNull { it.administered_by })
                            showVaccinationDialog = false
                            editingVaccination = null
                        } else {
                            vaccinationWriteError = "Unable to confirm the vaccination was saved. Check the list before retrying."
                        }
                    } finally {
                        isSavingVaccination = false
                    }
                }
            }
        )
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
                            // Close the dialog so it can't be submitted again.
                            showFollowUpDialog = false
                            android.widget.Toast.makeText(
                                context,
                                "Follow-up booked for ${DisplayFormat.date(date)} at ${DisplayFormat.time(time)}",
                                android.widget.Toast.LENGTH_LONG
                            ).show()
                        } else {
                            followUpError = "Unable to confirm the follow-up. Check appointments before retrying."
                        }
                    } catch (_: DailyLimitReachedException) {
                        followUpError = DAILY_LIMIT_FULL_MESSAGE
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

    // Case lock: an active case claimed by another vet (head vet is never locked out).
    val lockingCase = cases.firstOrNull {
        it.id != null && it.isActiveMedicalCase() && it.assigned_vet_id != null && !it.canBeChangedBy(currentProfile)
    }

    /** The claimed case that blocks writing [prescription] (null = allowed). Mirrors guard_prescription_case_lock. */
    fun prescriptionLockedBy(prescription: Prescription?): Case? {
        val linked = prescription?.case_id?.let { id -> cases.firstOrNull { it.id == id } }
        return if (linked != null) linked.takeIf { it.assigned_vet_id != null && !it.canBeChangedBy(currentProfile) }
        else lockingCase
    }

    fun showLockedToast(locked: Case) {
        val claimant = locked.assigned_vet_id?.let { caseVetNames[it] }?.let { "Dr. $it" } ?: "the vet who claimed the case"
        android.widget.Toast.makeText(
            context,
            "Only $claimant or the head veterinarian can change prescriptions for this case.",
            android.widget.Toast.LENGTH_LONG
        ).show()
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
            followUpError = ""
            showFollowUpDialog = true
        },
        vaccinations = vaccinations,
        vaccinationVetNames = vaccinationVetNames,
        loadingVaccinations = loadingVaccinations,
        vaccinationError = vaccinationError,
        onRecordVaccination = if (Roles.isVetLevel(clinicalRole)) { { editing ->
            editingVaccination = editing
            vaccinationWriteError = ""
            showVaccinationDialog = true
        } } else null,
        prescriptions = prescriptions,
        prescriptionVetNames = prescriptionVetNames,
        loadingPrescriptions = loadingPrescriptions,
        prescriptionError = prescriptionError,
        // Case lock: while an active case is claimed by another vet, only that vet
        // or the head vet prescribes for this patient (same rule as the case screen).
        prescriptionLockNote = lockingCase?.let { locked ->
            val claimant = locked.assigned_vet_id?.let { caseVetNames[it] }?.let { "Dr. $it" } ?: "another veterinarian"
            "This patient's active ${DisplayFormat.label(locked.case_type).lowercase()} case is claimed by " +
                "$claimant. Only $claimant or the head veterinarian can prescribe for it."
        }?.takeIf { Roles.isVetLevel(clinicalRole) },
        onPrescribe = if (Roles.isVetLevel(clinicalRole)) { { editing ->
            prescriptionLockedBy(editing)?.let { showLockedToast(it) } ?: run {
                editingPrescription = editing
                prescriptionWriteError = ""
                showPrescribeDialog = true
            }
        } } else null,
        onStopPrescription = if (Roles.isVetLevel(clinicalRole)) { { toStop ->
            prescriptionLockedBy(toStop)?.let { showLockedToast(it) } ?: run {
                prescriptionWriteError = ""
                prescriptionToStop = toStop
            }
        } } else null,
        onRecordVisit = if (Roles.isVetLevel(clinicalRole)) { {
            visitWriteError = ""
            showVisitDialog = true
        } } else null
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
    onCreateMedicalCase: (() -> Unit)? = null,
    vaccinations: List<Vaccination> = emptyList(),
    vaccinationVetNames: Map<String, String> = emptyMap(),
    loadingVaccinations: Boolean = false,
    vaccinationError: String = "",
    onRecordVaccination: ((Vaccination?) -> Unit)? = null,
    prescriptions: List<Prescription> = emptyList(),
    prescriptionVetNames: Map<String, String> = emptyMap(),
    loadingPrescriptions: Boolean = false,
    prescriptionError: String = "",
    onPrescribe: ((Prescription?) -> Unit)? = null,
    onStopPrescription: ((Prescription) -> Unit)? = null,
    onRecordVisit: (() -> Unit)? = null,
    prescriptionLockNote: String? = null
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
                        onCreateMedicalCase = onCreateMedicalCase,
                        vaccinations = vaccinations,
                        vaccinationVetNames = vaccinationVetNames,
                        loadingVaccinations = loadingVaccinations,
                        vaccinationError = vaccinationError,
                        onRecordVaccination = onRecordVaccination,
                        prescriptions = prescriptions,
                        prescriptionVetNames = prescriptionVetNames,
                        loadingPrescriptions = loadingPrescriptions,
                        prescriptionError = prescriptionError,
                        onPrescribe = onPrescribe,
                        onStopPrescription = onStopPrescription,
                        onRecordVisit = onRecordVisit,
                        onFollowUpClick = onFollowUpClick,
                        prescriptionLockNote = prescriptionLockNote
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
    onCreateMedicalCase: (() -> Unit)?,
    vaccinations: List<Vaccination>,
    vaccinationVetNames: Map<String, String>,
    loadingVaccinations: Boolean,
    vaccinationError: String,
    onRecordVaccination: ((Vaccination?) -> Unit)?,
    prescriptions: List<Prescription>,
    prescriptionVetNames: Map<String, String>,
    loadingPrescriptions: Boolean,
    prescriptionError: String,
    onPrescribe: ((Prescription?) -> Unit)?,
    onStopPrescription: ((Prescription) -> Unit)?,
    onRecordVisit: (() -> Unit)?,
    onFollowUpClick: (() -> Unit)? = null,
    prescriptionLockNote: String? = null
) {
    // Cases with a medicine being given today (shown as "Ongoing prescription").
    val prescriptionCases = remember(prescriptions) {
        val today = java.time.LocalDate.parse(clinicDate())
        prescriptions.filter { PrescriptionSchedule.isActiveOn(it, today) }.mapNotNullTo(mutableSetOf()) { it.case_id }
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

        // Allergies matter before any treatment, so surface them at the top.
        pet.known_allergies?.takeIf { it.isNotBlank() }?.let { allergies ->
            Surface(
                color = MaterialTheme.colorScheme.errorContainer,
                shape = MaterialTheme.shapes.small,
                modifier = Modifier.fillMaxWidth()
            ) {
                Text(
                    "Allergies: $allergies",
                    modifier = Modifier.padding(12.dp),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onErrorContainer
                )
            }
        }

        HorizontalDivider()
        DetailSection(title = "Medical Records") {
            // Any visit (e.g. a consultation) is recorded as a completed case with no timeline.
            onRecordVisit?.let { action ->
                OutlinedButton(onClick = action, modifier = Modifier.fillMaxWidth()) { Text("Record Visit") }
                // Same action as the top-bar icon, shown as a labelled button for vets.
                onFollowUpClick?.let { followUp ->
                    OutlinedButton(onClick = followUp, modifier = Modifier.fillMaxWidth()) { Text("Schedule Follow-Up") }
                }
            }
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
                        Text("${DisplayFormat.label(record.case_type)} · ${record.medicalCaseStatusLabel()}")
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
                        it.chief_complaint, it.exam_findings, it.treatment_plan,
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

        DetailSection(title = "Prescriptions") {
            if (prescriptionLockNote != null) {
                Text(
                    prescriptionLockNote,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            } else onPrescribe?.let { prescribe ->
                Button(onClick = { prescribe(null) }, modifier = Modifier.fillMaxWidth()) { Text("Prescribe Medicine") }
            }
            if (loadingPrescriptions || prescriptionError.isNotEmpty()) {
                ListStatus(loadingPrescriptions, prescriptionError, false, "")
            } else {
                PrescriptionList(
                    prescriptions = prescriptions,
                    vetNames = prescriptionVetNames,
                    emptyText = if (prescriptions.isEmpty()) "No prescriptions yet." else "No current prescriptions.",
                    onEditClick = onPrescribe?.let { edit -> { p: Prescription -> edit(p) } },
                    onStopClick = onStopPrescription
                )
            }
        }

        HorizontalDivider()

        DetailSection(title = "Vaccinations") {
            onRecordVaccination?.let { record ->
                Button(onClick = { record(null) }, modifier = Modifier.fillMaxWidth()) { Text("Record Vaccination") }
            }
            val latest = VaccineSchedule.latestPerVaccine(vaccinations)
            ListStatus(loadingVaccinations, vaccinationError, latest.isEmpty(), "No vaccination records yet.")
            if (!loadingVaccinations && vaccinationError.isEmpty()) {
                latest.forEach { dose ->
                    VaccineSummaryCard(
                        latestDose = dose,
                        vetName = dose.administered_by?.let { vaccinationVetNames[it] }
                    )
                }
                if (vaccinations.isNotEmpty()) {
                    var showHistory by rememberSaveable { mutableStateOf(false) }
                    TextButton(onClick = { showHistory = !showHistory }) {
                        Text(if (showHistory) "Hide full history" else "View full history (${vaccinations.size})")
                    }
                    if (showHistory) {
                        VaccinationHistoryList(
                            history = vaccinations,
                            vetNames = vaccinationVetNames,
                            onEditClick = onRecordVaccination?.let { record -> { dose: Vaccination -> record(dose) } }
                        )
                    }
                }
            }
        }

        HorizontalDivider()

        DetailSection(title = "Pet Profile") {
            DetailRow("Sex", pet.sex.lowercase().replaceFirstChar { it.uppercase() })
            DetailRow("Birth Date", pet.birth_date?.let { DisplayFormat.date(it) } ?: "Not recorded")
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
        subtitle = (case.admission_date ?: case.created_at)?.let { DisplayFormat.date(it) } ?: "Date not recorded",
        status = listOfNotNull(status, caseVitalsSummary(case), "Ongoing prescription".takeIf { activePrescription })
            .joinToString(" | "),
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
                    Text("Active Patient", style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
                    androidx.compose.material3.Switch(
                        checked = isActive,
                        onCheckedChange = { isActive = it }
                    )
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

// ─── Functions ─────────────────────────────────────────────────────────────────

/** Vet names for the given profile ids (empty when profiles can't be read). */
internal suspend fun loadVetNames(vetIds: List<String>): Map<String, String> =
    try {
        GetProfileData.getProfilesByIds(vetIds.distinct())
            .mapValues { it.value.full_name }
    } catch (e: kotlinx.coroutines.CancellationException) {
        throw e
    } catch (_: Exception) {
        emptyMap()
    }

internal const val PRESCRIPTION_SAVE_ERROR =
    "Unable to confirm the prescription was saved. Check the list before retrying."

/** Adds or updates a prescription; throws with a user-facing message on failure. */
internal suspend fun savePrescription(prescription: Prescription): Prescription {
    val saved = try {
        if (prescription.id == null) GetPrescriptionData.addPrescription(prescription)
        else GetPrescriptionData.updatePrescription(prescription)
    } catch (e: GetPrescriptionData.NotSetUpException) {
        throw IllegalStateException(PRESCRIPTIONS_NOT_SET_UP)
    }
    return saved ?: throw IllegalStateException(PRESCRIPTION_SAVE_ERROR)
}

/** Stops a prescription; null if the update didn't land. */
internal suspend fun stopPrescription(prescriptionId: String): Prescription? =
    try {
        GetPrescriptionData.stopPrescription(prescriptionId)
    } catch (e: GetPrescriptionData.NotSetUpException) {
        throw IllegalStateException(PRESCRIPTIONS_NOT_SET_UP)
    }

internal const val PRESCRIPTIONS_NOT_SET_UP =
    "Prescriptions aren't set up on the server yet. Run the prescriptions SQL in Supabase first."

/** Confirms stopping a medicine early. */
@Composable
internal fun StopPrescriptionDialog(
    prescription: Prescription,
    isStopping: Boolean,
    error: String,
    onDismiss: () -> Unit,
    onConfirm: () -> Unit
) {
    AlertDialog(
        onDismissRequest = { if (!isStopping) onDismiss() },
        properties = submissionDialogProperties(isStopping),
        title = { Text("Stop ${prescription.medicine_name}?") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (error.isNotBlank()) Text(error, color = MaterialTheme.colorScheme.error)
                Text("The owner will no longer be reminded to give it. It stays in the pet's prescription history.")
            }
        },
        confirmButton = {
            TextButton(onClick = onConfirm, enabled = !isStopping) {
                if (isStopping) SubmissionProgress("Stopping...") else Text("Stop medicine", color = MaterialTheme.colorScheme.error)
            }
        },
        dismissButton = { TextButton(onClick = onDismiss, enabled = !isStopping) { Text("Cancel") } }
    )
}
