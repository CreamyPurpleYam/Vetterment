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
import androidx.compose.ui.platform.LocalContext
import com.jcm.vetterment.features.staff.patients.PatientModelViewer
import com.jcm.vetterment.supabase.CaseVisualizationData
import com.jcm.vetterment.supabase.ModelFileCache
import com.jcm.vetterment.supabase.PetBodyModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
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
internal fun SavedModelPreview(model: PetBodyModel, thumbnailRevision: Int = 0, buttonLabel: String = "View 3D Model") {
    SavedModelThumbnail(model, thumbnailRevision)
    var open by remember(model.id) { mutableStateOf(false) }
    OutlinedButton(onClick = { open = true }) { Text(buttonLabel) }
    if (open) PatientModelViewer(model, onDismiss = { open = false })
}

@Composable
internal fun SavedModelThumbnail(model: PetBodyModel, thumbnailRevision: Int = 0) {
    val cacheDir = LocalContext.current.cacheDir
    var image by remember(model.id, thumbnailRevision) { mutableStateOf<ImageBitmap?>(null) }
    LaunchedEffect(model.id, thumbnailRevision) {
        try {
            image = ModelFileCache.load(cacheDir, model, thumbnail = true) { bytes ->
                withContext(Dispatchers.Default) { checkNotNull(decodeModelThumbnail(bytes)).asImageBitmap() }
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

}

internal fun decodeModelThumbnail(bytes: ByteArray): android.graphics.Bitmap? {
    val dimensions = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeByteArray(bytes, 0, bytes.size, dimensions)
    if (dimensions.outMimeType != "image/png" ||
        dimensions.outWidth !in 1..1024 || dimensions.outHeight !in 1..1024
    ) return null
    return BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
}
