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
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ViewInAr
import androidx.lifecycle.compose.LifecycleResumeEffect
import com.jcm.vetterment.features.staff.patients.PatientModelViewer
import com.jcm.vetterment.supabase.CaseVisualizationData
import com.jcm.vetterment.supabase.LinkedBodyModel
import com.jcm.vetterment.supabase.ModelFileCache
import com.jcm.vetterment.supabase.PetBodyModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@Composable
internal fun PatientModelPreview(petId: String) {
    // The newest model that is on one of the pet's cases (never an unapplied
    // generated version), so vets, staff and the owner all see the same model.
    var linked by remember(petId) { mutableStateOf<LinkedBodyModel?>(null) }
    var refresh by remember(petId) { mutableIntStateOf(0) }
    LifecycleResumeEffect(petId) {
        refresh++
        onPauseOrDispose { }
    }
    LaunchedEffect(petId, refresh) {
        try {
            linked = CaseVisualizationData.linkedModel(petId)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            // A profile remains usable when there is no accessible preview.
        }
    }
    linked?.let {
        OutlinedCard(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("3D Patient Model", style = MaterialTheme.typography.titleMedium)
                Text(
                    "Model from the latest case that has one, created ${modelDate(it.model)}.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                SavedModelPreview(it.model, caseId = it.caseId)
            }
        }
    }
}

/**
 * Thumbnail plus "View in 3D". With [caseId], the viewer shows that case's pins;
 * [canEditPins] is true only for the vet who claimed the case.
 */
@Composable
internal fun SavedModelPreview(
    model: PetBodyModel,
    thumbnailRevision: Int = 0,
    buttonLabel: String = "View in 3D",
    caseId: String? = null,
    canEditPins: Boolean = false,
    onViewerClosed: () -> Unit = {}
) {
    SavedModelThumbnail(model, thumbnailRevision)
    var open by remember(model.id) { mutableStateOf(false) }
    Button(onClick = { open = true }, modifier = Modifier.fillMaxWidth()) {
        Icon(Icons.Outlined.ViewInAr, contentDescription = null)
        Spacer(Modifier.width(8.dp))
        Text(buttonLabel)
    }
    if (open) PatientModelViewer(model, caseId = caseId, canEditPins = canEditPins,
        onDismiss = { open = false; onViewerClosed() })
}

@Composable
internal fun SavedModelThumbnail(model: PetBodyModel, thumbnailRevision: Int = 0, height: Int = 168) {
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
            modifier = Modifier.fillMaxWidth().height(height.dp),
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
