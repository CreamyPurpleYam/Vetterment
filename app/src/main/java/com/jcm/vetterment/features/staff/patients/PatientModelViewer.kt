package com.jcm.vetterment.features.staff.patients

import com.jcm.vetterment.features.components.SubmissionProgress
import android.content.Context
import android.os.SystemClock
import android.util.Log
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.outlined.AddLocationAlt
import androidx.compose.material.icons.outlined.CenterFocusStrong
import androidx.compose.material.icons.outlined.Fullscreen
import androidx.compose.ui.unit.dp
import com.jcm.vetterment.supabase.CaseModelPin
import com.jcm.vetterment.supabase.CaseOrganFinding
import com.jcm.vetterment.supabase.CaseVisualizationData
import com.jcm.vetterment.supabase.OrganFindingsData
import com.jcm.vetterment.supabase.OrganReference
import com.jcm.vetterment.supabase.OrganTablesMissingException
import kotlinx.coroutines.launch
import com.jcm.vetterment.supabase.ModelFileCache
import com.jcm.vetterment.supabase.ModelStorageException
import com.jcm.vetterment.supabase.PetBodyModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import android.opengl.GLES20 as GL
import android.opengl.GLSurfaceView
import android.opengl.Matrix
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.ViewConfiguration
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.ui.text.style.TextAlign
import kotlinx.coroutines.delay
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.findViewTreeLifecycleOwner
import org.json.JSONObject
import java.nio.ByteBuffer
import java.nio.ByteOrder
import javax.microedition.khronos.egl.EGLConfig
import javax.microedition.khronos.opengles.GL10
import kotlin.math.sqrt

private const val TIMING_TAG = "PatientModelTiming"
private fun now() = SystemClock.elapsedRealtime()

/** Height of the model when it is shown inside a case card. */
internal val INLINE_MODEL_HEIGHT = 340.dp

/** The optional full-screen viewer: the same scene as the inline card, with a top bar. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun PatientModelViewer(
    model: PetBodyModel,
    caseId: String? = null,
    canEditPins: Boolean = false,
    canEditOrganInfo: Boolean = false,
    onDismiss: () -> Unit
) {
    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Scaffold(topBar = {
            TopAppBar(
                title = { Text("3D model") },
                navigationIcon = { TextButton(onClick = onDismiss) { Text("Back") } }
            )
        }) { padding ->
            PatientModelScene(
                model = model,
                caseId = caseId,
                canEditPins = canEditPins,
                canEditOrganInfo = canEditOrganInfo,
                fullScreen = true,
                modifier = Modifier.fillMaxSize().padding(padding)
            )
        }
    }
}

/**
 * The interactive 3D patient model: semi-transparent body with organs inside, the
 * case's pins, and the organ panel. Used inline in the case card (fixed height) and
 * in the full-screen viewer.
 *
 * Who can do what:
 *  - [canEditPins]: the vet who claimed the case. Adds/edits pins AND marks organs
 *    as affected with a case note.
 *  - [canEditOrganInfo]: any active vet or head vet. Edits the shared organ
 *    descriptions (same text on every case).
 *  - Everyone else who can open the case (clinical staff, owner, other vets) views.
 */
