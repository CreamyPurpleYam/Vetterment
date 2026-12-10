package com.jcm.vetterment.features.staff.appointments

import com.jcm.vetterment.features.components.submissionDialogProperties
import com.jcm.vetterment.features.components.SubmissionProgress
import com.jcm.vetterment.features.components.DisplayFormat
import com.jcm.vetterment.features.components.PaymentStatusChip
import com.jcm.vetterment.features.components.CancelExpiredDialog
import com.jcm.vetterment.features.components.ExpiredBookingCard
import com.jcm.vetterment.features.components.RescheduleDialog
import com.jcm.vetterment.features.components.RescheduleHistoryText
import com.jcm.vetterment.supabase.AppointmentPayment
import com.jcm.vetterment.supabase.PaymentRepository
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
import com.jcm.vetterment.features.data_models.Appointment
import com.jcm.vetterment.features.data_models.Pet
import com.jcm.vetterment.features.data_models.Profile
import com.jcm.vetterment.navigation.CaseRoutes
import com.jcm.vetterment.supabase.GetAppointmentData
import com.jcm.vetterment.supabase.ActiveMedicalCaseException
import com.jcm.vetterment.supabase.medicalCaseStatusLabel
import com.jcm.vetterment.supabase.GetPetData
import com.jcm.vetterment.supabase.GetProfileData
import com.jcm.vetterment.features.data_models.Roles
import com.jcm.vetterment.features.staff.cases.CaseStages
import com.jcm.vetterment.features.staff.patients.RecordVisitDialog
import com.jcm.vetterment.features.staff.patients.saveVisit
import com.jcm.vetterment.features.staff.patients.VISIT_SAVE_ERROR
import com.jcm.vetterment.supabase.clinicDate
import kotlinx.coroutines.launch

// ─── Logic layer ──────────────────────────────────────────────────────────────

