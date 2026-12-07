package com.jcm.vetterment.features.staff.patients

import android.graphics.Color as AndroidColor
import android.opengl.GLES20 as GL
import android.opengl.Matrix
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import com.jcm.vetterment.features.components.SubmissionProgress
import com.jcm.vetterment.supabase.CaseOrganFinding
import com.jcm.vetterment.supabase.ORGAN_DESCRIPTION_LIMIT
import com.jcm.vetterment.supabase.ORGAN_NOTE_LIMIT
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.sin
import kotlin.math.sqrt

// Simple, generic organs drawn inside the semi-transparent 3D body (cats and dogs).
// They are not taken from the Tripo model: they are ellipsoids placed by normalized
// positions inside the body's bounding box, so they are approximate by design.
//
//   1. Logic   – organ table, placement inside the body, tap picking.
//   2. Drawing – shaded ellipsoids; affected organs pulse red, the selected one glows.
//   3. UI      – the organ info bottom sheet.

// ─── 1. Logic ────────────────────────────────────────────────────────────────

/**
 * One organ mesh. [key] identifies it in case_organ_findings; [referenceKey] is the
 * shared description in organ_reference (both lungs share "lungs", both kidneys "kidneys").
 *
 * Position inside the torso: [along] 0 = front of the chest … 1 = pelvis,
 * [height] 0 = belly … 1 = back, [side] -1 = animal's right … +1 = animal's left.
 * Radii are fractions of the torso's length, height and half-width.
 */
internal data class OrganPart(
    val key: String,
    val referenceKey: String,
    val name: String,
    val color: Int,
    val along: Float,
    val height: Float,
    val side: Float,
    val radiusAlong: Float,
    val radiusHeight: Float,
    val radiusSide: Float
)

internal val ORGAN_PARTS = listOf(
    OrganPart("lung_left", "lungs", "Left lung", 0xFFE8A3B0.toInt(), 0.20f, 0.64f, 0.52f, 0.15f, 0.26f, 0.32f),
    OrganPart("lung_right", "lungs", "Right lung", 0xFFE8A3B0.toInt(), 0.20f, 0.64f, -0.52f, 0.15f, 0.26f, 0.32f),
    OrganPart("heart", "heart", "Heart", 0xFFB5525A.toInt(), 0.23f, 0.36f, 0.06f, 0.09f, 0.20f, 0.26f),
    OrganPart("liver", "liver", "Liver", 0xFF7B3F2A.toInt(), 0.40f, 0.50f, -0.05f, 0.07f, 0.32f, 0.70f),
    OrganPart("stomach", "stomach", "Stomach", 0xFFD9A066.toInt(), 0.49f, 0.52f, 0.38f, 0.08f, 0.20f, 0.32f),
    OrganPart("kidney_left", "kidneys", "Left kidney", 0xFF8E4B6A.toInt(), 0.59f, 0.74f, 0.35f, 0.06f, 0.12f, 0.16f),
    OrganPart("kidney_right", "kidneys", "Right kidney", 0xFF8E4B6A.toInt(), 0.55f, 0.74f, -0.35f, 0.06f, 0.12f, 0.16f),
    OrganPart("intestines", "intestines", "Intestines", 0xFFE6C08A.toInt(), 0.69f, 0.36f, 0.0f, 0.14f, 0.26f, 0.62f),
    OrganPart("bladder", "bladder", "Urinary bladder", 0xFFE8D86A.toInt(), 0.88f, 0.28f, 0.0f, 0.06f, 0.15f, 0.22f)
)

internal fun organPart(key: String): OrganPart? = ORGAN_PARTS.firstOrNull { it.key == key }

/** Built-in descriptions, used until organ_reference exists or when it can't be read. */
internal val BUILT_IN_ORGAN_TEXT: Map<String, Pair<String, String>> = mapOf(
    "heart" to ("Heart" to "The heart pumps blood through the body, carrying oxygen and nutrients to every organ. " +
        "It sits in the chest between the lungs, slightly towards the left side."),
    "lungs" to ("Lungs" to "The two lungs fill most of the chest. They take in oxygen when your pet breathes in " +
        "and remove carbon dioxide when it breathes out."),
    "liver" to ("Liver" to "The liver is a large organ just behind the diaphragm. It filters the blood, processes " +
        "nutrients and medicines, stores energy and makes bile to help digest fat."),
    "stomach" to ("Stomach" to "The stomach holds food after eating and starts digesting it with acid and enzymes " +
        "before passing it on to the intestines."),
    "kidneys" to ("Kidneys" to "The two kidneys sit near the spine, under the lower back. They filter waste from the " +
        "blood, balance water and salts, and produce urine."),
    "intestines" to ("Intestines" to "The small and large intestines fill much of the belly. They absorb nutrients " +
        "and water from food and carry waste out of the body."),
    "bladder" to ("Urinary bladder" to "The bladder sits at the back of the belly. It stores urine from the kidneys " +
        "until your pet urinates.")
)

