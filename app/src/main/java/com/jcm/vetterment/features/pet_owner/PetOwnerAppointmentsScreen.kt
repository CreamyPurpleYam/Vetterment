package com.jcm.vetterment.features.pet_owner



import com.jcm.vetterment.supabase.GetPetData
import com.jcm.vetterment.features.components.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.foundation.clickable

import androidx.compose.foundation.layout.*

import androidx.compose.foundation.lazy.LazyColumn

import androidx.compose.foundation.lazy.items

import androidx.compose.material.icons.Icons

import androidx.compose.material.icons.filled.Add

import androidx.compose.material.icons.filled.CalendarMonth

import androidx.compose.material3.*

import androidx.compose.runtime.*

import androidx.compose.ui.Alignment

import androidx.compose.ui.Modifier

import androidx.compose.ui.unit.dp

import androidx.navigation.NavController

import com.jcm.vetterment.features.data_models.Appointment

import com.jcm.vetterment.features.data_models.Pet

import com.jcm.vetterment.navigation.PetOwnerRoutes

import com.jcm.vetterment.supabase.GetAppointmentData

import com.jcm.vetterment.supabase.GetProfileData
import com.jcm.vetterment.ui.theme.PrimaryGreen
import com.jcm.vetterment.ui.theme.White



// ─── Logic layer ──────────────────────────────────────────────────────────────

@Composable

fun PetOwnerAppointmentsScreen(navController: NavController) {

    var appointments by remember { mutableStateOf<List<Appointment>>(emptyList()) }
    var petNames by remember { mutableStateOf<Map<String, String>>(emptyMap()) }
    val context = androidx.compose.ui.platform.LocalContext.current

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

            GetAppointmentData.expireOverdue()
            appointments = GetAppointmentData.getAppointmentsForOwner(profile.id, reportFailure = true)
            // Pet names label each card; a failed lookup just leaves the name off.
            petNames = runCatching { GetPetData.getPetsForOwner(profile.id) }.getOrDefault(emptyList())
                .mapNotNull { pet -> pet.id?.let { it to pet.name } }.toMap()
            com.jcm.vetterment.reminders.AppointmentReminders.sync(context, appointments, petNames)

        } catch (e: Exception) {

            e.printStackTrace()

            errorMessage = "Unable to load appointments."

        } finally {

            isLoading = false

        }

    }



    PetOwnerAppointmentsContent(

        navController = navController,

        appointments = appointments,
        petNames = petNames,

        isLoading = isLoading,

        errorMessage = errorMessage,

        onAppointmentClick = {

            it.id?.let { id -> navController.navigate(PetOwnerRoutes.appointmentDetail(id)) }

        },

        onBookClick = {

            navController.navigate(PetOwnerRoutes.BookAppointment)

        }

    )

}



// ─── UI layer ─────────────────────────────────────────────────────────────────

@Composable

