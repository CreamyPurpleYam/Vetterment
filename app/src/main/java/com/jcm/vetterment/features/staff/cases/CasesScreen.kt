package com.jcm.vetterment.features.staff.cases

import androidx.compose.runtime.saveable.rememberSaveable
import com.jcm.vetterment.features.components.*
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.navigation.NavController
import com.jcm.vetterment.features.branchmanager.BranchManagerScaffold
import com.jcm.vetterment.features.data_models.Case
import com.jcm.vetterment.features.data_models.Pet
import com.jcm.vetterment.features.data_models.Profile
import com.jcm.vetterment.features.data_models.Roles
import com.jcm.vetterment.features.staff.StaffScaffold
import com.jcm.vetterment.navigation.CaseRoutes
import com.jcm.vetterment.supabase.GetCaseData
import com.jcm.vetterment.supabase.GetPetData
import com.jcm.vetterment.supabase.GetProfileData
import com.jcm.vetterment.supabase.isActiveMedicalCase
import com.jcm.vetterment.supabase.medicalCaseStatusLabel

// ─── Logic layer ──────────────────────────────────────────────────────────────

@Composable
fun CasesScreen(navController: NavController) {
    var cases by remember { mutableStateOf<List<Case>>(emptyList()) }
    var isLoading by remember { mutableStateOf(true) }
    var errorMessage by remember { mutableStateOf("") }
    var pets by remember { mutableStateOf<Map<String, Pet>>(emptyMap()) }
    var vets by remember { mutableStateOf<Map<String, Profile>>(emptyMap()) }
    var currentRole by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(Unit) {
        isLoading = true
        errorMessage = ""
        try {
            currentRole = GetProfileData.getCurrentRole()

            val fetchedCases = GetCaseData.getAllCases()
            cases = fetchedCases

            pets = GetPetData.getPetsByIds(
                cases.map { it.pet_id }.distinct()
            )

            vets = GetProfileData.getProfilesByIds(
                fetchedCases
                    .mapNotNull { it.assigned_vet_id }
                    .distinct()
            )

        } catch (e: Exception) {
            e.printStackTrace()
            errorMessage = "Unable to load cases."

        } finally {
            isLoading = false
        }
    }

    CasesContent(
        navController = navController,
        cases = cases,
        pets = pets,
        vets = vets,
        isLoading = isLoading,
        errorMessage = errorMessage,
        isHeadVet = Roles.isHeadVet(currentRole),
        onCaseClick = { it.id?.let { id -> navController.navigate(CaseRoutes.caseDetails(id)) } },
        onCreateCaseClick = { navController.navigate(CaseRoutes.SearchPetForCase) }
    )
}

// ─── UI layer ─────────────────────────────────────────────────────────────────

@Composable
fun CasesContent(
    navController: NavController,
    cases: List<Case>,
    pets: Map<String, Pet>,
    isLoading: Boolean,
    errorMessage: String,
    vets: Map<String, Profile>,
    isHeadVet: Boolean,
    onCaseClick: (Case) -> Unit,
    onCreateCaseClick: () -> Unit
) {
    var query by rememberSaveable { mutableStateOf("") }
    var type by rememberSaveable { mutableStateOf("All types") }
    val matching = cases.filter { record ->
        (type == "All types" || record.case_type == type) &&
            matchesSearch(query, pets[record.pet_id]?.name, record.case_type, record.current_status,
                vets[record.assigned_vet_id]?.full_name)
    }
    var visible by remember(query, type) { mutableIntStateOf(25) }
    // Same active rule as the pet profile: a discharged pet stays active until
    // it is picked up; completed and cancelled cases are closed.
    val page = matching.sortedBy { record ->
        when {
            !record.isActiveMedicalCase() -> 2
            record.assigned_vet_id != null -> 1
            else -> 0
        }
    }.take(visible)
    val activeCases = page.filter { it.isActiveMedicalCase() }
    val unassignedCases = activeCases.filter { it.assigned_vet_id == null }
    val assignedCases   = activeCases.filter { it.assigned_vet_id != null }
    val completedCases = page.filter { !it.isActiveMedicalCase() }

    CasesScaffold(
        isHeadVet = isHeadVet,
        navController = navController,
        floatingActionButton = {
            FloatingActionButton(onClick = onCreateCaseClick) {
                Icon(Icons.Default.Add, contentDescription = "Create case")
            }
        }
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .padding(horizontal = 16.dp, vertical = 16.dp)
        ) {
            ListSearch(query, { query = it }, "Search pet, veterinarian or record")
            ListFilters(listOf("All types") + cases.map { it.case_type }.distinct(), type) { type = it }
            Spacer(modifier = Modifier.height(12.dp))

            if (errorMessage.isNotBlank()) {
                Text(errorMessage, color = MaterialTheme.colorScheme.error)
                Spacer(modifier = Modifier.height(8.dp))
            }

            if (isLoading) {
                Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator()
                }
                return@CasesScaffold
            }

            if (matching.isEmpty()) {
                Text(
                    "No cases match these filters.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                return@CasesScaffold
            }

            LazyColumn(
                verticalArrangement = Arrangement.spacedBy(8.dp),
                contentPadding = PaddingValues(bottom = 16.dp)
            ) {
                if (unassignedCases.isNotEmpty()) {
                    item { CaseSectionHeader(title = "Unassigned", count = unassignedCases.size) }
                    items(unassignedCases) { case ->
                        CaseCard(
                            case = case,
                            pet = pets[case.pet_id],
                            assignedVet = vets[case.assigned_vet_id],
                            onClick = { onCaseClick(case) }
                        )
                    }
                    item { Spacer(modifier = Modifier.height(8.dp)) }
                }

                if (assignedCases.isNotEmpty()) {
                    item { CaseSectionHeader(title = "Active", count = assignedCases.size) }
                    items(assignedCases) { case ->
                        CaseCard(
                            case = case,
                            pet = pets[case.pet_id],
                            assignedVet = vets[case.assigned_vet_id],
                            onClick = { onCaseClick(case) }
                        )
                    }
                    item { Spacer(modifier = Modifier.height(8.dp)) }
                }

                if (completedCases.isNotEmpty()) {
                    item { CaseSectionHeader(title = "Closed", count = completedCases.size) }
                    items(completedCases) { case ->
                        CaseCard(
                            case = case,
                            pet = pets[case.pet_id],
                            assignedVet = vets[case.assigned_vet_id],
                            onClick = { onCaseClick(case) }
                        )
                    }
                }
                loadMoreItems(visible, matching.size) { visible += 25 }
            }
        }
    }
}

