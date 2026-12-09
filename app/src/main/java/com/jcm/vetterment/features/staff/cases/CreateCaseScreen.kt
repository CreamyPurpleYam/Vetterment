package com.jcm.vetterment.features.staff.cases

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.saveable.rememberSaveable
import com.jcm.vetterment.features.components.ListSearch
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.navigation.NavController
import com.jcm.vetterment.features.data_models.PatientListItem
import com.jcm.vetterment.features.data_models.Case
import com.jcm.vetterment.navigation.CaseRoutes
import com.jcm.vetterment.supabase.GetCaseData
import com.jcm.vetterment.supabase.ActiveMedicalCaseException
import com.jcm.vetterment.supabase.medicalCaseStatusLabel
import com.jcm.vetterment.supabase.GetPetData
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

// ─── Step 1: Search for a pet ─────────────────────────────────────────────────

@Composable
fun SearchPetForCaseScreen(navController: NavController) {
    var searchText by remember { mutableStateOf("") }
    var patients by remember { mutableStateOf<List<PatientListItem>>(emptyList()) }
    var isLoading by remember { mutableStateOf(false) }
    var errorMessage by remember { mutableStateOf("") }

    SearchPetForCaseContent(
        searchText = searchText,
        patients = patients,
        isLoading = isLoading,
        errorMessage = errorMessage,
        onSearchChange = { searchText = it },
        onPatientClick = { patient ->
            navController.navigate(CaseRoutes.selectCaseType(patient.pet_id))
        },
        onBackClick = { navController.popBackStack() }
    )

    LaunchedEffect(searchText) {
        val normalized = searchText.trim()
        if (normalized.isBlank()) {
            patients = emptyList()
            isLoading = false
            return@LaunchedEffect
        }
        delay(300)
        isLoading = true
        errorMessage = ""
        try {
            patients = GetPetData.getPatientList(normalized)
        } catch (e: Exception) {
            e.printStackTrace()
            errorMessage = "Unable to search patients."
            patients = emptyList()
        } finally {
            isLoading = false
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SearchPetForCaseContent(
    searchText: String,
    patients: List<PatientListItem>,
    isLoading: Boolean,
    errorMessage: String,
    onSearchChange: (String) -> Unit,
    onPatientClick: (PatientListItem) -> Unit,
    onBackClick: () -> Unit
) {
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Select Patient") },
                navigationIcon = {
                    IconButton(onClick = onBackClick) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back")
                    }
                }
            )
        }
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .padding(horizontal = 16.dp, vertical = 8.dp)
        ) {
            ListSearch(searchText, onSearchChange, "Search patient or owner")
            Spacer(modifier = Modifier.height(12.dp))

            if (errorMessage.isNotBlank()) {
                Text(errorMessage, color = MaterialTheme.colorScheme.error)
                Spacer(modifier = Modifier.height(8.dp))
            }

            when {
                isLoading -> {
                    Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                        CircularProgressIndicator()
                    }
                }
                searchText.isBlank() -> {
                    Spacer(modifier = Modifier.height(32.dp))
                    Text(
                        text = "Search for the patient to create a case for.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.align(Alignment.CenterHorizontally)
                    )
                }
                patients.isEmpty() -> {
                    Text(
                        text = "No patients found for \"$searchText\".",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                else -> {
                    LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        items(patients) { patient ->
                            PatientPickerCard(
                                patient = patient,
                                onClick = { onPatientClick(patient) }
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun PatientPickerCard(patient: PatientListItem, onClick: () -> Unit) {
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .clickable { onClick() }
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = if (patient.species.uppercase() == "DOG") "🐶" else "🐱",
                style = MaterialTheme.typography.headlineMedium
            )
            Spacer(modifier = Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(patient.pet_name, style = MaterialTheme.typography.titleMedium)
                Text(
                    patient.breed ?: "No breed",
                    style = MaterialTheme.typography.bodySmall
                )
                Text(
                    "Owner: ${patient.owner_name}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}

// ─── Step 2: Select case type and create ─────────────────────────────────────

@Composable
fun SelectCaseTypeScreen(
    petId: String,
    navController: NavController
) {
    var selectedType by rememberSaveable { mutableStateOf("") }
    val requestId = rememberSaveable { java.util.UUID.randomUUID().toString() }
    var submittedType by rememberSaveable { mutableStateOf<String?>(null) }
    var showConfirm by rememberSaveable { mutableStateOf(false) }
    var isSubmitting by remember { mutableStateOf(false) }
    var errorMessage by remember { mutableStateOf("") }
    var activeCases by remember(petId) { mutableStateOf<List<Case>>(emptyList()) }
    // Consultation: vets record it straight away as a check-up visit (no timeline).
    var canRecordConsultation by remember { mutableStateOf(false) }
    var showVisitDialog by remember { mutableStateOf(false) }
    var isSavingVisit by remember { mutableStateOf(false) }
    var visitError by remember { mutableStateOf("") }
    var petName by remember { mutableStateOf("this patient") }
    val scope = rememberCoroutineScope()

    BackHandler(enabled = isSubmitting || isSavingVisit) {}
    SelectCaseTypeContent(
        selectedType = selectedType,
        isSubmitting = isSubmitting,
        errorMessage = errorMessage,
        onTypeSelect = { if (submittedType == null) selectedType = it },
        typeLocked = submittedType != null,
        onBackClick = { if (!isSubmitting) navController.popBackStack() },
        onCreateClick = {
            if (selectedType == CONSULTATION_TYPE) { visitError = ""; showVisitDialog = true }
            else if (!isSubmitting && activeCases.isEmpty() && selectedType.isNotBlank()) showConfirm = true
        },
        showConsultation = canRecordConsultation,
        activeCases = activeCases,
        onActiveCaseClick = { case -> case.id?.let { navController.navigate(CaseRoutes.caseDetails(it)) } }
    )

    LaunchedEffect(petId) {
        try {
            val profile = com.jcm.vetterment.supabase.GetProfileData.getCurrentProfile()
            canRecordConsultation = profile?.deactivated_at == null &&
                com.jcm.vetterment.features.data_models.Roles.isVetLevel(profile?.role)
            GetPetData.getPetById(petId, includeInactive = true)?.let { petName = it.name }
            activeCases = GetCaseData.getActiveCasesForPet(petId)
        } catch (e: Exception) {
            if (e is kotlinx.coroutines.CancellationException) throw e
            e.printStackTrace()
        }
    }

    if (showVisitDialog) {
        com.jcm.vetterment.features.staff.patients.RecordVisitDialog(
            petName = petName,
            isSaving = isSavingVisit,
            writeError = visitError,
            onDismiss = { if (!isSavingVisit) showVisitDialog = false },
            onSave = { details ->
                if (isSavingVisit) return@RecordVisitDialog
                isSavingVisit = true
                visitError = ""
                scope.launch {
                    try {
                        val saved = com.jcm.vetterment.features.staff.patients.saveVisit(petId, details)
                        showVisitDialog = false
                        saved.id?.let { id ->
                            navController.navigate(CaseRoutes.caseDetails(id)) {
                                val fromSearch = navController.previousBackStackEntry?.destination?.route == CaseRoutes.SearchPetForCase
                                popUpTo(if (fromSearch) CaseRoutes.SearchPetForCase else CaseRoutes.SelectCaseType) { inclusive = true }
                            }
                        }
                    } catch (e: kotlinx.coroutines.CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        visitError = e.message ?: com.jcm.vetterment.features.staff.patients.VISIT_SAVE_ERROR
                    } finally {
                        isSavingVisit = false
                    }
                }
            }
        )
    }

    if (showConfirm) {
        AlertDialog(
            onDismissRequest = { showConfirm = false },
            title = { Text("Create medical case?") },
            text = { Text("Start a " + selectedType.lowercase() + " record for this walk-in visit. Use the appointment screen for a booked visit.") },
            confirmButton = {
                TextButton(onClick = {
                    if (!isSubmitting) {
                        submittedType = selectedType
                        showConfirm = false
                        errorMessage = ""
                        isSubmitting = true
                    }
                }) { Text("Create medical case") }
            },
            dismissButton = { TextButton(onClick = { showConfirm = false }) { Text("Cancel") } }
        )
    }

    LaunchedEffect(isSubmitting) {
        if (!isSubmitting) return@LaunchedEffect

        if (selectedType.isBlank()) {
            errorMessage = "Please select a case type."
            isSubmitting = false
            return@LaunchedEffect
        }

        try {
            val created = GetCaseData.createCase(
                petId = petId,
                caseType = submittedType ?: selectedType,
                requestId = requestId
            )
            if (created?.id != null) {
                navController.navigate(CaseRoutes.caseDetails(created.id)) {
                    val fromSearch = navController.previousBackStackEntry?.destination?.route == CaseRoutes.SearchPetForCase
                    popUpTo(if (fromSearch) CaseRoutes.SearchPetForCase else CaseRoutes.SelectCaseType) { inclusive = true }
                }
            } else {
                errorMessage = "Could not confirm creation. Retry here to check the same case."
            }
        } catch (e: ActiveMedicalCaseException) {
            activeCases = e.cases
            errorMessage = "This patient already has an active medical case. Open the patient profile to review it."
        } catch (e: Exception) {
            if (e is kotlinx.coroutines.CancellationException) throw e
            errorMessage = "Could not confirm creation. Retry here to check the same case."
        } finally {
            isSubmitting = false
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SelectCaseTypeContent(
    selectedType: String,
    isSubmitting: Boolean,
    errorMessage: String,
    onTypeSelect: (String) -> Unit,
    typeLocked: Boolean = false,
    onBackClick: () -> Unit,
    onCreateClick: () -> Unit,
    activeCases: List<Case> = emptyList(),
    onActiveCaseClick: (Case) -> Unit = {},
    showConsultation: Boolean = false
) {
    // Consultation first (vets only): a check-up recorded in Medical Records, no timeline.
    val caseTypes = (if (showConsultation) listOf(CONSULTATION_TYPE) else emptyList()) + CaseStages.CREATABLE_CASE_TYPES

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Create Medical Case") },
                navigationIcon = {
                    IconButton(onClick = onBackClick, enabled = !isSubmitting) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back")
                    }
                }
            )
        }
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            if (activeCases.isNotEmpty()) {
                Text("This patient already has an active medical case.", style = MaterialTheme.typography.titleMedium)
                activeCases.forEach { record ->
                    Text("${record.case_type} · ${record.medicalCaseStatusLabel()}")
                    Button(onClick = { onActiveCaseClick(record) }) { Text("View Active Medical Case") }
                }
                return@Column
            }
            Text(
                text = "Select the walk-in visit type",
                style = MaterialTheme.typography.titleMedium
            )

            Spacer(modifier = Modifier.height(4.dp))

            if (errorMessage.isNotBlank()) {
                Text(errorMessage, color = MaterialTheme.colorScheme.error)
            }

            caseTypes.forEach { type ->
                val isSelected = selectedType == type
                OutlinedCard(
                    onClick = { onTypeSelect(type) },
                    enabled = !isSubmitting && !typeLocked,
                    modifier = Modifier.fillMaxWidth(),
                    colors = CardDefaults.outlinedCardColors(
                        containerColor = if (isSelected)
                            MaterialTheme.colorScheme.primaryContainer
                        else
                            MaterialTheme.colorScheme.surface
                    ),
                    border = CardDefaults.outlinedCardBorder().copy(
                        brush = if (isSelected)
                            androidx.compose.ui.graphics.SolidColor(
                                MaterialTheme.colorScheme.primary
                            )
                        else
                            androidx.compose.ui.graphics.SolidColor(
                                MaterialTheme.colorScheme.outline
                            )
                    )
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(16.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Column {
                            Text(
                                text = type.lowercase()
                                    .replaceFirstChar { it.uppercase() },
                                style = MaterialTheme.typography.titleSmall,
                                color = if (isSelected)
                                    MaterialTheme.colorScheme.onPrimaryContainer
                                else
                                    MaterialTheme.colorScheme.onSurface
                            )
                            Text(
                                text = caseTypeDescription(type),
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        if (isSelected) {
                            RadioButton(selected = true, onClick = null)
                        }
                    }
                }
            }

            Spacer(modifier = Modifier.height(8.dp))

            Button(
                onClick = onCreateClick,
                modifier = Modifier.fillMaxWidth(),
                enabled = selectedType.isNotBlank() && !isSubmitting
            ) {
                if (isSubmitting) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(18.dp),
                        strokeWidth = 2.dp,
                        color = MaterialTheme.colorScheme.onPrimary
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text("Creating…")
                } else {
                    Text(when {
                        typeLocked -> "Retry case creation"
                        selectedType == CONSULTATION_TYPE -> "Record consultation"
                        else -> "Review and create"
                    })
                }
            }

            Spacer(modifier = Modifier.height(16.dp))
        }
    }
}

// ─── Functions ──────────────────────────────────────────────────────────────────

private const val CONSULTATION_TYPE = "CONSULTATION"

/** Plain-text stage list (some phone fonts can't draw an arrow character). */
private fun caseTypeDescription(type: String): String {
    if (type == CONSULTATION_TYPE) return "Check-up recorded in Medical Records. No treatment timeline."
    val names = CaseStages.stagesFor(type).map { CaseStages.displayName(it) }
    return when (names.size) {
        0 -> ""
        1 -> names.first()
        else -> names.dropLast(1).joinToString(", ") + ", then " + names.last()
    }
}
