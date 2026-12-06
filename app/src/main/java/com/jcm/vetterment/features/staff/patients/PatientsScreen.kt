package com.jcm.vetterment.features.staff.patients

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
import com.jcm.vetterment.features.data_models.PatientListItem
import com.jcm.vetterment.features.staff.StaffScaffold
import com.jcm.vetterment.navigation.StaffRoutes
import com.jcm.vetterment.supabase.GetPetData
import androidx.compose.runtime.saveable.rememberSaveable
import com.jcm.vetterment.features.components.*
import com.jcm.vetterment.supabase.*

@Composable
fun PatientsScreen(navController: NavController, initialStatus: String? = null) {
    var query by rememberSaveable { mutableStateOf("") }
    var section by rememberSaveable { mutableStateOf(if (initialStatus == "All Patients") "All Patients" else "Active Patients") }
    var status by rememberSaveable(initialStatus) { mutableStateOf(initialStatus?.takeUnless { it == "All Patients" } ?: "All statuses") }
    var patients by remember { mutableStateOf<List<PatientListItem>>(emptyList()) }
    var loading by remember { mutableStateOf(true) }
    var error by remember { mutableStateOf("") }
    var reloadKey by remember { mutableIntStateOf(0) }

    LaunchedEffect(reloadKey) {
        loading = true
        error = ""
        try {
            patients = loadClinicalOverview().patients
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (_: Exception) {
            error = "Unable to load patients."
        } finally {
            loading = false
        }
    }

    val filtered = patients.filter {
        (section == "All Patients" || it.active_status != NO_ONGOING_CARE) &&
            (status == "All statuses" || it.active_status == status) &&
            matchesSearch(query, it.pet_name, it.owner_name, it.breed, it.species)
    }
    var visible by remember(query, section, status) { mutableIntStateOf(25) }
    StaffScaffold(navController, floatingActionButton = {
        FloatingActionButton(onClick = { navController.navigate(StaffRoutes.SearchOwner) }) {
            Icon(Icons.Default.Add, contentDescription = "Register patient")
        }
    }) { padding ->
        Column(Modifier.fillMaxSize().padding(padding).padding(16.dp)) {
            ListSearch(query, { query = it }, "Search pet or owner")
            ListFilters(listOf("Active Patients", "All Patients"), section) {
                section = it
                status = "All statuses"
            }
            if (status != "All statuses") {
                ListFilters(listOf("All statuses", status), status) { status = it }
            }
            val emptyText = when {
                patients.isEmpty() -> "No patients are registered yet."
                query.isBlank() && status == "All statuses" && section == "Active Patients" ->
                    "No pets are in active care. Choose All Patients to see every registered pet."
                else -> "No patients match these filters."
            }
            ListStatus(loading, error, filtered.isEmpty(), emptyText, onRetry = { reloadKey++ })
            if (!loading && error.isEmpty()) {
                LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    items(filtered.take(visible), key = { it.pet_id }) { patient ->
                        PatientCard(patient) { navController.navigate(StaffRoutes.petDetails(patient.pet_id)) }
                    }
                    loadMoreItems(visible, filtered.size) { visible += 25 }
                }
            }
        }
    }
}

@Composable
fun PatientCard(patient: PatientListItem, onClick: () -> Unit) {
    val status = patient.active_status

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

            Text(
                text = status,
                style = MaterialTheme.typography.labelMedium,
                color = when (status.lowercase()) {
                    "active"    -> MaterialTheme.colorScheme.primary
                    "completed" -> MaterialTheme.colorScheme.tertiary
                    else        -> MaterialTheme.colorScheme.secondary
                }
            )
        }
    }
}
