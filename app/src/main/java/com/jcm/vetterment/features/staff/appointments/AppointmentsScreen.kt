package com.jcm.vetterment.features.staff.appointments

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
import com.jcm.vetterment.features.data_models.Appointment
import com.jcm.vetterment.features.staff.StaffScaffold
import com.jcm.vetterment.navigation.AppointmentRoutes
import com.jcm.vetterment.supabase.*
import com.jcm.vetterment.features.components.*
import com.jcm.vetterment.features.data_models.Pet
import com.jcm.vetterment.features.data_models.Profile
import androidx.compose.runtime.saveable.rememberSaveable

// ─── Logic layer ──────────────────────────────────────────────────────────────

@Composable
fun AppointmentsScreen(navController: NavController, todayOnly: Boolean = false) {
    var appointments by remember { mutableStateOf<List<Appointment>>(emptyList()) }
    var pets by remember { mutableStateOf<Map<String, Pet>>(emptyMap()) }
    var owners by remember { mutableStateOf<Map<String, Profile>>(emptyMap()) }
    var loading by remember { mutableStateOf(true) }
    var error by remember { mutableStateOf("") }
    var query by rememberSaveable { mutableStateOf("") }
    var day by rememberSaveable(todayOnly) { mutableStateOf(if (todayOnly) "Today" else "Any day") }
    var type by rememberSaveable { mutableStateOf("All types") }
    var status by rememberSaveable { mutableStateOf("All statuses") }

    LaunchedEffect(Unit) {
        try {
            appointments = GetAppointmentData.getAllAppointments(reportFailure = true)
            pets = appointments.map { it.pet_id }.distinct().chunked(50).fold(emptyMap()) { rows, ids ->
                rows + GetPetData.getPetsByIds(ids)
            }
            owners = appointments.map { it.owner_id }.distinct().chunked(50).fold(emptyMap()) { rows, ids ->
                rows + GetProfileData.getProfilesByIds(ids, reportFailure = true)
            }
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (_: Exception) {
            error = "Unable to load appointments."
        } finally {
            loading = false
        }
    }
    val filtered = appointments.filter {
        (day != "Today" || it.appointment_date == clinicDate() && it.status !in setOf("CANCELLED", "NO_SHOW")) &&
            (type == "All types" || it.appointment_type == type) &&
            (status == "All statuses" || it.status == status) &&
            matchesSearch(query, pets[it.pet_id]?.name, owners[it.owner_id]?.full_name,
                it.appointment_type, it.status, it.appointment_date, it.reason)
    }
    // Today and upcoming visits first (soonest at the top), then past visits (most recent first).
    val today = clinicDate()
    val ordered = filtered.filter { it.appointment_date >= today }
        .sortedWith(compareBy({ it.appointment_date }, { it.appointment_time })) +
        filtered.filter { it.appointment_date < today }
            .sortedWith(compareByDescending<Appointment> { it.appointment_date }.thenByDescending { it.appointment_time })
    var visible by remember(query, day, type, status) { mutableIntStateOf(25) }
    StaffScaffold(navController) { padding ->
        Column(Modifier.fillMaxSize().padding(padding).padding(16.dp)) {
            ListSearch(query, { query = it }, "Search pet, owner or appointment")
            ListFilters(listOf("Any day", "Today"), day) { day = it }
            ListFilters(listOf("All types") + appointments.map { it.appointment_type }.distinct(), type) { type = it }
            ListFilters(listOf("All statuses") + appointments.map { it.status }.distinct(), status) { status = it }
            ListStatus(loading, error, filtered.isEmpty(), "No appointments match these filters.")
            if (!loading && error.isEmpty()) {
                LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    items(ordered.take(visible)) { appointment ->
                        AppointmentCard(appointment, petName = pets[appointment.pet_id]?.name,
                            ownerName = owners[appointment.owner_id]?.full_name) {
                            appointment.id?.let { navController.navigate(AppointmentRoutes.appointmentDetail(it)) }
                        }
                    }
                    loadMoreItems(visible, filtered.size) { visible += 25 }
                }
            }
        }
    }
}

@Composable
fun AppointmentCard(appointment: Appointment, petName: String? = null, ownerName: String? = null, onClick: () -> Unit) {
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
                petName?.let { Text(it, style = MaterialTheme.typography.titleMedium) }
                ownerName?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
                Text(
                    text = appointment.appointment_type
                        .lowercase()
                        .replace("_", " ")
                        .replaceFirstChar { it.uppercase() },
                    style = MaterialTheme.typography.titleMedium
                )
                Text(
                    text = appointment.visitDateLabel,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                appointment.reason?.takeIf { it.isNotBlank() }?.let {
                    Text(
                        text = it,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
            Column(horizontalAlignment = Alignment.End, verticalArrangement = Arrangement.spacedBy(4.dp)) {
                AppointmentStatusChip(status = appointment.status)
                if (appointment.payment_status != Appointment.PAYMENT_NOT_REQUIRED) {
                    PaymentStatusChip(appointment)
                }
            }
        }
    }
}

@Composable
fun AppointmentStatusChip(status: String) {
    val containerColor = when (status) {
        "PENDING"    -> MaterialTheme.colorScheme.secondaryContainer
        "CONFIRMED"  -> MaterialTheme.colorScheme.primaryContainer
        "CHECKED_IN" -> MaterialTheme.colorScheme.tertiaryContainer
        "COMPLETED"  -> MaterialTheme.colorScheme.tertiaryContainer
        "CANCELLED",
        "NO_SHOW"    -> MaterialTheme.colorScheme.errorContainer
        else         -> MaterialTheme.colorScheme.surfaceVariant
    }
    val contentColor = when (status) {
        "PENDING"    -> MaterialTheme.colorScheme.onSecondaryContainer
        "CONFIRMED"  -> MaterialTheme.colorScheme.onPrimaryContainer
        "CHECKED_IN" -> MaterialTheme.colorScheme.onTertiaryContainer
        "COMPLETED"  -> MaterialTheme.colorScheme.onTertiaryContainer
        "CANCELLED",
        "NO_SHOW"    -> MaterialTheme.colorScheme.onErrorContainer
        else         -> MaterialTheme.colorScheme.onSurfaceVariant
    }
    Surface(shape = MaterialTheme.shapes.small, color = containerColor) {
        Text(
            text = status.replace("_", " ")
                .lowercase()
                .replaceFirstChar { it.uppercase() },
            style = MaterialTheme.typography.labelSmall,
            color = contentColor,
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
        )
    }
}
