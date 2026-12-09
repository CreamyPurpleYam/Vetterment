package com.jcm.vetterment.features.components

import androidx.compose.foundation.clickable
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.EventBusy
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import com.jcm.vetterment.features.data_models.Appointment
import com.jcm.vetterment.features.pet_owner.SlotsCard
import com.jcm.vetterment.supabase.AppointmentActionException
import com.jcm.vetterment.supabase.GetAppointmentData
import com.jcm.vetterment.supabase.earliestBookingDate
import com.jcm.vetterment.supabase.validateBookingDate
import kotlinx.coroutines.launch

// ─── Logic ────────────────────────────────────────────────────────────────────

/** Shown to owners before they pay: what happens if they miss the visit. */
const val MISSED_VISIT_POLICY =
    "Please arrive by ${Appointment.CLINIC_CUTOFF_LABEL} on your visit day. If you miss your visit, " +
        "your booking expires and you have ${Appointment.RESCHEDULE_WINDOW_DAYS} days to pick a new date " +
        "at no extra charge. If you cancel or don't reschedule in time, your fee is refunded to your " +
        "PayPal after staff approve it."

/** Owner-facing fee text, always the doctor's fee (never the PayPal test amount). */
fun doctorFeeLabel(appointment: Appointment): String =
    "₱${GetAppointmentData.doctorFee(appointment.appointment_type)}"

/** Amber colours for EXPIRED, distinct from the red used for cancelled/no-show. */
@Composable
fun expiredContainerColor(): Color = if (isSystemInDarkTheme()) Color(0xFF5C3B00) else Color(0xFFFFE0B2)

@Composable
fun expiredContentColor(): Color = if (isSystemInDarkTheme()) Color(0xFFFFDDB3) else Color(0xFF6B3A00)

/** "Expired · reschedule by Dec 15, 2026, 4:45 PM" or a days-left version. */
fun expiredSummary(appointment: Appointment): String {
    val deadline = appointment.rescheduleDeadlineLabel
    return when {
        !appointment.canReschedule() -> "Expired · reschedule window ended"
        deadline != null -> "Expired · reschedule by $deadline"
        else -> "Expired · reschedule within ${Appointment.RESCHEDULE_WINDOW_DAYS} days"
    }
}

// ─── UI ───────────────────────────────────────────────────────────────────────

/** Amber banner for a missed visit (owner dashboard and appointment cards). */
@Composable
fun MissedVisitBanner(
    appointment: Appointment,
    petName: String?,
    modifier: Modifier = Modifier,
    onClick: (() -> Unit)? = null
) {
    val daysLeft = appointment.daysLeftToReschedule()
    Card(
        modifier = modifier
            .fillMaxWidth()
            .then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier),
        colors = CardDefaults.cardColors(containerColor = expiredContainerColor())
    ) {
        Row(
            modifier = Modifier.padding(12.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(Icons.Filled.EventBusy, contentDescription = null, tint = expiredContentColor())
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    "Missed visit${petName?.let { " for $it" } ?: ""}",
                    style = MaterialTheme.typography.titleSmall,
                    color = expiredContentColor()
                )
                Text(
                    buildString {
                        append(expiredSummary(appointment))
                        if (appointment.canReschedule() && daysLeft > 0) {
                            append(" (${if (daysLeft == 1) "1 day" else "$daysLeft days"} left)")
                        }
                        append(". Tap to pick a new date.")
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = expiredContentColor()
                )
            }
        }
    }
}

/**
 * Expiry details plus Reschedule / Cancel actions, used on the owner and staff
 * appointment detail screens. [forOwner] switches the wording.
 */
@Composable
fun ExpiredBookingCard(
    appointment: Appointment,
    forOwner: Boolean,
    onReschedule: () -> Unit,
    onCancel: () -> Unit
) {
    val canReschedule = appointment.canReschedule()
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = expiredContainerColor())
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Text("Missed visit", style = MaterialTheme.typography.titleMedium, color = expiredContentColor())
            Text(
                if (forOwner)
                    "Your pet wasn't brought in by ${Appointment.CLINIC_CUTOFF_LABEL} on " +
                        "${DisplayFormat.date(appointment.appointment_date)}, so this booking expired."
                else
                    "Not seen by ${Appointment.CLINIC_CUTOFF_LABEL} on ${DisplayFormat.date(appointment.appointment_date)}. " +
                        "The owner or staff can move it to a new date.",
                style = MaterialTheme.typography.bodyMedium,
                color = expiredContentColor()
            )
            Text(
                expiredSummary(appointment),
                style = MaterialTheme.typography.labelLarge,
                color = expiredContentColor()
            )
            if (appointment.wasPaidOnline) {
                Text(
                    if (forOwner)
                        "Your ${doctorFeeLabel(appointment)} doctor's fee paid via PayPal carries over to the new date. " +
                            "If you cancel or don't reschedule in time, it's refunded to your PayPal after staff approve it."
                    else
                        "Paid via PayPal. The payment carries over; cancelling sends it to Refunds to send.",
                    style = MaterialTheme.typography.bodySmall,
                    color = expiredContentColor()
                )
            }
            if (canReschedule) {
                Button(onClick = onReschedule, modifier = Modifier.fillMaxWidth()) {
                    Text(if (forOwner) "Reschedule" else "Reschedule for owner")
                }
                OutlinedButton(onClick = onCancel, modifier = Modifier.fillMaxWidth()) {
                    Text("Cancel booking")
                }
            }
        }
    }
}

