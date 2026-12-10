package com.jcm.vetterment.features.pet_owner

import com.jcm.vetterment.navigation.PetOwnerRoutes
import com.jcm.vetterment.features.components.submissionDialogProperties
import com.jcm.vetterment.features.components.SubmissionProgress
import com.jcm.vetterment.features.components.DisplayFormat
import com.jcm.vetterment.features.components.PayPalCheckoutResult
import com.jcm.vetterment.features.components.PaymentStatusChip
import com.jcm.vetterment.features.components.rememberHoldRemaining
import com.jcm.vetterment.features.components.startPayPalCheckout
import com.jcm.vetterment.features.components.CancelExpiredDialog
import com.jcm.vetterment.features.components.ExpiredBookingCard
import com.jcm.vetterment.features.components.RescheduleDialog
import com.jcm.vetterment.features.components.RescheduleHistoryText
import com.jcm.vetterment.reminders.AppointmentReminders
import androidx.compose.ui.platform.LocalContext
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
import com.jcm.vetterment.supabase.GetAppointmentData
import com.jcm.vetterment.supabase.GetPetData
import kotlinx.coroutines.launch

// ─── Logic layer ──────────────────────────────────────────────────────────────

@Composable
fun PetOwnerAppointmentDetailScreen(
    appointmentId: String,
    navController: NavController
) {
    var appointment by remember { mutableStateOf<Appointment?>(null) }
    var pet by remember { mutableStateOf<Pet?>(null) }
    var isLoading by remember { mutableStateOf(true) }
    var errorMessage by remember { mutableStateOf("") }
    var showCancelDialog by remember { mutableStateOf(false) }
    var isCancelling by remember { mutableStateOf(false) }
    var cancelError by remember { mutableStateOf("") }
    var isOpeningPayPal by remember { mutableStateOf(false) }
    var payError by remember { mutableStateOf("") }
    var showRescheduleDialog by remember { mutableStateOf(false) }
    var showCancelExpiredDialog by remember { mutableStateOf(false) }
    BackHandler(enabled = isCancelling) {}
    val coroutineScope = rememberCoroutineScope()
    val context = LocalContext.current

    // "Pay now" for an unpaid booking still inside its 15-minute hold.
    fun payNow() {
        if (isOpeningPayPal) return
        isOpeningPayPal = true
        payError = ""
        coroutineScope.launch {
            try {
                when (val r = startPayPalCheckout(context, appointmentId)) {
                    PayPalCheckoutResult.Opened -> Unit
                    is PayPalCheckoutResult.NeedsCapture ->
                        navController.navigate(PetOwnerRoutes.paymentProcessing(r.orderId, false))
                    is PayPalCheckoutResult.Failed -> {
                        payError = r.message
                        GetAppointmentData.getAppointmentById(appointmentId)?.let { appointment = it }
                    }
                }
            } finally {
                isOpeningPayPal = false
            }
        }
    }

    LaunchedEffect(appointmentId) {
        isLoading = true
        errorMessage = ""
        try {
            // Bring missed visits up to date (EXPIRED / lapsed) before showing it.
            GetAppointmentData.expireOverdue()
            val appt = GetAppointmentData.getAppointmentById(appointmentId) ?: run {
                errorMessage = "Appointment not found."
                return@LaunchedEffect
            }
            appointment = appt
            pet = GetPetData.getPetById(appt.pet_id)
        } catch (e: Exception) {
            e.printStackTrace()
            errorMessage = "Unable to load appointment."
        } finally {
            isLoading = false
        }
    }

    PetOwnerAppointmentDetailContent(
        appointment = appointment,
        pet = pet,
        isLoading = isLoading,
        errorMessage = errorMessage,
        isCancelling = isCancelling,
        isOpeningPayPal = isOpeningPayPal,
        payError = payError,
        onPayNowClick = ::payNow,
        onBackClick = { if (!isCancelling) navController.popBackStack() },
        onCancelClick = { if (!isCancelling) { cancelError = ""; showCancelDialog = true } },
        onViewRecordClick = { caseId -> navController.navigate(PetOwnerRoutes.caseDetail(caseId)) },
        onRescheduleClick = { showRescheduleDialog = true },
        onCancelExpiredClick = { showCancelExpiredDialog = true }
    )

    appointment?.takeIf { showRescheduleDialog }?.let { current ->
        RescheduleDialog(
            appointment = current,
            forOwner = true,
            onDismiss = { showRescheduleDialog = false },
            onRescheduled = { saved ->
                appointment = saved
                showRescheduleDialog = false
                AppointmentReminders.upsert(context, saved, pet?.name)
            }
        )
    }

    appointment?.takeIf { showCancelExpiredDialog }?.let { current ->
        CancelExpiredDialog(
            appointment = current,
            forOwner = true,
            onDismiss = { showCancelExpiredDialog = false },
            onCancelled = { saved ->
                appointment = saved
                showCancelExpiredDialog = false
                AppointmentReminders.upsert(context, saved, pet?.name)
            }
        )
    }

    if (showCancelDialog) {
        AlertDialog(
            onDismissRequest = { if (!isCancelling) showCancelDialog = false },
            properties = submissionDialogProperties(isCancelling),
            title = { Text("Cancel Appointment") },
            text = {
                Text(cancelError.ifBlank {
                    if (appointment?.payment_status == Appointment.PAYMENT_PAID)
                        "Cancel this appointment? For refund requests, please contact the clinic."
                    else "Cancel this appointment?"
                })
            },
            confirmButton = {
                TextButton(
                    enabled = !isCancelling,
                    onClick = {
                        if (isCancelling) return@TextButton
                        isCancelling = true
                        cancelError = ""
                        coroutineScope.launch {
                            try {
                                val success = GetAppointmentData.cancelAppointment(appointmentId)
                                if (success) {
                                    appointment = appointment?.copy(status = "CANCELLED")
                                    showCancelDialog = false
                                } else {
                                    cancelError = "Unable to confirm cancellation. Check your appointments before retrying."
                                }
                            } catch (e: Exception) {
                                e.printStackTrace()
                                cancelError = "Unable to confirm cancellation. Check your appointments before retrying."
                            } finally {
                                isCancelling = false
                            }
                        }
                    }
                ) { if (isCancelling) SubmissionProgress("Cancelling...") else Text("Yes, Cancel") }
            },
            dismissButton = {
                TextButton(onClick = { showCancelDialog = false }, enabled = !isCancelling) { Text("Keep") }
            }
        )
    }
}

