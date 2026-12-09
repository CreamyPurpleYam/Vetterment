package com.jcm.vetterment.supabase

import com.jcm.vetterment.features.data_models.Case
import com.jcm.vetterment.features.data_models.Profile
import com.jcm.vetterment.features.data_models.Roles
import com.jcm.vetterment.features.staff.cases.CaseStages
import io.github.jan.supabase.auth.auth
import io.github.jan.supabase.postgrest.from
import io.github.jan.supabase.postgrest.postgrest
import io.github.jan.supabase.postgrest.query.Order
import io.github.jan.supabase.postgrest.rpc
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest

internal const val MODEL_BYTE_LIMIT = 20 * 1024 * 1024
internal const val THUMBNAIL_BYTE_LIMIT = 1024 * 1024

@Serializable
internal data class PetBodyModel(
    val id: String,
    val pet_id: String,
    val object_path: String,
    val created_at: String
)

@Serializable
private data class CaseModelLink(val body_model_id: String)

@Serializable
private data class CaseModelLinkRow(val case_id: String, val body_model_id: String)

/** A model that is linked to a case, with the case it is shown on. */
internal data class LinkedBodyModel(val model: PetBodyModel, val caseId: String)

/** A vet's marker on a case's 3D model. x/y/z are in the model file's own coordinates. */
@Serializable
internal data class CaseModelPin(
    val id: String,
    val case_id: String,
    val body_model_id: String,
    val x: Double,
    val y: Double,
    val z: Double,
    val label: String,
    val color: String,
    val note: String? = null,
    val created_by: String,
    val created_at: String,
    val updated_at: String
)

internal object CaseVisualizationData {
    /** Only Confinement and Surgery cases have a 3D model section. */
    fun showsVisualization(case: Case): Boolean =
        case.case_type.uppercase() in setOf("CONFINEMENT", "SURGERY")

    /**
     * Mirrors the server rule (assert_case_visualization_editor): only the vet who
     * claimed this Confinement or Surgery case, with an active account, may change
     * its model and pins. Head vets have no separate override.
     */
    fun canEdit(case: Case, profile: Profile?): Boolean =
        profile != null &&
            profile.role in Roles.VET_LEVEL_ROLES &&
            profile.deactivated_at == null &&
            showsVisualization(case) &&
            case.assigned_vet_id == profile.id

    /**
     * The newest model of this pet that is linked to a case, for pet profiles.
     * Unapplied generated versions are skipped, so every role sees the same model.
     */
    suspend fun linkedModel(petId: String): LinkedBodyModel? {
        val models = reusableModels(petId)
        if (models.isEmpty()) return null
        val links = SupabaseClient.client.from("case_visualizations").select {
            filter { isIn("body_model_id", models.map { it.id }) }
        }.decodeList<CaseModelLinkRow>()
        return models.firstNotNullOfOrNull { model ->
            links.firstOrNull { it.body_model_id == model.id }?.let { LinkedBodyModel(model, it.case_id) }
        }
    }

    suspend fun pins(caseId: String, modelId: String): List<CaseModelPin> =
        SupabaseClient.client.from("case_model_pins").select {
            filter {
                eq("case_id", caseId)
                eq("body_model_id", modelId)
            }
            order("created_at", Order.ASCENDING)
        }.decodeList<CaseModelPin>()

    /** Adds a pin ([pinId] null) or edits one. Returns the pin id. */
    suspend fun savePin(
        caseId: String,
        x: Float,
        y: Float,
        z: Float,
        label: String,
        color: String,
        note: String?,
        pinId: String? = null
    ): String = SupabaseClient.client.postgrest.rpc(
        "save_case_model_pin",
        buildJsonObject {
            put("p_case_id", caseId)
            put("p_x", x.toDouble())
            put("p_y", y.toDouble())
            put("p_z", z.toDouble())
            put("p_label", label.trim())
            put("p_color", color)
            put("p_note", note?.trim()?.takeIf { it.isNotEmpty() })
            put("p_pin_id", pinId)
        }
    ).decodeAs<String>()

    suspend fun deletePin(pinId: String) {
        val deleted = SupabaseClient.client.postgrest.rpc(
            "delete_case_model_pin",
            mapOf("p_pin_id" to pinId)
        ).decodeAs<Boolean>()
        check(deleted)
    }

    suspend fun savedModel(caseId: String): PetBodyModel? {
        val modelId = SupabaseClient.client.from("case_visualizations").select {
            filter { eq("case_id", caseId) }
        }.decodeList<CaseModelLink>().singleOrNull()?.body_model_id ?: return null
        return SupabaseClient.client.from("pet_body_models").select {
            filter { eq("id", modelId) }
        }.decodeSingle<PetBodyModel>()
    }

    suspend fun reusableModels(petId: String): List<PetBodyModel> =
        SupabaseClient.client.from("pet_body_models").select {
            filter { eq("pet_id", petId) }
            order("created_at", Order.DESCENDING)
        }.decodeList<PetBodyModel>()

