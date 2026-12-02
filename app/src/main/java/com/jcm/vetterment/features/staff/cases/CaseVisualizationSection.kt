package com.jcm.vetterment.features.staff.cases

import android.content.pm.ApplicationInfo
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.jcm.vetterment.features.components.SubmissionProgress
import com.jcm.vetterment.features.components.submissionDialogProperties
import com.jcm.vetterment.features.data_models.Case
import com.jcm.vetterment.features.staff.patients.validatePatientGlb
import com.jcm.vetterment.supabase.CaseVisualizationData
import com.jcm.vetterment.supabase.PatientGenerationData
import com.jcm.vetterment.supabase.PatientGenerationStatus
import com.jcm.vetterment.supabase.PetBodyModel
import com.jcm.vetterment.supabase.THUMBNAIL_BYTE_LIMIT
import com.jcm.vetterment.supabase.readModelBytes
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
internal fun CaseVisualizationSection(case: Case, canManage: Boolean) {
    val caseId = case.id ?: return
    var saved by remember(caseId) { mutableStateOf<PetBodyModel?>(null) }
    var loading by remember(caseId) { mutableStateOf(true) }
    var thumbnailRevision by remember(caseId) { mutableIntStateOf(0) }
    var error by remember(caseId) { mutableStateOf("") }
    var notice by remember(caseId) { mutableStateOf("") }
    var manage by remember(caseId) { mutableStateOf(false) }

    var workflow by remember(caseId) { mutableStateOf<String?>(null) }
    var progress by remember(caseId) { mutableStateOf<PatientGenerationStatus?>(null) }

    LaunchedEffect(caseId, canManage, workflow, manage) {
        if (!canManage || workflow != null) return@LaunchedEffect
        try {
            do {
                val next = PatientGenerationData.status(caseId)
                progress = next
                if (next.inProgress) delay(2_000)
            } while (next.inProgress)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            // Saved models remain available when the laptop is disconnected.
        }
    }

    LaunchedEffect(caseId) {
        try {
            saved = CaseVisualizationData.savedModel(caseId)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            error = "Unable to check saved visualizations."
        } finally {
            loading = false
        }
    }

    if (!canManage && saved == null) return

    OutlinedCard(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("3D Patient Visualization", style = MaterialTheme.typography.titleSmall)
            if (loading) SubmissionProgress("Checking Saved Models?")
            if (error.isNotEmpty()) Text(error, color = MaterialTheme.colorScheme.error)
            if (notice.isNotEmpty()) Text(notice, style = MaterialTheme.typography.bodySmall)
            val model = saved
            if (model == null && !loading && error.isEmpty()) {
                Text("No model saved for this case.", style = MaterialTheme.typography.bodySmall)
            }
            if (model != null) {
                Text("Patient Body Model", style = MaterialTheme.typography.bodyMedium)
                Text("Generated ${model.created_at.take(10)}", style = MaterialTheme.typography.bodySmall)
                SavedModelPreview(model, thumbnailRevision, buttonLabel = "View Model")
            }
            if (canManage) {
                val pending = progress
                val resume = pending != null && pending.phase != "photos" &&
                    !(pending.phase == "review" && pending.model_id == model?.id)
                if (pending?.inProgress == true) {
                    SubmissionProgress(pending.progressLabel())
                }
                if (resume) {
                    Button(onClick = { workflow = "resume" }) {
                        Text(if (pending?.phase == "review") "Review Generated Model" else "Open Generation Workflow")
                    }
                }
                if (model == null) {
                    OutlinedButton(enabled = !loading, onClick = { manage = true }) { Text("Visualization Options") }
                } else TextButton(enabled = !loading, onClick = { manage = true }) { Text("Manage Visualization") }
            }
        }
    }
    if (manage && canManage) {
        ModelManagementDialog(caseId, case.pet_id, saved, progress,
            onGenerate = { mode -> manage = false; workflow = mode }, onDismiss = { manage = false }) {
            saved = it
            error = ""
            thumbnailRevision++
            notice = "Visualization saved."
            manage = false
        }
    }
    val mode = workflow
    if (mode != null && canManage) {
        PatientGenerationDialog(caseId, progress, reusePhoto = mode == "saved", startNew = mode == "new",
            onStatus = { progress = it }, onDismiss = { workflow = null }) {
            saved = it
            thumbnailRevision++
            error = ""
            notice = "Visualization saved."
            workflow = null
        }
    }
}