@Composable
internal fun PatientModelScene(
    model: PetBodyModel,
    caseId: String?,
    canEditPins: Boolean,
    canEditOrganInfo: Boolean,
    fullScreen: Boolean,
    modifier: Modifier = Modifier,
    onOpenFullScreen: (() -> Unit)? = null,
    onPinsChanged: (Int) -> Unit = {}
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val background = MaterialTheme.colorScheme.surfaceContainerLow.toArgb()
    var attempt by remember(model.id) { mutableIntStateOf(0) }
    key(model.id, attempt) {
        var stage by remember { mutableStateOf("Loading 3D model…") }
        var error by remember { mutableStateOf<String?>(null) }
        var mesh by remember { mutableStateOf<BodyMesh?>(null) }
        val start = remember { now() }
        var downloadMs by remember { mutableLongStateOf(0L) }
        var parseMs by remember { mutableLongStateOf(0L) }
        var downloaded by remember { mutableStateOf(false) }
        LaunchedEffect(Unit) {
            try {
                var downloadStart = 0L
                mesh = ModelFileCache.load(context.cacheDir, model, onDownload = { starting ->
                    if (starting) downloadStart = now()
                    withContext(Dispatchers.Main.immediate) {
                        if (starting) {
                            downloaded = true
                            stage = "Loading 3D model…"
                        } else {
                            downloadMs = now() - downloadStart
                        }
                    }
                }) { bytes ->
                    withContext(Dispatchers.Main.immediate) { stage = "Loading 3D model…" }
                    val parseStart = now()
                    try {
                        withContext(Dispatchers.Default) {
                            check(CaseVisualizationData.matchesModel(model.object_path, bytes))
                            readBodyGlb(bytes)
                        }
                    } finally {
                        withContext(Dispatchers.Main.immediate) { parseMs += now() - parseStart }
                    }
                }
                stage = "Loading 3D model…"
            } catch (e: CancellationException) {
                throw e
            } catch (e: ModelStorageException) {
                Log.w(TIMING_TAG, "Model storage request failed with HTTP ${e.status}")
                error = "Couldn’t open the model. Tap Retry or sign in again."
            } catch (e: Exception) {
                Log.w(TIMING_TAG, "Could not load saved model", e)
                error = "Couldn’t load the model. Check your connection and tap Retry."
            }
        }
        val modelView = mesh?.let { body ->
            remember(context, background, body) {
                PatientModelView(context, background, body) { initMs, frameMs ->
                    if (initMs == null || frameMs == null) {
                        Log.w(TIMING_TAG, "Renderer failed before the first frame")
                        error = "Couldn’t display the model. Tap Retry."
                    } else if (stage.isNotEmpty()) {
                        Log.i(TIMING_TAG, "source=${if (downloaded) "download" else "cache"} " +
                            "download=${downloadMs}ms prepare=${parseMs}ms glInit=${initMs}ms " +
                            "firstFrame=${frameMs}ms total=${now() - start}ms")
                        stage = ""
                    }
                }
            }
        }
        val ready = stage.isEmpty() && error == null && modelView != null

        // ── Pins: loaded for the case's current model; edited only by the claiming vet.
        var pins by remember { mutableStateOf<List<CaseModelPin>>(emptyList()) }
        var pinsError by remember { mutableStateOf("") }
        var pinsRevision by remember { mutableIntStateOf(0) }
        var selectedPinId by remember { mutableStateOf<String?>(null) }
        var placing by remember { mutableStateOf(false) }
        var placeMessage by remember { mutableStateOf("") }
        var draftPoint by remember { mutableStateOf<FloatArray?>(null) }
        var editingPin by remember { mutableStateOf<CaseModelPin?>(null) }
        var detailsPin by remember { mutableStateOf<CaseModelPin?>(null) }
        var deletingPin by remember { mutableStateOf<CaseModelPin?>(null) }
        var pinBusy by remember { mutableStateOf(false) }
        var pinDialogError by remember { mutableStateOf("") }
        LaunchedEffect(caseId, pinsRevision) {
            if (caseId == null) return@LaunchedEffect
            try {
                pins = CaseVisualizationData.pins(caseId, model.id)
                pinsError = ""
                onPinsChanged(pins.size)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TIMING_TAG, "Could not load pins", e)
                pinsError = "Couldn’t load the marked spots. Reopen the case to try again."
            }
        }
        LaunchedEffect(modelView, pins, selectedPinId) {
            modelView?.showPins(pins.map { it.toPoint() }, selectedPinId)
        }

        // ── Organs: shared descriptions + this case's highlights and notes.
        var showOrgans by remember { mutableStateOf(true) }
        var references by remember { mutableStateOf<Map<String, OrganReference>>(emptyMap()) }
        var findings by remember { mutableStateOf<Map<String, CaseOrganFinding>>(emptyMap()) }
        var organsMissing by remember { mutableStateOf(false) }
        var organLoadError by remember { mutableStateOf("") }
        var organsRevision by remember { mutableIntStateOf(0) }
        var selectedOrgan by remember { mutableStateOf<String?>(null) }
        var sheetOrgan by remember { mutableStateOf<String?>(null) }
        var organBusy by remember { mutableStateOf(false) }
        var organError by remember { mutableStateOf("") }
        LaunchedEffect(caseId, organsRevision) {
            try {
                references = OrganFindingsData.references().associateBy { it.organ_key }
            } catch (e: CancellationException) {
                throw e
            } catch (_: OrganTablesMissingException) {
                organsMissing = true
            } catch (e: Exception) {
                // The built-in descriptions are shown instead.
                Log.w(TIMING_TAG, "Could not load organ descriptions", e)
            }
            if (caseId == null) return@LaunchedEffect
            try {
                findings = OrganFindingsData.findings(caseId).associateBy { it.organ_key }
                organLoadError = ""
            } catch (e: CancellationException) {
                throw e
            } catch (_: OrganTablesMissingException) {
                organsMissing = true
            } catch (e: Exception) {
                Log.w(TIMING_TAG, "Could not load organ findings", e)
                organLoadError = "Couldn’t load the vet’s organ notes. Check your connection and reopen the case."
            }
        }
        val affected = findings.values.filter { it.highlighted }.map { it.organ_key }.toSet()
        LaunchedEffect(modelView, showOrgans, affected, selectedOrgan) {
            modelView?.showOrgans(showOrgans, affected, selectedOrgan)
        }

        SideEffect {
            modelView?.placingPin = placing
            modelView?.onTap = { result ->
                when (result) {
                    is PinTap.OnSurface -> if (placing) {
                        placing = false
                        placeMessage = ""
                        pinDialogError = ""
                        draftPoint = result.point
                    }
                    is PinTap.OnPin -> pins.firstOrNull { it.id == result.id }?.let {
                        selectedPinId = it.id
                        selectedOrgan = null
                        detailsPin = it
                    }
                    is PinTap.OnOrgan -> {
                        selectedOrgan = result.key
                        selectedPinId = null
                        organError = ""
                        sheetOrgan = result.key
                    }
                    PinTap.Miss -> if (placing) {
                        placeMessage = "That tap missed the model. Tap directly on the body."
                    } else {
                        selectedOrgan = null
                    }
                }
            }
        }

        fun runPinWrite(operation: suspend () -> Unit) {
            if (pinBusy || caseId == null) return
            pinBusy = true
            pinDialogError = ""
            scope.launch {
                try {
                    operation()
                    pinsRevision++
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Log.w(TIMING_TAG, "Pin change failed", e)
                    pinDialogError = pinErrorMessage(e)
                } finally {
                    pinBusy = false
                }
            }
        }

        fun runOrganWrite(operation: suspend () -> Unit) {
            if (organBusy) return
            organBusy = true
            organError = ""
            scope.launch {
                try {
                    operation()
                    organsRevision++
                } catch (e: CancellationException) {
                    throw e
                } catch (e: OrganTablesMissingException) {
                    organsMissing = true
                    organError = ORGANS_NOT_SET_UP
                } catch (e: Exception) {
                    Log.w(TIMING_TAG, "Organ change failed", e)
                    organError = organErrorMessage(e)
                } finally {
                    organBusy = false
                }
            }
        }

        Column(modifier) {
            val viewerModifier = if (fullScreen) Modifier.fillMaxWidth().weight(1f)
            else Modifier.fillMaxWidth().height(INLINE_MODEL_HEIGHT)
            Box(viewerModifier, contentAlignment = Alignment.Center) {
                if (modelView != null && error == null) {
                    AndroidView(factory = { modelView }, modifier = Modifier.fillMaxSize())
                }
                val message = error
                if (message != null) {
                    Column(Modifier.padding(16.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                        Text(message, color = MaterialTheme.colorScheme.error, textAlign = TextAlign.Center)
                        TextButton(onClick = { attempt++ }) { Text("Retry") }
                    }
                } else if (stage.isNotEmpty()) {
                    Surface(shape = MaterialTheme.shapes.medium) {
                        Box(Modifier.padding(12.dp)) { SubmissionProgress(stage) }
                    }
                }
                // How to use the model; fades out after a few seconds.
                var hint by remember { mutableStateOf(true) }
                LaunchedEffect(ready) { if (ready) { delay(5_000); hint = false } }
                FadingOverlay(ready && hint && !placing, Modifier.align(Alignment.TopCenter).padding(top = 12.dp)) {
                    Surface(color = MaterialTheme.colorScheme.inverseSurface, shape = MaterialTheme.shapes.large) {
                        Text(MODEL_HINT, color = MaterialTheme.colorScheme.inverseOnSurface,
                            style = MaterialTheme.typography.labelLarge,
                            textAlign = TextAlign.Center,
                            modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp))
                    }
                }
                if (placing) {
                    Surface(color = MaterialTheme.colorScheme.primaryContainer, shape = MaterialTheme.shapes.large,
                        modifier = Modifier.align(Alignment.TopCenter).padding(12.dp)) {
                        Text(placeMessage.ifEmpty { "Tap the spot on the model where the finding is." },
                            color = MaterialTheme.colorScheme.onPrimaryContainer,
                            style = MaterialTheme.typography.labelLarge,
                            modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp))
                    }
                }
                if (ready) {
                    Row(Modifier.align(Alignment.BottomEnd).padding(8.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        FilledTonalIconButton(onClick = { modelView?.resetCamera() }) {
                            Icon(Icons.Outlined.CenterFocusStrong, contentDescription = "Reset view")
                        }
                        if (onOpenFullScreen != null) {
                            FilledTonalIconButton(onClick = onOpenFullScreen) {
                                Icon(Icons.Outlined.Fullscreen, contentDescription = "Open full screen")
                            }
                        }
                    }
                }
            }
            Text("Simplified illustration to help explain the vet’s findings. It is not a diagnosis.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp))

            if (ready) {
                val controls = if (fullScreen) Modifier.fillMaxWidth().heightIn(max = 320.dp)
                    .verticalScroll(rememberScrollState()) else Modifier.fillMaxWidth()
                Column(controls, verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    // Organs on/off, and the pin button for the vet who claimed the case.
                    Row(Modifier.fillMaxWidth().padding(horizontal = if (fullScreen) 12.dp else 0.dp),
                        verticalAlignment = Alignment.CenterVertically) {
                        FilterChip(
                            selected = showOrgans,
                            onClick = {
                                showOrgans = !showOrgans
                                if (!showOrgans) selectedOrgan = null
                            },
                            label = { Text(if (showOrgans) "Organs shown" else "Show organs") }
                        )
                        Spacer(Modifier.weight(1f))
                        if (caseId != null && canEditPins) {
                            if (placing) {
                                OutlinedButton(onClick = { placing = false; placeMessage = "" }) {
                                    Icon(Icons.Filled.Close, contentDescription = null)
                                    Spacer(Modifier.width(6.dp))
                                    Text("Cancel")
                                }
                            } else {
                                Button(enabled = !pinBusy, onClick = { placing = true; selectedPinId = null }) {
                                    Icon(Icons.Outlined.AddLocationAlt, contentDescription = null)
                                    Spacer(Modifier.width(6.dp))
                                    Text("Add pin")
                                }
                            }
                        }
                    }
                    if (showOrgans) {
                        // Every organ as a chip, so hidden or overlapping ones can still be opened.
                        Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState())
                            .padding(horizontal = if (fullScreen) 12.dp else 0.dp),
                            horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            ORGAN_PARTS.forEach { part ->
                                val isAffected = part.key in affected
                                FilterChip(
                                    selected = selectedOrgan == part.key,
                                    onClick = {
                                        selectedOrgan = part.key
                                        selectedPinId = null
                                        organError = ""
                                        sheetOrgan = part.key
                                    },
                                    leadingIcon = { OrganDot(part, isAffected, size = 14) },
                                    label = { Text(if (isAffected) "${part.name} (affected)" else part.name) }
                                )
                            }
                        }
                        val affectedNames = ORGAN_PARTS.filter { it.key in affected }.joinToString { it.name }
                        val organStatus = when {
                            caseId == null -> ""
                            organsMissing -> ORGANS_NOT_SET_UP
                            organLoadError.isNotEmpty() -> organLoadError
                            affectedNames.isNotEmpty() -> "Affected: $affectedNames"
                            canEditPins -> "No organs marked yet. Tap an organ to mark it as affected."
                            else -> "No organs marked as affected."
                        }
                        if (organStatus.isNotEmpty()) {
                            Text(organStatus, style = MaterialTheme.typography.bodySmall,
                                color = when {
                                    organLoadError.isNotEmpty() && !organsMissing -> MaterialTheme.colorScheme.error
                                    affectedNames.isNotEmpty() && !organsMissing -> MaterialTheme.colorScheme.error
                                    else -> MaterialTheme.colorScheme.onSurfaceVariant
                                },
                                modifier = Modifier.padding(horizontal = if (fullScreen) 16.dp else 0.dp))
                        }
                    }
                    if (caseId != null) {
                        HorizontalDivider(Modifier.padding(vertical = 4.dp))
                        Text("Marked spots (${pins.size})", style = MaterialTheme.typography.titleSmall,
                            color = MaterialTheme.colorScheme.onSurface,
                            modifier = Modifier.padding(horizontal = if (fullScreen) 16.dp else 0.dp))
                        if (pinsError.isNotEmpty()) {
                            Text(pinsError, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall,
                                modifier = Modifier.padding(horizontal = 16.dp))
                        }
                        PinList(
                            pins = pins,
                            selectedId = selectedPinId,
                            canEdit = canEditPins,
                            onSelect = {
                                selectedPinId = if (selectedPinId == it.id) null else it.id
                                selectedOrgan = null
                            },
                            onEdit = { pinDialogError = ""; editingPin = it },
                            onDelete = { pinDialogError = ""; deletingPin = it },
                            modifier = Modifier.fillMaxWidth().heightIn(max = 240.dp)
                        )
                    }
                }
            }
        }

        // ── Organ panel (slides up from the bottom) ───────────────────────
        sheetOrgan?.let(::organPart)?.let { part ->
            val reference = references[part.referenceKey]
            val builtIn = BUILT_IN_ORGAN_TEXT[part.referenceKey]
            OrganInfoSheet(
                part = part,
                referenceName = reference?.display_name ?: builtIn?.first ?: part.name,
                description = reference?.description ?: builtIn?.second.orEmpty(),
                finding = findings[part.key],
                canEditFinding = caseId != null && canEditPins,
                canEditDescription = canEditOrganInfo && reference != null,
                setupMessage = when {
                    caseId == null -> "Open this model from a case to see the vet’s notes for that case."
                    organsMissing -> ORGANS_NOT_SET_UP
                    else -> organLoadError
                },
                readOnlyNote = if (canEditOrganInfo && !canEditPins) "Only the vet who claimed this case can change it." else null,
                busy = organBusy,
                error = organError,
                onSaveFinding = { highlighted, notes ->
                    if (caseId != null) runOrganWrite { OrganFindingsData.saveFinding(caseId, part.key, highlighted, notes) }
                },
                onSaveDescription = { text ->
                    runOrganWrite { OrganFindingsData.saveReference(part.referenceKey, text) }
                },
                onDismiss = { sheetOrgan = null }
            )
        }

        // ── Pin dialogs ───────────────────────────────────────────────────
        val draft = draftPoint
        val editing = editingPin
        if (caseId != null && canEditPins && (draft != null || editing != null)) {
            PinEditorDialog(
                existing = editing,
                busy = pinBusy,
                error = pinDialogError,
                onSave = { label, color, note ->
                    runPinWrite {
                        val id = if (editing != null) {
                            CaseVisualizationData.savePin(caseId, editing.x.toFloat(), editing.y.toFloat(),
                                editing.z.toFloat(), label, color, note, editing.id)
                        } else {
                            val point = checkNotNull(draft)
                            CaseVisualizationData.savePin(caseId, point[0], point[1], point[2], label, color, note)
                        }
                        selectedPinId = id
                        draftPoint = null
                        editingPin = null
                    }
                },
                onDismiss = { draftPoint = null; editingPin = null }
            )
        }
        detailsPin?.let { pin ->
            PinDetailsDialog(
                pin = pin,
                canEdit = canEditPins && caseId != null,
                onEdit = { detailsPin = null; pinDialogError = ""; editingPin = pin },
                onDelete = { detailsPin = null; pinDialogError = ""; deletingPin = pin },
                onDismiss = { detailsPin = null }
            )
        }
        deletingPin?.let { pin ->
            DeletePinDialog(
                pin = pin,
                busy = pinBusy,
                error = pinDialogError,
                onConfirm = {
                    runPinWrite {
                        CaseVisualizationData.deletePin(pin.id)
                        if (selectedPinId == pin.id) selectedPinId = null
                        deletingPin = null
                    }
                },
                onDismiss = { deletingPin = null }
            )
        }
    }
}