fun PetOwnerAppointmentsContent(

    navController: NavController,

    appointments: List<Appointment>,
    petNames: Map<String, String> = emptyMap(),

    isLoading: Boolean,

    errorMessage: String,

    onAppointmentClick: (Appointment) -> Unit,

    onBookClick: () -> Unit

) {

    var query by rememberSaveable { mutableStateOf("") }
    var type by rememberSaveable { mutableStateOf("All types") }
    var status by rememberSaveable { mutableStateOf("All statuses") }
    val filtered = appointments.filter {
        (type == "All types" || it.appointment_type == type) &&
            (status == "All statuses" || it.status == status) &&
            matchesSearch(query, petNames[it.pet_id], it.appointment_type, it.status, it.appointment_date, it.reason)
    }
    var visible by remember(query, type, status) { mutableIntStateOf(25) }
    val page = filtered.sortedBy { it.status in listOf("COMPLETED", "CANCELLED", "NO_SHOW") }.take(visible)
    // Section ordering: action-needed first, historical last

    // Missed visits the owner can still act on (reschedule or cancel).
    val missed = page.filter { it.isExpired }.sortedBy { it.reschedule_deadline }

    val upcoming = page.filter {

        it.status in listOf("PENDING", "CONFIRMED", "RESCHEDULED", "CHECKED_IN")

    }.sortedWith(compareBy({ it.appointment_date }, { it.appointment_time }))



    val past = page.filter {

        it.status in listOf("COMPLETED", "CANCELLED", "NO_SHOW")

    }.sortedByDescending { it.appointment_date }



    PetOwnerScaffold(

        navController = navController,

        floatingActionButton = {

            ExtendedFloatingActionButton(
                onClick = onBookClick,
                icon = { Icon(Icons.Filled.CalendarMonth, contentDescription = null) },
                text = { Text("Book Appointment") },
                containerColor = PrimaryGreen,
                contentColor = White
            )

        }

    ) { innerPadding ->

        Column(

            modifier = Modifier

                .fillMaxSize()

                .padding(innerPadding)

                .padding(horizontal = 16.dp, vertical = 16.dp)

        ) {

            Text("Appointments", style = MaterialTheme.typography.headlineMedium)
            ListSearch(query, { query = it }, "Search pet or appointment")
            ListFilters(listOf("All types") + appointments.map { it.appointment_type }.distinct(), type) { type = it }
            ListFilters(listOf("All statuses") + appointments.map { it.status }.distinct(), status) { status = it }
            if (appointments.isNotEmpty() && filtered.isEmpty() && !isLoading && errorMessage.isBlank()) {
                ListStatus(false, "", true, "No appointments match these filters.")
                return@PetOwnerScaffold
            }

            Spacer(modifier = Modifier.height(12.dp))



            if (isLoading || errorMessage.isNotBlank()) {
                ListStatus(isLoading, errorMessage, false, "")
                return@PetOwnerScaffold
            }



            if (appointments.isEmpty()) {

                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {

                    Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(12.dp)) {

                        Text(

                            "No appointments yet.",

                            style = MaterialTheme.typography.bodyMedium,

                            color = MaterialTheme.colorScheme.onSurfaceVariant

                        )

                        Text(
                            "Book a consultation, confinement or surgery visit for your pet.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )

                        Button(onClick = onBookClick) {
                            Text("Book Appointment")
                        }

                    }

                }

                return@PetOwnerScaffold

            }



            LazyColumn(

                verticalArrangement = Arrangement.spacedBy(8.dp),

                contentPadding = PaddingValues(bottom = 80.dp)

            ) {

                if (missed.isNotEmpty()) {
                    item { OwnerApptSectionHeader("Missed visits", missed.size) }
                    items(missed) { appt ->
                        com.jcm.vetterment.features.components.MissedVisitBanner(
                            appointment = appt,
                            petName = petNames[appt.pet_id],
                            onClick = { onAppointmentClick(appt) }
                        )
                    }
                    item { Spacer(Modifier.height(4.dp)) }
                }

                if (upcoming.isNotEmpty()) {

                    item { OwnerApptSectionHeader("Upcoming", upcoming.size) }

                    items(upcoming) { appt ->

                        OwnerAppointmentCard(

                            appointment = appt,

                            petName = petNames[appt.pet_id],

                            onClick = { onAppointmentClick(appt) }

                        )

                    }

                    item { Spacer(Modifier.height(4.dp)) }

                }

                if (past.isNotEmpty()) {

                    item { OwnerApptSectionHeader("Past", past.size) }

                    items(past) { appt ->

                        OwnerAppointmentCard(

                            appointment = appt,

                            petName = petNames[appt.pet_id],

                            onClick = { onAppointmentClick(appt) }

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

private fun OwnerApptSectionHeader(title: String, count: Int) {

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

fun OwnerAppointmentCard(appointment: Appointment, petName: String? = null, onClick: () -> Unit) {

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

                petName?.let {
                    Text(it, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
                }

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

                // Initial doctor's fee: paid with PayPal for owner bookings,
                // at the clinic for clinic-made bookings (vet follow-ups).
                if (appointment.status !in listOf("CANCELLED", "NO_SHOW")) {
                    val feePlace = if (appointment.payment_status == Appointment.PAYMENT_NOT_REQUIRED) "at clinic" else "PayPal"
                    Text(
                        text = "Doctor's fee: ₱${GetAppointmentData.doctorFee(appointment.appointment_type)} ($feePlace)",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.primary
                    )
                }
                // PayPal payment state (owner bookings only)
                if (appointment.payment_status != Appointment.PAYMENT_NOT_REQUIRED) {
                    Spacer(modifier = Modifier.height(4.dp))
                    PaymentStatusChip(appointment)
                }

            }

            OwnerAppointmentStatusChip(status = appointment.status)

        }

    }

}



@Composable

fun OwnerAppointmentStatusChip(status: String) {

    val containerColor = when (status) {

        "PENDING"     -> MaterialTheme.colorScheme.secondaryContainer

        "CONFIRMED"   -> MaterialTheme.colorScheme.primaryContainer

        "CHECKED_IN"  -> MaterialTheme.colorScheme.tertiaryContainer

        "COMPLETED"   -> MaterialTheme.colorScheme.tertiaryContainer

        "RESCHEDULED" -> MaterialTheme.colorScheme.secondaryContainer

        Appointment.STATUS_EXPIRED -> com.jcm.vetterment.features.components.expiredContainerColor()

        "CANCELLED",

        "NO_SHOW"     -> MaterialTheme.colorScheme.errorContainer

        else          -> MaterialTheme.colorScheme.surfaceVariant

    }

    val contentColor = when (status) {

        "PENDING"     -> MaterialTheme.colorScheme.onSecondaryContainer

        "CONFIRMED"   -> MaterialTheme.colorScheme.onPrimaryContainer

        "CHECKED_IN"  -> MaterialTheme.colorScheme.onTertiaryContainer

        "COMPLETED"   -> MaterialTheme.colorScheme.onTertiaryContainer

        "RESCHEDULED" -> MaterialTheme.colorScheme.onSecondaryContainer

        Appointment.STATUS_EXPIRED -> com.jcm.vetterment.features.components.expiredContentColor()

        "CANCELLED",

        "NO_SHOW"     -> MaterialTheme.colorScheme.onErrorContainer

        else          -> MaterialTheme.colorScheme.onSurfaceVariant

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