/** An organ placed in the model file's own coordinates (axis-aligned ellipsoid). */
internal class PlacedOrgan(val part: OrganPart, val center: FloatArray, val radii: FloatArray)

/**
 * Places [ORGAN_PARTS] inside the body. Assumptions (glTF/Tripo conventions):
 *  - Y is up; the longest horizontal axis (X or Z) runs head → tail.
 *  - The head is the end whose part above the back line is WIDER: a head with
 *    ears is wide, a raised tail is thin (so a curled-up cat tail is not taken
 *    for the head). If neither end rises above the back, the higher end wins.
 *  - The torso is the middle of the body: from 20 % to 82 % of the length,
 *    measured from the head. Its belly/back height and width are measured from
 *    the vertices in the middle slice (40–60 %), where there are no legs.
 */
internal fun placeOrgans(positions: ByteBuffer, vertexCount: Int, min: FloatArray, max: FloatArray): List<PlacedOrgan> {
    val long = if (max[0] - min[0] >= max[2] - min[2]) 0 else 2
    val lateral = 2 - long
    val length = (max[long] - min[long]).coerceAtLeast(1e-6f)
    val fullHeight = (max[1] - min[1]).coerceAtLeast(1e-6f)
    val vertices = positions.duplicate().order(ByteOrder.LITTLE_ENDIAN).apply { position(0) }.asFloatBuffer()

    var bellyY = Float.MAX_VALUE
    var backY = -Float.MAX_VALUE
    var sideLow = Float.MAX_VALUE
    var sideHigh = -Float.MAX_VALUE
    var midCount = 0
    for (i in 0 until vertexCount) {
        val y = vertices.get(i * 3 + 1)
        val t = (vertices.get(i * 3 + long) - min[long]) / length
        val s = vertices.get(i * 3 + lateral)
        if (t in 0.4f..0.6f) {
            midCount++
            if (y < bellyY) bellyY = y
            if (y > backY) backY = y
            if (s < sideLow) sideLow = s
            if (s > sideHigh) sideHigh = s
        }
    }
    if (midCount < 8 || backY - bellyY < 0.15f * fullHeight || sideHigh - sideLow <= 0f) {
        // Fallback proportions when the middle slice can't be measured.
        bellyY = min[1] + 0.35f * fullHeight
        backY = min[1] + 0.80f * fullHeight
        val sideCenter = (min[lateral] + max[lateral]) / 2
        val sideHalf = (max[lateral] - min[lateral]) * 0.35f
        sideLow = sideCenter - sideHalf
        sideHigh = sideCenter + sideHalf
    }
    // Second pass: the two ends, above the back line.
    val endLow = floatArrayOf(Float.MAX_VALUE, Float.MAX_VALUE)
    val endHigh = floatArrayOf(-Float.MAX_VALUE, -Float.MAX_VALUE)
    val endTop = floatArrayOf(-Float.MAX_VALUE, -Float.MAX_VALUE)
    for (i in 0 until vertexCount) {
        val t = (vertices.get(i * 3 + long) - min[long]) / length
        val end = when {
            t < 0.25f -> 0
            t > 0.75f -> 1
            else -> continue
        }
        val y = vertices.get(i * 3 + 1)
        if (y > endTop[end]) endTop[end] = y
        if (y > backY) {
            val s = vertices.get(i * 3 + lateral)
            if (s < endLow[end]) endLow[end] = s
            if (s > endHigh[end]) endHigh[end] = s
        }
    }
    val widthNearMin = (endHigh[0] - endLow[0]).coerceAtLeast(0f)
    val widthNearMax = (endHigh[1] - endLow[1]).coerceAtLeast(0f)
    val headAtMax = if (widthNearMin > 0f || widthNearMax > 0f) widthNearMax > widthNearMin
    else endTop[1] > endTop[0]
    val forward = if (headAtMax) 1f else -1f
    // The animal's left = up × forward: +X forward → left is -Z; +Z forward → left is +X.
    val leftSign = if (long == 0) -forward else forward
    val torsoStart = 0.20f
    val torsoEnd = 0.82f
    val torsoLength = (torsoEnd - torsoStart) * length
    val torsoHeight = backY - bellyY
    val sideCenter = (sideLow + sideHigh) / 2
    val halfWidth = (sideHigh - sideLow) / 2

    return ORGAN_PARTS.map { part ->
        val fromHead = (torsoStart + part.along * (torsoEnd - torsoStart)) * length
        val center = FloatArray(3)
        val radii = FloatArray(3)
        center[long] = if (headAtMax) max[long] - fromHead else min[long] + fromHead
        center[1] = bellyY + part.height * torsoHeight
        center[lateral] = sideCenter + part.side * halfWidth * leftSign
        radii[long] = part.radiusAlong * torsoLength
        radii[1] = part.radiusHeight * torsoHeight
        radii[lateral] = part.radiusSide * halfWidth
        PlacedOrgan(part, center, radii)
    }
}

