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
import com.jcm.vetterment.supabase.PetBodyModel
import com.jcm.vetterment.supabase.THUMBNAIL_BYTE_LIMIT
import com.jcm.vetterment.supabase.readModelBytes
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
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
            Text("3D patient visualization", style = MaterialTheme.typography.titleSmall)
            if (loading) SubmissionProgress("Checking for a saved model...")
            if (error.isNotEmpty()) Text(error, color = MaterialTheme.colorScheme.error)
            if (notice.isNotEmpty()) Text(notice, style = MaterialTheme.typography.bodySmall)
            val model = saved
            if (model == null && !loading && error.isEmpty()) {
                Text("No model saved for this case.", style = MaterialTheme.typography.bodySmall)
            }
            if (model != null) {
                SavedModelPreview(model, thumbnailRevision)
                Text("Generated ${model.created_at.take(10)}", style = MaterialTheme.typography.bodySmall)
            }
            if (canManage) {
                TextButton(enabled = !loading, onClick = { manage = true }) {
                    Text("Manage visualization")
                }
            }
        }
    }
    if (manage && canManage) {
        ModelManagementDialog(caseId, case.pet_id, saved, onDismiss = { manage = false }) {
            saved = it
            error = ""
            thumbnailRevision++
            notice = "Visualization saved."
            manage = false
        }
    }
}

@Composable
private fun ModelManagementDialog(
    caseId: String,
    petId: String,
    current: PetBodyModel?,
    onDismiss: () -> Unit,
    onSaved: (PetBodyModel) -> Unit
) {
    val resolver = LocalContext.current.contentResolver
    val scope = rememberCoroutineScope()
    val debug = LocalContext.current.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE != 0
    var confirmGeneration by remember { mutableStateOf(false) }
    var generationUnavailable by remember { mutableStateOf(false) }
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
                    "Checking thumbnail..." -> "Use a PNG up to 1024 ? 1024 and 1 MB."
                    "Uploading thumbnail..." -> "Unable to save the thumbnail. A preview may already exist."
                    "Checking GLB..." -> "Choose a supported GLB under 20 MB. Normalize the export with Blender if needed."
                    else -> "Unable to confirm the saved model. You can retry with the same GLB."
                }
            } finally {
                stage = ""
            }
        }
    }

    val importGlb = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (debug && uri != null) save("Checking GLB...") {
            val bytes = withContext(Dispatchers.IO) {
                checkNotNull(resolver.openInputStream(uri)).use { it.readModelBytes() }.also(::validatePatientGlb)
            }
            stage = "Uploading and verifying model..."
            CaseVisualizationData.saveNew(caseId, petId, bytes)
        }
    }

    val importThumbnail = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (debug && uri != null && current != null) save("Checking thumbnail...") {
            val bytes = withContext(Dispatchers.IO) {
                checkNotNull(resolver.openInputStream(uri)).use { it.readModelBytes(THUMBNAIL_BYTE_LIMIT) }
                    .also { checkNotNull(decodeModelThumbnail(it)) }
            }
            stage = "Uploading thumbnail..."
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
                if (loadingModels) SubmissionProgress("Checking reusable models...")
                models.filterNot { it.id == current?.id }.forEach { model ->
                    SavedModelThumbnail(model)
                    Text("Generated ${model.created_at.take(10)}", style = MaterialTheme.typography.bodySmall)
                    OutlinedButton(enabled = !busy, onClick = {
                        save("Checking saved model...") {
                            CaseVisualizationData.authorize(model.object_path)
                            stage = "Linking model to case..."
                            CaseVisualizationData.attach(caseId, model)
                            checkNotNull(CaseVisualizationData.savedModel(caseId)).also { check(it.id == model.id) }
                        }
                    }) { Text("Use Existing Model") }
                }
                if (generationUnavailable) {
                    Text("Automated generation is not connected yet.", color = MaterialTheme.colorScheme.error)
                }
                Button(enabled = !busy && !loadingModels, onClick = { confirmGeneration = true }) {
                    Text(if (current != null || models.isNotEmpty()) "Generate New Model" else "Generate 3D Model")
                }
                if (debug) {
                    Text("Development tools", style = MaterialTheme.typography.labelMedium)
                    if (current != null) {
                        TextButton(enabled = !busy, onClick = { importThumbnail.launch(arrayOf("image/png")) }) {
                            Text("Attach PNG preview")
                        }
                    }
                    TextButton(enabled = !busy, onClick = { importGlb.launch(arrayOf("*/*")) }) {
                        Text("Import Completed GLB")
                    }
                }
            }
        },
        confirmButton = { TextButton(enabled = !busy, onClick = onDismiss) { Text("Close") } }
    )
    if (confirmGeneration) {
        AlertDialog(
            onDismissRequest = { confirmGeneration = false },
            title = { Text("Generate a new 3D model?") },
            text = { Text("A new model will be linked to this case after it is saved. Other cases keep their existing models.") },
            confirmButton = {
                TextButton(onClick = {
                    confirmGeneration = false
                    generationUnavailable = true
                }) { Text("Confirm") }
            },
            dismissButton = { TextButton(onClick = { confirmGeneration = false }) { Text("Cancel") } }
        )
    }
}
