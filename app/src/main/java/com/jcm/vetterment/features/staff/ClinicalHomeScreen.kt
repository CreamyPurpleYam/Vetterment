package com.jcm.vetterment.features.staff

import com.jcm.vetterment.features.components.DisplayFormat
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.navigation.NavController
import com.jcm.vetterment.features.components.ListStatus
import com.jcm.vetterment.features.components.SectionHeading
import com.jcm.vetterment.features.data_models.Profile
import com.jcm.vetterment.features.data_models.VetSchedule
import com.jcm.vetterment.navigation.*
import com.jcm.vetterment.supabase.*
import io.github.jan.supabase.auth.auth
import kotlinx.coroutines.CancellationException

@Composable
fun ClinicalHomeScreen(navController: NavController, head: Boolean) {
    var overview by remember { mutableStateOf<ClinicalOverview?>(null) }
    var error by remember { mutableStateOf("") }
    var showSchedule by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        try {
            // Missed visits become EXPIRED before counting today's appointments.
            com.jcm.vetterment.supabase.GetAppointmentData.expireOverdue()
            overview = loadClinicalOverview()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            error = "Unable to load the clinical overview."
        }
    }

    StaffScaffold(navController) { padding ->
        LazyColumn(Modifier.fillMaxSize().padding(padding), contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)) {
            item { SectionHeading(if (head) "Clinic overview" else "Clinical overview") }
            val summary = overview
            if (summary == null) {
                item { ListStatus(error.isEmpty(), error, false, "") }
            } else {
                item {
                    val today = clinicDate()
                    OverviewCard("Today's appointments", summary.appointments.count {
                        it.appointment_date == today && it.status !in setOf("CANCELLED", "NO_SHOW", "EXPIRED")
                    }) { navController.navigate(StaffRoutes.todayAppointments()) }
                }
                summary.appointments.count { it.isRefundRequested }.takeIf { it > 0 }?.let { refunds ->
                    item {
                        OverviewCard("Refunds to send", refunds) {
                            navController.navigate(StaffRoutes.refundAppointments())
                        }
                    }
                }
                item {
                    OverviewCard("Active patients", summary.patients.count { it.active_status != NO_ONGOING_CARE }) {
                        navController.navigate(StaffRoutes.patientsByStatus("All statuses"))
                    }
                }
                item {
                    OverviewCard("Confined patients", summary.patients.count { it.active_status == CONFINED }) {
                        navController.navigate(StaffRoutes.patientsByStatus(CONFINED))
                    }
                }
                item {
                    OverviewCard("Ready for discharge or pickup", summary.patients.count { it.active_status == READY_FOR_PICKUP }) {
                        navController.navigate(StaffRoutes.patientsByStatus(READY_FOR_PICKUP))
                    }
                }
                val waiting = casesWaitingToClaim(summary.cases)
                item { QueueHeading("Cases waiting to claim", waiting.size) }
                if (waiting.isEmpty()) {
                    item { EmptyNote("No cases are waiting for a vet.") }
                } else {
                    items(waiting.take(5), key = { it.id ?: it.pet_id }) { case ->
                        NeedsAttentionCard(case = case, petName = summary.petsById[case.pet_id]?.name) {
                            case.id?.let { navController.navigate(CaseRoutes.caseDetails(it)) }
                        }
                    }
                    if (waiting.size > 5) {
                        item { TextButton(onClick = { navController.navigate(CaseRoutes.Cases) }) { Text("View all cases") } }
                    }
                }
                val queue = todaysQueue(summary.appointments)
                item { QueueHeading("Today's queue", queue.size) }
                item {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        TodaysQueueList(navController, queue, summary.petsById)
                        if (queue.size > 5) {
                            TextButton(onClick = { navController.navigate(StaffRoutes.todayAppointments()) }) { Text("View all") }
                        }
                    }
                }
                if (head) {
                    item { OverviewCard("Clinic appointments", summary.appointments.size) { navController.navigate(StaffRoutes.Appointments) } }
                    item { OverviewCard("Registered patients", summary.patients.size) { navController.navigate(StaffRoutes.patientsByStatus("All Patients")) } }
                }
            }
            item { OutlinedButton(onClick = { showSchedule = true }) { Text("My schedule") } }
            if (head) {
                item { Button(onClick = { navController.navigate(HeadVetRoutes.MonthlyReport) }) { Text("Monthly report") } }
                item { OutlinedButton(onClick = { navController.navigate(HeadVetRoutes.StaffList) }) { Text("Employee roster") } }
                item { OutlinedButton(onClick = { navController.navigate(HeadVetRoutes.Schedules) }) { Text("Manage schedules") } }
            }
        }
    }
    if (showSchedule) OwnScheduleDialog { showSchedule = false }
}

