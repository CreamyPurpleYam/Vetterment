package com.jcm.vetterment.features.components

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.outlined.Link
import androidx.compose.material.icons.outlined.NotificationsActive
import androidx.compose.material.icons.outlined.Timer
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.jcm.vetterment.features.data_models.Case
import com.jcm.vetterment.features.data_models.CaseProgress
import com.jcm.vetterment.features.data_models.FollowUpRequest
import com.jcm.vetterment.features.staff.cases.SurgeryEstimates
import com.jcm.vetterment.supabase.clinicDate
import java.time.LocalDate

// Shared by the staff and owner case screens: surgery estimate, follow-up links
// between cases, and vet-to-owner follow-up visit requests.

/** "Consultation · Dec 6, 2026" for a case in a link or list. */
fun caseShortTitle(case: Case): String =
    "${DisplayFormat.label(case.case_type)} · ${DisplayFormat.date(case.admission_date ?: case.created_at)}"

// ─── Surgery estimate ───────────────────────────────────────────────────────────

@Composable
fun SurgeryEstimateSection(case: Case, progress: List<CaseProgress>, onEditClick: (() -> Unit)?) {
    if (!case.case_type.equals("SURGERY", ignoreCase = true)) return
    OutlinedCard(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Outlined.Timer, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                Spacer(Modifier.width(8.dp))
                Text("Surgery estimate", style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f))
                onEditClick?.let { TextButton(onClick = it) { Text(if (case.surgery_type == null) "+ Set" else "Edit") } }
            }
            val type = case.surgery_type
            if (type == null) {
                Text(
                    if (onEditClick != null) "Pick the procedure to show its estimated duration."
                    else "The vet hasn't set the procedure yet.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            } else {
                Text(type, style = MaterialTheme.typography.bodyMedium)
                Text(
                    case.surgery_minutes?.let { "Estimated duration: ${SurgeryEstimates.durationLabel(it)}" }
                        ?: "No estimated duration for this procedure.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                SurgeryEstimates.expectedFinishLabel(case, progress)?.let {
                    Text(it, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
                }
                Text(
                    "An estimate only. The actual time depends on what the vet finds during surgery.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SurgeryEstimateDialog(
    currentType: String?,
    currentMinutes: Int?,
    isSaving: Boolean,
    error: String,
    onDismiss: () -> Unit,
    onSave: (type: String, minutes: Int?) -> Unit
) {
    var type by remember { mutableStateOf(currentType ?: SurgeryEstimates.PROCEDURES.first().name) }
    var minutesText by remember {
        mutableStateOf((currentMinutes ?: SurgeryEstimates.defaultMinutes(type))?.toString() ?: "")
    }
    var expanded by remember { mutableStateOf(false) }
    var validation by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = { if (!isSaving) onDismiss() },
        properties = submissionDialogProperties(isSaving),
        title = { Text("Surgery estimate") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                if (validation.isNotBlank() || error.isNotBlank()) {
                    Text(validation.ifBlank { error }, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                }
                ExposedDropdownMenuBox(expanded = expanded, onExpandedChange = { if (!isSaving) expanded = it }) {
                    OutlinedTextField(
                        value = type, onValueChange = {}, readOnly = true, enabled = !isSaving,
                        label = { Text("Procedure") },
                        trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded) },
                        modifier = Modifier.menuAnchor(ExposedDropdownMenuAnchorType.PrimaryNotEditable, !isSaving).fillMaxWidth()
                    )
                    ExposedDropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
                        SurgeryEstimates.PROCEDURES.forEach { procedure ->
                            DropdownMenuItem(
                                text = {
                                    Text(procedure.minutes?.let { "${procedure.name} (${SurgeryEstimates.durationLabel(it)})" }
                                        ?: procedure.name)
                                },
                                onClick = {
                                    expanded = false
                                    type = procedure.name
                                    minutesText = procedure.minutes?.toString() ?: ""
                                    validation = ""
                                }
                            )
                        }
                    }
                }
                OutlinedTextField(
                    value = minutesText,
                    onValueChange = { minutesText = it.filter(Char::isDigit).take(3); validation = "" },
                    label = { Text("Estimated minutes") },
                    supportingText = { Text("Suggested for the procedure; change it if needed.") },
                    singleLine = true, enabled = !isSaving,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    modifier = Modifier.fillMaxWidth()
                )
            }
        },
        confirmButton = {
            Button(enabled = !isSaving, onClick = {
                val minutes = minutesText.trim().takeIf { it.isNotEmpty() }?.toIntOrNull()
                validation = when {
                    minutesText.isNotBlank() && (minutes == null || minutes !in 5..720) -> "Enter 5 to 720 minutes."
                    minutes == null && type != SurgeryEstimates.OTHER -> "Enter the estimated minutes."
                    else -> ""
                }
                if (validation.isEmpty()) onSave(type, minutes)
            }) { if (isSaving) SubmissionProgress("Saving...") else Text("Save") }
        },
        dismissButton = { TextButton(onClick = onDismiss, enabled = !isSaving) { Text("Cancel") } }
    )
}