@Composable
fun AppointmentDetailScreen(
    appointmentId: String,
    navController: NavController
) {
    var appointment by remember { mutableStateOf<Appointment?>(null) }
    var pet by remember { mutableStateOf<Pet?>(null) }
    var owner by remember { mutableStateOf<Profile?>(null) }
    var payment by remember { mutableStateOf<AppointmentPayment?>(null) }
    var isLoading by remember { mutableStateOf(true) }
    var isActioning by remember { mutableStateOf(false) }
    var errorMessage by remember { mutableStateOf("") }
    var actionError by remember { mutableStateOf("") }
    var pendingAction by remember { mutableStateOf("") }
    var showCancelDialog by remember { mutableStateOf(false) }
    var cancelNotes by remember { mutableStateOf("") }
    var clinicalRole by remember { mutableStateOf<String?>(null) }
    var showVisitDialog by remember { mutableStateOf(false) }
    var isSavingVisit by remember { mutableStateOf(false) }
    var visitWriteError by remember { mutableStateOf("") }
    var showVitalsDialog by remember { mutableStateOf(false) }
    var isSavingVitals by remember { mutableStateOf(false) }
    var vitalsWriteError by remember { mutableStateOf("") }
    var showRescheduleDialog by remember { mutableStateOf(false) }
    var showCancelExpiredDialog by remember { mutableStateOf(false) }
    var showRefundDialog by remember { mutableStateOf(false) }
    var refundMessage by remember { mutableStateOf("") }
    val scope = rememberCoroutineScope()

    BackHandler(enabled = isActioning || pendingAction.isNotBlank() || isSavingVisit || isSavingVitals) {}

    // Initial load
    LaunchedEffect(appointmentId) {
        isLoading = true
        errorMessage = ""
        try {
            GetAppointmentData.expireOverdue()
            val fetched = GetAppointmentData.getAppointmentById(appointmentId)
            if (fetched == null) {
                errorMessage = "Appointment not found."
                return@LaunchedEffect
            }
            appointment = fetched
            pet = GetPetData.getPetById(fetched.pet_id)
            owner = GetProfileData.getProfileById(fetched.owner_id)
            if (fetched.payment_status != Appointment.PAYMENT_NOT_REQUIRED) {
                payment = PaymentRepository.getInstance().getLatestPayment(appointmentId)
            }
            clinicalRole = GetProfileData.getCurrentRole()
        } catch (e: Exception) {
            e.printStackTrace()
            errorMessage = "Unable to load appointment."
        } finally {
            isLoading = false
        }
    }

    // Action handler
    LaunchedEffect(pendingAction) {
        if (pendingAction.isBlank()) return@LaunchedEffect
        isActioning = true
        actionError = ""
        try {
            when (pendingAction) {
                "CONFIRM" -> {
                    val success = GetAppointmentData.confirmAppointment(appointmentId)
                    if (success) appointment = appointment?.copy(status = "CONFIRMED")
                    else actionError = "Failed to confirm appointment."
                }
                "CANCEL" -> {
                    val success = GetAppointmentData.cancelAppointment(
                        appointmentId, cancelNotes
                    )
                    if (success) {
                        appointment = appointment?.copy(status = "CANCELLED")
                        showCancelDialog = false
                        cancelNotes = ""
                    }
                    else actionError = "Failed to cancel appointment."
                }
                "NO_SHOW" -> {
                    val success = GetAppointmentData.markNoShow(appointmentId)
                    if (success) appointment = appointment?.copy(status = "NO_SHOW")
                    else actionError = "Failed to mark as no show."
                }
                "CHECK_IN" -> {
                    val success = GetAppointmentData.checkInAppointment(appointmentId)
                    if (success) {
                        appointment = appointment?.copy(status = "CHECKED_IN")
                        // Treatment starts only at physical check-in — create the
                        // case now for confinement/surgery stays. Consultations
                        // never get a case.
                        if (appointment?.appointment_type in listOf("CONFINEMENT", "SURGERY")) {
                            val treatmentCase = GetAppointmentData.startTreatment(appointmentId)
                            if (treatmentCase?.id != null) {
                                appointment = appointment?.copy(linked_case_id = treatmentCase.id)
                            } else {
                                actionError = "Pet checked in, but creating the treatment case failed."
                            }
                        }
                    } else {
                        actionError = "Failed to check in."
                    }
                }
                "OPEN_CASE" -> {
                    val linkedCase = GetAppointmentData.getLinkedCase(appointmentId)
                        ?: if (appointment?.status == "CHECKED_IN" &&
                            appointment?.appointment_type in listOf("CONFINEMENT", "SURGERY")) {
                            GetAppointmentData.startTreatment(appointmentId)
                        } else null
                    if (linkedCase?.id != null) {
                        appointment = appointment?.copy(linked_case_id = linkedCase.id)
                        navController.navigate(CaseRoutes.caseDetails(linkedCase.id))
                    } else {
                        actionError = "No case linked to this appointment."
                    }
                }
            }
        } catch (e: ActiveMedicalCaseException) {
            val detail = e.cases.joinToString { "${it.case_type} (${it.medicalCaseStatusLabel()})" }
            actionError = "This patient already has an active medical case." +
                (if (detail.isEmpty()) "" else " $detail.") +
                " Open the patient profile to review it."
        } catch (e: Exception) {
            if (e is kotlinx.coroutines.CancellationException) throw e
            e.printStackTrace()
            actionError = "The appointment could not be updated. Check its status before trying again."
        } finally {
            isActioning = false
            pendingAction = ""
        }
    }

    AppointmentDetailContent(
        appointment = appointment,
        pet = pet,
        owner = owner,
        payment = payment,
        isLoading = isLoading,
        isActioning = isActioning,
        errorMessage = errorMessage,
        actionError = actionError,
        onBackClick = { if (pendingAction.isBlank() && !isActioning) navController.popBackStack() },
        onConfirmClick = { if (pendingAction.isBlank() && !isActioning) pendingAction = "CONFIRM" },
        onCancelClick = { if (pendingAction.isBlank() && !isActioning) { actionError = ""; showCancelDialog = true } },
        onNoShowClick = { if (pendingAction.isBlank() && !isActioning) pendingAction = "NO_SHOW" },
        onCheckInClick = { if (pendingAction.isBlank() && !isActioning) pendingAction = "CHECK_IN" },
        onOpenCaseClick = { if (pendingAction.isBlank() && !isActioning) pendingAction = "OPEN_CASE" },
        onRescheduleClick = { if (pendingAction.isBlank() && !isActioning) showRescheduleDialog = true },
        onCancelExpiredClick = { if (pendingAction.isBlank() && !isActioning) showCancelExpiredDialog = true },
        onSendRefundClick = { if (pendingAction.isBlank() && !isActioning) { refundMessage = ""; showRefundDialog = true } },
        refundMessage = refundMessage,
        // Non-timeline visits (e.g. consultations): once the pet is at the clinic a vet
        // records the visit, which saves a completed case and closes the appointment.
        onRecordVisitClick = if (Roles.isVetLevel(clinicalRole) &&
            appointment?.linked_case_id == null &&
            appointment?.appointment_type?.let { CaseStages.hasTimeline(it) } == false &&
            appointment?.status in listOf("CHECKED_IN", "COMPLETED")) {
            { if (pendingAction.isBlank() && !isActioning) { visitWriteError = ""; showVisitDialog = true } }
        } else null,
        // Triage at check-in: clinical staff, vets and the head vet record vitals and
        // the chief complaint. The vet's examination completes the visit later.
        onRecordVitalsClick = if (Roles.isStaff(clinicalRole) && appointment?.status == "CHECKED_IN") {
            { if (pendingAction.isBlank() && !isActioning) { vitalsWriteError = ""; showVitalsDialog = true } }
        } else null
    )

    val vitalsAppointment = appointment
    if (showVitalsDialog && vitalsAppointment != null) {
        RecordVisitDialog(
            petName = pet?.name ?: "this patient",
            existing = vitalsAppointment.triageVisitDetails(clinicDate()),
            vitalsOnly = true,
            isSaving = isSavingVitals,
            writeError = vitalsWriteError,
            onDismiss = { if (!isSavingVitals) { showVitalsDialog = false; vitalsWriteError = "" } },
            onSave = { record ->
                if (isSavingVitals) return@RecordVisitDialog
                isSavingVitals = true
                vitalsWriteError = ""
                scope.launch {
                    try {
                        appointment = GetAppointmentData.saveTriageVitals(appointmentId, record)
                        showVitalsDialog = false
                    } catch (e: kotlinx.coroutines.CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        vitalsWriteError = e.message ?: "Unable to confirm the vitals were saved."
                    } finally {
                        isSavingVitals = false
                    }
                }
            }
        )
    }

    appointment?.takeIf { showRescheduleDialog }?.let { current ->
        RescheduleDialog(
            appointment = current,
            forOwner = false,
            onDismiss = { showRescheduleDialog = false },
            onRescheduled = { saved -> appointment = saved; showRescheduleDialog = false }
        )
    }

    appointment?.takeIf { showCancelExpiredDialog }?.let { current ->
        CancelExpiredDialog(
            appointment = current,
            forOwner = false,
            onDismiss = { showCancelExpiredDialog = false },
            onCancelled = { saved ->
                appointment = saved
                showCancelExpiredDialog = false
                if (saved.isRefundRequested) scope.launch {
                    payment = PaymentRepository.getInstance().getLatestPayment(appointmentId)
                }
            }
        )
    }

    appointment?.takeIf { showRefundDialog }?.let { current ->
        SendRefundDialog(
            appointment = current,
            payment = payment?.takeIf { it.status == "CAPTURED" },
            ownerName = owner?.full_name,
            onDismiss = { showRefundDialog = false },
            onDone = { result ->
                showRefundDialog = false
                refundMessage = result.message
                scope.launch {
                    GetAppointmentData.getAppointmentById(appointmentId)?.let { appointment = it }
                    payment = PaymentRepository.getInstance().getLatestPayment(appointmentId)
                }
            }
        )
    }

    val visitAppointment = appointment
    if (showVisitDialog && visitAppointment != null) {
        RecordVisitDialog(
            petName = pet?.name ?: "this patient",
            // Opens prefilled with the vitals clinical staff took at check-in.
            existing = visitAppointment.triageVisitDetails(clinicDate()),
            isSaving = isSavingVisit,
            writeError = visitWriteError,
            onDismiss = { if (!isSavingVisit) { showVisitDialog = false; visitWriteError = "" } },
            onSave = { record ->
                if (isSavingVisit) return@RecordVisitDialog
                isSavingVisit = true
                visitWriteError = ""
                scope.launch {
                    try {
                        val saved = saveVisit(
                            petId = visitAppointment.pet_id,
                            details = record,
                            caseType = visitAppointment.appointment_type,
                            appointmentId = appointmentId
                        )
                        showVisitDialog = false
                        appointment = appointment?.copy(linked_case_id = saved.id, status = "COMPLETED")
                        if (!GetAppointmentData.attachVisitCase(appointmentId, saved.id)) {
                            actionError = "Visit saved, but the appointment could not be closed. Check its status."
                        }
                        saved.id?.let { navController.navigate(CaseRoutes.caseDetails(it)) }
                    } catch (e: kotlinx.coroutines.CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        visitWriteError = e.message ?: VISIT_SAVE_ERROR
                    } finally {
                        isSavingVisit = false
                    }
                }
            }
        )
    }

    if (showCancelDialog) {
        AlertDialog(
            onDismissRequest = { if (pendingAction.isBlank()) showCancelDialog = false },
            properties = submissionDialogProperties(pendingAction.isNotBlank()),
            title = { Text("Cancel Appointment") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Add an optional reason for cancellation.")
                    if (actionError.isNotBlank()) Text(actionError, color = MaterialTheme.colorScheme.error)
                    OutlinedTextField(
                        value = cancelNotes,
                        enabled = pendingAction.isBlank(),
                        onValueChange = { cancelNotes = it },
                        label = { Text("Reason (optional)") },
                        modifier = Modifier.fillMaxWidth(),
                        minLines = 2,
                        maxLines = 4
                    )
                }
            },
            confirmButton = {
                TextButton(enabled = pendingAction.isBlank(), onClick = {
                    if (pendingAction.isBlank()) pendingAction = "CANCEL"
                }) {
                    if (pendingAction.isNotBlank()) SubmissionProgress("Cancelling...") else Text("Confirm")
                }
            },
            dismissButton = {
                TextButton(enabled = pendingAction.isBlank(), onClick = { showCancelDialog = false }) { Text("Back") }
            }
        )
    }
}

