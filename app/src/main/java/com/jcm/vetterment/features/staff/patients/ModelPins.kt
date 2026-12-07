package com.jcm.vetterment.features.staff.patients

import android.graphics.Color as AndroidColor
import android.opengl.GLES20 as GL
import android.opengl.Matrix
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.jcm.vetterment.features.components.SubmissionProgress
import com.jcm.vetterment.features.components.submissionDialogProperties
import com.jcm.vetterment.supabase.CaseModelPin
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.cos
import kotlin.math.sin

// Pins on the 3D patient model: a vet taps the model, names the spot and
// picks a colour. Everyone who can see the case model sees the pins and the
// list; only the vet who claimed the case can add, edit or delete them.
//
// This file holds the parts that do not depend on the viewer screen:
//   1. Logic   – ray-casting a tap onto the mesh, projecting pins to the screen.
//   2. Drawing – small coloured spheres drawn after the body mesh.
//   3. UI      – the pin list and the add/edit/delete dialogs.

/** Colours offered for pins. The first one is the default. */
internal val PIN_COLORS = listOf(
    "#E53935" to "Red",
    "#FB8C00" to "Orange",
    "#FDD835" to "Yellow",
    "#43A047" to "Green",
    "#1E88E5" to "Blue",
    "#8E24AA" to "Purple"
)

internal const val PIN_LABEL_LIMIT = 60
internal const val PIN_NOTE_LIMIT = 500

// ─── 1. Logic ────────────────────────────────────────────────────────────────

/** A pin as the renderer needs it: model-file coordinates and an ARGB colour. */
internal data class PinPoint(val id: String, val x: Float, val y: Float, val z: Float, val color: Int)

/** What a tap on the 3D view hit. */
internal sealed interface PinTap {
    data class OnPin(val id: String) : PinTap
    class OnSurface(val point: FloatArray) : PinTap
    /** An organ inside the body (see ModelOrgans.kt); [key] is an OrganPart key. */
    data class OnOrgan(val key: String) : PinTap
    data object Miss : PinTap
}

internal fun CaseModelPin.toPoint() = PinPoint(id, x.toFloat(), y.toFloat(), z.toFloat(), pinColorArgb(color))

/**
 * Finds where a tap hits the mesh. [mvp] maps model-file coordinates to clip
 * space (projection × view × model). [ndcX]/[ndcY] are the tap in normalized
 * device coordinates (-1..1, y up). Returns the nearest hit in model-file
 * coordinates, or null when the tap misses the body.
 */
internal fun pickMeshPoint(
    mvp: FloatArray,
    ndcX: Float,
    ndcY: Float,
    positions: ByteBuffer,
    indices: ByteBuffer,
    indexCount: Int
): FloatArray? {
    val inverse = FloatArray(16)
    if (!Matrix.invertM(inverse, 0, mvp, 0)) return null
    val near = unproject(inverse, ndcX, ndcY, -1f) ?: return null
    val far = unproject(inverse, ndcX, ndcY, 1f) ?: return null
    val dir = FloatArray(3) { far[it] - near[it] }

    val vertices = positions.duplicate().order(ByteOrder.LITTLE_ENDIAN).apply { position(0) }.asFloatBuffer()
    val triangles = indices.duplicate().order(ByteOrder.LITTLE_ENDIAN).apply { position(0) }.asShortBuffer()
    var best = Float.MAX_VALUE
    val a = FloatArray(3)
    val b = FloatArray(3)
    val c = FloatArray(3)
    var i = 0
    while (i + 2 < indexCount) {
        readVertex(vertices, triangles.get(i).toInt() and 0xffff, a)
        readVertex(vertices, triangles.get(i + 1).toInt() and 0xffff, b)
        readVertex(vertices, triangles.get(i + 2).toInt() and 0xffff, c)
        val t = intersectTriangle(near, dir, a, b, c)
        if (t != null && t < best) best = t
        i += 3
    }
    if (best == Float.MAX_VALUE) return null
    return FloatArray(3) { near[it] + dir[it] * best }
}

/**
 * Screen position (pixels, y down) and clip depth of a model-file point, or
 * null when it is behind the camera.
 */