// ─── Follow-up links between cases ──────────────────────────────────────────────

/**
 * "Follow-up of" (tappable link to the earlier case) and the follow-up visits
 * recorded after this case. [onLinkClick] lets the vet set or change the link.
 */
@Composable
fun CaseFollowUpLinks(
    previous: Case?,
    followUps: List<Case>,
    onOpenCase: (Case) -> Unit,
    onLinkClick: (() -> Unit)? = null
) {
    if (previous == null && followUps.isEmpty() && onLinkClick == null) return
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (previous != null) {
            LinkedCaseCard("Follow-up of", previous) { onOpenCase(previous) }
        }
        followUps.forEach { next -> LinkedCaseCard("Follow-up visit", next) { onOpenCase(next) } }
        onLinkClick?.let {
            TextButton(onClick = it) {
                Icon(Icons.Outlined.Link, contentDescription = null)
                Spacer(Modifier.width(6.dp))
                Text(if (previous == null) "Mark as follow-up of an earlier case" else "Change linked case")
            }
        }
    }
}

@Composable
private fun LinkedCaseCard(label: String, case: Case, onClick: () -> Unit) {
    OutlinedCard(onClick = onClick, modifier = Modifier.fillMaxWidth()) {
        Row(Modifier.fillMaxWidth().padding(14.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(label, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
                Text(caseShortTitle(case), style = MaterialTheme.typography.titleSmall)
                case.diagnosis?.takeIf { it.isNotBlank() }?.let {
                    Text(clinicalDisplayText(it), style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
            Icon(Icons.AutoMirrored.Filled.ArrowForward, contentDescription = "Open case", tint = MaterialTheme.colorScheme.primary)
        }
    }
}

@Composable
fun LinkPreviousCaseDialog(
    candidates: List<Case>?,
    currentId: String?,
    isSaving: Boolean,
    error: String,
    onDismiss: () -> Unit,
    onPick: (Case?) -> Unit
) {
    AlertDialog(
        onDismissRequest = { if (!isSaving) onDismiss() },
        properties = submissionDialogProperties(isSaving),
        title = { Text("Follow-up of which case?") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (error.isNotBlank()) Text(error, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                when {
                    isSaving -> SubmissionProgress("Saving...")
                    candidates == null -> SubmissionProgress("Loading cases...")
                    candidates.isEmpty() -> Text("This pet has no earlier cases.", style = MaterialTheme.typography.bodyMedium)
                    else -> LazyColumn(Modifier.heightIn(max = 360.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        items(candidates, key = { it.id ?: "" }) { option ->
                            val selected = option.id == currentId
                            OutlinedCard(onClick = { onPick(option) }, modifier = Modifier.fillMaxWidth(),
                                colors = if (selected) CardDefaults.outlinedCardColors(
                                    containerColor = MaterialTheme.colorScheme.secondaryContainer,
                                    contentColor = MaterialTheme.colorScheme.onSecondaryContainer
                                ) else CardDefaults.outlinedCardColors()) {
                                Column(Modifier.padding(12.dp)) {
                                    Text(caseShortTitle(option), style = MaterialTheme.typography.bodyMedium)
                                    option.diagnosis?.takeIf { it.isNotBlank() }?.let {
                                        Text(clinicalDisplayText(it), style = MaterialTheme.typography.bodySmall,
                                            maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    }
                                }
                            }
                        }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss, enabled = !isSaving) { Text("Close") } },
        dismissButton = if (currentId != null) {
            { TextButton(onClick = { onPick(null) }, enabled = !isSaving) { Text("Remove link") } }
        } else null
    )
}

// ─── Follow-up visit requests (vet → owner, in-app only) ────────────────────────

/** Staff view on a case: open requests, and the vet's "Request follow-up visit" button. */
@Composable
fun FollowUpRequestsSection(
    requests: List<FollowUpRequest>,
    onRequestClick: (() -> Unit)?,
    onCancel: ((FollowUpRequest) -> Unit)?
) {
    val visible = requests.filter { it.isOpen }
    if (visible.isEmpty() && onRequestClick == null) return
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        visible.forEach { request ->
            OutlinedCard(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text("Follow-up visit requested", style = MaterialTheme.typography.titleSmall)
                    Text(
                        buildString {
                            append("Sent ${DisplayFormat.date(request.created_at)}")
                            request.due_date?.let { append(" · come back by ${DisplayFormat.date(it)}") }
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    request.message?.let { Text(it, style = MaterialTheme.typography.bodyMedium) }
                    Text(
                        if (request.status == FollowUpRequest.STATUS_ACKNOWLEDGED) "The owner has seen this request."
                        else "Waiting for the owner to see it in the app.",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.primary
                    )
                    onCancel?.let { cancel ->
                        TextButton(onClick = { cancel(request) }, modifier = Modifier.align(Alignment.End)) { Text("Withdraw") }
                    }
                }
            }
        }
        onRequestClick?.let {
            OutlinedButton(onClick = it, modifier = Modifier.fillMaxWidth()) {
                Icon(Icons.Outlined.NotificationsActive, contentDescription = null)
                Spacer(Modifier.width(8.dp))
                Text("Request follow-up visit")
            }
        }
    }
}

@Composable
fun RequestFollowUpDialog(
    petName: String,
    isSaving: Boolean,
    error: String,
    onDismiss: () -> Unit,
    onSave: (dueDate: String, message: String) -> Unit
) {
    var dueDate by remember { mutableStateOf(LocalDate.parse(clinicDate()).plusDays(7).toString()) }
    var message by remember { mutableStateOf("Please bring $petName back so we can check that recovery is going well.") }
    AlertDialog(
        onDismissRequest = { if (!isSaving) onDismiss() },
        properties = submissionDialogProperties(isSaving),
        title = { Text("Request follow-up visit") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    "The owner gets a notice in the app. Nothing is booked; they bring $petName in on a walk-in basis or book a visit.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                if (error.isNotBlank()) Text(error, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                DatePickerField(dueDate, "Come back by", onValueChange = { dueDate = it }, enabled = !isSaving)
                OutlinedTextField(
                    value = message, onValueChange = { message = it.take(500) },
                    label = { Text("Message to the owner") }, minLines = 2, maxLines = 5,
                    enabled = !isSaving, modifier = Modifier.fillMaxWidth()
                )
            }
        },
        confirmButton = {
            Button(enabled = !isSaving && dueDate.isNotBlank(), onClick = { onSave(dueDate, message) }) {
                if (isSaving) SubmissionProgress("Sending...") else Text("Send request")
            }
        },
        dismissButton = { TextButton(onClick = onDismiss, enabled = !isSaving) { Text("Cancel") } }
    )
}

/** Owner home / case screen notice for one open request. */
@Composable
fun OwnerFollowUpRequestCard(
    request: FollowUpRequest,
    petName: String?,
    onOpenCase: (() -> Unit)?,
    onBookVisit: () -> Unit,
    onMarkSeen: (() -> Unit)?
) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.tertiaryContainer,
            contentColor = MaterialTheme.colorScheme.onTertiaryContainer
        )
    ) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Outlined.NotificationsActive, contentDescription = null)
                Spacer(Modifier.width(8.dp))
                Text("Follow-up visit for ${petName ?: "your pet"}", style = MaterialTheme.typography.titleMedium)
            }
            Text(followUpDueText(request), style = MaterialTheme.typography.bodyMedium)
            request.message?.let { Text(it, style = MaterialTheme.typography.bodyMedium) }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                onOpenCase?.let { TextButton(onClick = it) { Text("View case") } }
                onMarkSeen?.let { TextButton(onClick = it) { Text("Got it") } }
                TextButton(onClick = onBookVisit) { Text("Book visit") }
            }
        }
    }
}

fun followUpDueText(request: FollowUpRequest): String =
    request.due_date?.let { "Your vet asks to see your pet again by ${DisplayFormat.date(it)}." }
        ?: "Your vet asks to see your pet again."
