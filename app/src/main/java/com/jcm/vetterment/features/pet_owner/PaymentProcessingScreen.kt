package com.jcm.vetterment.features.pet_owner

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Error
import androidx.compose.material.icons.filled.HourglassTop
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.navigation.NavController
import com.jcm.vetterment.features.components.DisplayFormat
import com.jcm.vetterment.features.components.PayPalCheckoutResult
import com.jcm.vetterment.features.components.SubmissionProgress
import com.jcm.vetterment.features.components.formatHoldRemaining
import com.jcm.vetterment.features.components.rememberHoldRemaining
import com.jcm.vetterment.features.components.startPayPalCheckout
import com.jcm.vetterment.features.data_models.Appointment
import com.jcm.vetterment.navigation.PetOwnerRoutes
import com.jcm.vetterment.supabase.GetAppointmentData
import com.jcm.vetterment.supabase.PaymentException
import com.jcm.vetterment.supabase.PaymentRepository
import kotlinx.coroutines.launch

// ─── Logic layer ──────────────────────────────────────────────────────────────

private enum class PaymentOutcome { PROCESSING, PAID, CANCELLED, FAILED }

/**
 * Shown when PayPal returns to the app (vetterment://payment).
 * Approved: the server captures and verifies the payment, then confirms the
 * booking. Cancelled/failed: explains why and offers "Try again" while the
 * 15-minute hold is still running.
 */
@Composable
fun PaymentProcessingScreen(
    orderId: String,
    isCancel: Boolean,
    navController: NavController
) {
    val paymentRepo = remember { PaymentRepository.getInstance() }
    val coroutineScope = rememberCoroutineScope()
    val context = LocalContext.current

    var outcome by remember { mutableStateOf(if (isCancel) PaymentOutcome.CANCELLED else PaymentOutcome.PROCESSING) }
    var message by remember { mutableStateOf(if (isCancel) "You cancelled the payment in PayPal." else "") }
    var appointment by remember { mutableStateOf<Appointment?>(null) }
    var isRetrying by remember { mutableStateOf(false) }
    var captureRetry by remember { mutableIntStateOf(0) }
    BackHandler(enabled = outcome == PaymentOutcome.PROCESSING) {}

    // Find the booking this order belongs to (owners can read their own payment rows).
    suspend fun loadAppointment(appointmentId: String?) {
        val id = appointmentId
            ?: paymentRepo.getPaymentByOrderId(orderId)?.appointment_id
            ?: return
        appointment = GetAppointmentData.getAppointmentById(id)
    }

    LaunchedEffect(orderId, isCancel, captureRetry) {
        if ((isCancel && captureRetry == 0) || orderId.isBlank() || orderId == "none") {
            loadAppointment(null)
            if (!isCancel) {
                outcome = PaymentOutcome.FAILED
                message = "PayPal didn’t send the payment details back."
            }
            return@LaunchedEffect
        }
        val result = paymentRepo.captureOrder(orderId)
        result.onSuccess {
            outcome = PaymentOutcome.PAID
            message = "Payment received, appointment confirmed."
            loadAppointment(it.appointment_id)
        }.onFailure { e ->
            val code = (e as? PaymentException)?.code
            outcome = if (code == "NOT_APPROVED") PaymentOutcome.CANCELLED else PaymentOutcome.FAILED
            message = e.message ?: "Couldn’t confirm your payment."
            loadAppointment(null)
        }
    }

    fun tryAgain() {
        val id = appointment?.id ?: return
        if (isRetrying) return
        isRetrying = true
        coroutineScope.launch {
            try {
                when (val r = startPayPalCheckout(context, id)) {
                    PayPalCheckoutResult.Opened -> Unit
                    is PayPalCheckoutResult.NeedsCapture -> {
                        if (r.orderId == orderId) {
                            outcome = PaymentOutcome.PROCESSING
                            message = ""
                            captureRetry++
                        } else {
                            navController.navigate(PetOwnerRoutes.paymentProcessing(r.orderId, false)) {
                                launchSingleTop = true
                            }
                        }
                    }
                    is PayPalCheckoutResult.Failed -> {
                        message = r.message
                        appointment = GetAppointmentData.getAppointmentById(id)
                    }
                }
            } finally {
                isRetrying = false
            }
        }
    }

    PaymentProcessingContent(
        outcome = outcome,
        message = message,
        appointment = appointment,
        isRetrying = isRetrying,
        onTryAgain = ::tryAgain,
        onViewAppointments = {
            navController.navigate(PetOwnerRoutes.Appointments) {
                popUpTo(PetOwnerRoutes.Dashboard)
                launchSingleTop = true
            }
        }
    )
}