// ─── UI layer ─────────────────────────────────────────────────────────────────

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PetOwnerAppointmentDetailContent(
    appointment: Appointment?,
    pet: Pet?,
    isLoading: Boolean,
    errorMessage: String,
    isCancelling: Boolean,
    isOpeningPayPal: Boolean = false,
    payError: String = "",
    onPayNowClick: () -> Unit = {},
    onBackClick: () -> Unit,
    onCancelClick: () -> Unit,
    onViewRecordClick: (String) -> Unit = {},
    onRescheduleClick: () -> Unit = {},
    onCancelExpiredClick: () -> Unit = {}
) {
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Appointment Details") },
                navigationIcon = {
                    IconButton(onClick = onBackClick) {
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
                isLoading -> CircularProgressIndicator(
                    modifier = Modifier.align(Alignment.Center)
                )
                errorMessage.isNotBlank() && appointment == null -> Text(
                    text = errorMessage,
                    color = MaterialTheme.colorScheme.error,
                    modifier = Modifier
                        .align(Alignment.Center)
                        .padding(24.dp)
                )
                appointment != null -> PetOwnerAppointmentDetailBody(
                    appointment = appointment,
                    pet = pet,
                    isCancelling = isCancelling,
                    errorMessage = errorMessage,
                    isOpeningPayPal = isOpeningPayPal,
                    payError = payError,
                    onPayNowClick = onPayNowClick,
                    onCancelClick = onCancelClick,
                    onViewRecordClick = onViewRecordClick,
                    onRescheduleClick = onRescheduleClick,
                    onCancelExpiredClick = onCancelExpiredClick
                )
            }
        }
    }
}

