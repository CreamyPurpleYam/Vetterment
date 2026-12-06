package com.jcm.vetterment.features.components

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.jcm.vetterment.features.data_models.Case
import com.jcm.vetterment.features.data_models.hasVisitDetails

// Visit details stored on a case. Shared by the staff and pet owner case screens.

/**
 * Vitals, chief complaint and exam findings of a case. With [includeAssessment]
 * the diagnosis and plan are shown too (for screens that don't list them elsewhere).
 */
@Composable
fun CaseVisitDetailsSection(case: Case, includeAssessment: Boolean = false) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (!case.hasVisitDetails() && !(includeAssessment &&
                listOf(case.diagnosis, case.treatment_plan).any { !it.isNullOrBlank() })) {
            Text(
                "No visit details recorded yet.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            return@Column
        }
        VisitValueRow("Weight", case.weight_kg?.let { "${formatVital(it)} kg" })
        VisitValueRow("Temperature", case.temperature_c?.let { "${formatVital(it)} °C" })
        VisitValueRow("Heart Rate", case.heart_rate_bpm?.let { "$it bpm" })
        VisitValueRow("Respiratory Rate", case.respiratory_rate?.let { "$it / min" })
        VisitNote("Chief Complaint", case.chief_complaint)
        VisitNote("Exam Findings", case.exam_findings)
        if (includeAssessment) {
            VisitNote("Diagnosis", case.diagnosis)
            VisitNote("Plan", case.treatment_plan)
        }
    }
}

@Composable
private fun VisitValueRow(label: String, value: String?) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.Top) {
        Text(label, style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.weight(0.45f))
        Text(value ?: "Not recorded", style = MaterialTheme.typography.bodyMedium,
            color = if (value == null) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.weight(0.55f))
    }
}

@Composable
private fun VisitNote(label: String, value: String?) {
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(label, style = MaterialTheme.typography.labelLarge)
        Text(
            value?.takeIf { it.isNotBlank() }?.let(::clinicalDisplayText) ?: "Not recorded",
            style = MaterialTheme.typography.bodyMedium,
            color = if (value.isNullOrBlank()) MaterialTheme.colorScheme.onSurfaceVariant
                else MaterialTheme.colorScheme.onSurface
        )
    }
}

// ─── Functions ─────────────────────────────────────────────────────────────────

/** "4.2 kg · 38.5 °C" style line for a list card, or null when no vitals were taken. */
fun caseVitalsSummary(case: Case): String? =
    listOfNotNull(
        case.weight_kg?.let { "${formatVital(it)} kg" },
        case.temperature_c?.let { "${formatVital(it)} °C" },
        case.heart_rate_bpm?.let { "HR $it" },
        case.respiratory_rate?.let { "RR $it" }
    ).joinToString(" · ").ifBlank { null }

private fun formatVital(value: Double): String =
    if (value % 1.0 == 0.0) value.toLong().toString() else value.toString()