/** Shown on the 3D section and over the model. */
internal const val MODEL_HINT = "Drag to rotate · Pinch to zoom · Tap an organ for details"

private const val ORGANS_NOT_SET_UP =
    "Organ highlights and case notes aren’t available yet: the clinic database needs an update."

/** Fades [content] in and out (kept outside the Column/Box scopes of the viewer). */
@Composable
private fun FadingOverlay(visible: Boolean, modifier: Modifier, content: @Composable () -> Unit) {
    AnimatedVisibility(visible, modifier = modifier, enter = fadeIn(), exit = fadeOut()) { content() }
}

/** Plain-language message for a failed pin change; technical detail goes to the log. */
private fun pinErrorMessage(error: Exception): String {
    val detail = error.message.orEmpty()
    return when {
        "claimed this case" in detail -> "Only the vet who claimed this case can change its pins."
        "Add a 3D model" in detail || "current model" in detail ->
            "This case’s 3D model was changed. Close and reopen it, then try again."
        "deactivated" in detail -> "Your account is deactivated."
        else -> "Couldn’t save the change. Check your connection and try again."
    }
}

/** Plain-language message for a failed organ change. */
private fun organErrorMessage(error: Exception): String {
    val detail = error.message.orEmpty()
    return when {
        "claimed this case" in detail -> "Only the vet who claimed this case can change its organ notes."
        "Veterinarian access required" in detail -> "Only veterinarians can edit organ descriptions."
        "deactivated" in detail -> "Your account is deactivated."
        "Confinement and Surgery" in detail -> "Organ notes are only available for Confinement and Surgery cases."
        else -> "Couldn’t save the change. Check your connection and try again."
    }
}

