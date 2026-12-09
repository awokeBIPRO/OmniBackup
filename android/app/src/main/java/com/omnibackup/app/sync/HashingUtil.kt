package com.omnibackup.app.sync

import android.content.Context
import android.net.Uri
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileInputStream
import java.io.InputStream
import java.security.MessageDigest

object HashingUtil {
    private const val BUFFER_SIZE = 256 * 1024 // 256 KB streaming buffer

    suspend fun sha256(context: Context, uriString: String): String = withContext(Dispatchers.IO) {
        openInputStream(context, uriString).use { input ->
            val digest = MessageDigest.getInstance("SHA-256")
            val buffer = ByteArray(BUFFER_SIZE)
            while (true) {
                val read = input.read(buffer)
                if (read <= 0) break
                digest.update(buffer, 0, read)
            }
            digest.digest().joinToString("") { "%02x".format(it) }
        }
    }

    fun openInputStream(context: Context, uriString: String): InputStream {
        val uri = Uri.parse(uriString)
        if (uri.scheme == "file") {
            val path = uri.path ?: throw IllegalArgumentException("Invalid file URI: $uriString")
            return FileInputStream(File(path))
        }
        return context.contentResolver.openInputStream(uri)
            ?: throw IllegalStateException("Unable to open stream for $uriString")
    }

    fun skipFully(input: InputStream, bytesToSkip: Long) {
        var remaining = bytesToSkip
        while (remaining > 0) {
            val skipped = input.skip(remaining)
            if (skipped > 0) {
                remaining -= skipped
            } else {
                // Fallback read if skip returns 0
                val b = input.read()
                if (b == -1) break
                remaining -= 1
            }
        }
    }
}
