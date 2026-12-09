package com.jcm.vetterment.features.pet_owner

import com.jcm.vetterment.features.components.DisplayFormat
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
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
import com.jcm.vetterment.features.components.PayPalCheckoutResult
import com.jcm.vetterment.features.components.formatHoldRemaining
import com.jcm.vetterment.features.components.rememberHoldRemaining
import com.jcm.vetterment.features.components.startPayPalCheckout
import com.jcm.vetterment.navigation.PetOwnerRoutes
import androidx.compose.ui.platform.LocalContext
import kotlinx.coroutines.launch
import java.util.UUID

// ─── Logic layer ──────────────────────────────────────────────────────────────

@Composable
fun BookAppointmentScreen(navController: NavController) {
    var pets by remember { mutableStateOf<List<Pet>>(emptyList()) }
    var ownerId by remember { mutableStateOf("") }
    var isLoadingPets by remember { mutableStateOf(true) }
    var isSubmitting by remember { mutableStateOf(false) }
    var errorMessage by remember { mutableStateOf("") }
    // Booking created and held for 15 minutes while the owner pays in PayPal.
    var pendingBooking by remember { mutableStateOf<Appointment?>(null) }
    var paymentMessage by remember { mutableStateOf("") }
    var isOpeningPayPal by remember { mutableStateOf(false) }
    val coroutineScope = rememberCoroutineScope()
    val context = LocalContext.current

    // Opens PayPal for the held booking (or goes straight to capture if already approved).
    fun payForBooking(booking: Appointment) {
        val id = booking.id ?: return
        if (isOpeningPayPal) return
        isOpeningPayPal = true
        paymentMessage = ""
        coroutineScope.launch {
            try {
                when (val r = startPayPalCheckout(context, id)) {
                    PayPalCheckoutResult.Opened -> Unit
                    is PayPalCheckoutResult.NeedsCapture ->
                        navController.navigate(PetOwnerRoutes.paymentProcessing(r.orderId, false))
                    is PayPalCheckoutResult.Failed -> paymentMessage = r.message
                }
            } finally {
                isOpeningPayPal = false
            }
        }
    }

    var selectedPet by remember { mutableStateOf<Pet?>(null) }
    var date by remember { mutableStateOf("") }
    var appointmentType by remember { mutableStateOf(GetAppointmentData.APPOINTMENT_TYPES.first()) }
    var reason by remember { mutableStateOf("") }
    val bookingDetails = listOf(ownerId, selectedPet?.id.orEmpty(), date.trim(), appointmentType, reason.trim())
        .joinToString("\u0000")
    var submittedDetails by rememberSaveable { mutableStateOf<String?>(null) }
    var submittedId by rememberSaveable { mutableStateOf<String?>(null) }
    val bookingId = submittedId.takeIf { submittedDetails == bookingDetails }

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
            // One pet: pick it so the owner doesn't have to.
            if (selectedPet == null && pets.size == 1) selectedPet = pets.first()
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
        pendingBooking = pendingBooking,
        paymentMessage = paymentMessage,
        isOpeningPayPal = isOpeningPayPal,
        onPayNow = { pendingBooking?.let { payForBooking(it) } },
        onViewAppointments = {
            navController.navigate(PetOwnerRoutes.Appointments) {
                popUpTo(PetOwnerRoutes.BookAppointment) { inclusive = true }
            }
        },
        selectedPet = selectedPet,
        date = date,
        appointmentType = appointmentType,
        reason = reason,
        onDuty = onDuty,
        isLoadingDuty = isLoadingDuty,
        onDutyError = onDutyError,
        slotsTaken = slotsTaken,
        isLoadingSlots = isLoadingSlots,
        isDateFull = isDateFull && bookingId == null,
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
            if (isDateFull && bookingId == null) {
                errorMessage = DAILY_LIMIT_FULL_MESSAGE
                return@BookAppointmentContent
            }
            isSubmitting = true
            val submissionId = bookingId ?: UUID.randomUUID().toString()
            submittedDetails = bookingDetails
            submittedId = submissionId
            errorMessage = ""
            coroutineScope.launch {
                try {
                    val appt = Appointment(
                        id = submissionId,
                        pet_id = pet.id,
                        owner_id = ownerId,
                        appointment_type = appointmentType,
                        appointment_date = date.trim(),
                        appointment_time = Appointment.DATE_ONLY_TIME,
                        // The database keeps owner bookings PENDING + UNPAID (15-min hold)
                        // until the server verifies the PayPal payment.
                        status = "PENDING",
                        reason = reason.trim().takeIf { it.isNotBlank() }
                    )
                    val result = GetAppointmentData.createAppointment(appt)
                    if (result?.id != null) {
                        pendingBooking = result
                        payForBooking(result)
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
    pendingBooking: Appointment?,
    paymentMessage: String,
    isOpeningPayPal: Boolean,
    onPayNow: () -> Unit,
    onViewAppointments: () -> Unit,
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

        if (pendingBooking != null) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding)
                    .padding(24.dp),
                contentAlignment = Alignment.Center
            ) {
                AwaitingPaymentPanel(
                    booking = pendingBooking,
                    paymentMessage = paymentMessage,
                    isOpeningPayPal = isOpeningPayPal,
                    onPayNow = onPayNow,
                    onViewAppointments = onViewAppointments
                )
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

            // ── Pet selector ──────────────────────────────────────────────
            Text("Select Pet", style = MaterialTheme.typography.labelLarge)

            if (isLoadingPets) {
                CircularProgressIndicator(modifier = Modifier.size(24.dp))
            } else if (pets.isEmpty()) {
                Text(
                    "You have no registered pets yet. Add your pet under My Pets first, then come back to book.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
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

            // ── Appointment Type (Consultation, Confinement or Surgery) ──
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
                Column(
                    modifier = Modifier.fillMaxWidth().padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column {
                            Text("Doctor's fee", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onPrimaryContainer)
                            Text("₱${GetAppointmentData.doctorFee(appointmentType)}", style = MaterialTheme.typography.headlineSmall, color = MaterialTheme.colorScheme.onPrimaryContainer)
                        }
                        Text("Pay with PayPal", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onPrimaryContainer)
                    }
                    Text(
                        "Your slot is held for 15 minutes until the PayPal payment is completed.",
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
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text(
                        "Appointments are date-based and do not guarantee a specific consultation time or queue priority. Patients are accommodated on a first-come, first-served basis.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    // Real money: say what happens to the fee before the owner pays.
                    Text(
                        com.jcm.vetterment.features.components.MISSED_VISIT_POLICY,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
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

            // Shown next to the button so a failed submit is visible without scrolling up.
            if (errorMessage.isNotBlank()) {
                Text(errorMessage, color = MaterialTheme.colorScheme.error)
            }

            Button(
                onClick = onSubmit,
                modifier = Modifier.fillMaxWidth(),
                enabled = !isSubmitting && !isDateFull
            ) {
                if (isSubmitting) SubmissionProgress("Booking appointment…") else Text("Book and pay ₱${GetAppointmentData.doctorFee(appointmentType)} with PayPal")
            }

            Spacer(modifier = Modifier.height(24.dp))
        }
    }
}

// ─── Functions ────────────────────────────────────────────────────────────────

/** Shown after booking: the slot is held while the owner pays in PayPal. */
@Composable
private fun AwaitingPaymentPanel(
    booking: Appointment,
    paymentMessage: String,
    isOpeningPayPal: Boolean,
    onPayNow: () -> Unit,
    onViewAppointments: () -> Unit
) {
    val remaining = rememberHoldRemaining(booking)
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Text("Finish your payment in PayPal", style = MaterialTheme.typography.titleLarge)
        Text(
            "Your appointment is confirmed once the PayPal payment is verified.",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Text(
            if (remaining > 0) "Slot held for ${formatHoldRemaining(remaining)}"
            else "The 15-minute payment window has ended.",
            style = MaterialTheme.typography.titleMedium,
            color = if (remaining > 0) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error
        )
        if (paymentMessage.isNotBlank()) {
            Text(paymentMessage, color = MaterialTheme.colorScheme.error)
        }
        Text(
            com.jcm.vetterment.features.components.MISSED_VISIT_POLICY,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Button(
            onClick = onPayNow,
            enabled = remaining > 0 && !isOpeningPayPal,
            modifier = Modifier.fillMaxWidth()
        ) {
            if (isOpeningPayPal) SubmissionProgress("Opening PayPal…")
            else Text("Pay ₱${GetAppointmentData.doctorFee(booking.appointment_type)} with PayPal")
        }
        OutlinedButton(onClick = onViewAppointments, modifier = Modifier.fillMaxWidth()) {
            Text("View appointments")
        }
    }
}

@Composable
internal fun SlotsCard(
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
                text = "Veterinarians on Duty — ${DisplayFormat.date(date)}",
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
                                    text = DisplayFormat.timeRange(schedule.start_time, schedule.end_time),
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
