package com.jcm.vetterment.features.staff.cases

import android.graphics.BitmapFactory
import android.net.Uri
import android.util.Log
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.core.content.FileProvider
import com.jcm.vetterment.features.components.SubmissionProgress
import com.jcm.vetterment.features.components.submissionDialogProperties
import com.jcm.vetterment.supabase.CaseVisualizationData
import com.jcm.vetterment.supabase.PatientGenerationData
import com.jcm.vetterment.supabase.PatientGenerationStatus
import com.jcm.vetterment.supabase.PetBodyModel
import com.jcm.vetterment.supabase.readModelBytes
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

private val slots = listOf("left" to "Left side (required)", "right" to "Right side",
    "front" to "Front", "back" to "Back")
private val generationStageLabels = listOf("Preparing Model Request", "Generating 3D Model",
    "Preparing Model", "Creating Model Preview", "Saving Model")

internal fun PatientGenerationStatus.progressLabel(): String {
    if (phase == "preparing") return "Preparing Patient Image…"
    return generationStageLabels.getOrNull(stages.indexOf("Processing"))?.let { "$it…" }
        ?: "Preparing Model Request…"
}

internal val PatientGenerationStatus.inProgress: Boolean
    get() = phase == "preparing" || phase == "generating"

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun PatientGenerationDialog(
    caseId: String,
    initial: PatientGenerationStatus?,
    reusePhoto: Boolean,
    startNew: Boolean,
    onStatus: (PatientGenerationStatus) -> Unit,
    onDismiss: () -> Unit,
    onApplied: (PetBodyModel) -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var status by remember { mutableStateOf(initial) }
    var showPhotos by remember { mutableStateOf(startNew) }
    var useApproved by remember { mutableStateOf(reusePhoto) }
    var busy by remember { mutableStateOf(false) }
    var busyLabel by remember { mutableStateOf("") }
    var error by remember { mutableStateOf("") }
    var refresh by remember { mutableIntStateOf(0) }
    var confirm by remember { mutableStateOf<String?>(null) }
    var selectedSlot by remember { mutableStateOf("") }
    var capture by remember { mutableStateOf<File?>(null) }
    var review by remember { mutableStateOf<PetBodyModel?>(null) }
    val current = status
    LaunchedEffect(current?.error, current?.generation_error) {
        current?.error?.takeIf { it.isNotBlank() }?.let { Log.w("PatientGeneration", it) }
        current?.generation_error?.takeIf { it.isNotBlank() }?.let { Log.w("PatientGeneration", it) }
    }

    fun accept(next: PatientGenerationStatus) {
        status = next
        onStatus(next)
    }

    fun submit(label: String, operation: suspend () -> Unit) {
        if (busy) return
        busyLabel = label
        busy = true
        error = ""
        scope.launch {
            try {
                operation()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w("PatientGeneration", "Request failed", e)
                error = "Couldn’t complete this step. Check the connection and try again."
            } finally {
                busy = false
            }
        }
    }

    fun action(name: String) = submit(
        if (name in listOf("prepare", "retry-preparation", "reprocess")) "Preparing Patient Image…"
        else "Preparing Model Request…"
    ) {
        accept(PatientGenerationData.status(caseId, name, "POST"))
        showPhotos = false
        useApproved = false
        refresh++
    }

    fun savePhoto(uri: Uri, original: File? = null) {
        val slot = selectedSlot
        submit("Saving Patient Photo…") {
            try {
                val bytes = withContext(Dispatchers.IO) {
                    checkNotNull(context.contentResolver.openInputStream(uri)).use {
                        it.readModelBytes(PatientGenerationData.PHOTO_LIMIT)
                    }
                }
                accept(PatientGenerationData.status(caseId, slot, "PUT", bytes))
                refresh++
            } finally {
                withContext(Dispatchers.IO) { original?.delete() }
            }
        }
    }

    val gallery = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        uri?.let { savePhoto(it) }
    }
    val camera = rememberLauncherForActivityResult(ActivityResultContracts.TakePicture()) { success ->
        val file = capture
        capture = null
        if (file != null && success) {
            savePhoto(FileProvider.getUriForFile(context, "${context.packageName}.patientphotos", file), file)
        } else {
            scope.launch(Dispatchers.IO) { file?.delete() }
        }
    }

    LaunchedEffect(refresh) {
        try {
            do {
                val next = PatientGenerationData.status(caseId)
                accept(next)
                if (next.inProgress) delay(2_000)
            } while (next.inProgress)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w("PatientGeneration", "Status check failed", e)
            error = "Couldn’t check progress. Make sure the phone is connected and tap Refresh."
        }
    }

    LaunchedEffect(current?.model_id, refresh) {
        review = null
        val id = current?.model_id ?: return@LaunchedEffect
        try {
            review = CaseVisualizationData.model(id)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            error = "Unable to load the saved model for review."
        }
    }

    val step = when {
        current?.phase == "generating" || (current?.phase == "generation_failed" && !current.terminal_failure) -> 3
        showPhotos -> 1
        useApproved -> 2
        current?.phase == "review" -> 4
        current?.phase == "generation_failed" -> 3
        current?.phase in listOf("preparing", "prepare_failed", "prepared") -> 2
        else -> 1
    }
    val title = listOf("Patient Photographs", "Image Preparation", "Model Generation", "Model Review")[step - 1]

    Dialog(
        onDismissRequest = { if (!busy) onDismiss() },
        properties = DialogProperties(usePlatformDefaultWidth = false, dismissOnBackPress = !busy,
            dismissOnClickOutside = false)
    ) {
        Scaffold(topBar = {
            TopAppBar(title = { Text("3D patient visualization") }, navigationIcon = {
                TextButton(enabled = !busy, onClick = onDismiss) { Text("Back") }
            })
        }) { padding ->
            Column(Modifier.padding(padding).fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text("Step $step of 4", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
                Text(title, style = MaterialTheme.typography.headlineSmall)
                if (busy) SubmissionProgress(busyLabel)
                if (error.isNotEmpty()) {
                    Text(error, color = MaterialTheme.colorScheme.error)
                    TextButton(enabled = !busy, onClick = { error = ""; refresh++ }) { Text("Refresh") }
                }
                if (current == null) {
                    if (error.isEmpty()) SubmissionProgress("Checking Visualization Status…")
                    return@Column
                }
                if (current.error.isNotEmpty() && !(showPhotos && step == 1)) {
                    val message = when {
                        current.terminal_failure -> "Model generation ended without a model. You can start a new request."
                        current.phase == "prepare_failed" -> "Couldn’t prepare the image. Retry preparation or replace the photo."
                        else -> "Couldn’t finish the model. Retry unfinished steps."
                    }
                    Text(message, color = MaterialTheme.colorScheme.error)
                }
                if (step in 1..2 && current.generation_error.isNotEmpty()) {
                    Text("Model generation is unavailable right now. Ask your administrator for help.",
                        color = MaterialTheme.colorScheme.error)
                }
                when (step) {
                    1 -> {
                        Text("Only the left-side photograph is used for generation. Other angles are optional patient references.")
                        slots.chunked(2).forEach { row ->
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                row.forEach { (slot, label) ->
                                    val exists = slot in current.photos
                                    OutlinedCard(Modifier.weight(1f)) {
                                        Column(Modifier.padding(8.dp)) {
                                            Text(label, style = MaterialTheme.typography.titleSmall)
                                            if (exists) WorkflowPhoto(caseId, slot, current.revision, 100)
                                            TextButton(enabled = !busy, onClick = {
                                                selectedSlot = slot
                                                submit("Opening Camera…") {
                                                    val file = withContext(Dispatchers.IO) {
                                                        val directory = File(context.cacheDir, "patient-capture").apply { mkdirs() }
                                                        File.createTempFile("pet-", ".jpg", directory)
                                                    }
                                                    capture = file
                                                    camera.launch(FileProvider.getUriForFile(context,
                                                        "${context.packageName}.patientphotos", file))
                                                }
                                            }) { Text("Camera") }
                                            TextButton(enabled = !busy, onClick = {
                                                selectedSlot = slot
                                                gallery.launch("image/*")
                                            }) { Text(if (exists) "Replace from gallery" else "Gallery") }
                                            if (exists) TextButton(enabled = !busy, onClick = {
                                                submit("Removing Patient Photo…") {
                                                    accept(PatientGenerationData.status(caseId, slot, "DELETE"))
                                                    refresh++
                                                }
                                            }) { Text("Remove") }
                                        }
                                    }
                                }
                            }
                        }
                        Button(enabled = !busy && !current.inProgress && current.generation_error.isEmpty() && "left" in current.photos,
                            onClick = { action("prepare") }) { Text("Prepare Photographs") }
                    }
                    2 -> {
                        if (useApproved) {
                            Text("Previously approved left-side photograph")
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                Column(Modifier.weight(1f)) {
                                    Text("Original")
                                    WorkflowPhoto(caseId, "approved-original", current.revision, 150)
                                }
                                Column(Modifier.weight(1f)) {
                                    Text("Prepared")
                                    WorkflowPhoto(caseId, "approved", current.revision, 150)
                                }
                            }
                        } else if (current.phase == "preparing") {
                            SubmissionProgress("Preparing Patient Image…")
                        } else {
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                Column(Modifier.weight(1f)) {
                                    Text("Original")
                                    WorkflowPhoto(caseId, "original", current.revision, 150)
                                }
                                if (current.phase == "prepared") Column(Modifier.weight(1f)) {
                                    Text("Prepared")
                                    WorkflowPhoto(caseId, "prepared", current.revision, 150)
                                }
                            }
                        }
                        if (current.phase == "prepared" || useApproved) {
                            Text("Check that the prepared image shows the same patient standing naturally on all four legs.")
                            Button(enabled = !busy && current.generation_error.isEmpty(),
                                onClick = { confirm = if (useApproved) "generate-saved" else "generate" }) {
                                Text("Confirm and Generate Model")
                            }
                        }
                        if (!current.inProgress) {
                            if (!useApproved) TextButton(enabled = !busy && current.generation_error.isEmpty(), onClick = {
                                action(if (current.phase == "prepare_failed") "retry-preparation" else "reprocess")
                            }) { Text(if (current.phase == "prepare_failed") "Retry preparation" else "Reprocess photograph") }
                            TextButton(enabled = !busy, onClick = { useApproved = false; showPhotos = true }) {
                                Text("Replace photograph")
                            }
                        }
                    }
                    3 -> {
                        if (current.inProgress) SubmissionProgress(current.progressLabel())
                        generationStageLabels.forEachIndexed { index, label ->
                            ListItem(headlineContent = { Text(label) },
                                supportingContent = { Text(current.stages.getOrNull(index) ?: "Pending") })
                        }
                        if (current.phase == "generation_failed" && !current.terminal_failure) Button(enabled = !busy,
                            onClick = { action("retry-generation") }) { Text("Retry unfinished stages") }
                        OutlinedButton(enabled = !busy, onClick = onDismiss) { Text("Return to Medical Case") }
                    }
                    4 -> {
                        val model = review
                        if (model != null) {
                            Text("The generated model is saved and ready for review.")
                            SavedModelPreview(model, buttonLabel = "View Model")
                            Button(enabled = !busy, onClick = { confirm = "apply" }) { Text("Apply to Medical Case") }
                        } else if (error.isEmpty()) {
                            SubmissionProgress("Loading Model…")
                        }
                    }
                }
            }
        }
    }
    confirm?.let { pending ->
        val apply = pending == "apply"
        AlertDialog(
            onDismissRequest = { confirm = null },
            properties = submissionDialogProperties(busy),
            title = { Text(if (apply) "Apply this model to the case?" else "Generate this 3D model?") },
            text = {
                Text(if (apply) "This changes the visualization for this case only."
                    else "Use the approved left-side photograph to generate one 3D model. This uses generation credits.")
            },
            confirmButton = {
                TextButton(enabled = !busy, onClick = {
                    confirm = null
                    if (apply) review?.let { chosen -> submit("Applying Model…") {
                        CaseVisualizationData.attach(caseId, chosen)
                        val attached = checkNotNull(CaseVisualizationData.savedModel(caseId))
                        check(attached.id == chosen.id)
                        onApplied(attached)
                    } } else action(pending)
                }) { Text("Confirm") }
            },
            dismissButton = { TextButton(onClick = { confirm = null }) { Text("Cancel") } }
        )
    }
}

@Composable
private fun WorkflowPhoto(caseId: String, slot: String, revision: String, height: Int) {
    var bitmap by remember(caseId, slot, revision) { mutableStateOf<ImageBitmap?>(null) }
    var failed by remember(caseId, slot, revision) { mutableStateOf(false) }
    LaunchedEffect(caseId, slot, revision) {
        try {
            val bytes = PatientGenerationData.photo(caseId, slot)
            bitmap = withContext(Dispatchers.Default) {
                checkNotNull(BitmapFactory.decodeByteArray(bytes, 0, bytes.size)).asImageBitmap()
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            failed = true
        }
    }
    val image = bitmap
    if (image != null) Image(image, "$slot photograph", Modifier.fillMaxWidth().height(height.dp), contentScale = ContentScale.Fit)
    else if (failed) Text("Photo unavailable", style = MaterialTheme.typography.bodySmall)
    else LinearProgressIndicator(Modifier.fillMaxWidth())
}