private class PatientModelView(
    context: Context,
    background: Int,
    mesh: BodyMesh,
    reportFrame: (Long?, Long?) -> Unit
) : GLSurfaceView(context), DefaultLifecycleObserver {
    private var owner: LifecycleOwner? = null
    private val modelRenderer = BodyRenderer(mesh, background) { initMs, frameMs -> post { reportFrame(initMs, frameMs) } }
    private var lastX = 0f
    private var lastY = 0f
    private var dragging = false
    private val scaleDetector = ScaleGestureDetector(context, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
        override fun onScale(detector: ScaleGestureDetector): Boolean {
            val factor = detector.scaleFactor
            queueEvent { modelRenderer.zoomBy(factor) }
            requestRender()
            return true
        }
    })

    init {
        setEGLContextClientVersion(2)
        setRenderer(modelRenderer)
        renderMode = RENDERMODE_WHEN_DIRTY
        scaleDetector.isQuickScaleEnabled = false
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        owner = findViewTreeLifecycleOwner()
        owner?.lifecycle?.addObserver(this)
    }

    override fun onDetachedFromWindow() {
        owner?.lifecycle?.removeObserver(this)
        owner = null
        super.onDetachedFromWindow()
    }

    override fun onResume(owner: LifecycleOwner) = onResume()
    override fun onPause(owner: LifecycleOwner) = onPause()

    fun resetCamera() {
        queueEvent(modelRenderer::resetCamera)
        requestRender()
    }

    /** Set from Compose: whether the next tap places a pin, and who receives taps. */
    var placingPin = false
    var onTap: (PinTap) -> Unit = {}
    private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop
    private var downX = 0f
    private var downY = 0f
    private var tapCandidate = false

    fun showPins(points: List<PinPoint>, selected: String?) {
        queueEvent { modelRenderer.setPins(points, selected) }
        requestRender()
    }

    /** Organs on/off, the affected ones (pulsing, so the view redraws continuously), and the selected one. */
    fun showOrgans(visible: Boolean, affected: Set<String>, selected: String?) {
        queueEvent { modelRenderer.setOrgans(visible, affected, selected) }
        renderMode = if (visible && affected.isNotEmpty()) RENDERMODE_CONTINUOUSLY else RENDERMODE_WHEN_DIRTY
        requestRender()
    }

    private fun handleTap(x: Float, y: Float) {
        val placing = placingPin
        val radius = 28f * resources.displayMetrics.density
        queueEvent {
            val result = modelRenderer.tap(x, y, placing, radius)
            post { onTap(result) }
        }
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        // Inside a scrolling page, keep the drag on the model instead of scrolling the page.
        if (event.actionMasked == MotionEvent.ACTION_DOWN) parent?.requestDisallowInterceptTouchEvent(true)
        scaleDetector.onTouchEvent(event)
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downX = event.x
                downY = event.y
                tapCandidate = true
            }
            MotionEvent.ACTION_MOVE -> {
                if (kotlin.math.hypot(event.x - downX, event.y - downY) > touchSlop) tapCandidate = false
            }
            MotionEvent.ACTION_POINTER_DOWN, MotionEvent.ACTION_CANCEL -> tapCandidate = false
            MotionEvent.ACTION_UP -> if (tapCandidate) {
                tapCandidate = false
                handleTap(event.x, event.y)
            }
        }
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN, MotionEvent.ACTION_MOVE -> {
                if (event.pointerCount == 1 && !scaleDetector.isInProgress) {
                    if (dragging) {
                        val dx = (event.x - lastX) * 180f / width.coerceAtLeast(1)
                        val dy = (event.y - lastY) * 180f / height.coerceAtLeast(1)
                        queueEvent { modelRenderer.rotateBy(dx, dy) }
                        requestRender()
                    }
                    lastX = event.x
                    lastY = event.y
                    dragging = true
                } else {
                    dragging = false
                }
            }
            else -> dragging = false
        }
        return true
    }
}