internal fun projectPin(mvp: FloatArray, x: Float, y: Float, z: Float, width: Int, height: Int): FloatArray? {
    val clip = FloatArray(4)
    Matrix.multiplyMV(clip, 0, mvp, 0, floatArrayOf(x, y, z, 1f), 0)
    if (clip[3] <= 0f) return null
    val ndcX = clip[0] / clip[3]
    val ndcY = clip[1] / clip[3]
    return floatArrayOf((ndcX + 1f) / 2f * width, (1f - ndcY) / 2f * height, clip[2] / clip[3])
}

/** The pin closest to a tap, within [radiusPx], preferring the one nearest the camera. */
internal fun pinAt(
    pins: List<PinPoint>,
    mvp: FloatArray,
    tapX: Float,
    tapY: Float,
    width: Int,
    height: Int,
    radiusPx: Float
): String? = pins.mapNotNull { pin ->
    val screen = projectPin(mvp, pin.x, pin.y, pin.z, width, height) ?: return@mapNotNull null
    val dx = screen[0] - tapX
    val dy = screen[1] - tapY
    if (dx * dx + dy * dy <= radiusPx * radiusPx) pin.id to screen[2] else null
}.minByOrNull { it.second }?.first

// ─── 2. Drawing ──────────────────────────────────────────────────────────────

/**
 * Draws pins as small shaded spheres. Create and call [init] on the GL thread
 * (onSurfaceCreated), then call [draw] after the body mesh each frame.
 */
internal class PinMarkers {
    private val sphere = buildSphere(rings = 8, segments = 14)
    private var program = 0
    private val pinModel = FloatArray(16)
    private val pinMvp = FloatArray(16)

    fun init() {
        program = try {
            linkProgram(
                """
                attribute vec3 aPosition;
                uniform mat4 uMvp;
                varying mediump vec3 normal;
                void main() {
                    normal = aPosition;
                    gl_Position = uMvp * vec4(aPosition, 1.0);
                }
                """.trimIndent(),
                """
                precision mediump float;
                uniform vec4 uColor;
                varying mediump vec3 normal;
                void main() {
                    float light = max(dot(normalize(normal), normalize(vec3(0.3, 0.6, 1.0))), 0.0);
                    gl_FragColor = vec4(uColor.rgb * (0.55 + 0.45 * light), 1.0);
                }
                """.trimIndent()
            )
        } catch (_: Exception) {
            0 // Pins are optional; the body model still renders.
        }
    }

    /**
     * [viewProjection] is projection × view; [model] is the body's model matrix.
     * [radius] is the pin size in model-file units; the selected pin is drawn larger.
     */
    fun draw(viewProjection: FloatArray, model: FloatArray, pins: List<PinPoint>, radius: Float, selectedId: String?) {
        if (program == 0 || pins.isEmpty()) return
        GL.glUseProgram(program)
        val position = GL.glGetAttribLocation(program, "aPosition")
        val mvpLocation = GL.glGetUniformLocation(program, "uMvp")
        val colorLocation = GL.glGetUniformLocation(program, "uColor")
        GL.glEnableVertexAttribArray(position)
        GL.glVertexAttribPointer(position, 3, GL.GL_FLOAT, false, 0, sphere.positions)
        pins.forEach { pin ->
            val size = if (pin.id == selectedId) radius * 1.7f else radius
            System.arraycopy(model, 0, pinModel, 0, 16)
            Matrix.translateM(pinModel, 0, pin.x, pin.y, pin.z)
            Matrix.scaleM(pinModel, 0, size, size, size)
            Matrix.multiplyMM(pinMvp, 0, viewProjection, 0, pinModel, 0)
            GL.glUniformMatrix4fv(mvpLocation, 1, false, pinMvp, 0)
            GL.glUniform4f(colorLocation,
                AndroidColor.red(pin.color) / 255f, AndroidColor.green(pin.color) / 255f,
                AndroidColor.blue(pin.color) / 255f, 1f)
            GL.glDrawElements(GL.GL_TRIANGLES, sphere.indexCount, GL.GL_UNSIGNED_SHORT, sphere.indices)
        }
        GL.glDisableVertexAttribArray(position)
    }
}