@Composable
private fun OwnScheduleDialog(onDismiss: () -> Unit) {
    var schedules by remember { mutableStateOf<List<VetSchedule>>(emptyList()) }
    var loading by remember { mutableStateOf(true) }
    var error by remember { mutableStateOf("") }
    LaunchedEffect(Unit) {
        try {
            val id = checkNotNull(SupabaseClient.client.auth.currentUserOrNull()?.id)
            schedules = GetScheduleData.getSchedulesForVet(id, clinicDate())
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            error = "Unable to load your schedule."
        } finally {
            loading = false
        }
    }
    AlertDialog(onDismissRequest = onDismiss, title = { Text("My schedule") }, text = {
        if (loading || error.isNotBlank() || schedules.isEmpty()) {
            ListStatus(loading, error, schedules.isEmpty(), "No upcoming shifts.")
        } else {
            LazyColumn(Modifier.heightIn(max = 320.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                items(schedules) { shift ->
                    Text("${DisplayFormat.date(shift.schedule_date)} • ${DisplayFormat.timeRange(shift.start_time, shift.end_time)}")
                }
            }
        }
    }, confirmButton = { TextButton(onClick = onDismiss) { Text("Done") } })
}

@Composable
private fun QueueHeading(label: String, count: Int) {
    Row(Modifier.fillMaxWidth().padding(top = 8.dp), horizontalArrangement = Arrangement.SpaceBetween) {
        Text(label, style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.primary)
        Text(count.toString(), style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.primary)
    }
}

@Composable
private fun EmptyNote(text: String) {
    Text(text, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

@Composable
private fun OverviewCard(label: String, count: Int, onClick: () -> Unit) {
    Card(onClick = onClick, modifier = Modifier.fillMaxWidth()) {
        Row(Modifier.fillMaxWidth().padding(16.dp), horizontalArrangement = Arrangement.SpaceBetween) {
            Text(label, modifier = Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
            Text(count.toString(), color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.titleMedium)
        }
    }
}

@Composable
fun AdminHomeScreen(navController: NavController) {
    var employees by remember { mutableStateOf<List<Profile>?>(null) }
    var error by remember { mutableStateOf("") }
    LaunchedEffect(Unit) {
        try {
            employees = GetProfileData.getAllStaff(reportFailure = true)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            error = "Unable to load the employee overview."
        }
    }
    StaffScaffold(navController) { padding ->
        Column(Modifier.fillMaxSize().padding(padding).padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            SectionHeading("Employee overview")
            ListStatus(employees == null && error.isEmpty(), error, false, "")
            employees?.let { roster ->
                OverviewCard("Active employees", roster.count { it.deactivated_at == null }) {
                    navController.navigate(AdminRoutes.employeeList("Active"))
                }
                OverviewCard("Inactive employees", roster.count { it.deactivated_at != null }) {
                    navController.navigate(AdminRoutes.employeeList("Inactive"))
                }
            }
            Button(onClick = { navController.navigate(AdminRoutes.CreateStaffAccount) }) { Text("Create employee account") }
            OutlinedButton(onClick = { navController.navigate(AdminRoutes.Employees) }) { Text("Manage employees") }
        }
    }
}