// ─── Helper composables ───────────────────────────────────────────────────────

/** Picks the bottom bar by role: head-vet roles get the head-vet bar, other staff the vet bar. */
@Composable
private fun CasesScaffold(
    isHeadVet: Boolean,
    navController: NavController,
    floatingActionButton: @Composable () -> Unit,
    content: @Composable (PaddingValues) -> Unit
) {
    if (isHeadVet) {
        BranchManagerScaffold(
            navController = navController,
            floatingActionButton = floatingActionButton,
            content = content
        )
    } else {
        StaffScaffold(
            navController = navController,
            floatingActionButton = floatingActionButton,
            content = content
        )
    }
}

@Composable
private fun CaseSectionHeader(title: String, count: Int) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Text(
            text = title,
            style = MaterialTheme.typography.titleSmall,
            color = MaterialTheme.colorScheme.primary
        )
        Text(
            text = "$count",
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

@Composable
fun CaseCard(
    case: Case,
    pet: Pet?,
    assignedVet: Profile?,
    onClick: () -> Unit
) {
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
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = DisplayFormat.label(case.case_type),
                    style = MaterialTheme.typography.titleMedium
                )

                Text(
                    text = pet?.let {
                        val speciesIcon = when (it.species.uppercase()) {
                            "DOG" -> "🐶"
                            "CAT" -> "🐱"
                            else -> "🐾"
                        }
                        "$speciesIcon ${it.name} • ${it.species.lowercase().replaceFirstChar { c -> c.uppercase() }}"
                    } ?: "Unknown Pet",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )

                (case.admission_date ?: case.created_at)?.let {
                    Text(
                        text = DisplayFormat.date(it),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }

                Text(
                    text = assignedVet?.let {
                        "Assigned to: Dr. ${it.full_name}"
                    } ?: "Unassigned",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }

            StatusChip(
                status = case.current_status,
                label = case.medicalCaseStatusLabel(),
                closed = !case.isActiveMedicalCase()
            )
        }
    }
}

@Composable
fun StatusChip(
    status: String,
    label: String = CaseStages.displayName(status),
    closed: Boolean = status in listOf("COMPLETED", "DISCHARGED")
) {
    val isCompleted = closed
    val isQueued = status == "QUEUED"
    Surface(
        shape = MaterialTheme.shapes.small,
        color = when {
            isCompleted -> MaterialTheme.colorScheme.tertiaryContainer
            isQueued    -> MaterialTheme.colorScheme.secondaryContainer
            else        -> MaterialTheme.colorScheme.primaryContainer
        }
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
            color = when {
                isCompleted -> MaterialTheme.colorScheme.onTertiaryContainer
                isQueued    -> MaterialTheme.colorScheme.onSecondaryContainer
                else        -> MaterialTheme.colorScheme.onPrimaryContainer
            }
        )
    }
}
