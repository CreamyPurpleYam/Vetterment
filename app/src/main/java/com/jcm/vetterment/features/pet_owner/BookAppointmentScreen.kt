package com.jcm.vetterment.features.pet_owner

import androidx.activity.compose.BackHandler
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
import com.jcm.vetterment.features.components.DatePickerField
import com.jcm.vetterment.features.components.SubmissionProgress
import com.jcm.vetterment.features.data_models.Appointment
import com.jcm.vetterment.features.data_models.ClinicHours
import com.jcm.vetterment.features.data_models.Pet
import com.jcm.vetterment.features.data_models.Profile
import com.jcm.vetterment.features.data_models.Roles
import com.jcm.vetterment.features.data_models.VetSchedule
import com.jcm.vetterment.features.data_models.VetShifts
import com.jcm.vetterment.supabase.DAILY_LIMIT_FULL_MESSAGE
import com.jcm.vetterment.supabase.DailyLimitReachedException
import com.jcm.vetterment.supabase.GetAppointmentData
import com.jcm.vetterment.supabase.GetPetData
import com.jcm.vetterment.supabase.GetProfileData
import com.jcm.vetterment.supabase.GetScheduleData
import com.jcm.vetterment.supabase.earliestBookingDate
import com.jcm.vetterment.supabase.validateBookingDate
import kotlinx.coroutines.launch

// ─── Logic layer ──────────────────────────────────────────────────────────────

