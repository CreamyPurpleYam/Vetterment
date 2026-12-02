package com.jcm.vetterment.supabase

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.util.UUID

internal object ModelFileCache {
    private const val SIZE_LIMIT = 100L * 1024 * 1024
    private val lock = Mutex()
    private var generation = 0L

    suspend fun <T : Any> load(
        cacheDir: File,
        model: PetBodyModel,
        thumbnail: Boolean = false,
        onDownload: suspend (Boolean) -> Unit = {},
        decode: suspend (ByteArray) -> T
    ): T? = withContext(Dispatchers.IO) {
        val user = CaseVisualizationData.currentUserId()
        val path = if (thumbnail) CaseVisualizationData.thumbnailPath(model) else model.object_path
        val limit = if (thumbnail) THUMBNAIL_BYTE_LIMIT else MODEL_BYTE_LIMIT
        val directory = File(cacheDir, "clinical-models")
        val extension = if (thumbnail) "png" else "glb"
        val file = File(directory, "${UUID.fromString(model.id)}.$extension")
        val (epoch, cached) = lock.withLock { generation to file.isFile }

        fun checkSession() {
            check(generation == epoch && CaseVisualizationData.currentUserId() == user) {
                "Sign in again to access the model."
            }
        }

        if (cached) {
            CaseVisualizationData.authorize(path)
            val bytes = lock.withLock {
                checkSession()
                try {
                    file.inputStream().use { it.readModelBytes(limit) }
                } catch (_: IOException) {
                    null
                } catch (_: IllegalArgumentException) {
                    null
                }
            }
            val decoded = try {
                bytes?.let { decode(it) }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                null
            }
            lock.withLock {
                checkSession()
                if (decoded == null) file.delete() else file.setLastModified(System.currentTimeMillis())
            }
            if (decoded != null) return@withContext decoded
        }

        onDownload(true)
        val bytes = try {
            if (thumbnail) CaseVisualizationData.thumbnail(model) else CaseVisualizationData.download(path)
        } finally {
            onDownload(false)
        } ?: return@withContext null
        val result = decode(bytes)
        lock.withLock {
            checkSession()
            try {
                directory.mkdirs()
                val temp = File.createTempFile("model-", ".tmp", directory)
                try {
                    temp.writeBytes(bytes)
                    if (!temp.renameTo(file)) throw IOException("Unable to publish cached model.")
                } finally {
                    temp.delete()
                }
                val files = directory.listFiles().orEmpty().sortedBy { it.lastModified() }
                var size = files.sumOf { it.length() }
                for (old in files) {
                    if (size <= SIZE_LIMIT) break
                    val length = old.length()
                    if (old.delete()) size -= length
                }
            } catch (_: IOException) {
                // The verified download can still be displayed without a cache file.
            }
        }
        result
    }

    suspend fun clear(cacheDir: File) = withContext(Dispatchers.IO) {
        lock.withLock {
            generation++
            File(cacheDir, "clinical-models").deleteRecursively()
        }
    }
}
