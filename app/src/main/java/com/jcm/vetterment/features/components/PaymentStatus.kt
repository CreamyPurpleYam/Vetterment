package com.jcm.vetterment.features.components

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import androidx.browser.customtabs.CustomTabsIntent
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import com.jcm.vetterment.features.data_models.Appointment
import com.jcm.vetterment.supabase.PaymentException
import com.jcm.vetterment.supabase.PaymentRepository
import kotlinx.coroutines.delay

// ─── Logic ────────────────────────────────────────────────────────────────────

/** Outcome of tapping "Pay now" / booking: PayPal opened, already approved, or an error. */
sealed interface PayPalCheckoutResult {
    data object Opened : PayPalCheckoutResult
    data class NeedsCapture(val orderId: String) : PayPalCheckoutResult
    data class Failed(val code: String, val message: String) : PayPalCheckoutResult
}

/**
 * Asks the server for the booking's PayPal order and opens the approval page in
 * a Chrome Custom Tab. PayPal returns to the app via vetterment://payment.
 */
suspend fun startPayPalCheckout(context: Context, appointmentId: String): PayPalCheckoutResult {
    val result = PaymentRepository.getInstance().createOrder(appointmentId)
    val order = result.getOrElse { e ->
        val pe = e as? PaymentException
        return PayPalCheckoutResult.Failed(pe?.code ?: "SERVER_ERROR", e.message ?: "Couldn’t start the payment.")
    }
    if (order.needs_capture) return PayPalCheckoutResult.NeedsCapture(order.order_id)
    val url = order.approve_url
        ?: return PayPalCheckoutResult.Failed("PAYPAL_ERROR", "PayPal didn’t return a payment page. Try again.")
    openPayPalCheckout(context, url)
    return PayPalCheckoutResult.Opened
}

/** Opens [url] in a Custom Tab, falling back to any browser. */
fun openPayPalCheckout(context: Context, url: String) {
    val uri = url.toUri()
    try {
        CustomTabsIntent.Builder()
            .setShowTitle(true)
            .build()
            .launchUrl(context, uri)
    } catch (_: ActivityNotFoundException) {
        context.startActivity(Intent(Intent.ACTION_VIEW, uri).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }
}

/** "mm:ss" for a remaining duration. */
fun formatHoldRemaining(millis: Long): String {
    val totalSeconds = (millis / 1000).coerceAtLeast(0)
    return "%d:%02d".format(totalSeconds / 60, totalSeconds % 60)
}

/** Live countdown of an appointment's payment hold, ticking every second. */
@Composable
fun rememberHoldRemaining(appointment: Appointment): Long {
    var remaining by remember(appointment.id, appointment.payment_hold_expires_at) {
        mutableLongStateOf(appointment.paymentHoldRemainingMillis())
    }
    LaunchedEffect(appointment.id, appointment.payment_hold_expires_at, appointment.payment_status) {
        while (appointment.isAwaitingPayment) {
            remaining = appointment.paymentHoldRemainingMillis()
            if (remaining <= 0L) break
            delay(1_000)
        }
    }
    return remaining
}

/** Payment label for an appointment as shown to owners and staff. */
fun paymentLabel(appointment: Appointment, remainingMillis: Long): String = when {
    appointment.payment_status == Appointment.PAYMENT_SANDBOX -> "PayPal Sandbox booking"
    appointment.payment_status == Appointment.PAYMENT_PAID -> "Paid via PayPal"
    appointment.isRefundRequested ->
        "Refund pending, ₱${com.jcm.vetterment.supabase.GetAppointmentData.doctorFee(appointment.appointment_type)}"
    appointment.isRefunded ->
        "Refunded to PayPal, ₱${com.jcm.vetterment.supabase.GetAppointmentData.doctorFee(appointment.appointment_type)}"
    appointment.isAwaitingPayment && remainingMillis > 0 ->
        "Awaiting payment, ${formatHoldRemaining(remainingMillis)} left"
    appointment.payment_status == Appointment.PAYMENT_UNPAID -> "Payment window expired"
    else -> "Payment not required"
}

// ─── UI ───────────────────────────────────────────────────────────────────────

/** Small chip showing the booking-fee payment state. */
@Composable
fun PaymentStatusChip(appointment: Appointment, modifier: Modifier = Modifier) {
    val remaining = rememberHoldRemaining(appointment)
    val paid = appointment.payment_status == Appointment.PAYMENT_PAID
    val awaiting = appointment.isAwaitingPayment && remaining > 0
    val expired = appointment.payment_status == Appointment.PAYMENT_UNPAID && !awaiting
    val refundPending = appointment.isRefundRequested
    val refunded = appointment.isRefunded

    val container = when {
        refundPending -> MaterialTheme.colorScheme.tertiaryContainer
        refunded -> MaterialTheme.colorScheme.secondaryContainer
        paid -> MaterialTheme.colorScheme.primaryContainer
        awaiting -> MaterialTheme.colorScheme.tertiaryContainer
        expired -> MaterialTheme.colorScheme.errorContainer
        else -> MaterialTheme.colorScheme.surfaceVariant
    }
    val content = when {
        refundPending -> MaterialTheme.colorScheme.onTertiaryContainer
        refunded -> MaterialTheme.colorScheme.onSecondaryContainer
        paid -> MaterialTheme.colorScheme.onPrimaryContainer
        awaiting -> MaterialTheme.colorScheme.onTertiaryContainer
        expired -> MaterialTheme.colorScheme.onErrorContainer
        else -> MaterialTheme.colorScheme.onSurfaceVariant
    }
    Surface(shape = MaterialTheme.shapes.small, color = container, modifier = modifier) {
        Text(
            text = paymentLabel(appointment, remaining),
            style = MaterialTheme.typography.labelSmall,
            color = content,
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
        )
    }
}
