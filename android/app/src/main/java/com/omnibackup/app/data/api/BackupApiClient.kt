package com.omnibackup.app.data.api

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import okio.BufferedSink
import java.io.IOException
import java.util.concurrent.TimeUnit

@Serializable
data class HealthResponse(
    val status: String = "",
    val version: String = "",
    @SerialName("total_files") val totalFiles: Int = 0,
    @SerialName("total_bytes") val totalBytes: Long = 0L,
    @SerialName("active_uploads") val activeUploads: Int = 0
)

@Serializable
data class CheckRequest(
    val hashes: List<String>
)

@Serializable
data class CheckItemResult(
    val sha256: String,
    val status: String, // "backed_up", "partial", "missing"
    @SerialName("stored_path") val storedPath: String? = null,
    @SerialName("upload_id") val uploadId: String? = null,
    val offset: Long = 0L
)

@Serializable
data class CheckResponse(
    val results: List<CheckItemResult> = emptyList()
)

@Serializable
data class CreateUploadRequest(
    val sha256: String,
    @SerialName("original_sha256") val originalSha256: String? = null,
    val filename: String,
    @SerialName("relative_path") val relativePath: String,
    val size: Long,
    @SerialName("mime_type") val mimeType: String,
    @SerialName("modified_at") val modifiedAt: Long
)

@Serializable
data class CreateUploadResponse(
    val status: String, // "already_exists", "resuming", "created"
    @SerialName("upload_id") val uploadId: String? = null,
    val offset: Long = 0L,
    @SerialName("stored_path") val storedPath: String? = null
)

@Serializable
data class PatchUploadResponse(
    val status: String = "", // "uploading", "completed"
    val offset: Long = 0L,
    @SerialName("stored_path") val storedPath: String? = null,
    @SerialName("expected_offset") val expectedOffset: Long? = null,
    val error: String? = null
)

sealed class PatchResult {
    data class InProgress(val newOffset: Long) : PatchResult()
    data class Completed(val storedPath: String?) : PatchResult()
    data class OffsetConflict(val serverOffset: Long) : PatchResult()
    data class HashMismatch(val message: String) : PatchResult()
    data class NotFound(val message: String) : PatchResult()
}

class BackupApiClient {
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    private val client = OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
        .writeTimeout(60, TimeUnit.SECONDS)
        .retryOnConnectionFailure(true)
        .build()

    private val jsonMediaType = "application/json; charset=utf-8".toMediaType()
    private val octetStreamType = "application/offset+octet-stream".toMediaType()

    private fun Request.Builder.withAuth(apiKey: String): Request.Builder {
        if (apiKey.isNotBlank()) {
            header("Authorization", "Bearer $apiKey")
        }
        return this
    }

    suspend fun healthCheck(baseUrl: String, apiKey: String): Result<HealthResponse> =
        withContext(Dispatchers.IO) {
            runCatching {
                val url = "${baseUrl.trimEnd('/')}/api/v1/health"
                val request = Request.Builder()
                    .url(url)
                    .get()
                    .withAuth(apiKey)
                    .build()
                client.newCall(request).execute().use { resp ->
                    val bodyStr = resp.body?.string().orEmpty()
                    if (!resp.isSuccessful) {
                        throw IOException("HTTP ${resp.code}: ${bodyStr.ifBlank { resp.message }}")
                    }
                    json.decodeFromString(HealthResponse.serializer(), bodyStr)
                }
            }
        }

    suspend fun checkHashes(
        baseUrl: String,
        apiKey: String,
        hashes: List<String>
    ): Result<List<CheckItemResult>> = withContext(Dispatchers.IO) {
        runCatching {
            if (hashes.isEmpty()) return@runCatching emptyList()
            val url = "${baseUrl.trimEnd('/')}/api/v1/check"
            val payload = json.encodeToString(CheckRequest.serializer(), CheckRequest(hashes))
            val request = Request.Builder()
                .url(url)
                .post(payload.toRequestBody(jsonMediaType))
                .withAuth(apiKey)
                .build()
            client.newCall(request).execute().use { resp ->
                val bodyStr = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) {
                    throw IOException("HTTP ${resp.code}: ${bodyStr.ifBlank { resp.message }}")
                }
                json.decodeFromString(CheckResponse.serializer(), bodyStr).results
            }
        }
    }

    suspend fun createOrResumeUpload(
        baseUrl: String,
        apiKey: String,
        req: CreateUploadRequest
    ): Result<CreateUploadResponse> = withContext(Dispatchers.IO) {
        runCatching {
            val url = "${baseUrl.trimEnd('/')}/api/v1/uploads"
            val payload = json.encodeToString(CreateUploadRequest.serializer(), req)
            val request = Request.Builder()
                .url(url)
                .post(payload.toRequestBody(jsonMediaType))
                .withAuth(apiKey)
                .build()
            client.newCall(request).execute().use { resp ->
                val bodyStr = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) {
                    throw IOException("HTTP ${resp.code}: ${bodyStr.ifBlank { resp.message }}")
                }
                json.decodeFromString(CreateUploadResponse.serializer(), bodyStr)
            }
        }
    }

    suspend fun uploadChunk(
        baseUrl: String,
        apiKey: String,
        uploadId: String,
        offset: Long,
        chunkBytes: ByteArray,
        length: Int
    ): Result<PatchResult> = withContext(Dispatchers.IO) {
        runCatching {
            val url = "${baseUrl.trimEnd('/')}/api/v1/uploads/$uploadId"
            val body = object : RequestBody() {
                override fun contentType() = octetStreamType
                override fun contentLength() = length.toLong()
                override fun writeTo(sink: BufferedSink) {
                    sink.write(chunkBytes, 0, length)
                }
            }
            val request = Request.Builder()
                .url(url)
                .patch(body)
                .header("Upload-Offset", offset.toString())
                .withAuth(apiKey)
                .build()

            client.newCall(request).execute().use { resp ->
                val bodyStr = resp.body?.string().orEmpty()
                when (resp.code) {
                    200, 204 -> {
                        val parsed = runCatching {
                            json.decodeFromString(PatchUploadResponse.serializer(), bodyStr)
                        }.getOrNull()
                        if (parsed?.status == "completed") {
                            PatchResult.Completed(parsed.storedPath)
                        } else {
                            val headerOffset = resp.header("Upload-Offset")?.toLongOrNull()
                            val newOffset = parsed?.offset ?: headerOffset ?: (offset + length)
                            PatchResult.InProgress(newOffset)
                        }
                    }
                    409 -> {
                        val headerOffset = resp.header("Upload-Offset")?.toLongOrNull()
                        val parsedOffset = runCatching {
                            json.decodeFromString(PatchUploadResponse.serializer(), bodyStr).expectedOffset
                        }.getOrNull()
                        PatchResult.OffsetConflict(headerOffset ?: parsedOffset ?: 0L)
                    }
                    404 -> PatchResult.NotFound(bodyStr.ifBlank { "Upload session expired or not found" })
                    422 -> PatchResult.HashMismatch(bodyStr.ifBlank { "SHA-256 verification failed on server" })
                    else -> throw IOException("HTTP ${resp.code}: ${bodyStr.ifBlank { resp.message }}")
                }
            }
        }
    }
}
