package com.jcm.vetterment.features.pet_owner

import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.navigation.NavController
import com.jcm.vetterment.features.components.OwnerPrescriptionsSection
import com.jcm.vetterment.features.data_models.Pet
import com.jcm.vetterment.features.data_models.Prescription
import com.jcm.vetterment.reminders.PrescriptionReminders
import com.jcm.vetterment.supabase.GetPetData
import com.jcm.vetterment.supabase.GetPrescriptionData
import com.jcm.vetterment.supabase.GetProfileData
import com.jcm.vetterment.supabase.SupabaseClient
import io.github.jan.supabase.auth.auth

// Pet owner: every pet's prescriptions in one place (route PetOwnerRoutes.Medications).
// Prescriptions are the single source for medicines; see GetPrescriptionData.

// ── Screen (logic layer) ──────────────────────────────────────────────────────

@Composable
fun PetOwnerMedicationsScreen(navController: NavController) {
    var pets by remember { mutableStateOf<List<Pet>>(emptyList()) }
    var prescriptions by remember { mutableStateOf<List<Prescription>>(emptyList()) }
    var vetNames by remember { mutableStateOf<Map<String, String>>(emptyMap()) }
    var isLoading by remember { mutableStateOf(true) }
    var errorMessage by remember { mutableStateOf<String?>(null) }
    val context = LocalContext.current

    LaunchedEffect(Unit) {
        isLoading = true
        errorMessage = null
        try {
            val currentUser = SupabaseClient.client.auth.currentUserOrNull()
            if (currentUser == null) {
                errorMessage = "Not signed in."
                return@LaunchedEffect
            }
            val ownedPets = GetPetData.getPetsForOwner(currentUser.id)
            val petIds = ownedPets.mapNotNull { it.id }
            val loaded = GetPrescriptionData.getPrescriptionsForPets(petIds, reportFailure = true)
            PrescriptionReminders.sync(context, petIds, loaded, ownedPets.mapNotNull { p -> p.id?.let { it to p.name } }.toMap())
            pets = ownedPets
            prescriptions = loaded
            vetNames = GetProfileData.getProfilesByIds(loaded.mapNotNull { it.prescribed_by }.distinct())
                .mapValues { it.value.full_name }
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            e.printStackTrace()
            errorMessage = "Failed to load prescriptions."
        } finally {
            isLoading = false
        }
    }

    PetOwnerMedicationsContent(
        navController = navController,
        pets = pets,
        prescriptions = prescriptions,
        vetNames = vetNames,
        isLoading = isLoading,
        errorMessage = errorMessage
    )
}

// ── Content (UI layer) ────────────────────────────────────────────────────────

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun PetOwnerMedicationsContent(
    navController: NavController,
    pets: List<Pet>,
    prescriptions: List<Prescription>,
    vetNames: Map<String, String>,
    isLoading: Boolean,
    errorMessage: String?
) {
    PetOwnerScaffold(navController = navController) { paddingValues ->
        Scaffold(topBar = {
            TopAppBar(
                title = { Text("Prescriptions") },
                navigationIcon = {
                    IconButton(onClick = { navController.popBackStack() }) {
                        Icon(androidx.compose.material.icons.Icons.AutoMirrored.Filled.ArrowBack, "Back")
                    }
                }
            )
        }) { innerPadding ->
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(paddingValues)
                    .padding(innerPadding)
            ) {
                when {
                    isLoading -> CircularProgressIndicator(modifier = Modifier.align(Alignment.Center))
                    errorMessage != null -> Text(
                        text = errorMessage,
                        color = MaterialTheme.colorScheme.error,
                        modifier = Modifier.align(Alignment.Center).padding(16.dp)
                    )
                    pets.isEmpty() -> Text(
                        text = "Add a pet to see its prescriptions here.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.align(Alignment.Center).padding(16.dp)
                    )
                    else -> Column(
                        modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        // Pets with prescriptions first.
                        pets.sortedByDescending { pet -> prescriptions.any { it.pet_id == pet.id } }.forEach { pet ->
                            Text(pet.name, style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary)
                            OwnerPrescriptionsSection(
                                pet = pet,
                                prescriptions = prescriptions.filter { it.pet_id == pet.id },
                                vetNames = vetNames,
                                isLoading = false,
                                errorMessage = ""
                            )
                        }
                    }
                }
            }
        }
    }
}
