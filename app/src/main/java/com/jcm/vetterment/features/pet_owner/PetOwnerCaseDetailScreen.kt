package com.jcm.vetterment.features.pet_owner

import com.jcm.vetterment.features.components.DisplayFormat
import com.jcm.vetterment.features.components.CaseVisitDetailsSection
import com.jcm.vetterment.features.data_models.hasVisitDetails
import com.jcm.vetterment.features.staff.cases.CaseVisualizationSection
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.navigation.NavController
import com.jcm.vetterment.features.data_models.Case
import com.jcm.vetterment.features.data_models.Pet
import com.jcm.vetterment.features.data_models.Profile
import com.jcm.vetterment.features.staff.cases.CaseStages
import com.jcm.vetterment.features.staff.cases.CaseTimeline
import com.jcm.vetterment.supabase.GetCaseData
import com.jcm.vetterment.supabase.medicalCaseStatusLabel
import com.jcm.vetterment.supabase.GetPetData
import com.jcm.vetterment.supabase.GetProfileData
import com.jcm.vetterment.supabase.FollowUpData
import com.jcm.vetterment.features.data_models.CaseProgress
import com.jcm.vetterment.features.data_models.FollowUpRequest
import com.jcm.vetterment.features.components.CaseFollowUpLinks
import com.jcm.vetterment.features.components.OwnerFollowUpRequestCard
import com.jcm.vetterment.features.components.SurgeryEstimateSection
import com.jcm.vetterment.navigation.PetOwnerRoutes
import kotlinx.coroutines.launch

// ─── Logic layer ──────────────────────────────────────────────────────────────

@Composable
fun PetOwnerCaseDetailScreen(
    caseId: String,
    navController: NavController
) {
    var case by remember { mutableStateOf<Case?>(null) }
    var pet by remember { mutableStateOf<Pet?>(null) }
    var assignedVet by remember { mutableStateOf<Profile?>(null) }
    var isLoading by remember { mutableStateOf(true) }
    var errorMessage by remember { mutableStateOf("") }
    var progress by remember { mutableStateOf<List<CaseProgress>>(emptyList()) }
    var previousCase by remember { mutableStateOf<Case?>(null) }
    var followUpCases by remember { mutableStateOf<List<Case>>(emptyList()) }
    var followUpRequests by remember { mutableStateOf<List<FollowUpRequest>>(emptyList()) }
    val scope = rememberCoroutineScope()

    LaunchedEffect(caseId) {
        isLoading = true
        errorMessage = ""
        try {
            val fetchedCase = GetCaseData.getCaseById(caseId) ?: run {
                errorMessage = "Record not found."
                return@LaunchedEffect
            }
            case = fetchedCase
            pet = GetPetData.getPetById(fetchedCase.pet_id)
            assignedVet = fetchedCase.assigned_vet_id?.let {
                GetProfileData.getProfileById(it)
            }
            // Surgery start time for the estimate; links to related visits; the vet's follow-up requests.
            if (fetchedCase.case_type == "SURGERY") progress = GetCaseData.getProgressForCase(caseId)
            previousCase = fetchedCase.previous_case_id?.let { GetCaseData.getCaseById(it) }
            followUpCases = FollowUpData.followUpsOf(caseId)
            followUpRequests = FollowUpData.requestsForCase(caseId).filter { it.isOpen }
        } catch (e: Exception) {
            e.printStackTrace()
            errorMessage = "Unable to load this medical record."
        } finally {
            isLoading = false
        }
    }

    PetOwnerCaseDetailContent(
        case = case,
        pet = pet,
        assignedVet = assignedVet,
        isLoading = isLoading,
        errorMessage = errorMessage,
        onBackClick = { navController.popBackStack() },
        progress = progress,
        previousCase = previousCase,
        followUpCases = followUpCases,
        followUpRequests = followUpRequests,
        onOpenCase = { other -> other.id?.let { navController.navigate(PetOwnerRoutes.caseDetail(it)) } },
        onBookVisit = { navController.navigate(PetOwnerRoutes.BookAppointment) },
        onMarkSeen = { request ->
            scope.launch {
                try {
                    val seen = request.id?.let { FollowUpData.acknowledge(it) }
                    if (seen != null) followUpRequests = followUpRequests.map { if (it.id == seen.id) seen else it }
                } catch (e: kotlinx.coroutines.CancellationException) {
                    throw e
                } catch (e: Exception) {
                    e.printStackTrace()
                }
            }
        }
    )
}

