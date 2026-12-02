package com.jcm.vetterment.features.staff.cases

import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.webkit.MimeTypeMap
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
            if (model != null) SavedModelPreview(model, thumbnailRevision)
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
    var photo by remember { mutableStateOf<Uri?>(null) }
    var photoExported by remember { mutableStateOf(false) }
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

    val pickPhoto = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null && stage.isEmpty()) {
            photo = uri
            photoExported = false
            error = ""
        }
    }
    val exportPhoto = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        val output = result.data?.data
        val input = photo
        if (result.resultCode == Activity.RESULT_OK && output != null && input != null && stage.isEmpty()) {
            stage = "Saving photo copy..."
            error = ""
            scope.launch {
                try {
                    withContext(Dispatchers.IO) {
                        checkNotNull(resolver.openInputStream(input)).use { source ->
                            checkNotNull(resolver.openOutputStream(output, "w")).use { source.copyTo(it) }
                        }
                    }
                    photoExported = true
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    error = "Unable to save the photo copy."
                } finally {
                    stage = ""
                }
            }
        }
    }
    val importGlb = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) save("Checking GLB...") {
            val bytes = withContext(Dispatchers.IO) {
                checkNotNull(resolver.openInputStream(uri)).use { it.readModelBytes() }.also(::validatePatientGlb)
            }
            stage = "Uploading and verifying model..."
            CaseVisualizationData.saveNew(caseId, petId, bytes)
        }
    }

    val importThumbnail = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null && current != null) save("Checking thumbnail...") {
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
                    OutlinedButton(enabled = !busy, onClick = {
                        save("Checking saved model...") {
                            val bytes = CaseVisualizationData.download(model.object_path)
                            withContext(Dispatchers.Default) { validatePatientGlb(bytes) }
                            stage = "Linking model to case..."
                            CaseVisualizationData.attach(caseId, model)
                            checkNotNull(CaseVisualizationData.savedModel(caseId)).also { check(it.id == model.id) }
                        }
                    }) { Text("Reuse model from ${model.created_at.take(10)}") }
                }
                if (current != null) {
                    OutlinedButton(enabled = !busy, onClick = { importThumbnail.launch(arrayOf("image/png")) }) {
                        Text("Attach PNG preview")
                    }
                }
                Text("New model", style = MaterialTheme.typography.titleSmall)
                Text("After examination and findings, select a full-body photo. Prepare it on the laptop and generate one model in Tripo Studio.", style = MaterialTheme.typography.bodySmall)
                OutlinedButton(enabled = !busy, onClick = { pickPhoto.launch(arrayOf("image/*")) }) {
                    Text(if (photo == null) "Select full-body photo" else "Change selected photo")
                }
                photo?.let { selected ->
                    OutlinedButton(enabled = !busy, onClick = {
                        val mime = resolver.getType(selected)?.takeIf { it.startsWith("image/") } ?: "image/jpeg"
                        val extension = MimeTypeMap.getSingleton().getExtensionFromMimeType(mime) ?: "jpg"
                        exportPhoto.launch(Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
                            addCategory(Intent.CATEGORY_OPENABLE)
                            type = mime
                            putExtra(Intent.EXTRA_TITLE, "patient-full-body.$extension")
                        })
                    }) { Text(if (photoExported) "Save another photo copy" else "Save photo copy for laptop") }
                }
                Button(enabled = !busy, onClick = { importGlb.launch(arrayOf("*/*")) }) {
                    Text("Import completed GLB")
                }
            }
        },
        confirmButton = { TextButton(enabled = !busy, onClick = onDismiss) { Text("Close") } }
    )
}
