package com.jcm.vetterment.features.staff.appointments

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.unit.dp
import com.jcm.vetterment.features.components.SubmissionProgress
import com.jcm.vetterment.features.components.submissionDialogProperties
import com.jcm.vetterment.features.data_models.Appointment
import com.jcm.vetterment.supabase.AppointmentPayment
import com.jcm.vetterment.supabase.PaymentException
import com.jcm.vetterment.supabase.PaymentRepository
import kotlinx.coroutines.launch

// ─── Logic ────────────────────────────────────────────────────────────────────

/** Result of a refund attempt, with a message ready to show staff. */
data class RefundResult(val refunded: Boolean, val message: String)

/** Sends the refund through the refund-paypal-payment Edge Function. */
suspend fun sendPayPalRefund(appointmentId: String): RefundResult =
    PaymentRepository.getInstance().sendRefund(appointmentId).fold(
        onSuccess = { r ->
            val amount = r.amount?.toDoubleOrNull()?.let { formatMoney(it, r.currency ?: "PHP") } ?: "The payment"
            if (r.status == "REFUNDED") RefundResult(true, "$amount was refunded to the owner's PayPal.")
            else RefundResult(false, "PayPal is still processing the refund of $amount. Check again later.")
        },
        onFailure = { e ->
            RefundResult(false, (e as? PaymentException)?.message ?: "Couldn't send the refund. Try again.")
        }
    )

/** "₱1.00" style amount for the true captured PayPal value (staff only). */
fun formatMoney(amount: Double, currency: String = "PHP"): String =
    (if (currency == "PHP") "₱" else "$currency ") + "%,.2f".format(amount)

// ─── UI ───────────────────────────────────────────────────────────────────────

/** "Send ₱X back to the owner's PayPal? This can't be undone." */
@Composable
fun SendRefundDialog(
    appointment: Appointment,
    payment: AppointmentPayment?,
    ownerName: String?,
    onDismiss: () -> Unit,
    onDone: (RefundResult) -> Unit
) {
    val scope = rememberCoroutineScope()
    var isSending by remember { mutableStateOf(false) }
    val amount = payment?.let { formatMoney(it.amount, it.currency) } ?: "the captured payment"

    AlertDialog(
        onDismissRequest = { if (!isSending) onDismiss() },
        properties = submissionDialogProperties(isSending),
        title = { Text("Send refund?") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Send $amount back to ${ownerName ?: "the owner"}'s PayPal? This can't be undone.")
                appointment.cancellation_reason?.let {
                    Text("Reason: $it", style = MaterialTheme.typography.bodySmall)
                }
            }
        },
        confirmButton = {
            TextButton(
                enabled = !isSending && payment != null,
                onClick = {
                    val id = appointment.id ?: return@TextButton
                    isSending = true
                    scope.launch {
                        try {
                            onDone(sendPayPalRefund(id))
                        } finally {
                            isSending = false
                        }
                    }
                }
            ) { if (isSending) SubmissionProgress("Sending…") else Text("Send refund") }
        },
        dismissButton = {
            TextButton(enabled = !isSending, onClick = onDismiss) { Text("Not now") }
        }
    )
}