// ─── UI layer ─────────────────────────────────────────────────────────────────

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PetOwnerCaseDetailContent(
    case: Case?,
    pet: Pet?,
    assignedVet: Profile?,
    isLoading: Boolean,
    errorMessage: String,
    onBackClick: () -> Unit,
    progress: List<CaseProgress> = emptyList(),
    previousCase: Case? = null,
    followUpCases: List<Case> = emptyList(),
    followUpRequests: List<FollowUpRequest> = emptyList(),
    onOpenCase: (Case) -> Unit = {},
    onBookVisit: () -> Unit = {},
    onMarkSeen: (FollowUpRequest) -> Unit = {}
) {
    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text(
                            text = case?.case_type
                                ?.lowercase()
                                ?.replaceFirstChar { it.uppercase() } ?: "Medical Record",
                            style = MaterialTheme.typography.titleLarge
                        )
                        pet?.let {
                            Text(
                                text = it.name,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                },
                navigationIcon = {
                    IconButton(onClick = onBackClick) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back")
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
                isLoading -> CircularProgressIndicator(
                    modifier = Modifier.align(Alignment.Center)
                )
                errorMessage.isNotBlank() -> Text(
                    text = errorMessage,
                    color = MaterialTheme.colorScheme.error,
                    modifier = Modifier
                        .align(Alignment.Center)
                        .padding(24.dp)
                )
                case != null -> PetOwnerCaseDetailBody(
                    case = case,
                    pet = pet,
                    assignedVet = assignedVet,
                    progress = progress,
                    previousCase = previousCase,
                    followUpCases = followUpCases,
                    followUpRequests = followUpRequests,
                    onOpenCase = onOpenCase,
                    onBookVisit = onBookVisit,
                    onMarkSeen = onMarkSeen
                )
            }
        }
    }
}

// ─── Body ─────────────────────────────────────────────────────────────────────

