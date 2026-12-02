package com.jcm.vetterment.features.staff.cases

import android.graphics.BitmapFactory
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.dp
import com.jcm.vetterment.features.components.SubmissionProgress
import com.jcm.vetterment.features.staff.patients.PatientModelViewer
import com.jcm.vetterment.supabase.CaseVisualizationData
import com.jcm.vetterment.supabase.ModelStorageException
import com.jcm.vetterment.supabase.PetBodyModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
internal fun PatientModelPreview(petId: String) {
    var model by remember(petId) { mutableStateOf<PetBodyModel?>(null) }
    LaunchedEffect(petId) {
        try {
            model = CaseVisualizationData.reusableModels(petId).firstOrNull()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            // A profile remains usable when there is no accessible preview.
        }
    }
    model?.let {
        OutlinedCard(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Saved 3D body model", style = MaterialTheme.typography.titleSmall)
                SavedModelPreview(it)
            }
        }
    }
}

@Composable
internal fun SavedModelPreview(model: PetBodyModel, thumbnailRevision: Int = 0) {
    var image by remember(model.id, thumbnailRevision) { mutableStateOf<ImageBitmap?>(null) }
    var glb by remember(model.id) { mutableStateOf<ByteArray?>(null) }
    var opening by remember(model.id) { mutableStateOf(false) }
    var error by remember(model.id) { mutableStateOf("") }
    val scope = rememberCoroutineScope()
    LaunchedEffect(model.id, thumbnailRevision) {
        try {
            image = CaseVisualizationData.thumbnail(model)?.let { bytes ->
                withContext(Dispatchers.Default) { decodeModelThumbnail(bytes)?.asImageBitmap() }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            // GLB viewing is independent of the optional PNG preview.
        }
    }
    image?.let {
        Image(
            bitmap = it,
            contentDescription = "Preview of the saved 3D body model",
            modifier = Modifier.fillMaxWidth().height(168.dp),
            contentScale = ContentScale.Fit
        )
    }
    if (error.isNotBlank()) Text(error, color = MaterialTheme.colorScheme.error)
    OutlinedButton(enabled = !opening, onClick = {
        if (opening) return@OutlinedButton
        opening = true
        error = ""
        scope.launch {
            try {
                glb = CaseVisualizationData.download(model.object_path)
            } catch (e: CancellationException) {
                throw e
            } catch (e: ModelStorageException) {
                error = "Unable to download the saved model (HTTP ${e.status})."
            } catch (_: Exception) {
                error = "Unable to download the saved 3D model."
            } finally {
                opening = false
            }
        }
    }) {
        if (opening) SubmissionProgress("Downloading model...") else Text("View 3D Model")
    }
    glb?.let { PatientModelViewer(it, onDismiss = { glb = null }) }
}

internal fun decodeModelThumbnail(bytes: ByteArray): android.graphics.Bitmap? {
    val dimensions = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeByteArray(bytes, 0, bytes.size, dimensions)
    if (dimensions.outMimeType != "image/png" ||
        dimensions.outWidth !in 1..1024 || dimensions.outHeight !in 1..1024
    ) return null
    return BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
}