@Composable
private fun ModelManagementDialog(
    caseId: String,
    petId: String,
    current: PetBodyModel?,
    progress: PatientGenerationStatus?,
    onGenerate: (String) -> Unit,
    onDismiss: () -> Unit,
    onSaved: (PetBodyModel) -> Unit
) {
    val resolver = LocalContext.current.contentResolver
    val scope = rememberCoroutineScope()
    val debug = LocalContext.current.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE != 0
    var models by remember { mutableStateOf<List<PetBodyModel>>(emptyList()) }
    var loadingModels by remember { mutableStateOf(true) }
    var stage by remember { mutableStateOf("") }
    var error by remember { mutableStateOf("") }
    val busy = stage.isNotEmpty()

    LaunchedEffect(petId) {
        try {
            models = CaseVisualizationData.reusableModels(petId)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            error = "Unable to load reusable models."
        } finally {
            loadingModels = false
        }
    }

    fun save(initialStage: String, operation: suspend () -> PetBodyModel) {
        if (stage.isNotEmpty()) return
        error = ""
        stage = initialStage
        scope.launch {
            try {
                onSaved(operation())
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                error = when (stage) {
                    "Checking preview?" -> "Choose a smaller preview image."
                    "Saving preview?" -> "Unable to save the thumbnail. A preview may already exist."
                    "Checking model file?" -> "Choose a supported model file under 20 MB."
                    else -> "Couldn?t save the model. Check your connection and try again."
                }
            } finally {
                stage = ""
            }
        }
    }

    val importGlb = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (debug && uri != null) save("Checking model file?") {
            val bytes = withContext(Dispatchers.IO) {
                checkNotNull(resolver.openInputStream(uri)).use { it.readModelBytes() }.also(::validatePatientGlb)
            }
            stage = "Saving Model?"
            CaseVisualizationData.saveNew(caseId, petId, bytes)
        }
    }

    val importThumbnail = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (debug && uri != null && current != null) save("Checking preview?") {
            val bytes = withContext(Dispatchers.IO) {
                checkNotNull(resolver.openInputStream(uri)).use { it.readModelBytes(THUMBNAIL_BYTE_LIMIT) }
                    .also { checkNotNull(decodeModelThumbnail(it)) }
            }
            stage = "Saving preview?"
            CaseVisualizationData.saveThumbnail(current, bytes)
            current
        }
    }

    AlertDialog(
        onDismissRequest = { if (stage.isEmpty()) onDismiss() },
        properties = submissionDialogProperties(busy),
        title = { Text("Manage visualization") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (busy) SubmissionProgress(stage)
                if (error.isNotEmpty()) Text(error, color = MaterialTheme.colorScheme.error)
                if (loadingModels) SubmissionProgress("Loading Saved Models?")
                models.filterNot { it.id == current?.id }.forEach { model ->
                    SavedModelThumbnail(model)
                    Text("Generated ${model.created_at.take(10)}", style = MaterialTheme.typography.bodySmall)
                    OutlinedButton(enabled = !busy, onClick = {
                        save("Loading Model?") {
                            CaseVisualizationData.authorize(model.object_path)
                            stage = "Applying Model?"
                            CaseVisualizationData.attach(caseId, model)
                            checkNotNull(CaseVisualizationData.savedModel(caseId)).also { check(it.id == model.id) }
                        }
                    }) { Text("Use Existing Model") }
                }
                val pending = progress?.phase in listOf("preparing", "generating") ||
                    (progress?.phase == "generation_failed" && !progress.terminal_failure)
                if (progress?.saved_photo == true && !pending) {
                    OutlinedButton(enabled = !busy, onClick = { onGenerate("saved") }) {
                        Text("Generate from Saved Photograph")
                    }
                }
                Button(enabled = !busy && !pending && !loadingModels, onClick = { onGenerate("new") }) {
                    Text(if (current != null || models.isNotEmpty() || progress?.saved_photo == true)
                        "Generate New Model" else "Generate 3D Model")
                }
                if (debug) {
                    Text("Development tools", style = MaterialTheme.typography.labelMedium)
                    if (current != null) {
                        TextButton(enabled = !busy, onClick = { importThumbnail.launch(arrayOf("image/png")) }) {
                            Text("Attach Preview")
                        }
                    }
                    TextButton(enabled = !busy, onClick = { importGlb.launch(arrayOf("*/*")) }) {
                        Text("Import Model File")
                    }
                }
            }
        },
        confirmButton = { TextButton(enabled = !busy, onClick = onDismiss) { Text("Close") } }
    )
}