@Composable
private fun PetOwnerCaseDetailBody(
    case: Case,
    pet: Pet?,
    assignedVet: Profile?,
    progress: List<CaseProgress> = emptyList(),
    previousCase: Case? = null,
    followUpCases: List<Case> = emptyList(),
    followUpRequests: List<FollowUpRequest> = emptyList(),
    onOpenCase: (Case) -> Unit = {},
    onBookVisit: () -> Unit = {},
    onMarkSeen: (FollowUpRequest) -> Unit = {}
) {
    val stages = CaseStages.stagesFor(case.case_type)
    val currentIndex = stages.indexOf(case.current_status)
    val isCompleted = case.current_status in listOf("COMPLETED", "DISCHARGED")

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        // ── Vet asked for a follow-up visit (in-app notice) ─────────────────
        followUpRequests.forEach { request ->
            OwnerFollowUpRequestCard(
                request = request,
                petName = pet?.name,
                onOpenCase = null,
                onBookVisit = onBookVisit,
                onMarkSeen = if (request.status == FollowUpRequest.STATUS_REQUESTED) { { onMarkSeen(request) } } else null
            )
        }

        // ── Printable copy of a finished visit (not shown before the vet is done) ──
        com.jcm.vetterment.features.components.PrintVisitRecordButton(case, pet, Modifier.fillMaxWidth())

        // ── Pet summary card ──────────────────────────────────────────────
        if (pet != null) {
            Card(modifier = Modifier.fillMaxWidth()) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(12.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = when (pet.species.uppercase()) {
                            "DOG" -> "🐶"
                            "CAT" -> "🐱"
                            else  -> "🐾"
                        },
                        style = MaterialTheme.typography.headlineSmall
                    )
                    Spacer(modifier = Modifier.width(12.dp))
                    Column {
                        Text(pet.name, style = MaterialTheme.typography.titleMedium)
                        Text(
                            text = pet.breed ?: pet.species.lowercase()
                                .replaceFirstChar { it.uppercase() },
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        assignedVet?.let {
                            Text(
                                text = "Veterinarian: Dr. ${it.full_name}",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        } ?: Text(
                            text = "Veterinarian: Not yet assigned",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }
        }

        // ── Timeline (Confinement, Surgery and Emergency) ─────────────────
        if (CaseStages.hasTimeline(case.case_type)) {
            HorizontalDivider()
            Text(
                text = "Status",
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.primary
            )
            CaseTimeline(stages = stages, currentIndex = currentIndex)
        }
        SurgeryEstimateSection(case, progress, onEditClick = null)

        // ── Related visits (follow-up of an earlier case, later follow-ups) ──
        CaseFollowUpLinks(previous = previousCase, followUps = followUpCases, onOpenCase = onOpenCase)

        // ── 3D model from the vet (Confinement and Surgery only, read-only) ──
        CaseVisualizationSection(case, canManage = false, petName = pet?.name, showWhenEmpty = true, ownerView = true)

        // ── Case info — owner-safe fields only ────────────────────────────
        HorizontalDivider()
        Text(
            text = "Visit Information",
            style = MaterialTheme.typography.titleSmall,
            color = MaterialTheme.colorScheme.primary
        )

        CaseOwnerRow(
            "Type",
            case.case_type.lowercase()
                .replace("_", " ")
                .replaceFirstChar { it.uppercase() }
        )
        CaseOwnerRow("Status", case.medicalCaseStatusLabel())
        case.admission_date?.let { CaseOwnerRow("Admission Date", DisplayFormat.date(it)) }
        case.expected_discharge_date?.let { CaseOwnerRow("Expected Discharge", DisplayFormat.date(it)) }
        case.actual_discharge_date?.let { CaseOwnerRow("Discharge Date", DisplayFormat.date(it)) }

        // ── Visit details recorded by the vet (read-only for owners) ──────
        // Simple visits (no timeline) also show the vet's diagnosis and plan.
        val simpleVisit = !CaseStages.hasTimeline(case.case_type)
        if (case.hasVisitDetails() || simpleVisit) {
            HorizontalDivider()
            Text(
                text = "Visit Details",
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.primary
            )
            CaseVisitDetailsSection(case, includeAssessment = simpleVisit)
        }

        // ── Discharge summary — visible to owner once completed ───────────
        if (isCompleted) {
            case.discharge_summary?.takeIf { it.isNotBlank() }?.let { summary ->
                HorizontalDivider()
                Text(
                    text = "Discharge Summary",
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.primary
                )
                Text(
                    text = summary,
                    style = MaterialTheme.typography.bodyMedium
                )
            }
        }

        // ── Status message ────────────────────────────────────────────────
        if (!isCompleted) {
            OutlinedCard(modifier = Modifier.fillMaxWidth()) {
                Text(
                    text = when {
                        assignedVet == null ->
                            "Your pet is in the queue. A veterinarian will be assigned shortly."
                        else ->
                            "Your pet is currently under the care of Dr. ${assignedVet.full_name}."
                    },
                    modifier = Modifier.padding(16.dp),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }

        Spacer(modifier = Modifier.height(24.dp))
    }
}

// ─── Helpers ──────────────────────────────────────────────────────────────────

@Composable
private fun CaseOwnerRow(label: String, value: String) {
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
