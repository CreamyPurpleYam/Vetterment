package com.jcm.vetterment.features.components

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.jcm.vetterment.features.data_models.Pet
import com.jcm.vetterment.features.data_models.Vaccination
import com.jcm.vetterment.supabase.VaccineSchedule

// Shared vaccination UI used by the pet owner vaccination card and the staff
// pet profile. Status badges come from VaccineSchedule.statusOf().

// ─── UI Layer ────────────────────────────────────────────────────────────────

/** Booklet-style header of a pet's vaccination card. */
@Composable
fun VaccinationBookletHeader(pet: Pet) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primaryContainer)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(16.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    "VACCINATION CARD",
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.75f)
                )
                Text(pet.name, style = MaterialTheme.typography.titleLarge, color = MaterialTheme.colorScheme.onPrimaryContainer)
                Text(
                    petDescription(pet),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onPrimaryContainer
                )
                Text(
                    "PetHub Veterinary Clinic",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.75f)
                )
            }
            Surface(
                modifier = Modifier.size(56.dp),
                shape = CircleShape,
                color = MaterialTheme.colorScheme.surface
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Text(petAvatar(pet), style = MaterialTheme.typography.headlineMedium)
                }
            }
        }
    }
}

/** Small pill showing a dose's status (Overdue / Due soon / Up to date / Complete). */
@Composable
fun VaccinationStatusBadge(status: VaccineSchedule.Status) {
    val (container, content) = statusColors(status)
    Surface(color = container, contentColor = content, shape = RoundedCornerShape(50)) {
        Text(
            status.label,
            style = MaterialTheme.typography.labelMedium,
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp)
        )
    }
}

/** One card per vaccine: the latest dose and its status. */
@Composable
fun VaccineSummaryCard(
    latestDose: Vaccination,
    vetName: String?,
    onEditClick: (() -> Unit)? = null
) {
    OutlinedCard(modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    latestDose.vaccine_name,
                    style = MaterialTheme.typography.titleMedium,
                    modifier = Modifier.weight(1f)
                )
                VaccinationStatusBadge(VaccineSchedule.statusOf(latestDose))
                onEditClick?.let {
                    IconButton(onClick = it, modifier = Modifier.size(36.dp)) {
                        Icon(Icons.Filled.Edit, contentDescription = "Edit ${latestDose.vaccine_name} dose")
                    }
                }
            }
            Text(
                "Last given ${VaccineSchedule.displayDate(latestDose.date_given)}, dose ${latestDose.dose_number}",
                style = MaterialTheme.typography.bodyMedium
            )
            Text(
                latestDose.next_due_date?.let { "Next due ${VaccineSchedule.displayDate(it)}" } ?: "No further dose due",
                style = MaterialTheme.typography.bodyMedium
            )
            batchAndVet(latestDose, vetName)?.let {
                Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

/** One row of the full vaccination history (every dose, newest first). */
@Composable
fun VaccinationHistoryItem(
    dose: Vaccination,
    vetName: String?,
    onEditClick: (() -> Unit)? = null
) {
    OutlinedCard(modifier = Modifier.fillMaxWidth()) {
        Row(modifier = Modifier.fillMaxWidth().padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text("${dose.vaccine_name}, dose ${dose.dose_number}", style = MaterialTheme.typography.titleSmall)
                Text(
                    listOfNotNull(VaccineSchedule.displayDate(dose.date_given), batchAndVet(dose, vetName)).joinToString(", "),
                    style = MaterialTheme.typography.bodySmall
                )
                Text(
                    dose.next_due_date?.let { "Next due ${VaccineSchedule.displayDate(it)}" } ?: "No further dose due",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                dose.notes?.takeIf { it.isNotBlank() }?.let {
                    Text("Notes: $it", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            onEditClick?.let {
                IconButton(onClick = it) {
                    Icon(Icons.Filled.Edit, contentDescription = "Edit dose")
                }
            }
        }
    }
}

/** Full history with a filter chip per vaccine. */
@Composable
fun VaccinationHistoryList(
    history: List<Vaccination>,
    vetNames: Map<String, String>,
    onEditClick: ((Vaccination) -> Unit)? = null
) {
    var filter by rememberSaveable { mutableStateOf("All") }
    val vaccines = remember(history) { history.map { it.vaccine_name }.distinct().sorted() }
    val shown = history
        .filter { filter == "All" || it.vaccine_name == filter }
        .sortedWith(compareByDescending<Vaccination> { it.date_given }.thenByDescending { it.dose_number })

    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (vaccines.size > 1) ListFilters(listOf("All") + vaccines, filter) { filter = it }
        if (shown.isEmpty()) {
            Text(
                "No vaccination records yet.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        shown.forEach { dose ->
            VaccinationHistoryItem(
                dose = dose,
                vetName = dose.administered_by?.let { vetNames[it] },
                onEditClick = onEditClick?.let { edit -> { edit(dose) } }
            )
        }
        Text(
            "Only the latest dose of each vaccine is used for reminders.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

// ─── Functions ───────────────────────────────────────────────────────────────

@Composable
private fun statusColors(status: VaccineSchedule.Status): Pair<Color, Color> = when (status) {
    VaccineSchedule.Status.OVERDUE ->
        MaterialTheme.colorScheme.errorContainer to MaterialTheme.colorScheme.onErrorContainer
    VaccineSchedule.Status.DUE_SOON ->
        MaterialTheme.colorScheme.tertiaryContainer to MaterialTheme.colorScheme.onTertiaryContainer
    VaccineSchedule.Status.UP_TO_DATE ->
        MaterialTheme.colorScheme.secondaryContainer to MaterialTheme.colorScheme.onSecondaryContainer
    VaccineSchedule.Status.COMPLETE ->
        MaterialTheme.colorScheme.surfaceVariant to MaterialTheme.colorScheme.onSurfaceVariant
}

private fun batchAndVet(dose: Vaccination, vetName: String?): String? =
    listOfNotNull(
        dose.batch_number?.takeIf { it.isNotBlank() }?.let { "Batch $it" },
        dose.manufacturer?.takeIf { it.isNotBlank() },
        vetName?.takeIf { it.isNotBlank() }?.let { if (it.startsWith("Dr", ignoreCase = true)) it else "Dr. $it" }
    ).joinToString(", ").takeIf { it.isNotBlank() }

private fun petDescription(pet: Pet): String =
    listOfNotNull(
        pet.species.lowercase().replaceFirstChar { it.uppercase() },
        pet.breed?.takeIf { it.isNotBlank() },
        pet.sex.lowercase().replaceFirstChar { it.uppercase() },
        pet.birth_date?.takeIf { it.isNotBlank() }?.let { "born ${VaccineSchedule.displayDate(it)}" }
    ).joinToString(", ")

private fun petAvatar(pet: Pet): String {
    val photo = pet.photo_url?.trim().orEmpty()
    // photo_url may still hold a legacy emoji avatar; real URLs fall back to the species icon.
    return if (photo.isNotEmpty() && photo.length <= 4) photo else when (pet.species.uppercase()) {
        "CAT" -> "🐱"
        "DOG" -> "🐶"
        else -> "🐾"
    }
}
