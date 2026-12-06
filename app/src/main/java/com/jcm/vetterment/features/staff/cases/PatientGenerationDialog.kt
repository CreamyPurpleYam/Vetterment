package com.jcm.vetterment.features.staff.cases

import android.graphics.BitmapFactory
import android.net.Uri
import android.util.Log
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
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
import com.jcm.vetterment.supabase.WorkflowRequestException
import com.jcm.vetterment.supabase.readModelBytes
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

// Guided 3D model creation for Vets and Head Vets: Photo → Check → Create.
// The work runs on the clinic laptop (PatientGenerationData); the finished model
// is applied to the case automatically by CaseVisualizationSection.

/** Where the guided flow opens. */
internal enum class GenerationStart { Resume, NewPhoto, SavedPhoto }

private val optionalAngles = listOf("right" to "Right side", "front" to "Front", "back" to "Back")
private val generationStageLabels = listOf("Sending the request", "Building the 3D model",
    "Preparing the model", "Creating a preview", "Saving the model")
private val stepLabels = listOf("Photo", "Check", "Create")

internal fun PatientGenerationStatus.progressLabel(): String {
    if (phase == "preparing") return "Getting the photo ready…"
    return generationStageLabels.getOrNull(stages.indexOf("Processing"))?.let { "$it…" }
        ?: "Sending the request…"
}

internal val PatientGenerationStatus.inProgress: Boolean
    get() = phase == "preparing" || phase == "generating"