/** The organ nearest the camera under a tap (ray vs. ellipsoids), or null. */
internal fun pickOrgan(mvp: FloatArray, ndcX: Float, ndcY: Float, organs: List<PlacedOrgan>): String? {
    val inverse = FloatArray(16)
    if (!Matrix.invertM(inverse, 0, mvp, 0)) return null
    val near = unproject(inverse, ndcX, ndcY, -1f) ?: return null
    val far = unproject(inverse, ndcX, ndcY, 1f) ?: return null
    var best = Float.MAX_VALUE
    var bestKey: String? = null
    organs.forEach { organ ->
        // In the organ's unit-sphere space the ray parameter t is unchanged.
        val o = FloatArray(3) { (near[it] - organ.center[it]) / organ.radii[it] }
        val d = FloatArray(3) { (far[it] - near[it]) / organ.radii[it] }
        val a = d[0] * d[0] + d[1] * d[1] + d[2] * d[2]
        val b = 2f * (o[0] * d[0] + o[1] * d[1] + o[2] * d[2])
        val c = o[0] * o[0] + o[1] * o[1] + o[2] * o[2] - 1f
        val disc = b * b - 4f * a * c
        if (a <= 0f || disc < 0f) return@forEach
        val root = sqrt(disc)
        val t = listOf((-b - root) / (2f * a), (-b + root) / (2f * a)).filter { it >= 0f }.minOrNull()
            ?: return@forEach
        if (t < best) {
            best = t
            bestKey = organ.part.key
        }
    }
    return bestKey
}

// ─── 2. Drawing ──────────────────────────────────────────────────────────────

/** Transparency of the body while organs are shown. */
internal const val BODY_ALPHA_WITH_ORGANS = 0.3f

/** Colour affected organs pulse towards (#FF1744). */
private val HIGHLIGHT_RGB = floatArrayOf(1f, 0.09f, 0.27f)

/**
 * Draws the organs as shaded ellipsoids. Create and call [init] on the GL thread
 * (onSurfaceCreated); call [draw] BEFORE the transparent body, with depth writes on.
 */
internal class OrganMeshes {
    private val sphere = buildSphere(rings = 16, segments = 24)
    private var program = 0
    private val organModel = FloatArray(16)
    private val organMvp = FloatArray(16)

    fun init() {
        program = try {
            linkProgram(
                """
                attribute vec3 aPosition;
                uniform mat4 uMvp;
                uniform mat4 uModel;
                uniform vec3 uRadii;
                varying mediump vec3 normal;
                void main() {
                    // Unit-sphere normal mapped onto the ellipsoid, then turned like the body.
                    normal = (uModel * vec4(aPosition / uRadii, 0.0)).xyz;
                    gl_Position = uMvp * vec4(aPosition, 1.0);
                }
                """.trimIndent(),
                """
                precision mediump float;
                uniform vec3 uColor;
                uniform vec3 uHighlightColor;
                uniform float uHighlight;
                uniform float uSelected;
                varying mediump vec3 normal;
                void main() {
                    vec3 n = normalize(normal);
                    float key = max(dot(n, normalize(vec3(0.4, 0.8, 1.0))), 0.0);
                    float fill = max(dot(n, normalize(vec3(-0.7, 0.3, -0.6))), 0.0);
                    vec3 base = mix(uColor, uHighlightColor, uHighlight);
                    vec3 color = base * (0.42 + 0.5 * key + 0.2 * fill) + uHighlightColor * 0.25 * uHighlight;
                    float rim = pow(1.0 - abs(n.z), 2.0);
                    color += uSelected * (0.18 + 0.7 * rim) * vec3(1.0);
                    gl_FragColor = vec4(min(color, vec3(1.0)), 1.0);
                }
                """.trimIndent()
            )
        } catch (_: Exception) {
            0 // Organs are optional; the body model still renders.
        }
    }