    suspend fun model(id: String): PetBodyModel =
        SupabaseClient.client.from("pet_body_models").select {
            filter { eq("id", id) }
        }.decodeSingle<PetBodyModel>()

    suspend fun attach(caseId: String, model: PetBodyModel) {
        val savedId = SupabaseClient.client.postgrest.rpc(
            "save_case_visualization",
            mapOf("p_case_id" to caseId, "p_model_id" to model.id)
        ).decodeAs<String>()
        check(savedId == model.id)
    }

    suspend fun saveNew(caseId: String, petId: String, bytes: ByteArray): PetBodyModel {
        val hash = withContext(Dispatchers.Default) { digest(bytes) }
        val path = "$petId/$hash.glb"
        var uploadProblem: IOException? = null
        try {
            request(path, upload = bytes)
        } catch (e: IOException) {
            // A retry can encounter the same immutable object, including after a lost response.
            uploadProblem = e
        }
        val stored = try {
            download(path)
        } catch (e: IOException) {
            throw uploadProblem ?: e
        }
        check(withContext(Dispatchers.Default) { digest(stored) } == hash) {
            "The saved file could not be verified."
        }
        val id = SupabaseClient.client.postgrest.rpc(
            "save_case_visualization",
            mapOf("p_case_id" to caseId, "p_object_path" to path)
        ).decodeAs<String>()
        return checkNotNull(savedModel(caseId)).also { check(it.id == id && it.object_path == path) }
    }

    fun currentUserId(): String = checkNotNull(SupabaseClient.client.auth.currentUserOrNull()?.id) {
        "Sign in again to access the model."
    }

    suspend fun authorize(path: String) {
        request(path, head = true)
    }

    fun matchesModel(path: String, bytes: ByteArray): Boolean =
        digest(bytes) == path.substringAfterLast('/').removeSuffix(".glb")

    suspend fun download(path: String): ByteArray = request(path)

    suspend fun thumbnail(model: PetBodyModel): ByteArray? =
        try {
            request(thumbnailPath(model))
        } catch (e: ModelStorageException) {
            if (e.status in setOf(400, 403, 404)) null else throw e
        }

    suspend fun saveThumbnail(model: PetBodyModel, bytes: ByteArray) {
        require(bytes.size <= THUMBNAIL_BYTE_LIMIT)
        request(thumbnailPath(model), upload = bytes)
    }

    fun thumbnailPath(model: PetBodyModel): String =
        model.object_path.removeSuffix(".glb") + ".png"

    private suspend fun request(path: String, upload: ByteArray? = null, head: Boolean = false): ByteArray =
        withContext(Dispatchers.IO) {
            require(path.matches(Regex("[0-9a-f-]{36}/[0-9a-f]{64}\\.(glb|png)")))
            val isThumbnail = path.endsWith(".png")
            val limit = if (isThumbnail) THUMBNAIL_BYTE_LIMIT else MODEL_BYTE_LIMIT
            val client = SupabaseClient.client
            val session = checkNotNull(client.auth.currentSessionOrNull()) { "Sign in again to access the model." }
            val operation = if (upload == null) "object/authenticated" else "object"
            val endpoint = URL("${client.supabaseHttpUrl.trimEnd('/')}/storage/v1/$operation/patient-models/$path")
            val connection = endpoint.openConnection() as HttpURLConnection
            try {
                connection.instanceFollowRedirects = false
                connection.connectTimeout = 15_000
                connection.readTimeout = 45_000
                connection.setRequestProperty("apikey", client.supabaseKey)
                connection.setRequestProperty("Authorization", "Bearer ${session.accessToken}")
                if (head) connection.requestMethod = "HEAD"
                if (upload != null) {
                    connection.requestMethod = "POST"
                    connection.doOutput = true
                    connection.setRequestProperty("Content-Type", if (isThumbnail) "image/png" else "model/gltf-binary")
                    connection.setRequestProperty("x-upsert", "false")
                    connection.setFixedLengthStreamingMode(upload.size)
                    connection.outputStream.use { it.write(upload) }
                }
                val status = connection.responseCode
                if (status !in 200..299) throw ModelStorageException(status)
                if (head) return@withContext byteArrayOf()
                connection.inputStream.use { if (upload == null) it.readModelBytes(limit) else byteArrayOf() }
            } finally {
                connection.disconnect()
            }
        }

    private fun digest(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
}

internal class ModelStorageException(val status: Int) : IOException("Model storage returned HTTP $status.")

internal fun InputStream.readModelBytes(limit: Int = MODEL_BYTE_LIMIT): ByteArray {
    val result = ByteArrayOutputStream()
    val buffer = ByteArray(8192)
    while (true) {
        val count = read(buffer)
        if (count < 0) break
        require(result.size() + count <= limit) { "The selected file is too large." }
        result.write(buffer, 0, count)
    }
    return result.toByteArray()
}