// ─── Body ─────────────────────────────────────────────────────────────────────

@Composable
private fun PetOwnerAppointmentDetailBody(
    appointment: Appointment,
    pet: Pet?,
    isCancelling: Boolean,
    errorMessage: String,
    isOpeningPayPal: Boolean,
    payError: String,
    onPayNowClick: () -> Unit,
    onCancelClick: () -> Unit,
    onViewRecordClick: (String) -> Unit = {},
    onRescheduleClick: () -> Unit = {},
    onCancelExpiredClick: () -> Unit = {}
) {
    val isCancellable = appointment.status in listOf("PENDING", "CONFIRMED", "RESCHEDULED")
    // EXPIRED has its own card (reschedule / cancel) instead of the status message.
    val isTerminal = appointment.status in listOf("COMPLETED", "CANCELLED", "NO_SHOW", Appointment.STATUS_EXPIRED)

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        // ── Status chip ───────────────────────────────────────────────────
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = appointment.appointment_type
                    .lowercase()
                    .replace("_", " ")
                    .replaceFirstChar { it.uppercase() },
                style = MaterialTheme.typography.titleLarge
            )
            OwnerAppointmentStatusChip(status = appointment.status)
        }

        // ── Missed visit: reschedule or cancel ────────────────────────────
        if (appointment.isExpired) {
            ExpiredBookingCard(
                appointment = appointment,
                forOwner = true,
                onReschedule = onRescheduleClick,
                onCancel = onCancelExpiredClick
            )
        }

        // ── Pet info ──────────────────────────────────────────────────────
        pet?.let {
            Card(modifier = Modifier.fillMaxWidth()) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(12.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = when (it.species.uppercase()) {
                            "DOG" -> "🐶"
                            "CAT" -> "🐱"
                            else  -> "🐾"
                        },
                        style = MaterialTheme.typography.headlineSmall
                    )
                    Spacer(modifier = Modifier.width(12.dp))
                    Column {
                        Text(it.name, style = MaterialTheme.typography.titleMedium)
                        Text(
                            text = it.breed ?: it.species.lowercase()
                                .replaceFirstChar { c -> c.uppercase() },
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }
        }

        // ── Schedule details ──────────────────────────────────────────────
        HorizontalDivider()
        Text(
            "Schedule",
            style = MaterialTheme.typography.titleSmall,
            color = MaterialTheme.colorScheme.primary
        )
        OwnerDetailRow("Date", DisplayFormat.date(appointment.appointment_date))
        RescheduleHistoryText(appointment)
        appointment.cancellation_reason?.takeIf { appointment.status == "CANCELLED" }?.let {
            OwnerDetailRow("Cancelled", it)
        }
        appointment.scheduledTime?.let { OwnerDetailRow("Time", DisplayFormat.time(it)) }
        appointment.reason?.takeIf { it.isNotBlank() }?.let {
            OwnerDetailRow("Reason", it)
        }
        appointment.notes?.takeIf { it.isNotBlank() }?.let {
            OwnerDetailRow("Clinic Notes", it)
        }

        // Initial doctor's fee for this appointment type (not the final bill).
        // Owner bookings pay it through PayPal (section below); clinic-made
        // bookings such as vet follow-ups pay it at the clinic.
        if (appointment.status !in listOf("CANCELLED", "NO_SHOW") &&
            appointment.payment_status == Appointment.PAYMENT_NOT_REQUIRED) {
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
                        Text("Doctor's fee", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onPrimaryContainer)
                        Text("₱${GetAppointmentData.doctorFee(appointment.appointment_type)}", style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onPrimaryContainer)
                    }
                    Text(
                        "Payable at clinic",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onPrimaryContainer
                    )
                }
            }
        }

        // ── Doctor's fee paid with PayPal ─────────────────────────────────
        if (appointment.payment_status != Appointment.PAYMENT_NOT_REQUIRED) {
            OwnerPaymentSection(appointment, isOpeningPayPal, payError, onPayNowClick)
        }

        // ── Status message ────────────────────────────────────────────────
        if (!isTerminal) {
            OutlinedCard(modifier = Modifier.fillMaxWidth()) {
                Text(
                    text = when (appointment.status) {
                        "PENDING"     -> if (appointment.payment_status == Appointment.PAYMENT_UNPAID)
                            "Pay the doctor's fee with PayPal to confirm this appointment."
                            else "Waiting for the clinic to confirm your appointment."
                        "CONFIRMED"   -> "Your appointment is confirmed. Bring your pet to the clinic on this date; pets are seen first-come, first-served."
                        "RESCHEDULED" -> "Your appointment has been rescheduled. Please review the updated appointment details."
                        "CHECKED_IN"  -> if (appointment.isAwaitingVet)
                            "Vitals taken, awaiting vet. The veterinarian will examine your pet next."
                            else "You have checked in. Please wait to be called."
                        else          -> ""
                    },
                    modifier = Modifier.padding(16.dp),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }

        // Once the clinic has opened a record for this visit, link straight to it.
        appointment.linked_case_id?.let { caseId ->
            Button(onClick = { onViewRecordClick(caseId) }, modifier = Modifier.fillMaxWidth()) {
                Text("View Medical Record")
            }
        }

        if (errorMessage.isNotBlank()) {
            Text(errorMessage, color = MaterialTheme.colorScheme.error)
        }

        // ── Cancel button ─────────────────────────────────────────────────
        if (isCancellable) {
            OutlinedButton(
                onClick = onCancelClick,
                modifier = Modifier.fillMaxWidth(),
                enabled = !isCancelling,
                colors = ButtonDefaults.outlinedButtonColors(
                    contentColor = MaterialTheme.colorScheme.error
                )
            ) {
                if (isCancelling) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(18.dp),
                        strokeWidth = 2.dp
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text("Cancelling…")
                } else {
                    Text("Cancel Appointment")
                }
            }
        }

        Spacer(modifier = Modifier.height(24.dp))
    }
}

