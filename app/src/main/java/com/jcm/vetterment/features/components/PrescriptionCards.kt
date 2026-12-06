package com.jcm.vetterment.features.components

import android.Manifest
import android.content.Intent
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import com.jcm.vetterment.features.data_models.Pet
import com.jcm.vetterment.features.data_models.Prescription
import com.jcm.vetterment.reminders.PrescriptionReminders
import com.jcm.vetterment.supabase.PrescriptionSchedule
import java.time.LocalDate

// Shared prescription UI: the staff pet profile / case details (vets prescribe,
// clinical staff view) and the pet owner's Prescriptions section with reminders.

// ─── UI Layer ────────────────────────────────────────────────────────────────

/** One prescribed medicine and its schedule. */
@Composable
fun PrescriptionCard(
    prescription: Prescription,
    vetName: String? = null,
    onEditClick: (() -> Unit)? = null,
    onStopClick: (() -> Unit)? = null
) {
    OutlinedCard(modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    prescription.medicine_name,
                    style = MaterialTheme.typography.titleMedium,
                    modifier = Modifier.weight(1f)
                )
                PrescriptionStatusBadge(prescription)
                onEditClick?.let {
                    IconButton(onClick = it, modifier = Modifier.size(36.dp)) {
                        Icon(Icons.Filled.Edit, contentDescription = "Edit ${prescription.medicine_name}")
                    }
                }
            }
            Text("${prescription.dose}, ${prescription.frequency.lowercase()}", style = MaterialTheme.typography.bodyMedium)
            Text(
                "Times: ${PrescriptionSchedule.timesLabel(prescription)}",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.primary
            )
            Text(
                "${PrescriptionSchedule.dateRangeLabel(prescription)} (${PrescriptionSchedule.durationLabel(prescription)})",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            prescription.instructions?.takeIf { it.isNotBlank() }?.let {
                Text(it, style = MaterialTheme.typography.bodySmall, fontStyle = FontStyle.Italic)
            }
            vetName?.takeIf { it.isNotBlank() }?.let {
                Text(
                    "Prescribed by ${if (it.startsWith("Dr", ignoreCase = true)) it else "Dr. $it"}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            onStopClick?.let {
                TextButton(onClick = it, contentPadding = PaddingValues(0.dp)) {
                    Text("Stop medicine", color = MaterialTheme.colorScheme.error)
                }
            }
        }
    }
}

/** Small pill: "3 days left", "Ongoing", "Completed", "Stopped", "Starts ...". */
@Composable
fun PrescriptionStatusBadge(prescription: Prescription) {
    val label = PrescriptionSchedule.statusLabel(prescription)
    val (container, content) = when {
        !prescription.is_active -> MaterialTheme.colorScheme.surfaceVariant to MaterialTheme.colorScheme.onSurfaceVariant
        !PrescriptionSchedule.isCurrent(prescription) -> MaterialTheme.colorScheme.surfaceVariant to MaterialTheme.colorScheme.onSurfaceVariant
        PrescriptionSchedule.isActiveOn(prescription) -> MaterialTheme.colorScheme.secondaryContainer to MaterialTheme.colorScheme.onSecondaryContainer
        else -> MaterialTheme.colorScheme.tertiaryContainer to MaterialTheme.colorScheme.onTertiaryContainer
    }
    RxPill(label, container, content)
}

/**
 * Current prescriptions with a split-out history. Used by the staff pet profile
 * and case details; owners use [OwnerPrescriptionsSection].
 */