// ─── 3. UI ───────────────────────────────────────────────────────────────────

/** The list under the viewer: colour dot, label and note. Tapping a row highlights its pin. */
@Composable
internal fun PinList(
    pins: List<CaseModelPin>,
    selectedId: String?,
    canEdit: Boolean,
    onSelect: (CaseModelPin) -> Unit,
    onEdit: (CaseModelPin) -> Unit,
    onDelete: (CaseModelPin) -> Unit,
    modifier: Modifier = Modifier
) {
    Column(modifier.verticalScroll(rememberScrollState())) {
        if (pins.isEmpty()) {
            Text(
                if (canEdit) "No pins yet. Tap \"Add pin\", then tap the model where the finding is."
                else "The vet hasn't marked any spots on this model.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp)
            )
        }
        pins.forEachIndexed { index, pin ->
            val selected = pin.id == selectedId
            ListItem(
                modifier = Modifier
                    .clickable { onSelect(pin) }
                    .semantics { this.selected = selected; role = Role.Button },
                colors = ListItemDefaults.colors(
                    containerColor = if (selected) MaterialTheme.colorScheme.secondaryContainer
                    else MaterialTheme.colorScheme.surface
                ),
                leadingContent = { PinDot(pin.color, label = "${index + 1}") },
                headlineContent = { Text(pin.label) },
                supportingContent = if (pin.note != null) {
                    { Text(pin.note) }
                } else null,
                trailingContent = if (canEdit && selected) {
                    {
                        Row {
                            IconButton(onClick = { onEdit(pin) }) {
                                Icon(Icons.Outlined.Edit, contentDescription = "Edit pin ${pin.label}")
                            }
                            IconButton(onClick = { onDelete(pin) }) {
                                Icon(Icons.Outlined.Delete, contentDescription = "Delete pin ${pin.label}")
                            }
                        }
                    }
                } else null
            )
        }
    }
}

/** Colour dot with the pin's number, matching the sphere on the model. */
@Composable
internal fun PinDot(color: String, label: String? = null, size: Int = 28) {
    Box(
        Modifier
            .size(size.dp)
            .background(Color(pinColorArgb(color)), CircleShape)
            .border(1.dp, MaterialTheme.colorScheme.outline, CircleShape),
        contentAlignment = Alignment.Center
    ) {
        if (label != null) {
            Text(label, style = MaterialTheme.typography.labelMedium,
                color = if (pinNeedsDarkText(color)) Color.Black else Color.White)
        }
    }
}

/**
 * Add or edit a pin. Label is required; colour defaults to the first swatch;
 * note is optional. Saving closes the dialog: there is no separate apply step.
 */
@Composable
internal fun PinEditorDialog(
    existing: CaseModelPin?,
    busy: Boolean,
    error: String,
    onSave: (label: String, color: String, note: String) -> Unit,
    onDismiss: () -> Unit
) {
    var label by remember(existing?.id) { mutableStateOf(existing?.label.orEmpty()) }
    var color by remember(existing?.id) { mutableStateOf(existing?.color ?: PIN_COLORS.first().first) }
    var note by remember(existing?.id) { mutableStateOf(existing?.note.orEmpty()) }
    val labelValid = label.trim().isNotEmpty()
    AlertDialog(
        onDismissRequest = { if (!busy) onDismiss() },
        properties = submissionDialogProperties(busy),
        title = { Text(if (existing == null) "New pin" else "Edit pin") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                if (busy) SubmissionProgress("Saving pin…")
                if (error.isNotEmpty()) Text(error, color = MaterialTheme.colorScheme.error)
                OutlinedTextField(
                    value = label,
                    onValueChange = { label = it.take(PIN_LABEL_LIMIT) },
                    label = { Text("Label (required)") },
                    placeholder = { Text("e.g. Fractured left femur") },
                    singleLine = true,
                    enabled = !busy,
                    modifier = Modifier.fillMaxWidth()
                )
                Text("Colour", style = MaterialTheme.typography.labelLarge)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    PIN_COLORS.forEach { (hex, name) ->
                        val chosen = hex == color
                        Box(
                            Modifier
                                .size(36.dp)
                                .background(Color(pinColorArgb(hex)), CircleShape)
                                .border(if (chosen) 3.dp else 1.dp,
                                    if (chosen) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.outline,
                                    CircleShape)
                                .clickable(enabled = !busy) { color = hex }
                                .semantics {
                                    contentDescription = name
                                    selected = chosen
                                    role = Role.RadioButton
                                },
                            contentAlignment = Alignment.Center
                        ) {
                            if (chosen) Icon(Icons.Filled.Check, contentDescription = null,
                                tint = if (pinNeedsDarkText(hex)) Color.Black else Color.White)
                        }
                    }
                }
                OutlinedTextField(
                    value = note,
                    onValueChange = { note = it.take(PIN_NOTE_LIMIT) },
                    label = { Text("Note (optional)") },
                    placeholder = { Text("What the owner should know about this spot") },
                    minLines = 2,
                    enabled = !busy,
                    modifier = Modifier.fillMaxWidth()
                )
            }
        },
        confirmButton = {
            Button(enabled = !busy && labelValid, onClick = { onSave(label.trim(), color, note.trim()) }) {
                Text("Save pin")
            }
        },
        dismissButton = { TextButton(enabled = !busy, onClick = onDismiss) { Text("Cancel") } }
    )
}