// ─── UI layer ─────────────────────────────────────────────────────────────────

@Composable
private fun PaymentProcessingContent(
    outcome: PaymentOutcome,
    message: String,
    appointment: Appointment?,
    isRetrying: Boolean,
    onTryAgain: () -> Unit,
    onViewAppointments: () -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(24.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp, Alignment.CenterVertically),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        when (outcome) {
            PaymentOutcome.PROCESSING -> {
                CircularProgressIndicator(modifier = Modifier.size(48.dp), strokeWidth = 4.dp)
                Text("Verifying your payment…", style = MaterialTheme.typography.bodyLarge)
                Text(
                    "Please wait while we confirm the payment with PayPal.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            PaymentOutcome.PAID -> {
                OutcomeHeader(Icons.Filled.CheckCircle, MaterialTheme.colorScheme.primary, "Appointment confirmed", message)
                appointment?.let {
                    Text(
                        "${DisplayFormat.label(it.appointment_type)} on ${it.visitDateLabel}",
                        style = MaterialTheme.typography.bodyMedium
                    )
                    Text(
                        "Doctor's fee ₱${GetAppointmentData.doctorFee(it.appointment_type)} paid via PayPal",
                        style = MaterialTheme.typography.bodyMedium
                    )
                }
                Text(
                    "For refund requests, please contact the clinic. Refunds are processed by authorized clinic personnel.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center
                )
                Button(onClick = onViewAppointments) { Text("View appointments") }
            }
            PaymentOutcome.CANCELLED, PaymentOutcome.FAILED -> {
                val cancelled = outcome == PaymentOutcome.CANCELLED
                OutcomeHeader(
                    icon = if (cancelled) Icons.Filled.HourglassTop else Icons.Filled.Error,
                    tint = if (cancelled) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.error,
                    title = if (cancelled) "Payment not completed" else "Payment not confirmed",
                    message = message
                )
                RetrySection(appointment, isRetrying, onTryAgain)
                OutlinedButton(onClick = onViewAppointments) { Text("View appointments") }
            }
        }
    }
}

@Composable
private fun OutcomeHeader(icon: ImageVector, tint: androidx.compose.ui.graphics.Color, title: String, message: String) {
    Icon(imageVector = icon, contentDescription = null, tint = tint, modifier = Modifier.size(64.dp))
    Text(title, style = MaterialTheme.typography.headlineSmall)
    if (message.isNotBlank()) {
        Text(
            message,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center
        )
    }
}

/** "Try again" while the booking's hold is still running, with the time left. */
@Composable
private fun RetrySection(appointment: Appointment?, isRetrying: Boolean, onTryAgain: () -> Unit) {
    if (appointment == null || !appointment.isAwaitingPayment) {
        if (appointment?.payment_status == Appointment.PAYMENT_UNPAID) {
            Text(
                "The payment window has ended and the slot was released. Please book again.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error,
                textAlign = TextAlign.Center
            )
        }
        return
    }
    val remaining = rememberHoldRemaining(appointment)
    if (remaining <= 0L) {
        Text(
            "The 15-minute payment window has ended. Please book again.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.error,
            textAlign = TextAlign.Center
        )
        return
    }
    Text("Slot held for ${formatHoldRemaining(remaining)}", style = MaterialTheme.typography.titleMedium)
    Button(onClick = onTryAgain, enabled = !isRetrying) {
        if (isRetrying) SubmissionProgress("Opening PayPal…") else Text("Try again")
    }
}