@Composable
fun PrescriptionList(
    prescriptions: List<Prescription>,
    vetNames: Map<String, String> = emptyMap(),
    emptyText: String,
    onEditClick: ((Prescription) -> Unit)? = null,
    onStopClick: ((Prescription) -> Unit)? = null
) {
    val today = LocalDate.now()
    val sorted = PrescriptionSchedule.sortForDisplay(prescriptions, today)
    val current = sorted.filter { PrescriptionSchedule.isCurrent(it, today) }
    val past = sorted - current.toSet()
    var showPast by rememberSaveable { mutableStateOf(false) }

    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (current.isEmpty()) {
            Text(emptyText, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        current.forEach { p ->
            PrescriptionCard(
                prescription = p,
                vetName = p.prescribed_by?.let { vetNames[it] },
                onEditClick = onEditClick?.let { edit -> { edit(p) } },
                onStopClick = onStopClick?.let { stop -> { stop(p) } }
            )
        }
        if (past.isNotEmpty()) {
            TextButton(onClick = { showPast = !showPast }) {
                Text(if (showPast) "Hide past prescriptions" else "Past prescriptions (${past.size})")
            }
            if (showPast) {
                past.forEach { p -> PrescriptionCard(prescription = p, vetName = p.prescribed_by?.let { vetNames[it] }) }
            }
        }
    }
}

/**
 * The pet owner's Prescriptions section on the pet profile. Reminders are
 * mandatory: every current medicine with dose times is reminded automatically.
 */
@Composable
fun OwnerPrescriptionsSection(
    pet: Pet,
    prescriptions: List<Prescription>,
    vetNames: Map<String, String>,
    isLoading: Boolean,
    errorMessage: String
) {
    val withTimes = prescriptions.filter { PrescriptionSchedule.isCurrent(it) && it.dose_times.isNotEmpty() }

    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow)
    ) {
        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Surface(
                    modifier = Modifier.size(40.dp),
                    shape = RoundedCornerShape(10.dp),
                    color = MaterialTheme.colorScheme.primaryContainer
                ) {
                    Box(contentAlignment = Alignment.Center) { Text("💊", style = MaterialTheme.typography.titleMedium) }
                }
                Spacer(modifier = Modifier.width(12.dp))
                Text("Prescriptions", style = MaterialTheme.typography.titleMedium)
            }
            HorizontalDivider()
            when {
                isLoading -> ListStatus(true, "", false, "")
                errorMessage.isNotBlank() -> ListStatus(false, errorMessage, false, "")
                prescriptions.isEmpty() -> Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text("No prescriptions yet", style = MaterialTheme.typography.titleSmall)
                    Text(
                        "Medicines the veterinarian prescribes for ${pet.name} will appear here with their schedule.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                else -> {
                    if (withTimes.isNotEmpty()) {
                        Text(
                            "This phone reminds you at each dose time.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        ReminderPermissionBanner()
                    }
                    PrescriptionList(
                        prescriptions = prescriptions,
                        vetNames = vetNames,
                        emptyText = "No current prescriptions."
                    )
                }
            }
        }
    }
}

/** Asks for notification permission when reminders can't be shown yet. */
@Composable
fun ReminderPermissionBanner() {
    val context = LocalContext.current
    var allowed by remember { mutableStateOf(PrescriptionReminders.areNotificationsAllowed(context)) }
    LifecycleResumeEffect(Unit) {
        allowed = PrescriptionReminders.areNotificationsAllowed(context)
        onPauseOrDispose { }
    }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        allowed = granted || PrescriptionReminders.areNotificationsAllowed(context)
        if (!allowed) openNotificationSettings(context)
    }
    if (allowed) return
    OutlinedCard(modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text("Medicine reminders need notifications. Turn them on so reminders appear on this phone.", style = MaterialTheme.typography.bodyMedium)
            Button(onClick = {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) launcher.launch(Manifest.permission.POST_NOTIFICATIONS)
                else openNotificationSettings(context)
            }) { Text("Allow reminders") }
        }
    }
}

/**
 * Asks once (per screen visit) for Android 13+ notification permission so
 * medicine reminders can show, then falls back to [ReminderPermissionBanner].
 * Shown on the pet owner's home screen.
 */
@Composable
fun RequestReminderPermission() {
    val context = LocalContext.current
    var asked by rememberSaveable { mutableStateOf(false) }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { }
    LaunchedEffect(Unit) {
        if (!asked && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            !PrescriptionReminders.areNotificationsAllowed(context)
        ) {
            asked = true
            launcher.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
    }
}

// ─── Functions ───────────────────────────────────────────────────────────────

@Composable
private fun RxPill(label: String, container: Color, content: Color) {
    Surface(color = container, contentColor = content, shape = RoundedCornerShape(50)) {
        Text(label, style = MaterialTheme.typography.labelMedium, modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp))
    }
}

private fun openNotificationSettings(context: android.content.Context) {
    val intent = Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
        .putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    runCatching { context.startActivity(intent) }
}