/** Read-only details of a tapped pin, with Edit/Delete for the vet who claimed the case. */
@Composable
internal fun PinDetailsDialog(
    pin: CaseModelPin,
    canEdit: Boolean,
    onEdit: () -> Unit,
    onDelete: () -> Unit,
    onDismiss: () -> Unit
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        icon = { PinDot(pin.color) },
        title = { Text(pin.label) },
        text = {
            Text(pin.note ?: "No note added.", style = MaterialTheme.typography.bodyMedium)
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Close") } },
        dismissButton = if (canEdit) {
            {
                Row {
                    TextButton(onClick = onDelete) {
                        Icon(Icons.Outlined.Delete, contentDescription = null)
                        Spacer(Modifier.width(4.dp))
                        Text("Delete")
                    }
                    TextButton(onClick = onEdit) {
                        Icon(Icons.Outlined.Edit, contentDescription = null)
                        Spacer(Modifier.width(4.dp))
                        Text("Edit")
                    }
                }
            }
        } else null
    )
}

/** The one confirmation before a pin is deleted. */
@Composable
internal fun DeletePinDialog(
    pin: CaseModelPin,
    busy: Boolean,
    error: String,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit
) {
    AlertDialog(
        onDismissRequest = { if (!busy) onDismiss() },
        properties = submissionDialogProperties(busy),
        title = { Text("Delete this pin?") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (busy) SubmissionProgress("Deleting pin…")
                if (error.isNotEmpty()) Text(error, color = MaterialTheme.colorScheme.error)
                Text("\"${pin.label}\" will be removed for everyone who can see this case.")
            }
        },
        confirmButton = {
            TextButton(enabled = !busy, onClick = onConfirm) {
                Text("Delete", color = MaterialTheme.colorScheme.error)
            }
        },
        dismissButton = { TextButton(enabled = !busy, onClick = onDismiss) { Text("Cancel") } }
    )
}

// ─── Functions ───────────────────────────────────────────────────────────────

internal fun pinColorArgb(hex: String): Int =
    runCatching { AndroidColor.parseColor(hex) }.getOrDefault(AndroidColor.parseColor(PIN_COLORS.first().first))

private fun pinNeedsDarkText(hex: String): Boolean {
    val argb = pinColorArgb(hex)
    val luminance = 0.299 * AndroidColor.red(argb) + 0.587 * AndroidColor.green(argb) + 0.114 * AndroidColor.blue(argb)
    return luminance > 160
}

internal fun unproject(inverse: FloatArray, x: Float, y: Float, z: Float): FloatArray? {
    val out = FloatArray(4)
    Matrix.multiplyMV(out, 0, inverse, 0, floatArrayOf(x, y, z, 1f), 0)
    if (out[3] == 0f) return null
    return floatArrayOf(out[0] / out[3], out[1] / out[3], out[2] / out[3])
}

private fun readVertex(vertices: java.nio.FloatBuffer, index: Int, out: FloatArray) {
    out[0] = vertices.get(index * 3)
    out[1] = vertices.get(index * 3 + 1)
    out[2] = vertices.get(index * 3 + 2)
}

