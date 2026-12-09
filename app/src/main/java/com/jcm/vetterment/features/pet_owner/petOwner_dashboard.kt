package com.jcm.vetterment.features.pet_owner

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.navigation.NavController
import com.jcm.vetterment.features.components.RequestReminderPermission
import com.jcm.vetterment.features.data_models.Appointment
import com.jcm.vetterment.features.data_models.Case
import com.jcm.vetterment.features.data_models.Prescription
import com.jcm.vetterment.reminders.PrescriptionReminders
import com.jcm.vetterment.supabase.PrescriptionSchedule
import androidx.compose.ui.platform.LocalContext
import com.jcm.vetterment.features.data_models.Pet
import com.jcm.vetterment.features.data_models.Profile
import com.jcm.vetterment.features.data_models.Vaccination
import com.jcm.vetterment.navigation.PetOwnerRoutes
import com.jcm.vetterment.supabase.GetAppointmentData
import com.jcm.vetterment.supabase.GetCaseData
import com.jcm.vetterment.supabase.GetPetData
import com.jcm.vetterment.supabase.GetProfileData
import com.jcm.vetterment.supabase.GetVaccinationData
import com.jcm.vetterment.supabase.VaccineSchedule
import com.jcm.vetterment.supabase.isActiveMedicalCase
import com.jcm.vetterment.supabase.medicalCaseStatusLabel
import kotlinx.coroutines.launch

// ─── Logic layer ──────────────────────────────────────────────────────────────