// ─── Helpers ──────────────────────────────────────────────────────────────────

/** Doctor's fee paid with PayPal, with "Pay" while the 15-minute hold is running. */
@Composable
private fun OwnerPaymentSection(
    appointment: Appointment,
    isOpeningPayPal: Boolean,
    payError: String,
    onPayNowClick: () -> Unit
) {
    val remaining = rememberHoldRemaining(appointment)
    OutlinedCard(modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text("Doctor's fee (PayPal)", style = MaterialTheme.typography.labelLarge)
                Text("₱${GetAppointmentData.doctorFee(appointment.appointment_type)}", style = MaterialTheme.typography.titleMedium)
            }
            PaymentStatusChip(appointment)
            val paymentNote = when {
                appointment.isRefundRequested ->
                    "Your ₱${GetAppointmentData.doctorFee(appointment.appointment_type)} doctor's fee will be returned to your PayPal account once clinic staff approve the refund, usually within 1-2 days."
                appointment.isRefunded ->
                    "Your ₱${GetAppointmentData.doctorFee(appointment.appointment_type)} doctor's fee was refunded to your PayPal account. It can take a few days to show in PayPal."
                appointment.isExpired ->
                    "Your payment carries over if you reschedule. If you cancel or don't reschedule in time, it's refunded to your PayPal after staff approve it."
                appointment.payment_status == Appointment.PAYMENT_PAID ->
                    "For refund requests, please contact the clinic. Refunds are processed by authorized clinic personnel."
                else -> null
            }
            paymentNote?.let {
                Text(
                    it,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            if (payError.isNotBlank()) {
                Text(payError, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
            }
            if (appointment.isAwaitingPayment && remaining > 0) {
                Button(
                    onClick = onPayNowClick,
                    enabled = !isOpeningPayPal,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    if (isOpeningPayPal) SubmissionProgress("Opening PayPal…") else Text("Pay ₱${GetAppointmentData.doctorFee(appointment.appointment_type)} with PayPal")
                }
            }
        }
    }
}

@Composable
private fun OwnerDetailRow(label: String, value: String) {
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