/** Möller–Trumbore ray/triangle test; returns the ray parameter t (> 0) or null. */
private fun intersectTriangle(origin: FloatArray, dir: FloatArray, a: FloatArray, b: FloatArray, c: FloatArray): Float? {
    val e1x = b[0] - a[0]; val e1y = b[1] - a[1]; val e1z = b[2] - a[2]
    val e2x = c[0] - a[0]; val e2y = c[1] - a[1]; val e2z = c[2] - a[2]
    val px = dir[1] * e2z - dir[2] * e2y
    val py = dir[2] * e2x - dir[0] * e2z
    val pz = dir[0] * e2y - dir[1] * e2x
    val det = e1x * px + e1y * py + e1z * pz
    if (kotlin.math.abs(det) < 1e-12f) return null
    val inv = 1f / det
    val tx = origin[0] - a[0]; val ty = origin[1] - a[1]; val tz = origin[2] - a[2]
    val u = (tx * px + ty * py + tz * pz) * inv
    if (u < 0f || u > 1f) return null
    val qx = ty * e1z - tz * e1y
    val qy = tz * e1x - tx * e1z
    val qz = tx * e1y - ty * e1x
    val v = (dir[0] * qx + dir[1] * qy + dir[2] * qz) * inv
    if (v < 0f || u + v > 1f) return null
    val t = (e2x * qx + e2y * qy + e2z * qz) * inv
    return if (t > 1e-6f) t else null
}

internal class SphereMesh(val positions: ByteBuffer, val indices: ByteBuffer, val indexCount: Int)

/** Unit sphere; positions double as normals. */
internal fun buildSphere(rings: Int, segments: Int): SphereMesh {
    val vertices = ArrayList<Float>()
    for (ring in 0..rings) {
        val phi = Math.PI * ring / rings
        for (segment in 0..segments) {
            val theta = 2 * Math.PI * segment / segments
            vertices += (sin(phi) * cos(theta)).toFloat()
            vertices += cos(phi).toFloat()
            vertices += (sin(phi) * sin(theta)).toFloat()
        }
    }
    val indices = ArrayList<Short>()
    for (ring in 0 until rings) {
        for (segment in 0 until segments) {
            val first = ring * (segments + 1) + segment
            val second = first + segments + 1
            indices += first.toShort(); indices += second.toShort(); indices += (first + 1).toShort()
            indices += second.toShort(); indices += (second + 1).toShort(); indices += (first + 1).toShort()
        }
    }
    val positionBuffer = ByteBuffer.allocateDirect(vertices.size * 4).order(ByteOrder.nativeOrder())
    vertices.forEach(positionBuffer::putFloat)
    positionBuffer.position(0)
    val indexBuffer = ByteBuffer.allocateDirect(indices.size * 2).order(ByteOrder.nativeOrder())
    indices.forEach(indexBuffer::putShort)
    indexBuffer.position(0)
    return SphereMesh(positionBuffer, indexBuffer, indices.size)
}

internal fun linkProgram(vertexSource: String, fragmentSource: String): Int {
    fun compile(type: Int, source: String): Int {
        val shader = GL.glCreateShader(type)
        GL.glShaderSource(shader, source)
        GL.glCompileShader(shader)
        val compiled = IntArray(1)
        GL.glGetShaderiv(shader, GL.GL_COMPILE_STATUS, compiled, 0)
        check(compiled[0] == GL.GL_TRUE)
        return shader
    }
    val vertex = compile(GL.GL_VERTEX_SHADER, vertexSource)
    val fragment = compile(GL.GL_FRAGMENT_SHADER, fragmentSource)
    val program = GL.glCreateProgram()
    GL.glAttachShader(program, vertex)
    GL.glAttachShader(program, fragment)
    GL.glLinkProgram(program)
    GL.glDeleteShader(vertex)
    GL.glDeleteShader(fragment)
    val linked = IntArray(1)
    GL.glGetProgramiv(program, GL.GL_LINK_STATUS, linked, 0)
    check(linked[0] == GL.GL_TRUE)
    return program
}