@Composable
fun PetOwner_Dashboard(navController: NavController) {
    var profile by remember { mutableStateOf<Profile?>(null) }
    var pets by remember { mutableStateOf<List<Pet>>(emptyList()) }
    var appointments by remember { mutableStateOf<List<Appointment>>(emptyList()) }
    var activeCases by remember { mutableStateOf<List<Pair<Case, Pet?>>>(emptyList()) }
    var casesError by remember { mutableStateOf("") }
    var isLoading by remember { mutableStateOf(true) }
    var errorMessage by remember { mutableStateOf("") }
    var medications by remember { mutableStateOf<List<Pair<Prescription, Pet?>>>(emptyList()) }
    val context = LocalContext.current
    var vaccinationReminders by remember { mutableStateOf<List<Pair<Vaccination, Pet>>>(emptyList()) }
    var followUpRequests by remember { mutableStateOf<List<com.jcm.vetterment.features.data_models.FollowUpRequest>>(emptyList()) }
    val scope = rememberCoroutineScope()

    LaunchedEffect(Unit) {
        isLoading = true
        errorMessage = ""
        try {
            val currentProfile = GetProfileData.getCurrentProfile()
            profile = currentProfile

            if (currentProfile != null) {
                val ownedPets = GetPetData.getPetsForOwner(currentProfile.id)
                pets = ownedPets
                // Missed visits become EXPIRED (and lapsed ones CANCELLED) before listing.
                GetAppointmentData.expireOverdue()
                appointments = GetAppointmentData.getAppointmentsForOwner(currentProfile.id)
                // Visit / missed-visit / refund reminders on this phone.
                com.jcm.vetterment.reminders.AppointmentReminders.sync(
                    context, appointments, ownedPets.mapNotNull { p -> p.id?.let { it to p.name } }.toMap()
                )

                // Vet's follow-up visit requests (in-app notice; empty if not set up yet).
                // Seen ones stay as a reminder until their come-back date passes.
                val today = com.jcm.vetterment.supabase.clinicDate()
                followUpRequests = com.jcm.vetterment.supabase.FollowUpData.openRequestsForOwner(currentProfile.id)
                    .filter { it.status == com.jcm.vetterment.features.data_models.FollowUpRequest.STATUS_REQUESTED || (it.due_date ?: "") >= today }

                // Cases load on their own so a failure shows a message here
                // instead of hiding the whole dashboard or reading as "no cases".
                casesError = ""
                try {
                    val cases = mutableListOf<Pair<Case, Pet?>>()
                    ownedPets.forEach { pet ->
                        val petId = pet.id ?: return@forEach
                        GetCaseData.getCasesForPet(petId, reportFailure = true)
                            .filter { it.isActiveMedicalCase() }
                            .forEach { case -> cases.add(case to pet) }
                    }
                    activeCases = cases
                } catch (e: kotlinx.coroutines.CancellationException) {
                    throw e
                } catch (e: Exception) {
                    e.printStackTrace()
                    activeCases = emptyList()
                    casesError = "Couldn't load your pets' treatment updates. Reopen this screen to try again."
                }

                // Today's medicines from prescriptions; also refreshes this phone's dose reminders.
                val petsByIdForRx = ownedPets.mapNotNull { p -> p.id?.let { it to p } }.toMap()
                // A failed load returns null and leaves the reminders armed.
                val prescriptions = PrescriptionReminders.refresh(context, ownedPets).orEmpty()
                medications = prescriptions
                    .filter { PrescriptionSchedule.isActiveOn(it) }
                    .sortedBy { PrescriptionSchedule.localTimes(it).firstOrNull() ?: java.time.LocalTime.MAX }
                    .map { it to petsByIdForRx[it.pet_id] }

                // Vaccination reminders: latest dose of each vaccine that is overdue or due soon
                val petsById = ownedPets.mapNotNull { p -> p.id?.let { it to p } }.toMap()
                val doses = GetVaccinationData.getVaccinationsForPets(petsById.keys.toList())
                vaccinationReminders = doses
                    .groupBy { it.pet_id }
                    .flatMap { (petId, petDoses) ->
                        val pet = petsById[petId] ?: return@flatMap emptyList()
                        VaccineSchedule.reminders(petDoses).map { it to pet }
                    }
                    .sortedBy { it.first.next_due_date ?: "" }
            } else {
                errorMessage = "Unable to load profile."
            }
        } catch (e: Exception) {
            e.printStackTrace()
            errorMessage = "Unable to load dashboard."
        } finally {
            isLoading = false
        }
    }

    val upcomingAppointments = appointments
        .filter { it.status in listOf("PENDING", "CONFIRMED", "CHECKED_IN", "RESCHEDULED") }
        .sortedWith(compareBy({ it.appointment_date }, { it.appointment_time }))

    val petNamesById = pets.mapNotNull { p -> p.id?.let { it to p.name } }.toMap()
    val missedVisits = appointments.filter { it.isExpired }.sortedBy { it.reschedule_deadline }
    val pendingRefunds = appointments.filter { it.isRefundRequested }

    // One-time pop-up the first time the owner opens the app after a visit expires.
    var popupFor by remember { mutableStateOf<Appointment?>(null) }
    LaunchedEffect(missedVisits) {
        if (popupFor == null) {
            popupFor = missedVisits.firstOrNull { appt ->
                appt.id?.let { com.jcm.vetterment.reminders.AppointmentReminders.shouldShowExpiredPopup(context, it) } == true
            }
        }
    }
    popupFor?.let { appt ->
        val dismiss = {
            appt.id?.let { com.jcm.vetterment.reminders.AppointmentReminders.markExpiredPopupShown(context, it) }
            popupFor = null
        }
        AlertDialog(
            onDismissRequest = dismiss,
            title = { Text("Missed visit") },
            text = {
                Text(
                    buildString {
                        append("${petNamesById[appt.pet_id] ?: "Your pet"} wasn't brought in by ")
                        append("${Appointment.CLINIC_CUTOFF_LABEL} on ${com.jcm.vetterment.features.components.DisplayFormat.date(appt.appointment_date)}, so the booking expired. ")
                        append("Pick a new date by ${appt.rescheduleDeadlineLabel ?: "the deadline"} or it will be cancelled.")
                        if (appt.wasPaidOnline) {
                            append(" Your ${com.jcm.vetterment.features.components.doctorFeeLabel(appt)} doctor's fee carries over, so you won't be charged again.")
                            append(" If you cancel or don't reschedule in time, it's refunded to your PayPal after staff approve it.")
                        }
                    }
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    dismiss()
                    appt.id?.let { navController.navigate(PetOwnerRoutes.appointmentDetail(it)) }
                }) { Text("Reschedule") }
            },
            dismissButton = { TextButton(onClick = dismiss) { Text("Later") } }
        )
    }

    // Medicine reminders are mandatory, so ask for notification permission on the owner's home screen.
    RequestReminderPermission()

    PetOwnerDashboardContent(
        navController = navController,
        ownerName = profile?.full_name,
        isLoading = isLoading,
        errorMessage = errorMessage,
        pets = pets,
        upcomingAppointments = upcomingAppointments,
        missedVisits = missedVisits,
        pendingRefunds = pendingRefunds,
        petNamesById = petNamesById,
        activeCases = activeCases,
        casesError = casesError,
        medications = medications,
        vaccinationReminders = vaccinationReminders,
        followUpRequests = followUpRequests,
        onMarkFollowUpSeen = { request ->
            scope.launch {
                try {
                    val seen = request.id?.let { com.jcm.vetterment.supabase.FollowUpData.acknowledge(it) }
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

@Composable
fun PetOwnerDashboardContent(
    navController: NavController,
    ownerName: String?,
    isLoading: Boolean,
    errorMessage: String,
    pets: List<Pet>,
    upcomingAppointments: List<Appointment>,
    missedVisits: List<Appointment> = emptyList(),
    pendingRefunds: List<Appointment> = emptyList(),
    petNamesById: Map<String, String> = emptyMap(),
    activeCases: List<Pair<Case, Pet?>>,
    casesError: String = "",
    medications: List<Pair<Prescription, Pet?>>,
    vaccinationReminders: List<Pair<Vaccination, Pet>> = emptyList(),
    followUpRequests: List<com.jcm.vetterment.features.data_models.FollowUpRequest> = emptyList(),
    onMarkFollowUpSeen: (com.jcm.vetterment.features.data_models.FollowUpRequest) -> Unit = {}
) {
    PetOwnerScaffold(navController = navController) { innerPadding ->
        when {
            isLoading -> {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(innerPadding),
                    contentAlignment = Alignment.Center
                ) {
                    CircularProgressIndicator()
                }
            }
            errorMessage.isNotBlank() -> {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(innerPadding),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = errorMessage,
                        color = MaterialTheme.colorScheme.error
                    )
                }
            }
            else -> {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(innerPadding)
                        .padding(horizontal = 16.dp)
                        .verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(16.dp)
                ) {
                    Spacer(modifier = Modifier.height(8.dp))

                    ElevatedCard(modifier = Modifier.fillMaxWidth()) {
                        Column(modifier = Modifier.padding(16.dp)) {
                            Text(
                                text = if (!ownerName.isNullOrBlank()) "Welcome, $ownerName" else "Welcome",
                                style = MaterialTheme.typography.headlineMedium
                            )
                            Spacer(modifier = Modifier.height(4.dp))
                            Text(
                                text = "Manage your pets, appointments, and care updates in one place.",
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }

                    // Shortcuts to the all-pets records and prescriptions lists
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        FilledTonalButton(
                            onClick = { navController.navigate(PetOwnerRoutes.Cases) },
                            modifier = Modifier.weight(1f)
                        ) { Text("Medical Records") }
                        FilledTonalButton(
                            onClick = { navController.navigate(PetOwnerRoutes.Medications) },
                            modifier = Modifier.weight(1f)
                        ) { Text("Prescriptions") }
                    }

                    // Vet asked to see a pet again (recovery check): in-app notice only.
                    followUpRequests.forEach { request ->
                        com.jcm.vetterment.features.components.OwnerFollowUpRequestCard(
                            request = request,
                            petName = request.pet_id?.let { petNamesById[it] },
                            onOpenCase = { navController.navigate(PetOwnerRoutes.caseDetail(request.case_id)) },
                            onBookVisit = { navController.navigate(PetOwnerRoutes.BookAppointment) },
                            onMarkSeen = if (request.status == com.jcm.vetterment.features.data_models.FollowUpRequest.STATUS_REQUESTED) {
                                { onMarkFollowUpSeen(request) }
                            } else null
                        )
                    }

                    // Missed visits: reschedule within 7 days (amber banner per booking)
                    missedVisits.forEach { appt ->
                        com.jcm.vetterment.features.components.MissedVisitBanner(
                            appointment = appt,
                            petName = petNamesById[appt.pet_id],
                            onClick = { appt.id?.let { navController.navigate(PetOwnerRoutes.appointmentDetail(it)) } }
                        )
                    }

                    // Refunds waiting for staff approval
                    pendingRefunds.forEach { appt ->
                        OutlinedCard(
                            modifier = Modifier.fillMaxWidth(),
                            onClick = { appt.id?.let { navController.navigate(PetOwnerRoutes.appointmentDetail(it)) } }
                        ) {
                            Text(
                                "Refund pending: your ${com.jcm.vetterment.features.components.doctorFeeLabel(appt)} doctor's fee for " +
                                    "${petNamesById[appt.pet_id] ?: "your pet"}'s cancelled visit will be returned to your PayPal " +
                                    "once clinic staff approve it, usually within 1-2 days.",
                                modifier = Modifier.padding(16.dp),
                                style = MaterialTheme.typography.bodySmall
                            )
                        }
                    }

                    // Active Treatment Progress Banner (Confinement / Surgery)
                    if (casesError.isNotBlank()) {
                        Text(casesError, color = MaterialTheme.colorScheme.error)
                    }
                    val ongoingTreatments = activeCases.filter { (c, _) ->
                        c.case_type in listOf("CONFINEMENT", "SURGERY")
                    }
                    if (ongoingTreatments.isNotEmpty()) {
                        ongoingTreatments.forEach { (c, pet) ->
                            Card(
                                modifier = Modifier.fillMaxWidth().clickable {
                                    c.id?.let { id -> navController.navigate(PetOwnerRoutes.caseDetail(id)) }
                                },
                                colors = CardDefaults.cardColors(
                                    containerColor = MaterialTheme.colorScheme.primaryContainer
                                )
                            ) {
                                Row(
                                    modifier = Modifier.fillMaxWidth().padding(16.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Surface(
                                        modifier = Modifier.size(44.dp),
                                        shape = RoundedCornerShape(12.dp),
                                        color = MaterialTheme.colorScheme.primary
                                    ) {
                                        Box(contentAlignment = Alignment.Center) {
                                            Text(if (c.case_type == "SURGERY") "\uD83E\uDE7A" else "\uD83C\uDFE5", style = MaterialTheme.typography.titleMedium)
                                        }
                                    }
                                    Spacer(modifier = Modifier.width(12.dp))
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            text = "Treatment in Progress: ${pet?.name ?: "Your Pet"}",
                                            style = MaterialTheme.typography.titleMedium,
                                            color = MaterialTheme.colorScheme.onPrimaryContainer
                                        )
                                        Text(
                                            text = "${c.case_type.lowercase().replaceFirstChar { it.uppercase() }} • Stage: ${c.medicalCaseStatusLabel()}",
                                            style = MaterialTheme.typography.bodyMedium,
                                            color = MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.8f)
                                        )
                                        Text(
                                            text = "Tap to view treatment progress",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.primary
                                        )
                                    }
                                }
                            }
                        }
                    }
                    // My Pets section (Priority A)
                    DashboardSection(title = "My Pets") {
                        if (pets.isEmpty()) {
                            OutlinedCard(
                                modifier = Modifier.fillMaxWidth(),
                                onClick = { navController.navigate(PetOwnerRoutes.MyPets) }
                            ) {
                                Column(modifier = Modifier.padding(16.dp)) {
                                    Text(
                                        text = "No pets registered yet.",
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                    Spacer(modifier = Modifier.height(4.dp))
                                    Text(
                                        text = "Tap to add your first pet",
                                        style = MaterialTheme.typography.labelMedium,
                                        color = MaterialTheme.colorScheme.primary
                                    )
                                }
                            }
                        } else {
                            LazyRow(
                                horizontalArrangement = Arrangement.spacedBy(12.dp),
                                contentPadding = PaddingValues(vertical = 4.dp)
                            ) {
                                items(pets) { pet ->
                                    DashboardPetCard(
                                        pet = pet,
                                        onClick = {
                                            pet.id?.let { id ->
                                                navController.navigate(PetOwnerRoutes.petDetail(id))
                                            } ?: navController.navigate(PetOwnerRoutes.MyPets)
                                        }
                                    )
                                }
                            }
                        }
                    }

                    // Upcoming appointments (Priority B)
                    DashboardSection(
                        title = "Upcoming Appointments",
                        action = {
                            IconButton(onClick = { navController.navigate(PetOwnerRoutes.BookAppointment) }) {
                                Icon(
                                    imageVector = Icons.Filled.Add,
                                    contentDescription = "Book Appointment",
                                    tint = MaterialTheme.colorScheme.primary
                                )
                            }
                        }
                    ) {
                        if (upcomingAppointments.isEmpty()) {
                            OutlinedCard(
                                modifier = Modifier.fillMaxWidth(),
                                onClick = { navController.navigate(PetOwnerRoutes.BookAppointment) }
                            ) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(16.dp),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            text = "No upcoming appointments.",
                                            style = MaterialTheme.typography.bodyMedium,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                        Spacer(modifier = Modifier.height(2.dp))
                                        Text(
                                            text = "Book an appointment",
                                            style = MaterialTheme.typography.titleSmall,
                                            color = MaterialTheme.colorScheme.primary
                                        )
                                    }
                                    FilledIconButton(
                                        onClick = { navController.navigate(PetOwnerRoutes.BookAppointment) },
                                        colors = IconButtonDefaults.filledIconButtonColors(
                                            containerColor = MaterialTheme.colorScheme.primaryContainer,
                                            contentColor = MaterialTheme.colorScheme.onPrimaryContainer
                                        )
                                    ) {
                                        Icon(
                                            imageVector = Icons.Filled.Add,
                                            contentDescription = "Book Appointment"
                                        )
                                    }
                                }
                            }
                        } else {
                            upcomingAppointments.take(3).forEach { appt ->
                                val matchingPet = pets.find { it.id == appt.pet_id }
                                DashboardAppointmentCard(
                                    appointment = appt,
                                    petName = matchingPet?.name ?: "Pet",
                                    onClick = {
                                        appt.id?.let { id ->
                                            navController.navigate(PetOwnerRoutes.appointmentDetail(id))
                                        } ?: navController.navigate(PetOwnerRoutes.Appointments)
                                    }
                                )
                            }
                        }
                    }

                    // Vaccination Reminders (Priority C)
                    DashboardSection(title = "Vaccination Reminders") {
                        if (vaccinationReminders.isEmpty()) {
                            ElevatedCard(modifier = Modifier.fillMaxWidth()) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(16.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    VaccinationReminderIcon()
                                    Spacer(modifier = Modifier.width(12.dp))
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            text = "No vaccinations due soon.",
                                            style = MaterialTheme.typography.bodyMedium,
                                            color = MaterialTheme.colorScheme.onSurface
                                        )
                                        Text(
                                            text = "A reminder will appear here ${VaccineSchedule.DUE_SOON_DAYS} days before a pet's vaccination is due.",
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                    }
                                }
                            }
                        } else {
                            vaccinationReminders.forEach { (dose, pet) ->
                                ElevatedCard(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clickable {
                                            pet.id?.let { navController.navigate(PetOwnerRoutes.petDetail(it)) }
                                        }
                                ) {
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(16.dp),
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        VaccinationReminderIcon()
                                        Spacer(modifier = Modifier.width(12.dp))
                                        Column(modifier = Modifier.weight(1f)) {
                                            Text(
                                                text = "${pet.name}: ${dose.vaccine_name}",
                                                style = MaterialTheme.typography.titleSmall,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis
                                            )
                                            Text(
                                                text = "Due ${VaccineSchedule.displayDate(dose.next_due_date)}",
                                                style = MaterialTheme.typography.bodySmall,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant
                                            )
                                        }
                                        Spacer(modifier = Modifier.width(8.dp))
                                        com.jcm.vetterment.features.components.VaccinationStatusBadge(
                                            VaccineSchedule.statusOf(dose)
                                        )
                                    }
                                }
                            }
                        }
                    }

                    // Today's Medications (Priority D)
                    DashboardSection(title = "Today's Medicines") {
                        if (medications.isEmpty()) {
                            OutlinedCard(modifier = Modifier.fillMaxWidth()) {
                                Column(modifier = Modifier.padding(16.dp)) {
                                    Text(
                                        text = "No medicines to give today.",
                                        style = MaterialTheme.typography.titleMedium,
                                        color = MaterialTheme.colorScheme.onSurface
                                    )
                                    Spacer(modifier = Modifier.height(4.dp))
                                    Text(
                                        text = "Medicines your veterinarian prescribes will show here with their times.",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                            }
                        } else {
                            medications.take(3).forEach { (med, pet) ->
                                DashboardMedicationCard(medication = med, pet = pet)
                                Spacer(modifier = Modifier.height(8.dp))
                            }
                            if (medications.size > 3) {
                                TextButton(onClick = { navController.navigate(PetOwnerRoutes.Medications) }) {
                                    Text("See all ${medications.size} medicines")
                                }
                            }
                        }
                    }

                    Spacer(modifier = Modifier.height(24.dp))
                }
            }
        }
    }
}