/** Previous date and reschedule count, shown once a booking has been moved. */
@Composable
fun RescheduleHistoryText(appointment: Appointment) {
    val previous = appointment.previous_appointment_date ?: return
    Text(
        "Rescheduled from ${DisplayFormat.date(previous)}" +
            if (appointment.reschedule_count > 1) " (moved ${appointment.reschedule_count} times)" else "",
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant
    )
}

/**
 * Picks a new date for an EXPIRED booking (tomorrow or later, shows slots
 * left), then confirms. On success calls [onRescheduled] with the saved row.
 */
@Composable
fun RescheduleDialog(
    appointment: Appointment,
    forOwner: Boolean,
    onDismiss: () -> Unit,
    onRescheduled: (Appointment) -> Unit
) {
    val scope = rememberCoroutineScope()
    var date by remember { mutableStateOf("") }
    var slotsTaken by remember { mutableStateOf<Int?>(null) }
    var isLoadingSlots by remember { mutableStateOf(false) }
    var confirming by remember { mutableStateOf(false) }
    var isSaving by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf("") }

    val dateError = date.takeIf { it.isNotBlank() }?.let(::validateBookingDate).orEmpty()
    val isFull = (slotsTaken ?: 0) >= GetAppointmentData.DAILY_BOOKING_LIMIT

    LaunchedEffect(date) {
        slotsTaken = null
        if (date.isBlank() || validateBookingDate(date) != null) return@LaunchedEffect
        isLoadingSlots = true
        slotsTaken = GetAppointmentData.getSlotsTaken(date)
        isLoadingSlots = false
    }

    fun save() {
        val id = appointment.id ?: return
        isSaving = true
        error = ""
        scope.launch {
            try {
                onRescheduled(GetAppointmentData.rescheduleAppointment(id, date))
            } catch (e: AppointmentActionException) {
                error = e.message.orEmpty()
                confirming = false
            } finally {
                isSaving = false
            }
        }
    }

    AlertDialog(
        onDismissRequest = { if (!isSaving) onDismiss() },
        properties = submissionDialogProperties(isSaving),
        title = { Text(if (confirming) "Confirm new date" else "Pick a new date") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                if (!confirming) {
                    DatePickerField(
                        value = date,
                        label = "New visit date",
                        errorMessage = dateError,
                        onValueChange = { date = it; error = "" },
                        enabled = !isSaving,
                        minimumDate = ::earliestBookingDate
                    )
                    if (date.isNotBlank() && dateError.isBlank()) {
                        SlotsCard(slotsTaken = slotsTaken, isLoading = isLoadingSlots, isFull = isFull)
                    }
                    Text(
                        "Walk-ins are seen first-come, first-served until ${Appointment.CLINIC_CUTOFF_LABEL}.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                } else {
                    Text(
                        buildString {
                            append("Move this booking to ${DisplayFormat.date(date)}? ")
                            if (appointment.wasPaidOnline) {
                                append(
                                    if (forOwner) "Your ${doctorFeeLabel(appointment)} doctor's fee paid via PayPal carries over. You won't be charged again. "
                                    else "The owner's PayPal payment carries over; they won't be charged again. "
                                )
                            }
                            append("Staff will confirm the new date.")
                        },
                        style = MaterialTheme.typography.bodyMedium
                    )
                }
                if (error.isNotBlank()) {
                    Text(error, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                }
            }
        },
        confirmButton = {
            if (!confirming) {
                TextButton(
                    enabled = date.isNotBlank() && dateError.isBlank() && !isFull && !isLoadingSlots,
                    onClick = { confirming = true }
                ) { Text("Continue") }
            } else {
                TextButton(enabled = !isSaving, onClick = ::save) {
                    if (isSaving) SubmissionProgress("Saving…") else Text("Reschedule")
                }
            }
        },
        dismissButton = {
            TextButton(
                enabled = !isSaving,
                onClick = { if (confirming) confirming = false else onDismiss() }
            ) { Text(if (confirming) "Back" else "Close") }
        }
    )
}

/** Warning dialog before cancelling an EXPIRED booking. */
@Composable
fun CancelExpiredDialog(
    appointment: Appointment,
    forOwner: Boolean,
    onDismiss: () -> Unit,
    onCancelled: (Appointment) -> Unit
) {
    val scope = rememberCoroutineScope()
    var isSaving by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf("") }

    AlertDialog(
        onDismissRequest = { if (!isSaving) onDismiss() },
        properties = submissionDialogProperties(isSaving),
        title = { Text("Cancel this booking?") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    when {
                        !appointment.wasPaidOnline -> "This missed visit will be cancelled. This can't be undone."
                        forOwner -> "Your ${doctorFeeLabel(appointment)} doctor's fee will be returned to your PayPal " +
                            "account once clinic staff approve the refund, usually within 1-2 days. This can't be undone."
                        else -> "The booking will be cancelled and its PayPal payment added to Refunds to send. This can't be undone."
                    }
                )
                if (error.isNotBlank()) {
                    Text(error, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                }
            }
        },
        confirmButton = {
            TextButton(
                enabled = !isSaving,
                onClick = {
                    val id = appointment.id ?: return@TextButton
                    isSaving = true
                    error = ""
                    scope.launch {
                        try {
                            onCancelled(GetAppointmentData.cancelExpiredAppointment(id))
                        } catch (e: AppointmentActionException) {
                            error = e.message.orEmpty()
                        } finally {
                            isSaving = false
                        }
                    }
                }
            ) {
                if (isSaving) SubmissionProgress("Cancelling…")
                else Text("Cancel booking", color = MaterialTheme.colorScheme.error)
            }
        },
        dismissButton = {
            TextButton(enabled = !isSaving, onClick = onDismiss) { Text("Keep booking") }
        }
    )
}
