package com.jcm.vetterment.supabase

import io.github.jan.supabase.auth.auth
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.util.UUID

@Serializable
internal data class PatientGenerationStatus(
    val phase: String = "photos",
    val photos: List<String> = emptyList(),
    val saved_photo: Boolean = false,
    val preparation: String = "",
    val stages: List<String> = emptyList(),
    val error: String = "",
    val generation_error: String = "",
    val model_id: String? = null,
    val terminal_failure: Boolean = false,
    val revision: String = ""
)

internal object PatientGenerationData {
    const val PHOTO_LIMIT = 10 * 1024 * 1024
    private val json = Json { ignoreUnknownKeys = true }

    suspend fun status(caseId: String, action: String = "status", method: String = "GET", photo: ByteArray? = null) =
        json.decodeFromString<PatientGenerationStatus>(request(caseId, action, method, photo).decodeToString())

    suspend fun photo(caseId: String, slot: String): ByteArray = request(caseId, slot, "GET", null)

    private suspend fun request(caseId: String, action: String, method: String, photo: ByteArray?) =
        withContext(Dispatchers.IO) {
            val id = UUID.fromString(caseId)
            require(action.matches(Regex("[a-z-]+")))
            val session = checkNotNull(SupabaseClient.client.auth.currentSessionOrNull()) { "Sign in again." }
            val connection = URL("http://127.0.0.1:8765/cases/$id/$action").openConnection() as HttpURLConnection
            try {
                connection.requestMethod = method
                connection.instanceFollowRedirects = false
                connection.connectTimeout = 3_000
                connection.readTimeout = 20_000
                connection.setRequestProperty("Authorization", "Bearer ${session.accessToken}")
                if (photo != null) {
                    connection.doOutput = true
                    connection.setFixedLengthStreamingMode(photo.size)
                    connection.outputStream.use { it.write(photo) }
                }
                if (connection.responseCode !in 200..299) {
                    val response = connection.errorStream?.bufferedReader()?.use { it.readText() }.orEmpty()
                    val message = runCatching {
                        (json.parseToJsonElement(response) as kotlinx.serialization.json.JsonObject)["error"]
                            ?.let { (it as kotlinx.serialization.json.JsonPrimitive).content }
                    }.getOrNull()
                    throw WorkflowRequestException(message ?: "The laptop could not complete the request.")
                }
                connection.inputStream.use { it.readModelBytes(PHOTO_LIMIT) }
            } catch (e: WorkflowRequestException) {
                throw e
            } catch (_: IOException) {
                throw WorkflowRequestException("Generation server not reachable. Make sure the clinic laptop is running and connected to this phone.")
            } finally {
                connection.disconnect()
            }
        }
}

/** A generation-server error whose message can be shown to the vet as-is. */
internal class WorkflowRequestException(message: String) : IOException(message)