// ─── Helpers ──────────────────────────────────────────────────────────────────

@Composable
private fun DashboardSection(
    title: String,
    action: (@Composable () -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit
) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.primary
            )
            action?.invoke()
        }
        content()
    }
}

@Composable
private fun DashboardPetCard(
    pet: Pet,
    onClick: () -> Unit
) {
    ElevatedCard(
        modifier = Modifier
            .width(130.dp)
            .height(140.dp),
        onClick = onClick
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(12.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center
        ) {
            Surface(
                modifier = Modifier.size(40.dp),
                shape = CircleShape,
                color = MaterialTheme.colorScheme.primaryContainer
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Text(
                        text = if (!pet.photo_url.isNullOrBlank()) {
                            pet.photo_url
                        } else {
                            when (pet.species.uppercase()) {
                                "DOG" -> "\uD83D\uDC36"
                                "CAT" -> "\uD83D\uDC31"
                                else  -> "\uD83D\uDC3E"
                            }
                        },
                        style = MaterialTheme.typography.titleMedium
                    )
                }
            }

            Spacer(modifier = Modifier.height(6.dp))

            Text(
                text = pet.name,
                style = MaterialTheme.typography.titleMedium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )

            if (!pet.nickname.isNullOrBlank()) {
                Text(
                    text = "\"${pet.nickname}\"",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }

            Text(
                text = pet.breed?.takeIf { it.isNotBlank() }
                    ?: pet.species.lowercase().replaceFirstChar { it.uppercase() },
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

@Composable
private fun DashboardAppointmentCard(
    appointment: Appointment,
    petName: String,
    onClick: () -> Unit
) {
    ElevatedCard(
        modifier = Modifier
            .fillMaxWidth()
            .clickable { onClick() }
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "$petName \u2022 ${
                        appointment.appointment_type
                            .lowercase()
                            .replace("_", " ")
                            .replaceFirstChar { it.uppercase() }
                    }",
                    style = MaterialTheme.typography.titleMedium
                )
                Spacer(modifier = Modifier.height(4.dp))
                Text(
                    text = appointment.visitDateLabel,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                appointment.reason?.takeIf { it.isNotBlank() }?.let { reason ->
                    Spacer(modifier = Modifier.height(2.dp))
                    Text(
                        text = reason,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
            AssistChip(
                onClick = onClick,
                label = {
                    Text(
                        appointment.status
                            .split("_")
                            .joinToString(" ") { word ->
                                word.lowercase().replaceFirstChar { it.uppercase() }
                            }
                    )
                }
            )
        }
    }
}

@Composable
private fun DashboardMedicationCard(
    medication: Prescription,
    pet: Pet?
) {
    ElevatedCard(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f)) {
                val timeLabel = PrescriptionSchedule.timesLabel(medication)
                Text(
                    text = timeLabel,
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.primary
                )
                Spacer(modifier = Modifier.height(2.dp))
                Text(
                    text = "${medication.medicine_name} (${medication.dose})",
                    style = MaterialTheme.typography.titleMedium
                )
                Text(
                    text = "For ${pet?.name ?: "Pet"}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            Surface(
                modifier = Modifier.size(36.dp),
                shape = CircleShape,
                color = MaterialTheme.colorScheme.secondaryContainer
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Text("\uD83D\uDC8A", style = MaterialTheme.typography.bodyMedium)
                }
            }
        }
    }
}

@Composable
private fun VaccinationReminderIcon() {
    Surface(
        modifier = Modifier.size(44.dp),
        shape = RoundedCornerShape(12.dp),
        color = MaterialTheme.colorScheme.tertiaryContainer
    ) {
        Box(contentAlignment = Alignment.Center) {
            Text("\uD83D\uDC89", style = MaterialTheme.typography.titleMedium)
        }
    }
}