    val ready: Boolean get() = program != 0

    /**
     * [viewProjection] is projection × view; [model] is the body's model matrix.
     * Affected organs ([highlighted] keys) pulse red; [selected] glows white at the rim.
     */
    fun draw(
        viewProjection: FloatArray,
        model: FloatArray,
        organs: List<PlacedOrgan>,
        highlighted: Set<String>,
        selected: String?,
        timeMs: Long
    ) {
        if (program == 0 || organs.isEmpty()) return
        GL.glUseProgram(program)
        val position = GL.glGetAttribLocation(program, "aPosition")
        val mvpLocation = GL.glGetUniformLocation(program, "uMvp")
        val modelLocation = GL.glGetUniformLocation(program, "uModel")
        val radiiLocation = GL.glGetUniformLocation(program, "uRadii")
        val colorLocation = GL.glGetUniformLocation(program, "uColor")
        val highlightLocation = GL.glGetUniformLocation(program, "uHighlight")
        val selectedLocation = GL.glGetUniformLocation(program, "uSelected")
        GL.glUniform3f(GL.glGetUniformLocation(program, "uHighlightColor"),
            HIGHLIGHT_RGB[0], HIGHLIGHT_RGB[1], HIGHLIGHT_RGB[2])
        GL.glUniformMatrix4fv(modelLocation, 1, false, model, 0)
        GL.glEnableVertexAttribArray(position)
        GL.glVertexAttribPointer(position, 3, GL.GL_FLOAT, false, 0, sphere.positions)
        // 0.45 … 0.85 over 1.4 s.
        val pulse = 0.65f + 0.2f * sin(timeMs % 1400L / 1400f * 2f * Math.PI.toFloat())
        organs.forEach { organ ->
            System.arraycopy(model, 0, organModel, 0, 16)
            Matrix.translateM(organModel, 0, organ.center[0], organ.center[1], organ.center[2])
            Matrix.scaleM(organModel, 0, organ.radii[0], organ.radii[1], organ.radii[2])
            Matrix.multiplyMM(organMvp, 0, viewProjection, 0, organModel, 0)
            GL.glUniformMatrix4fv(mvpLocation, 1, false, organMvp, 0)
            GL.glUniform3f(radiiLocation, organ.radii[0], organ.radii[1], organ.radii[2])
            val color = organ.part.color
            GL.glUniform3f(colorLocation, AndroidColor.red(color) / 255f, AndroidColor.green(color) / 255f,
                AndroidColor.blue(color) / 255f)
            GL.glUniform1f(highlightLocation, if (organ.part.key in highlighted) pulse else 0f)
            GL.glUniform1f(selectedLocation, if (organ.part.key == selected) 1f else 0f)
            GL.glDrawElements(GL.GL_TRIANGLES, sphere.indexCount, GL.GL_UNSIGNED_SHORT, sphere.indices)
        }
        GL.glDisableVertexAttribArray(position)
    }
}

// ─── 3. UI ───────────────────────────────────────────────────────────────────

/** Colour dot matching an organ on the model; red ring when it is marked affected. */
@Composable
internal fun OrganDot(part: OrganPart, affected: Boolean, size: Int = 20) {
    Box(
        Modifier
            .size(size.dp)
            .background(Color(part.color), CircleShape)
            .border(if (affected) 3.dp else 1.dp,
                if (affected) Color(0xFFFF1744) else MaterialTheme.colorScheme.outline, CircleShape)
    )
}