private class BodyRenderer(
    private val body: BodyMesh,
    background: Int,
    private val reportFrame: (Long?, Long?) -> Unit
) : GLSurfaceView.Renderer {
    private val red = (background shr 16 and 255) / 255f
    private val green = (background shr 8 and 255) / 255f
    private val blue = (background and 255) / 255f
    private val viewCreatedAt = now()
    private var initializedAt = viewCreatedAt
    private var program = 0
    private var aspect = 1f
    private var pitch = 12f
    private var yaw = -35f
    private var zoom = 1f
    private var firstFrame = true
    private val model = FloatArray(16)
    private val viewModel = FloatArray(16)
    private val projection = FloatArray(16)
    private val view = FloatArray(16)
    private val mvp = FloatArray(16)
    private val viewProjection = FloatArray(16)
    private val pinMarkers = PinMarkers()
    private var pins: List<PinPoint> = emptyList()
    private var selectedPin: String? = null
    private var viewWidth = 1
    private var viewHeight = 1
    private val organMeshes = OrganMeshes()
    private var organsVisible = true
    private var affectedOrgans: Set<String> = emptySet()
    private var selectedOrgan: String? = null

    // Pins, organs and taps (GL thread only, via queueEvent).
    fun setPins(points: List<PinPoint>, selected: String?) {
        pins = points
        selectedPin = selected
    }

    fun setOrgans(visible: Boolean, affected: Set<String>, selected: String?) {
        organsVisible = visible
        affectedOrgans = affected
        selectedOrgan = selected
    }

    /**
     * A tap at view pixels (x, y). In add-pin mode: the body surface under it.
     * Otherwise: a pin near it, else the nearest organ under it (organs shown).
     */
    fun tap(x: Float, y: Float, placing: Boolean, pinRadiusPx: Float): PinTap {
        val ndcX = x / viewWidth * 2f - 1f
        val ndcY = 1f - y / viewHeight * 2f
        if (!placing) {
            pinAt(pins, mvp, x, y, viewWidth, viewHeight, pinRadiusPx)?.let { return PinTap.OnPin(it) }
            if (organsVisible && organMeshes.ready) {
                pickOrgan(mvp, ndcX, ndcY, body.organs)?.let { return PinTap.OnOrgan(it) }
            }
            return PinTap.Miss
        }
        return pickMeshPoint(mvp, ndcX, ndcY, body.positions, body.indices, body.indexCount)
            ?.let(PinTap::OnSurface) ?: PinTap.Miss
    }

    fun resetCamera() {
        pitch = 12f
        yaw = -35f
        zoom = 1f
    }

    fun rotateBy(dx: Float, dy: Float) {
        yaw = (yaw + dx) % 360f
        pitch = (pitch + dy).coerceIn(-89f, 89f)
    }

    fun zoomBy(factor: Float) {
        if (factor.isFinite() && factor > 0f) zoom = (zoom * factor).coerceIn(0.6f, 2.5f)
    }

    override fun onSurfaceCreated(gl: GL10?, config: EGLConfig?) {
        GL.glClearColor(red, green, blue, 1f)
        GL.glEnable(GL.GL_DEPTH_TEST)
        firstFrame = true
        try {
            program = createProgram()
            pinMarkers.init()
            organMeshes.init()
            initializedAt = now()
        } catch (_: Exception) {
            program = 0
            reportFrame(null, null)
        }
    }

    override fun onSurfaceChanged(gl: GL10?, width: Int, height: Int) {
        viewWidth = width.coerceAtLeast(1)
        viewHeight = height.coerceAtLeast(1)
        aspect = width.coerceAtLeast(1).toFloat() / height.coerceAtLeast(1)
        GL.glViewport(0, 0, width, height)
    }

    override fun onDrawFrame(gl: GL10?) {
        GL.glClear(GL.GL_COLOR_BUFFER_BIT or GL.GL_DEPTH_BUFFER_BIT)
        if (program == 0) return
        // A normalized bounding sphere stays in view at the reset zoom, even in portrait.
        val verticalHalfAngle = Math.toRadians(22.5)
        val horizontalSine = aspect * kotlin.math.tan(verticalHalfAngle)
        val halfAngle = minOf(verticalHalfAngle, kotlin.math.atan(horizontalSine))
        val distance = (1.14 / kotlin.math.sin(halfAngle)).toFloat()
        Matrix.perspectiveM(projection, 0, 45f, aspect, 0.05f, distance + 8f)
        Matrix.setLookAtM(view, 0, 0f, 0f, distance, 0f, 0f, 0f, 0f, 1f, 0f)
        Matrix.setIdentityM(model, 0)
        Matrix.rotateM(model, 0, pitch, 1f, 0f, 0f)
        Matrix.rotateM(model, 0, yaw, 0f, 1f, 0f)
        val scale = zoom / body.radius
        Matrix.scaleM(model, 0, scale, scale, scale)
        Matrix.translateM(model, 0, -body.center[0], -body.center[1], -body.center[2])
        Matrix.multiplyMM(viewModel, 0, view, 0, model, 0)
        Matrix.multiplyMM(mvp, 0, projection, 0, viewModel, 0)

        Matrix.multiplyMM(viewProjection, 0, projection, 0, view, 0)

        // With organs: opaque organs and pins first, then the body see-through on top
        // (blended, no depth writes) so the organs show inside it.
        val seeThrough = organsVisible && organMeshes.ready
        if (seeThrough) {
            organMeshes.draw(viewProjection, model, body.organs, affectedOrgans, selectedOrgan, SystemClock.uptimeMillis())
            pinMarkers.draw(viewProjection, model, pins, body.radius * 0.03f, selectedPin)
            GL.glEnable(GL.GL_BLEND)
            GL.glBlendFuncSeparate(GL.GL_SRC_ALPHA, GL.GL_ONE_MINUS_SRC_ALPHA, GL.GL_ZERO, GL.GL_ONE)
            GL.glDepthMask(false)
        }
        GL.glUseProgram(program)
        GL.glUniformMatrix4fv(GL.glGetUniformLocation(program, "uMvp"), 1, false, mvp, 0)
        GL.glUniformMatrix4fv(GL.glGetUniformLocation(program, "uModel"), 1, false, model, 0)
        GL.glUniform1f(GL.glGetUniformLocation(program, "uAlpha"), if (seeThrough) BODY_ALPHA_WITH_ORGANS else 1f)
        val position = GL.glGetAttribLocation(program, "aPosition")
        val normal = GL.glGetAttribLocation(program, "aNormal")
        GL.glEnableVertexAttribArray(position)
        GL.glEnableVertexAttribArray(normal)
        GL.glVertexAttribPointer(position, 3, GL.GL_FLOAT, false, 0, body.positions)
        GL.glVertexAttribPointer(normal, 3, GL.GL_FLOAT, false, 0, body.normals)
        GL.glDrawElements(GL.GL_TRIANGLES, body.indexCount, GL.GL_UNSIGNED_SHORT, body.indices)
        GL.glDisableVertexAttribArray(normal)
        if (seeThrough) {
            GL.glDepthMask(true)
            GL.glDisable(GL.GL_BLEND)
        } else {
            pinMarkers.draw(viewProjection, model, pins, body.radius * 0.03f, selectedPin)
        }
        if (firstFrame) {
            firstFrame = false
            GL.glFinish()
            if (GL.glGetError() == GL.GL_NO_ERROR) {
                reportFrame(initializedAt - viewCreatedAt, now() - initializedAt)
            } else {
                reportFrame(null, null)
            }
        }
    }

    private fun createProgram(): Int {
        val vertex = compileShader(GL.GL_VERTEX_SHADER, """
            attribute vec3 aPosition;
            attribute vec3 aNormal;
            uniform mat4 uMvp;
            uniform mat4 uModel;
            varying mediump vec3 normal;
            void main() {
                normal = (uModel * vec4(aNormal, 0.0)).xyz;
                gl_Position = uMvp * vec4(aPosition, 1.0);
            }
        """.trimIndent())
        val fragment = compileShader(GL.GL_FRAGMENT_SHADER, """
            precision mediump float;
            uniform float uAlpha;
            varying mediump vec3 normal;
            void main() {
                vec3 n = normalize(normal);
                float key = max(dot(n, normalize(vec3(0.4, 0.8, 1.0))), 0.0);
                float fill = max(dot(n, normalize(vec3(-0.7, 0.3, -0.6))), 0.0);
                gl_FragColor = vec4(vec3(0.74, 0.77, 0.72) * (0.36 + 0.52 * key + 0.22 * fill), uAlpha);
            }
        """.trimIndent())
        val result = GL.glCreateProgram()
        GL.glAttachShader(result, vertex)
        GL.glAttachShader(result, fragment)
        GL.glLinkProgram(result)
        GL.glDeleteShader(vertex)
        GL.glDeleteShader(fragment)
        val linked = IntArray(1)
        GL.glGetProgramiv(result, GL.GL_LINK_STATUS, linked, 0)
        check(linked[0] == GL.GL_TRUE)
        return result
    }

    private fun compileShader(type: Int, source: String): Int {
        val shader = GL.glCreateShader(type)
        GL.glShaderSource(shader, source)
        GL.glCompileShader(shader)
        val compiled = IntArray(1)
        GL.glGetShaderiv(shader, GL.GL_COMPILE_STATUS, compiled, 0)
        check(compiled[0] == GL.GL_TRUE)
        return shader
    }
}

