package com.jcm.vetterment.features.pet_owner

import androidx.compose.material.icons.automirrored.filled.ArrowBack
import com.jcm.vetterment.features.components.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.navigation.NavController
import com.jcm.vetterment.features.data_models.Case
import com.jcm.vetterment.features.data_models.Pet
import com.jcm.vetterment.navigation.PetOwnerRoutes
import com.jcm.vetterment.supabase.GetCaseData
import com.jcm.vetterment.supabase.GetPetData
import com.jcm.vetterment.supabase.GetProfileData
import com.jcm.vetterment.supabase.isActiveMedicalCase
import com.jcm.vetterment.supabase.medicalCaseStatusLabel

// ─── Logic layer ──────────────────────────────────────────────────────────────

@Composable
fun PetOwnerCasesScreen(navController: NavController) {
    var casesWithPets by remember { mutableStateOf<List<Pair<Case, Pet?>>>(emptyList()) }
    var isLoading by remember { mutableStateOf(true) }
    var errorMessage by remember { mutableStateOf("") }

    LaunchedEffect(Unit) {
        isLoading = true
        errorMessage = ""
        try {
            val profile = GetProfileData.getCurrentProfile() ?: run {
                errorMessage = "Unable to load profile."
                return@LaunchedEffect
            }
            val pets = GetPetData.getPetsForOwner(profile.id, reportFailure = true)
            val result = mutableListOf<Pair<Case, Pet?>>()
            pets.forEach { pet ->
                val petId = pet.id ?: return@forEach
                GetCaseData.getCasesForPet(petId, reportFailure = true).forEach { case ->
                    result.add(case to pet)
                }
            }
            // Most recent first
            casesWithPets = result.sortedByDescending { it.first.created_at }
        } catch (e: Exception) {
            e.printStackTrace()
            errorMessage = "Unable to load cases."
        } finally {
            isLoading = false
        }
    }

    PetOwnerCasesContent(
        navController = navController,
        casesWithPets = casesWithPets,
        isLoading = isLoading,
        errorMessage = errorMessage,
        onCaseClick = { it.id?.let { id -> navController.navigate(PetOwnerRoutes.caseDetail(id)) } }
    )
}

// ─── UI layer ─────────────────────────────────────────────────────────────────

@Composable
fun PetOwnerCasesContent(
    navController: NavController,
    casesWithPets: List<Pair<Case, Pet?>>,
    isLoading: Boolean,
    errorMessage: String,
    onCaseClick: (Case) -> Unit
) {
    var query by rememberSaveable { mutableStateOf("") }
    var type by rememberSaveable { mutableStateOf("All types") }
    val filtered = casesWithPets.filter { (record, pet) ->
        (type == "All types" || record.case_type == type) &&
            matchesSearch(query, pet?.name, record.case_type, record.current_status, record.admission_date)
    }
    var visible by remember(query, type) { mutableIntStateOf(25) }
    // Same active rule as the staff screens: a discharged pet stays active
    // until it has been picked up.
    val page = filtered.sortedBy { (record, _) ->
        when {
            record.current_status == "CANCELLED" -> 2
            !record.isActiveMedicalCase() -> 1
            else -> 0
        }
    }.take(visible)
    val activeCases = page.filter { it.first.isActiveMedicalCase() }
    val completedCases = page.filter {
        !it.first.isActiveMedicalCase() && it.first.current_status != "CANCELLED"
    }
    val cancelledCases = page.filter {
        it.first.current_status == "CANCELLED"
    }

    PetOwnerScaffold(navController = navController) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .padding(horizontal = 16.dp, vertical = 16.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = { navController.popBackStack() }) {
                    Icon(androidx.compose.material.icons.Icons.AutoMirrored.Filled.ArrowBack, "Back")
                }
                Text("Medical Records", style = MaterialTheme.typography.headlineMedium)
            }
            ListSearch(query, { query = it }, "Search pet or record")
            ListFilters(listOf("All types") + casesWithPets.map { it.first.case_type }.distinct(), type) { type = it }
            Spacer(modifier = Modifier.height(12.dp))

            if (isLoading || errorMessage.isNotBlank()) {
                ListStatus(isLoading, errorMessage, false, "")
                return@PetOwnerScaffold
            }

            if (filtered.isEmpty()) {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Text(
                        "No medical records match these filters.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                return@PetOwnerScaffold
            }

            LazyColumn(
                verticalArrangement = Arrangement.spacedBy(8.dp),
                contentPadding = PaddingValues(bottom = 16.dp)
            ) {
                if (activeCases.isNotEmpty()) {
                    item {
                        PetOwnerCaseSectionHeader("Active", activeCases.size)
                    }
                    items(activeCases) { (case, pet) ->
                        PetOwnerCaseCard(
                            case = case,
                            pet = pet,
                            onClick = { onCaseClick(case) }
                        )
                    }
                    item { Spacer(Modifier.height(4.dp)) }
                }

                if (completedCases.isNotEmpty()) {
                    item {
                        PetOwnerCaseSectionHeader("Completed", completedCases.size)
                    }
                    items(completedCases) { (case, pet) ->
                        PetOwnerCaseCard(
                            case = case,
                            pet = pet,
                            onClick = { onCaseClick(case) }
                        )
                    }
                }

                if (cancelledCases.isNotEmpty()) {
                    item {
                        PetOwnerCaseSectionHeader("Cancelled", cancelledCases.size)
                    }
                    items(cancelledCases) { (case, pet) ->
                        PetOwnerCaseCard(
                            case = case,
                            pet = pet,
                            onClick = { onCaseClick(case) }
                        )
                    }
                }
                loadMoreItems(visible, filtered.size) { visible += 25 }
            }
        }
    }
}

// ─── Helper composables ───────────────────────────────────────────────────────

@Composable
private fun PetOwnerCaseSectionHeader(title: String, count: Int) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 4.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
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
fun PetOwnerCaseCard(case: Case, pet: Pet?, onClick: () -> Unit) {
    val type = case.case_type.replace('_', ' ').lowercase().replaceFirstChar { it.titlecase() }
    val date = (case.admission_date ?: case.created_at)?.let { DisplayFormat.date(it) } ?: "Date not recorded"
    RecordLinkCard(
        title = pet?.name ?: "Pet medical record",
        subtitle = "$type | $date",
        status = case.medicalCaseStatusLabel(),
        onClick = onClick
    )
}