// ─── UI layer ─────────────────────────────────────────────────────────────────

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AppointmentDetailContent(
    appointment: Appointment?,
    pet: Pet?,
    owner: Profile?,
    payment: AppointmentPayment? = null,
    isLoading: Boolean,
    isActioning: Boolean,
    errorMessage: String,
    actionError: String,
    onBackClick: () -> Unit,
    onConfirmClick: () -> Unit,
    onCancelClick: () -> Unit,
    onNoShowClick: () -> Unit,
    onCheckInClick: () -> Unit,
    onOpenCaseClick: () -> Unit,
    onRecordVisitClick: (() -> Unit)? = null,
    onRescheduleClick: () -> Unit = {},
    onCancelExpiredClick: () -> Unit = {},
    onSendRefundClick: () -> Unit = {},
    refundMessage: String = "",
    onRecordVitalsClick: (() -> Unit)? = null
) {
    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Text(
                        appointment?.appointment_type
                            ?.lowercase()
                            ?.replace("_", " ")
                            ?.replaceFirstChar { it.uppercase() }
                            ?: "Appointment"
                    )
                },
                navigationIcon = {
                    IconButton(onClick = onBackClick, enabled = !isActioning) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back")
                    }
                }
            )
        }
    ) { innerPadding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
        ) {
            when {
                isLoading -> {
                    CircularProgressIndicator(modifier = Modifier.align(Alignment.Center))
                }
                errorMessage.isNotBlank() -> {
                    Text(
                        text = errorMessage,
                        color = MaterialTheme.colorScheme.error,
                        modifier = Modifier
                            .align(Alignment.Center)
                            .padding(24.dp)
                    )
                }
                appointment != null -> {
                    AppointmentDetailBody(
                        appointment = appointment,
                        pet = pet,
                        owner = owner,
                        payment = payment,
                        isActioning = isActioning,
                        actionError = actionError,
                        onConfirmClick = onConfirmClick,
                        onCancelClick = onCancelClick,
                        onNoShowClick = onNoShowClick,
                        onCheckInClick = onCheckInClick,
                        onOpenCaseClick = onOpenCaseClick,
                        onRecordVisitClick = onRecordVisitClick,
                        onRescheduleClick = onRescheduleClick,
                        onCancelExpiredClick = onCancelExpiredClick,
                        onSendRefundClick = onSendRefundClick,
                        refundMessage = refundMessage,
                        onRecordVitalsClick = onRecordVitalsClick
                    )
                }
            }
        }
    }
}