@Composable
fun BookAppointmentScreen(navController: NavController) {
    var pets by remember { mutableStateOf<List<Pet>>(emptyList()) }
    var ownerId by remember { mutableStateOf("") }
    var isLoadingPets by remember { mutableStateOf(true) }
    var isSubmitting by remember { mutableStateOf(false) }
    var errorMessage by remember { mutableStateOf("") }
    var successMessage by remember { mutableStateOf("") }
    val coroutineScope = rememberCoroutineScope()

    var selectedPet by remember { mutableStateOf<Pet?>(null) }
    var date by remember { mutableStateOf("") }
    var appointmentType by remember { mutableStateOf(GetAppointmentData.APPOINTMENT_TYPES.first()) }
    var reason by remember { mutableStateOf("") }

    // On-duty roster for the chosen day (informational only)
    var onDuty by remember { mutableStateOf<List<Pair<Profile, VetSchedule>>>(emptyList()) }
    var isLoadingDuty by remember { mutableStateOf(false) }
    var onDutyError by remember { mutableStateOf(false) }

    // Clinic-wide slots already taken on the chosen day (null = unknown)
    var slotsTaken by remember { mutableStateOf<Int?>(null) }
    var isLoadingSlots by remember { mutableStateOf(false) }
    var slotsRefresh by remember { mutableStateOf(0) }

    LaunchedEffect(date, slotsRefresh) {
        slotsTaken = null
        if (date.isBlank() || validateBookingDate(date.trim()) != null) return@LaunchedEffect
        isLoadingSlots = true
        slotsTaken = GetAppointmentData.getSlotsTaken(date.trim())
        isLoadingSlots = false
    }
    val isDateFull = (slotsTaken ?: 0) >= GetAppointmentData.DAILY_BOOKING_LIMIT

    LaunchedEffect(date) {
        if (date.isBlank()) {
            onDuty = emptyList()
            onDutyError = false
            return@LaunchedEffect
        }
        isLoadingDuty = true
        onDutyError = false
        try {
            onDuty = GetScheduleData.getOnDutyForDate(date.trim())
        } catch (e: Exception) {
            e.printStackTrace()
            onDuty = emptyList()
            onDutyError = true
        } finally {
            isLoadingDuty = false
        }
    }

    LaunchedEffect(Unit) {
        try {
            val profile = GetProfileData.getCurrentProfile() ?: return@LaunchedEffect
            ownerId = profile.id
            pets = GetPetData.getPetsForOwner(profile.id)
        } catch (e: Exception) {
            e.printStackTrace()
            errorMessage = "Unable to load your pets."
        } finally {
            isLoadingPets = false
        }
    }

    BackHandler(enabled = isSubmitting) {}
    BookAppointmentContent(
        pets = pets,
        isLoadingPets = isLoadingPets,
        isSubmitting = isSubmitting,
        errorMessage = errorMessage,
        successMessage = successMessage,
        selectedPet = selectedPet,
        date = date,
        appointmentType = appointmentType,
        reason = reason,
        onDuty = onDuty,
        isLoadingDuty = isLoadingDuty,
        onDutyError = onDutyError,
        slotsTaken = slotsTaken,
        isLoadingSlots = isLoadingSlots,
        isDateFull = isDateFull,
        onPetSelect = { selectedPet = it },
        onDateChange = {
            date = it
            if (errorMessage == DAILY_LIMIT_FULL_MESSAGE) errorMessage = ""
        },
        onTypeChange = { appointmentType = it },
        onReasonChange = { reason = it },
        onBackClick = { if (!isSubmitting) navController.popBackStack() },
        onSubmit = {
            if (isSubmitting) return@BookAppointmentContent
            val pet = selectedPet
            if (pet?.id == null) {
                errorMessage = "Please select a pet."
                return@BookAppointmentContent
            }
            if (date.isBlank()) {
                errorMessage = "Please select a date."
                return@BookAppointmentContent
            }
            val dateError = validateBookingDate(date.trim())
            if (dateError != null) {
                errorMessage = dateError
                return@BookAppointmentContent
            }
            if (isDateFull) {
                errorMessage = DAILY_LIMIT_FULL_MESSAGE
                return@BookAppointmentContent
            }
            isSubmitting = true
            errorMessage = ""
            coroutineScope.launch {
                try {
                    val appt = Appointment(
                        pet_id = pet.id,
                        owner_id = ownerId,
                        appointment_type = appointmentType,
                        appointment_date = date.trim(),
                        appointment_time = Appointment.DATE_ONLY_TIME,
                        status = "CONFIRMED",
                        reason = reason.trim().takeIf { it.isNotBlank() }
                    )
                    val result = GetAppointmentData.createAppointment(appt)
                    if (result != null) {
                        successMessage = "Appointment booked. The doctor’s fee is payable at the clinic."
                    } else {
                        errorMessage = "Couldn’t book the appointment. Check your details and try again."
                    }
                } catch (_: DailyLimitReachedException) {
                    // Someone else took the last slot first; refresh the count.
                    errorMessage = DAILY_LIMIT_FULL_MESSAGE
                    slotsRefresh++
                } catch (_: IllegalArgumentException) {
                    errorMessage = "Choose tomorrow or a later date."
                } catch (e: Exception) {
                    if (e is kotlinx.coroutines.CancellationException) throw e
                    e.printStackTrace()
                    errorMessage = "Couldn’t book the appointment. Try again."
                } finally {
                    isSubmitting = false
                }
            }
        }
    )
}