// ─── Logic + UI ──────────────────────────────────────────────────────────────

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun PatientGenerationDialog(
    caseId: String,
    petName: String,
    initial: PatientGenerationStatus?,
    start: GenerationStart,
    appliedModelId: String?,
    applyError: String,
    onRetryApply: () -> Unit,
    onStatus: (PatientGenerationStatus) -> Unit,
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var status by remember { mutableStateOf(initial) }
    var choosePhoto by remember { mutableStateOf(start == GenerationStart.NewPhoto) }
    var useApproved by remember { mutableStateOf(start == GenerationStart.SavedPhoto) }
    var showAngles by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var busyLabel by remember { mutableStateOf("") }
    var error by remember { mutableStateOf("") }
    var refresh by remember { mutableIntStateOf(0) }
    var confirmCreate by remember { mutableStateOf(false) }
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
            } catch (e: WorkflowRequestException) {
                Log.w("PatientGeneration", "Request failed", e)
                error = e.message ?: "Couldn’t complete this step. Try again."
            } catch (e: Exception) {
                Log.w("PatientGeneration", "Request failed", e)
                error = "Couldn’t complete this step. Check the connection and try again."
            } finally {
                busy = false
            }
        }
    }

    suspend fun runAction(name: String) {
        accept(PatientGenerationData.status(caseId, name, "POST"))
        choosePhoto = false
        useApproved = false
        refresh++
    }

    fun action(name: String) = submit(
        if (name in listOf("prepare", "retry-preparation", "reprocess")) "Getting the photo ready…"
        else "Starting model creation…"
    ) { runAction(name) }

    fun savePhoto(uri: Uri, original: File? = null) {
        val slot = selectedSlot
        submit("Saving photo…") {
            try {
                val bytes = withContext(Dispatchers.IO) {
                    checkNotNull(context.contentResolver.openInputStream(uri)).use {
                        it.readModelBytes(PatientGenerationData.PHOTO_LIMIT)
                    }
                }
                val next = PatientGenerationData.status(caseId, slot, "PUT", bytes)
                accept(next)
                // The left-side photo is the one used for the model: start getting it ready right away.
                if (slot == "left" && next.generation_error.isEmpty()) {
                    busyLabel = "Getting the photo ready…"
                    runAction("prepare")
                } else {
                    refresh++
                }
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

    fun openCamera(slot: String) {
        selectedSlot = slot
        submit("Opening camera…") {
            val file = withContext(Dispatchers.IO) {
                val directory = File(context.cacheDir, "patient-capture").apply { mkdirs() }
                File.createTempFile("pet-", ".jpg", directory)
            }
            capture = file
            camera.launch(FileProvider.getUriForFile(context, "${context.packageName}.patientphotos", file))
        }
    }

    fun openGallery(slot: String) {
        selectedSlot = slot
        gallery.launch("image/*")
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
        } catch (e: WorkflowRequestException) {
            Log.w("PatientGeneration", "Status check failed", e)
            error = e.message ?: "Generation server not reachable."
        } catch (e: Exception) {
            Log.w("PatientGeneration", "Status check failed", e)
            error = "Couldn’t check progress. Make sure the phone is connected and tap Try again."
        }
    }

    LaunchedEffect(current?.model_id, appliedModelId) {
        review = null
        val id = current?.model_id ?: return@LaunchedEffect
        if (id != appliedModelId) return@LaunchedEffect
        try {
            review = CaseVisualizationData.model(id)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            // The card on the case still shows the applied model.
        }
    }

    val step = when {
        current == null -> 1
        current.phase == "generating" || (current.phase == "generation_failed" && !current.terminal_failure) -> 3
        choosePhoto -> 1
        useApproved -> 2
        current.phase == "review" || current.phase == "generation_failed" -> 3
        current.phase in listOf("preparing", "prepare_failed", "prepared") -> 2
        else -> 1
    }
    val unavailable = current?.generation_error?.isNotEmpty() == true

    Dialog(
        onDismissRequest = { if (!busy) onDismiss() },
        properties = DialogProperties(usePlatformDefaultWidth = false, dismissOnBackPress = !busy,
            dismissOnClickOutside = false)
    ) {
        Scaffold(topBar = {
            TopAppBar(title = { Text("Create 3D model") }, navigationIcon = {
                TextButton(enabled = !busy, onClick = onDismiss) { Text("Close") }
            })
        }) { padding ->
            Column(Modifier.padding(padding).fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp)) {
                StepIndicator(step)
                if (busy) SubmissionProgress(busyLabel)
                if (error.isNotEmpty()) {
                    ErrorNote(error) { TextButton(enabled = !busy, onClick = { error = ""; refresh++ }) { Text("Try again") } }
                }
                if (current == null) {
                    if (error.isEmpty()) SubmissionProgress("Connecting to the generation server…")
                    return@Column
                }
                if (unavailable && step < 3) {
                    ErrorNote("3D model creation isn’t available on the clinic laptop right now. Ask your administrator for help.")
                }
                when (step) {
                    // ── Step 1: Photo ─────────────────────────────────────────
                    1 -> {
                        Text("Take a side photo of $petName", style = MaterialTheme.typography.headlineSmall)
                        Text(
                            "Photograph $petName from the left side: whole body in the frame, standing on all four legs, " +
                                "on a plain background if possible. This one photo is used to create the model.",
                            style = MaterialTheme.typography.bodyMedium
                        )
                        if (current.saved_photo && !unavailable) {
                            OutlinedCard(Modifier.fillMaxWidth()) {
                                Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                                    Text("A photo of $petName was already checked before.",
                                        style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f))
                                    TextButton(enabled = !busy, onClick = { useApproved = true; choosePhoto = false }) {
                                        Text("Use it")
                                    }
                                }
                            }
                        }
                        val hasLeft = "left" in current.photos
                        ElevatedCard(Modifier.fillMaxWidth()) {
                            Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                                Text("Left side (required)", style = MaterialTheme.typography.titleSmall)
                                if (hasLeft) WorkflowPhoto(caseId, "left", current.revision, 220)
                                else Surface(
                                    color = MaterialTheme.colorScheme.surfaceVariant,
                                    shape = MaterialTheme.shapes.medium,
                                    modifier = Modifier.fillMaxWidth().height(160.dp)
                                ) {
                                    Box(contentAlignment = Alignment.Center) {
                                        Text("No photo yet", color = MaterialTheme.colorScheme.onSurfaceVariant)
                                    }
                                }
                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    Button(enabled = !busy && !unavailable, onClick = { openCamera("left") },
                                        modifier = Modifier.weight(1f)) { Text(if (hasLeft) "Retake" else "Take photo") }
                                    OutlinedButton(enabled = !busy && !unavailable, onClick = { openGallery("left") },
                                        modifier = Modifier.weight(1f)) { Text("From gallery") }
                                }
                                if (hasLeft) {
                                    FilledTonalButton(enabled = !busy && !unavailable, onClick = { action("prepare") },
                                        modifier = Modifier.fillMaxWidth()) { Text("Continue with this photo") }
                                }
                            }
                        }
                        TextButton(onClick = { showAngles = !showAngles }) {
                            Text(if (showAngles) "Hide extra angles" else "Add more angles (optional)")
                        }
                        if (showAngles) {
                            Text("Extra angles are kept with $petName’s photos for reference. They are not used to create the model.",
                                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            optionalAngles.forEach { (slot, label) ->
                                val exists = slot in current.photos
                                OutlinedCard(Modifier.fillMaxWidth()) {
                                    Column(Modifier.padding(8.dp)) {
                                        Text(label, style = MaterialTheme.typography.titleSmall)
                                        if (exists) WorkflowPhoto(caseId, slot, current.revision, 100)
                                        Row {
                                            TextButton(enabled = !busy, onClick = { openCamera(slot) }) { Text("Camera") }
                                            TextButton(enabled = !busy, onClick = { openGallery(slot) }) { Text("Gallery") }
                                            if (exists) TextButton(enabled = !busy, onClick = {
                                                submit("Removing photo…") {
                                                    accept(PatientGenerationData.status(caseId, slot, "DELETE"))
                                                    refresh++
                                                }
                                            }) { Text("Remove") }
                                        }
                                    }
                                }
                            }
                        }
                    }
                    // ── Step 2: Check ─────────────────────────────────────────
                    2 -> {
                        Text("Check the photo", style = MaterialTheme.typography.headlineSmall)
                        when {
                            useApproved -> {
                                PhotoPair(caseId, current.revision, "approved-original", "approved")
                            }
                            current.phase == "preparing" -> {
                                SubmissionProgress("Getting the photo ready… this can take a minute.")
                                WorkflowPhoto(caseId, "original", current.revision, 180)
                            }
                            current.phase == "prepare_failed" -> {
                                ErrorNote("Couldn’t get the photo ready. Try again, or use a different photo.")
                                WorkflowPhoto(caseId, "original", current.revision, 180)
                            }
                            else -> PhotoPair(caseId, current.revision, "original", "prepared")
                        }
                        val ready = useApproved || current.phase == "prepared"
                        if (ready) {
                            Text("Make sure the photo on the right shows $petName standing naturally on all four legs.",
                                style = MaterialTheme.typography.bodyMedium)
                            Button(enabled = !busy && !unavailable, onClick = { confirmCreate = true },
                                modifier = Modifier.fillMaxWidth()) { Text("Create 3D model") }
                        }
                        if (current.phase == "prepare_failed" && !useApproved) {
                            Button(enabled = !busy && !unavailable, onClick = { action("retry-preparation") },
                                modifier = Modifier.fillMaxWidth()) { Text("Try again") }
                        }
                        if (!current.inProgress) {
                            Row {
                                if (current.phase == "prepared" && !useApproved) {
                                    TextButton(enabled = !busy && !unavailable, onClick = { action("reprocess") }) {
                                        Text("Redo photo check")
                                    }
                                }
                                TextButton(enabled = !busy, onClick = { useApproved = false; choosePhoto = true }) {
                                    Text("Use a different photo")
                                }
                            }
                        }
                    }
                    // ── Step 3: Create ────────────────────────────────────────
                    else -> when {
                        current.phase == "generating" -> {
                            Text("Creating the 3D model", style = MaterialTheme.typography.headlineSmall)
                            SubmissionProgress(current.progressLabel())
                            StageList(current)
                            Text("This takes a few minutes. You can close this screen: the model is added to the case automatically when it’s ready.",
                                style = MaterialTheme.typography.bodyMedium)
                            OutlinedButton(onClick = onDismiss, modifier = Modifier.fillMaxWidth()) { Text("Close") }
                        }
                        current.phase == "generation_failed" && !current.terminal_failure -> {
                            Text("Model creation stopped", style = MaterialTheme.typography.headlineSmall)
                            ErrorNote("Model creation stopped before it finished. Resume to continue where it left off.")
                            StageList(current)
                            Button(enabled = !busy, onClick = { action("retry-generation") },
                                modifier = Modifier.fillMaxWidth()) { Text("Resume") }
                        }
                        current.phase == "generation_failed" -> {
                            Text("No model was created", style = MaterialTheme.typography.headlineSmall)
                            ErrorNote("Model creation ended without a model. You can start again with a new photo.")
                            Button(enabled = !busy, onClick = { choosePhoto = true },
                                modifier = Modifier.fillMaxWidth()) { Text("Start over") }
                        }
                        current.model_id != null && current.model_id == appliedModelId -> {
                            Text("3D model added to the case", style = MaterialTheme.typography.headlineSmall)
                            Text("The owner can now see it in the case details.", style = MaterialTheme.typography.bodyMedium)
                            review?.let { SavedModelPreview(it) }
                            OutlinedButton(onClick = onDismiss, modifier = Modifier.fillMaxWidth()) { Text("Done") }
                            TextButton(enabled = !busy, onClick = { choosePhoto = true }) { Text("Not right? Try again") }
                        }
                        else -> {
                            Text("Model ready", style = MaterialTheme.typography.headlineSmall)
                            if (applyError.isNotEmpty()) {
                                ErrorNote(applyError)
                                Button(onClick = onRetryApply, modifier = Modifier.fillMaxWidth()) { Text("Add model to case") }
                            } else {
                                SubmissionProgress("Adding the model to this case…")
                            }
                        }
                    }
                }
            }
        }
    }
    if (confirmCreate) {
        AlertDialog(
            onDismissRequest = { confirmCreate = false },
            properties = submissionDialogProperties(busy),
            title = { Text("Create 3D model?") },
            text = {
                Text("This uses one 3D generation credit and takes a few minutes. " +
                    "The model is added to this case automatically when it’s ready.")
            },
            confirmButton = {
                TextButton(enabled = !busy, onClick = {
                    confirmCreate = false
                    action(if (useApproved) "generate-saved" else "generate")
                }) { Text("Create") }
            },
            dismissButton = { TextButton(onClick = { confirmCreate = false }) { Text("Cancel") } }
        )
    }
}