/**
 * The panel that slides up when an organ is tapped: the shared description
 * (editable by any vet), then this case's highlight and note (editable only by
 * the vet who claimed the case). Everyone else sees both read-only.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun OrganInfoSheet(
    part: OrganPart,
    referenceName: String,
    description: String,
    finding: CaseOrganFinding?,
    canEditFinding: Boolean,
    canEditDescription: Boolean,
    setupMessage: String,
    readOnlyNote: String?,
    busy: Boolean,
    error: String,
    onSaveFinding: (highlighted: Boolean, notes: String) -> Unit,
    onSaveDescription: (String) -> Unit,
    onDismiss: () -> Unit
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = false)
    var highlighted by remember(part.key, finding) { mutableStateOf(finding?.highlighted == true) }
    var notes by remember(part.key, finding) { mutableStateOf(finding?.notes.orEmpty()) }
    var editingDescription by remember(part.key) { mutableStateOf(false) }
    var draftDescription by remember(part.key, description) { mutableStateOf(description) }
    val findingChanged = highlighted != (finding?.highlighted == true) || notes.trim() != finding?.notes.orEmpty()

    ModalBottomSheet(onDismissRequest = { if (!busy) onDismiss() }, sheetState = sheetState) {
        Column(
            Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(start = 20.dp, end = 20.dp, bottom = 28.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                OrganDot(part, finding?.highlighted == true, size = 24)
                Spacer(Modifier.width(12.dp))
                Text(part.name, style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f))
                if (finding?.highlighted == true) {
                    Surface(color = MaterialTheme.colorScheme.errorContainer, shape = MaterialTheme.shapes.small) {
                        Text("Affected", color = MaterialTheme.colorScheme.onErrorContainer,
                            style = MaterialTheme.typography.labelLarge,
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp))
                    }
                }
            }
            if (busy) SubmissionProgress("Saving…")
            if (error.isNotEmpty()) Text(error, color = MaterialTheme.colorScheme.error,
                style = MaterialTheme.typography.bodySmall)

            // ── About this organ (shared by every case) ──
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("About the ${referenceName.lowercase()}", style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.primary, modifier = Modifier.weight(1f))
                if (canEditDescription && !editingDescription) {
                    TextButton(enabled = !busy, onClick = { draftDescription = description; editingDescription = true }) {
                        Icon(Icons.Outlined.Edit, contentDescription = null)
                        Spacer(Modifier.width(4.dp))
                        Text("Edit")
                    }
                }
            }
            if (editingDescription) {
                OutlinedTextField(
                    value = draftDescription,
                    onValueChange = { draftDescription = it.take(ORGAN_DESCRIPTION_LIMIT) },
                    label = { Text("General description") },
                    supportingText = { Text("Shared by every case. Any veterinarian can edit it.") },
                    minLines = 3,
                    enabled = !busy,
                    modifier = Modifier.fillMaxWidth()
                )
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                    TextButton(enabled = !busy, onClick = { editingDescription = false }) { Text("Cancel") }
                    Spacer(Modifier.width(8.dp))
                    Button(
                        enabled = !busy && draftDescription.isNotBlank() && draftDescription.trim() != description,
                        onClick = { onSaveDescription(draftDescription.trim()); editingDescription = false }
                    ) { Text("Save description") }
                }
            } else {
                Text(description, style = MaterialTheme.typography.bodyMedium)
            }

            HorizontalDivider()

            // ── This case ──
            Text("In this case", style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary)
            if (setupMessage.isNotEmpty()) {
                Text(setupMessage, style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
            } else if (canEditFinding) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("Mark as affected", style = MaterialTheme.typography.bodyLarge)
                        Text("Shown in red to everyone who can see this case.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    Switch(checked = highlighted, enabled = !busy, onCheckedChange = { highlighted = it })
                }
                OutlinedTextField(
                    value = notes,
                    onValueChange = { notes = it.take(ORGAN_NOTE_LIMIT) },
                    label = { Text("Case note (optional)") },
                    placeholder = { Text("What you found and what the owner should know") },
                    minLines = 2,
                    enabled = !busy,
                    modifier = Modifier.fillMaxWidth()
                )
                Button(
                    enabled = !busy && findingChanged,
                    onClick = { onSaveFinding(highlighted, notes.trim()) },
                    modifier = Modifier.fillMaxWidth()
                ) { Text("Save for this case") }
            } else {
                Text(
                    if (finding?.highlighted == true) "The vet marked this organ as affected."
                    else "Not marked as affected.",
                    style = MaterialTheme.typography.bodyMedium
                )
                Text(
                    finding?.notes?.takeIf { it.isNotBlank() } ?: "No case note.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = if (finding?.notes.isNullOrBlank()) MaterialTheme.colorScheme.onSurfaceVariant
                    else MaterialTheme.colorScheme.onSurface
                )
                readOnlyNote?.let {
                    Text(it, style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            Text(
                "Simplified illustration: organ shapes and positions are approximate. It is not a diagnosis.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}