// ─── UI layer ─────────────────────────────────────────────────────────────────

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun BookAppointmentContent(
    pets: List<Pet>,
    isLoadingPets: Boolean,
    isSubmitting: Boolean,
    errorMessage: String,
    successMessage: String,
    selectedPet: Pet?,
    date: String,
    appointmentType: String,
    reason: String,
    onDuty: List<Pair<Profile, VetSchedule>>,
    isLoadingDuty: Boolean,
    onDutyError: Boolean,
    slotsTaken: Int?,
    isLoadingSlots: Boolean,
    isDateFull: Boolean,
    onPetSelect: (Pet) -> Unit,
    onDateChange: (String) -> Unit,
    onTypeChange: (String) -> Unit,
    onReasonChange: (String) -> Unit,
    onBackClick: () -> Unit,
    onSubmit: () -> Unit
) {
    var petMenuExpanded by remember { mutableStateOf(false) }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Book Appointment") },
                navigationIcon = {
                    IconButton(onClick = onBackClick, enabled = !isSubmitting) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back")
                    }
                }
            )
        }
    ) { innerPadding ->

        if (successMessage.isNotBlank()) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding)
                    .padding(24.dp),
                contentAlignment = Alignment.Center
            ) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(
                        text = "✓",
                        style = MaterialTheme.typography.displayMedium,
                        color = MaterialTheme.colorScheme.primary
                    )
                    Spacer(modifier = Modifier.height(16.dp))
                    Text(
                        text = successMessage,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Spacer(modifier = Modifier.height(24.dp))
                    Button(onClick = onBackClick) {
                        Text("Back to Appointments")
                    }
                }
            }
            return@Scaffold
        }

        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .padding(horizontal = 16.dp)
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Spacer(modifier = Modifier.height(8.dp))

            if (errorMessage.isNotBlank()) {
                Text(errorMessage, color = MaterialTheme.colorScheme.error)
            }

            // ── Pet selector ──────────────────────────────────────────────
            Text("Select Pet", style = MaterialTheme.typography.labelLarge)

            if (isLoadingPets) {
                CircularProgressIndicator(modifier = Modifier.size(24.dp))
            } else {
                ExposedDropdownMenuBox(
                    expanded = petMenuExpanded,
                    onExpandedChange = { petMenuExpanded = it }
                ) {
                    OutlinedTextField(
                        value = selectedPet?.name ?: "",
                        onValueChange = {},
                        readOnly = true,
                        label = { Text("Pet") },
                        trailingIcon = {
                            ExposedDropdownMenuDefaults.TrailingIcon(expanded = petMenuExpanded)
                        },
                        modifier = Modifier
                            .fillMaxWidth()
                            .menuAnchor()
                    )
                    ExposedDropdownMenu(
                        expanded = petMenuExpanded,
                        onDismissRequest = { petMenuExpanded = false }
                    ) {
                        pets.forEach { pet ->
                            DropdownMenuItem(
                                text = { Text(pet.name) },
                                onClick = {
                                    onPetSelect(pet)
                                    petMenuExpanded = false
                                }
                            )
                        }
                    }
                }
            }

            // ── Appointment Type (Fixed: Consultation) ────────────────────
            Text("Appointment Type", style = MaterialTheme.typography.labelLarge)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                GetAppointmentData.APPOINTMENT_TYPES.forEach { type ->
                    FilterChip(
                        selected = appointmentType == type,
                        onClick = { onTypeChange(type) },
                        enabled = !isSubmitting,
                        label = { Text(type.lowercase().replaceFirstChar { it.uppercase() }) }
                    )
                }
            }

            // ── Doctor Fee ────────────────────────────────────────────────
            OutlinedCard(
                modifier = Modifier.fillMaxWidth(),
                colors = CardDefaults.cardColors(
                    containerColor = MaterialTheme.colorScheme.primaryContainer
                )
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(16.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column {
                        Text("Doctor's Fee", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onPrimaryContainer)
                        Text("₱${GetAppointmentData.doctorFee(appointmentType)}",
                            style = MaterialTheme.typography.headlineSmall, color = MaterialTheme.colorScheme.onPrimaryContainer)
                    }
                    Text(
                        "Payable at clinic",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onPrimaryContainer
                    )
                }
            }

            // ── Date and time ─────────────────────────────────────────────
            Text("Visit Date", style = MaterialTheme.typography.labelLarge)

            DatePickerField(
                value = date,
                label = "Visit Date",
                errorMessage = date.takeIf { it.isNotBlank() }?.let(::validateBookingDate).orEmpty(),
                onValueChange = onDateChange,
                enabled = !isSubmitting,
                minimumDate = ::earliestBookingDate
            )

            // ── Daily slots (clinic-wide limit) ───────────────────────────
            if (date.isNotBlank() && validateBookingDate(date) == null) {
                SlotsCard(
                    slotsTaken = slotsTaken,
                    isLoading = isLoadingSlots,
                    isFull = isDateFull
                )
            }

            // ── Veterinarians on duty (informational) ─────────────────────
            if (date.isNotBlank()) {
                OnDutyCard(
                    date = date,
                    onDuty = onDuty,
                    isLoading = isLoadingDuty,
                    isError = onDutyError
                )
            }

            // ── Booking Policy Notice ─────────────────────────────────────
            OutlinedCard(
                modifier = Modifier.fillMaxWidth(),
                colors = CardDefaults.outlinedCardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)
            ) {
                Text(
                    "Appointments are date-based and do not guarantee a specific consultation time or queue priority. Patients are accommodated on a first-come, first-served basis.",
                    modifier = Modifier.padding(16.dp),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }

            // ── Reason ────────────────────────────────────────────────────
            Text("Reason / Notes", style = MaterialTheme.typography.labelLarge)

            OutlinedTextField(
                value = reason,
                onValueChange = onReasonChange,
                label = { Text("Reason (optional)") },
                modifier = Modifier.fillMaxWidth(),
                minLines = 3,
                maxLines = 5
            )

            Spacer(modifier = Modifier.height(8.dp))

            Button(
                onClick = onSubmit,
                modifier = Modifier.fillMaxWidth(),
                enabled = !isSubmitting && !isDateFull
            ) {
                if (isSubmitting) SubmissionProgress("Booking appointment…") else Text("Book Appointment")
            }

            Spacer(modifier = Modifier.height(24.dp))
        }
    }
}