@Composable
private fun StepIndicator(step: Int) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        stepLabels.forEachIndexed { index, label ->
            val number = index + 1
            val active = number <= step
            Surface(
                shape = CircleShape,
                color = if (active) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surfaceVariant,
                contentColor = if (active) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(26.dp)
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Text(if (number < step) "✓" else "$number", style = MaterialTheme.typography.labelMedium)
                }
            }
            Text(
                label,
                style = MaterialTheme.typography.labelLarge,
                fontWeight = if (number == step) FontWeight.Bold else FontWeight.Normal,
                color = if (active) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant
            )
            if (number < stepLabels.size) {
                HorizontalDivider(Modifier.width(18.dp))
            }
        }
    }
}

@Composable
private fun StageList(current: PatientGenerationStatus) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        generationStageLabels.forEachIndexed { index, label ->
            val state = current.stages.getOrNull(index) ?: "Pending"
            val mark = when (state) {
                "Completed" -> "✓"
                "Processing" -> "…"
                "Failed" -> "✕"
                else -> "○"
            }
            Text("$mark  $label", style = MaterialTheme.typography.bodyMedium,
                color = if (state == "Pending") MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.onSurface)
        }
    }
}

@Composable
private fun ErrorNote(message: String, action: (@Composable () -> Unit)? = null) {
    Surface(color = MaterialTheme.colorScheme.errorContainer, shape = MaterialTheme.shapes.medium,
        modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(12.dp)) {
            Text(message, color = MaterialTheme.colorScheme.onErrorContainer, style = MaterialTheme.typography.bodyMedium)
            action?.invoke()
        }
    }
}

@Composable
private fun PhotoPair(caseId: String, revision: String, original: String, prepared: String) {
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Column(Modifier.weight(1f)) {
            Text("Your photo", style = MaterialTheme.typography.labelMedium)
            WorkflowPhoto(caseId, original, revision, 150)
        }
        Column(Modifier.weight(1f)) {
            Text("Ready for the model", style = MaterialTheme.typography.labelMedium)
            WorkflowPhoto(caseId, prepared, revision, 150)
        }
    }
}

// ─── Functions ───────────────────────────────────────────────────────────────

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
