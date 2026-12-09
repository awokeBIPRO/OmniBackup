package com.omnibackup.app.sync

import android.content.Context
import android.net.Uri
import android.os.Handler
import android.os.Looper
import androidx.annotation.OptIn
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import androidx.media3.effect.Presentation
import androidx.media3.transformer.Composition
import androidx.media3.transformer.DefaultEncoderFactory
import androidx.media3.transformer.EditedMediaItem
import androidx.media3.transformer.Effects
import androidx.media3.transformer.ExportException
import androidx.media3.transformer.ExportResult
import androidx.media3.transformer.Transformer
import androidx.media3.transformer.VideoEncoderSettings
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

data class TranscodeOutput(
    val file: File,
    val sizeBytes: Long,
    val sha256: String
)

class VideoTranscoder(private val context: Context) {
    private val cacheDir: File
        get() = File(context.cacheDir, "transcode").apply { mkdirs() }

    fun cachedFileFor(originalHash: String, maxHeight: Int): File {
        return File(cacheDir, "${originalHash}_${maxHeight}p.mp4")
    }

    fun cleanupFile(file: File?) {
        runCatching { file?.delete() }
    }

    /**
     * Transcodes a large video into a smaller H.264/AAC MP4 inside app cache without touching the original file.
     * Returns null if transcoding fails or does not save at least 10% size.
     */
    @OptIn(UnstableApi::class)
    suspend fun transcodeIfSmaller(
        sourceUriString: String,
        originalSizeBytes: Long,
        originalHash: String,
        maxHeight: Int
    ): TranscodeOutput? {
        val outFile = cachedFileFor(originalHash, maxHeight)

        // Reuse existing transcoded file if a previous upload was interrupted halfway and is resuming!
        if (outFile.exists() && outFile.length() > 0L && outFile.length() < (originalSizeBytes * 0.90).toLong()) {
            val hash = HashingUtil.sha256(context, Uri.fromFile(outFile).toString())
            return TranscodeOutput(file = outFile, sizeBytes = outFile.length(), sha256 = hash)
        }

        val tmpFile = File(cacheDir, "${originalHash}_${maxHeight}p.tmp.mp4")
        if (tmpFile.exists()) tmpFile.delete()
        if (outFile.exists()) outFile.delete()

        val targetBitrate = if (maxHeight <= 720) 2_500_000 else 4_500_000
        val mainHandler = Handler(Looper.getMainLooper())

        val succeeded = runCatching {
            suspendCancellableCoroutine<Unit> { cont ->
                mainHandler.post {
                    try {
                        val encoderFactory = DefaultEncoderFactory.Builder(context)
                            .setRequestedVideoEncoderSettings(
                                VideoEncoderSettings.Builder()
                                    .setBitrate(targetBitrate)
                                    .build()
                            )
                            .build()

                        val transformer = Transformer.Builder(context)
                            .setVideoMimeType(MimeTypes.VIDEO_H264)
                            .setAudioMimeType(MimeTypes.AUDIO_AAC)
                            .setEncoderFactory(encoderFactory)
                            .addListener(object : Transformer.Listener {
                                override fun onCompleted(composition: Composition, exportResult: ExportResult) {
                                    if (cont.isActive) cont.resume(Unit)
                                }

                                override fun onError(
                                    composition: Composition,
                                    exportResult: ExportResult,
                                    exportException: ExportException
                                ) {
                                    if (cont.isActive) cont.resumeWithException(exportException)
                                }
                            })
                            .build()

                        val mediaItem = MediaItem.fromUri(Uri.parse(sourceUriString))
                        val effects = Effects(
                            emptyList(),
                            listOf(Presentation.createForHeight(maxHeight))
                        )
                        val editedItem = EditedMediaItem.Builder(mediaItem)
                            .setEffects(effects)
                            .build()

                        cont.invokeOnCancellation {
                            mainHandler.post {
                                runCatching { transformer.cancel() }
                                runCatching { tmpFile.delete() }
                            }
                        }

                        transformer.start(editedItem, tmpFile.absolutePath)
                    } catch (ex: Exception) {
                        if (cont.isActive) cont.resumeWithException(ex)
                    }
                }
            }
        }

        if (succeeded.isFailure || !tmpFile.exists() || tmpFile.length() <= 0L) {
            runCatching { tmpFile.delete() }
            return null
        }

        // Only use the transcoded copy if it actually saves >= 10% bandwidth
        if (tmpFile.length() >= (originalSizeBytes * 0.90).toLong()) {
            runCatching { tmpFile.delete() }
            return null
        }

        return withContext(Dispatchers.IO) {
            if (!tmpFile.renameTo(outFile)) {
                tmpFile.copyTo(outFile, overwrite = true)
                tmpFile.delete()
            }
            val hash = HashingUtil.sha256(context, Uri.fromFile(outFile).toString())
            TranscodeOutput(file = outFile, sizeBytes = outFile.length(), sha256 = hash)
        }
    }
}