// ─── Functions ────────────────────────────────────────────────────────────────

@Composable
private fun SlotsCard(
    slotsTaken: Int?,
    isLoading: Boolean,
    isFull: Boolean
) {
    val limit = GetAppointmentData.DAILY_BOOKING_LIMIT
    OutlinedCard(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.outlinedCardColors(
            containerColor = if (isFull) MaterialTheme.colorScheme.errorContainer
            else MaterialTheme.colorScheme.surface
        )
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            when {
                isLoading -> Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                    Text(
                        "Checking available slots…",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                slotsTaken == null -> Text(
                    "Couldn't check available slots. The clinic accepts up to $limit bookings a day.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                else -> {
                    Text(
                        "${slotsTaken.coerceAtMost(limit)} of $limit slots taken",
                        style = MaterialTheme.typography.titleSmall,
                        color = if (isFull) MaterialTheme.colorScheme.onErrorContainer
                        else MaterialTheme.colorScheme.onSurface
                    )
                    LinearProgressIndicator(
                        progress = { (slotsTaken.toFloat() / limit).coerceIn(0f, 1f) },
                        modifier = Modifier.fillMaxWidth()
                    )
                    if (isFull) {
                        Text(
                            "This day is full. Please pick another date.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onErrorContainer
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun OnDutyCard(
    date: String,
    onDuty: List<Pair<Profile, VetSchedule>>,
    isLoading: Boolean,
    isError: Boolean
) {
    OutlinedCard(modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Text(
                text = "Veterinarians on Duty — $date",
                style = MaterialTheme.typography.labelLarge
            )
            when {
                isLoading -> {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(16.dp),
                            strokeWidth = 2.dp
                        )
                        Text(
                            text = "Checking the duty roster…",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
                isError -> {
                    Text(
                        text = "Couldn’t load the duty roster. You can still book an appointment.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                onDuty.isEmpty() -> {
                    Text(
                        text = "No vet schedule has been posted for this day yet.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                else -> {
                    onDuty.forEach { (profile, schedule) ->
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = profile.full_name,
                                    style = MaterialTheme.typography.bodyMedium
                                )
                                Text(
                                    text = Roles.displayName(profile.role),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            Column(horizontalAlignment = Alignment.End) {
                                Text(
                                    text = VetShifts.label(schedule.shift),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.primary
                                )
                                Text(
                                    text = "${schedule.start_time} – ${schedule.end_time}",
                                    style = MaterialTheme.typography.bodySmall
                                )
                            }
                        }
                    }
                }
            }

            HorizontalDivider()
            Text(
                text = "Walk-ins are accepted during clinic hours (${ClinicHours.hoursLabel()} daily). Cases are handled first-come, first-served — the attending veterinarian is assigned at the clinic.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}