private data class BodyMesh(
    val positions: ByteBuffer,
    val normals: ByteBuffer,
    val indices: ByteBuffer,
    val indexCount: Int,
    val center: FloatArray,
    val radius: Float,
    val organs: List<PlacedOrgan>
)

// The bundled export is a single baked, untextured mesh with packed attributes and 16-bit indices.
internal fun validatePatientGlb(bytes: ByteArray) {
    readBodyGlb(bytes)
}

private fun readBodyGlb(bytes: ByteArray): BodyMesh {
    val file = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
    require(file.int == 0x46546C67 && file.int == 2 && file.int == bytes.size)
    val jsonLength = file.int
    require(file.int == 0x4E4F534A && jsonLength in 1..(file.remaining() - 8))
    val json = ByteArray(jsonLength).also { file.get(it) }
    val document = JSONObject(json.toString(Charsets.UTF_8))
    val binaryLength = file.int
    require(file.int == 0x004E4942 && binaryLength in 1..file.remaining())
    val binaryStart = file.position()
    val meshes = document.getJSONArray("meshes")
    val nodes = document.getJSONArray("nodes")
    require(meshes.length() == 1 && nodes.length() == 1)
    val node = nodes.getJSONObject(0)
    require(node.getInt("mesh") == 0 &&
        listOf("matrix", "translation", "rotation", "scale", "skin", "children").none(node::has))
    val primitives = meshes.getJSONObject(0).getJSONArray("primitives")
    require(primitives.length() == 1)
    val primitive = primitives.getJSONObject(0)
    require(primitive.optInt("mode", 4) == 4)
    val attributes = primitive.getJSONObject("attributes")
    val accessors = document.getJSONArray("accessors")
    val position = accessors.getJSONObject(attributes.getInt("POSITION"))
    val normal = accessors.getJSONObject(attributes.getInt("NORMAL"))
    val indices = accessors.getJSONObject(primitive.getInt("indices"))
    require(position.getString("type") == "VEC3" && position.getInt("componentType") == 5126)
    require(normal.getString("type") == "VEC3" && normal.getInt("componentType") == 5126)
    require(indices.getString("type") == "SCALAR" && indices.getInt("componentType") == 5123)
    require(position.getInt("count") == normal.getInt("count"))

    fun copyAccessor(accessor: JSONObject, elementSize: Int): ByteBuffer {
        val view = document.getJSONArray("bufferViews").getJSONObject(accessor.getInt("bufferView"))
        require(view.getInt("buffer") == 0 && view.optInt("byteStride", elementSize) == elementSize)
        val offset = view.optInt("byteOffset") + accessor.optInt("byteOffset")
        val length = accessor.getInt("count").toLong() * elementSize
        require(offset >= 0 && length > 0 && offset + length <= binaryLength)
        return ByteBuffer.allocateDirect(length.toInt()).order(ByteOrder.LITTLE_ENDIAN).apply {
            put(bytes, binaryStart + offset, length.toInt())
            position(0)
        }
    }
    val lows = position.getJSONArray("min")
    val highs = position.getJSONArray("max")
    val center = FloatArray(3) { ((lows.getDouble(it) + highs.getDouble(it)) / 2).toFloat() }
    val radius = (sqrt((0..2).sumOf {
        val span = highs.getDouble(it) - lows.getDouble(it)
        span * span
    }) / 2).toFloat()
    require(radius.isFinite() && radius > 0f)
    val indexCount = indices.getInt("count")
    val vertexCount = position.getInt("count")
    require(indexCount > 0 && indexCount % 3 == 0 && vertexCount in 1..65_536)
    val indexBuffer = copyAccessor(indices, 2)
    val indexValues = indexBuffer.asShortBuffer()
    while (indexValues.hasRemaining()) require((indexValues.get().toInt() and 0xffff) < vertexCount)
    val positionBuffer = copyAccessor(position, 12)
    val low = FloatArray(3) { lows.getDouble(it).toFloat() }
    val high = FloatArray(3) { highs.getDouble(it).toFloat() }
    val organs = placeOrgans(positionBuffer, vertexCount, low, high)
    return BodyMesh(positionBuffer, copyAccessor(normal, 12), indexBuffer,
        indexCount, center, radius, organs)
}
