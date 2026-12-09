package com.jcm.vetterment.features.branchmanager

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.navigation.NavController
import com.jcm.vetterment.features.components.DisplayFormat
import com.jcm.vetterment.features.components.ListStatus
import com.jcm.vetterment.features.components.SectionHeading
import com.jcm.vetterment.features.staff.StaffScaffold
import com.jcm.vetterment.supabase.MonthlyReport
import com.jcm.vetterment.supabase.clinicDate
import com.jcm.vetterment.supabase.loadMonthlyReport
import java.time.LocalDate
import java.time.YearMonth
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlinx.coroutines.CancellationException

// ─── Logic ────────────────────────────────────────────────────────────────────

/** Head vet monthly report, in-app only (no export). Month picker with prev/next. */
@Composable
fun MonthlyReportScreen(navController: NavController) {
    val thisMonth = remember { YearMonth.from(LocalDate.parse(clinicDate())) }
    var month by remember { mutableStateOf(thisMonth) }
    var report by remember { mutableStateOf<MonthlyReport?>(null) }
    var loading by remember { mutableStateOf(true) }
    var error by remember { mutableStateOf("") }
    var reloadKey by remember { mutableIntStateOf(0) }

    LaunchedEffect(month, reloadKey) {
        loading = true
        error = ""
        report = null
        try {
            report = loadMonthlyReport(month)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            e.printStackTrace()
            error = "Unable to load the monthly report."
        } finally {
            loading = false
        }
    }

    StaffScaffold(navController) { padding ->
        MonthlyReportContent(
            month = month,
            canGoNext = month < thisMonth,
            report = report,
            loading = loading,
            error = error,
            onPrevious = { month = month.minusMonths(1) },
            onNext = { if (month < thisMonth) month = month.plusMonths(1) },
            onRetry = { reloadKey++ },
            modifier = Modifier.padding(padding)
        )
    }
}

// ─── UI Layer ─────────────────────────────────────────────────────────────────

@Composable
private fun MonthlyReportContent(
    month: YearMonth,
    canGoNext: Boolean,
    report: MonthlyReport?,
    loading: Boolean,
    error: String,
    onPrevious: () -> Unit,
    onNext: () -> Unit,
    onRetry: () -> Unit,
    modifier: Modifier = Modifier
) {
    LazyColumn(
        modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        item { SectionHeading("Monthly report") }
        item {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = onPrevious, enabled = !loading) {
                    Icon(Icons.AutoMirrored.Filled.KeyboardArrowLeft, contentDescription = "Previous month")
                }
                Text(
                    monthLabel(month),
                    modifier = Modifier.weight(1f),
                    style = MaterialTheme.typography.titleMedium,
                    textAlign = androidx.compose.ui.text.style.TextAlign.Center
                )
                IconButton(onClick = onNext, enabled = canGoNext && !loading) {
                    Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, contentDescription = "Next month")
                }
            }
        }
        if (report == null) {
            item { ListStatus(loading, error, false, "", onRetry = onRetry) }
            return@LazyColumn
        }
        item {
            ReportCard("Overview") {
                ReportRow("Appointments", report.totalAppointments)
                ReportRow("Completed visits", report.completedVisits)
                ReportRow("Vaccinations given", report.vaccinationsGiven)
                ReportRow("Prescriptions issued", report.prescriptionsIssued)
                ReportRow("New patients", report.newPatients)
            }
        }
        item { BreakdownCard("Appointments by status", report.appointmentsByStatus, "No appointments this month.") }
        item { BreakdownCard("Appointments by type", report.appointmentsByType, "No appointments this month.") }
        item { BreakdownCard("Cases opened", report.casesOpenedByType, "No confinement, surgery or emergency cases opened.") }
        item { BreakdownCard("Cases discharged", report.casesDischargedByType, "No cases discharged.") }
        item { SectionHeading("By veterinarian") }
        if (report.perVet.isEmpty()) {
            item { ListStatus(false, "", true, "No veterinarians on record.") }
        }
        items(report.perVet, key = { it.vet.id ?: it.vet.full_name }) { counts ->
            ReportCard("Dr. ${counts.vet.full_name}") {
                ReportRow("Visits recorded", counts.visitsRecorded)
                ReportRow("Cases claimed (opened this month)", counts.casesClaimed)
            }
        }
        item {
            Text(
                "Counts use clinic dates (Asia/Manila). Appointments by visit date; cases by the day they were " +
                    "opened or reached Discharge; prescriptions by the day they were written.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

@Composable
private fun BreakdownCard(title: String, rows: List<Pair<String, Int>>, emptyText: String) {
    ReportCard(title) {
        if (rows.isEmpty()) {
            ListStatus(false, "", true, emptyText)
        } else {
            rows.forEach { (key, count) -> ReportRow(breakdownLabel(key), count) }
        }
    }
}

@Composable
private fun ReportCard(title: String, content: @Composable ColumnScope.() -> Unit) {
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(title, style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.primary)
            content()
        }
    }
}

@Composable
private fun ReportRow(label: String, count: Int) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
        Text(label, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
        Text(count.toString(), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.primary)
    }
}

// ─── Functions ────────────────────────────────────────────────────────────────

private val MONTH_FORMAT = DateTimeFormatter.ofPattern("MMMM yyyy", Locale.ENGLISH)

private fun monthLabel(month: YearMonth): String = month.format(MONTH_FORMAT)

/** Status / type codes as readable labels ("NO_SHOW" -> "No show"). */
private fun breakdownLabel(code: String): String = DisplayFormat.label(code)