@Composable
private fun AppointmentDetailBody(
    appointment: Appointment,
    pet: Pet?,
    owner: Profile?,
    payment: AppointmentPayment?,
    isActioning: Boolean,
    actionError: String,
    onConfirmClick: () -> Unit,
    onCancelClick: () -> Unit,
    onNoShowClick: () -> Unit,
    onCheckInClick: () -> Unit,
    onOpenCaseClick: () -> Unit,
    onRecordVisitClick: (() -> Unit)?,
    onRescheduleClick: () -> Unit,
    onCancelExpiredClick: () -> Unit,
    onSendRefundClick: () -> Unit,
    refundMessage: String,
    onRecordVitalsClick: (() -> Unit)? = null
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        // ── Status chip ───────────────────────────────────────────────────
        Row {
            AppointmentStatusChip(status = appointment.status)
        }

        // ── Missed visit: reschedule for the owner or cancel ──────────────
        if (appointment.isExpired) {
            ExpiredBookingCard(
                appointment = appointment,
                forOwner = false,
                onReschedule = onRescheduleClick,
                onCancel = onCancelExpiredClick
            )
        }

        // ── Patient info ──────────────────────────────────────────────────
        if (pet != null) {
            Card(modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(12.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            text = if (pet.species.uppercase() == "DOG") "🐶" else "🐱",
                            style = MaterialTheme.typography.headlineSmall
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Column {
                            Text(pet.name, style = MaterialTheme.typography.titleMedium)
                            Text(
                                text = pet.breed ?: pet.species.lowercase()
                                    .replaceFirstChar { it.uppercase() },
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            if (owner != null) {
                                Text(
                                    text = "Owner: ${owner.full_name}",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                    }
                }
            }
        }

        HorizontalDivider()

        // ── Appointment details ───────────────────────────────────────────
        AppointmentSection(title = "Appointment Details") {
            AppointmentDetailRow("Type",
                appointment.appointment_type
                    .lowercase().replace("_", " ")
                    .replaceFirstChar { it.uppercase() }
            )
            AppointmentDetailRow("Date", DisplayFormat.date(appointment.appointment_date))
            RescheduleHistoryText(appointment)
            appointment.cancellation_reason?.takeIf { appointment.status == "CANCELLED" }?.let {
                AppointmentDetailRow("Cancelled", it)
            }
            appointment.scheduledTime?.let { AppointmentDetailRow("Time", DisplayFormat.time(it)) }
            appointment.reason?.takeIf { it.isNotBlank() }?.let {
                AppointmentDetailRow("Reason", it)
            }
            appointment.notes?.takeIf { it.isNotBlank() }?.let {
                AppointmentDetailRow("Notes", it)
            }
        }

        // ── Triage vitals taken at check-in ───────────────────────────────
        if (appointment.hasTriage || onRecordVitalsClick != null) {
            AppointmentSection(title = "Vitals at check-in") {
                if (appointment.hasTriage) {
                    appointment.triage_weight_kg?.let { AppointmentDetailRow("Weight", "${formatVital(it)} kg") }
                    appointment.triage_temperature_c?.let { AppointmentDetailRow("Temperature", "${formatVital(it)} °C") }
                    appointment.triage_heart_rate_bpm?.let { AppointmentDetailRow("Heart rate", "$it bpm") }
                    appointment.triage_respiratory_rate?.let { AppointmentDetailRow("Breathing rate", "$it /min") }
                    appointment.triage_chief_complaint?.takeIf { it.isNotBlank() }?.let {
                        AppointmentDetailRow("Chief complaint", it)
                    }
                    appointment.triage_recorded_at?.let { AppointmentDetailRow("Taken", DisplayFormat.dateTime(it)) }
                    if (appointment.isAwaitingVet) {
                        Text(
                            "Vitals taken, awaiting vet.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.primary
                        )
                    }
                } else {
                    Text(
                        "No vitals recorded yet.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                onRecordVitalsClick?.let { action ->
                    OutlinedButton(onClick = action, modifier = Modifier.fillMaxWidth(), enabled = !isActioning) {
                        Text(if (appointment.hasTriage) "Update vitals" else "Record vitals")
                    }
                }
            }
            HorizontalDivider()
        }

        // ── Booking fee (PayPal) ──────────────────────────────────────────
        if (appointment.payment_status != Appointment.PAYMENT_NOT_REQUIRED) {
            AppointmentSection(title = "Booking Fee (PayPal)") {
                PaymentStatusChip(appointment)
                if (payment != null) {
                    AppointmentDetailRow("Amount", "${payment.currency} ${"%.2f".format(payment.amount)}")
                    AppointmentDetailRow("Payment status", DisplayFormat.label(payment.status))
                    AppointmentDetailRow("PayPal order", payment.paypal_order_id)
                    payment.paypal_capture_id?.let { AppointmentDetailRow("PayPal capture", it) }
                    payment.captured_at?.let { AppointmentDetailRow("Captured", DisplayFormat.dateTime(it)) }
                    AppointmentDetailRow("Environment", DisplayFormat.label(payment.environment))
                    payment.failure_reason?.takeIf { it.isNotBlank() }?.let { AppointmentDetailRow("Issue", it) }
                    payment.refund_status?.let { AppointmentDetailRow("Refund", DisplayFormat.label(it)) }
                    payment.refund_amount?.let { AppointmentDetailRow("Refunded amount", formatMoney(it, payment.currency)) }
                    payment.refunded_at?.let { AppointmentDetailRow("Refunded", DisplayFormat.dateTime(it)) }
                    payment.paypal_refund_id?.let { AppointmentDetailRow("PayPal refund", it) }
                    payment.refund_failure_reason?.takeIf { it.isNotBlank() }?.let { AppointmentDetailRow("Refund issue", it) }
                } else {
                    Text(
                        "No PayPal payment started yet.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                if (appointment.isRefundRequested) {
                    Text(
                        "This missed visit was cancelled. Send the PayPal payment back to the owner.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Button(
                        onClick = onSendRefundClick,
                        enabled = !isActioning && payment?.status == "CAPTURED",
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(payment?.takeIf { it.status == "CAPTURED" }?.let { "Refund ${formatMoney(it.amount, it.currency)}" } ?: "PayPal refund unavailable")
                    }
                }
                if (refundMessage.isNotBlank()) {
                    Text(refundMessage, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
                }
                if (appointment.payment_status == Appointment.PAYMENT_PAID && !appointment.isExpired) {
                    Text(
                        "Booking fee refunds are processed by authorized clinic personnel.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }

        // ── Action error ──────────────────────────────────────────────────
        if (actionError.isNotBlank()) {
            Text(
                text = actionError,
                color = MaterialTheme.colorScheme.error,
                style = MaterialTheme.typography.bodySmall
            )
        }

        HorizontalDivider()

        // ── Actions ───────────────────────────────────────────────────────
        AppointmentSection(title = "Actions") {
            AppointmentActions(
                status = appointment.status,
                awaitingPayment = appointment.payment_status == Appointment.PAYMENT_UNPAID,
                canCreateCase = appointment.linked_case_id == null &&
                    appointment.appointment_type in listOf("CONFINEMENT", "SURGERY"),
                hasCaseAction = appointment.linked_case_id != null ||
                    appointment.appointment_type in listOf("CONFINEMENT", "SURGERY"),
                isActioning = isActioning,
                onConfirmClick = onConfirmClick,
                onCancelClick = onCancelClick,
                onNoShowClick = onNoShowClick,
                onCheckInClick = onCheckInClick,
                onOpenCaseClick = onOpenCaseClick
            )
            onRecordVisitClick?.let { action ->
                Button(onClick = action, modifier = Modifier.fillMaxWidth(), enabled = !isActioning) {
                    Text("Record Visit")
                }
            }
            // A completed appointment with a recorded visit opens its medical record.
            if (appointment.status == "COMPLETED" && appointment.linked_case_id != null) {
                OutlinedButton(onClick = onOpenCaseClick, modifier = Modifier.fillMaxWidth(), enabled = !isActioning) {
                    Text("Open Medical Record")
                }
            }
        }

        Spacer(modifier = Modifier.height(24.dp))
    }
}

@Composable
private fun AppointmentActions(
    status: String,
    awaitingPayment: Boolean = false,
    canCreateCase: Boolean,
    hasCaseAction: Boolean = true,
    isActioning: Boolean,
    onConfirmClick: () -> Unit,
    onCancelClick: () -> Unit,
    onNoShowClick: () -> Unit,
    onCheckInClick: () -> Unit,
    onOpenCaseClick: () -> Unit
) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        when (status) {
            "PENDING" -> {
                // Confirm or cancel. An owner booking waiting for its PayPal booking
                // fee is confirmed by the server once the payment is verified.
                if (awaitingPayment) {
                    Text(
                        text = "Waiting for the owner's PayPal payment. The booking confirms itself once paid, or is released after 15 minutes.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                } else {
                    Button(
                        onClick = onConfirmClick,
                        modifier = Modifier.fillMaxWidth(),
                        enabled = !isActioning
                    ) { ActionButtonContent("Confirm Appointment", isActioning) }
                }

                OutlinedButton(
                    onClick = onCancelClick,
                    modifier = Modifier.fillMaxWidth(),
                    enabled = !isActioning
                ) { Text("Cancel Appointment") }
            }
            "CONFIRMED" -> {
                // Check in, no show, or cancel
                Button(
                    onClick = onCheckInClick,
                    modifier = Modifier.fillMaxWidth(),
                    enabled = !isActioning
                ) { ActionButtonContent("Check In", isActioning) }

                OutlinedButton(
                    onClick = onNoShowClick,
                    modifier = Modifier.fillMaxWidth(),
                    enabled = !isActioning
                ) { Text("Mark as No Show") }

                OutlinedButton(
                    onClick = onCancelClick,
                    modifier = Modifier.fillMaxWidth(),
                    enabled = !isActioning
                ) { Text("Cancel Appointment") }
            }
            "CHECKED_IN" -> if (!hasCaseAction) {
                Text(
                    text = "Checked in. Staff can record vitals above; a veterinarian records the visit below, which closes this appointment.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            } else {
                // Navigate to the already-linked case
                Button(
                    onClick = onOpenCaseClick,
                    modifier = Modifier.fillMaxWidth(),
                    enabled = !isActioning
                ) {
                    val label = if (canCreateCase) "Create Medical Case" else "Open Medical Case"
                    ActionButtonContent(label, isActioning)
                }
            }
            "RESCHEDULED" -> {
                // Patient may still arrive on the new date — same options as CONFIRMED
                Button(
                    onClick = onCheckInClick,
                    modifier = Modifier.fillMaxWidth(),
                    enabled = !isActioning
                ) { ActionButtonContent("Check In", isActioning) }

                OutlinedButton(
                    onClick = onNoShowClick,
                    modifier = Modifier.fillMaxWidth(),
                    enabled = !isActioning
                ) { Text("Mark as No Show") }

                OutlinedButton(
                    onClick = onCancelClick,
                    modifier = Modifier.fillMaxWidth(),
                    enabled = !isActioning
                ) { Text("Cancel Appointment") }
            }
            Appointment.STATUS_EXPIRED -> {
                Text(
                    text = "Missed visit. Reschedule it for the owner or cancel it above.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            "COMPLETED", "CANCELLED", "NO_SHOW" -> {
                Text(
                    text = "This appointment is ${
                        status.lowercase().replace("_", " ")
                    }. No further actions available.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}

@Composable
private fun ActionButtonContent(label: String, isActioning: Boolean) {
    if (isActioning) {
        CircularProgressIndicator(
            modifier = Modifier.size(18.dp),
            strokeWidth = 2.dp,
            color = MaterialTheme.colorScheme.onPrimary
        )
        Spacer(modifier = Modifier.width(8.dp))
        Text("Please wait…")
    } else {
        Text(label)
    }
}

// ─── Helpers ──────────────────────────────────────────────────────────────────

/** 4.0 -> "4", 38.5 -> "38.5". */
private fun formatVital(value: Double): String =
    if (value % 1.0 == 0.0) value.toLong().toString() else value.toString()

@Composable
private fun AppointmentSection(
    title: String,
    content: @Composable ColumnScope.() -> Unit
) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(
            text = title,
            style = MaterialTheme.typography.titleSmall,
            color = MaterialTheme.colorScheme.primary
        )
        content()
    }
}

@Composable
private fun AppointmentDetailRow(label: String, value: String) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.Top
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.weight(0.4f)
        )
        Text(
            text = value,
            style = MaterialTheme.typography.bodyMedium,
            modifier = Modifier.weight(0.6f)
        )
    }
}
