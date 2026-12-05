package com.mojealterego.newgpt.data.local.gguf

import android.content.Context
import android.net.Uri
import android.os.StatFs
import android.provider.OpenableColumns
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import javax.inject.Inject
import javax.inject.Singleton
import com.mojealterego.newgpt.domain.repository.LocalModelImporter

/** Copies a SAF-selected GGUF into app-owned storage; native llama.cpp needs a real path. */
@Singleton
class GgufModelFileImporter @Inject constructor(
    @ApplicationContext private val context: Context
) : LocalModelImporter {
    override suspend fun importModel(contentUri: String): String = import(Uri.parse(contentUri)).absolutePath

    suspend fun import(uri: Uri): File = withContext(Dispatchers.IO) {
        require(uri.scheme == "content") { "Select a model through Android's document picker." }
        val displayName = queryDisplayName(uri)
            ?: uri.lastPathSegment?.substringAfterLast('/')?.takeIf { it.isNotBlank() }
            ?: throw IllegalArgumentException("The selected model has no filename.")
        require(displayName.length <= MAX_SOURCE_FILENAME_CHARS &&
            displayName.none { it.isISOControl() }) {
            "The selected model filename is invalid or too long."
        }
        val safeName = displayName
            .replace(UNSAFE_FILENAME_PATTERN, "_")
            .take(MAX_FILENAME_CHARS)
            .trim('.', '_', ' ')
        require(safeName.endsWith(".gguf", ignoreCase = true)) {
            "The selected file must have the .gguf extension."
        }

        val directory = File(context.filesDir, "models").apply {
            if (!exists() && !mkdirs()) throw IllegalStateException("Cannot create local model storage.")
            require(isDirectory) { "Local model storage is not a directory." }
        }
        val key = sha256(uri.normalizeScheme().toString()).take(32)
        val target = File(directory, "$key-$safeName")
        if (target.isFile && target.length() in GgufHeaderValidator.HEADER_BYTES.toLong()..MAX_MODEL_BYTES &&
            hasGgufHeader(target)) return@withContext target

        val available = StatFs(directory.absolutePath).availableBytes
        val usableBytes = (available - RESERVED_DISK_BYTES).coerceAtLeast(0L)
        require(usableBytes >= GgufHeaderValidator.HEADER_BYTES && usableBytes > 0L) {
            "Not enough free storage to import a local model."
        }
        val temporary = File(directory, ".$key-" + System.nanoTime() + ".part")
        try {
            val input = context.contentResolver.openInputStream(uri)
                ?: throw IllegalStateException("The selected document stream is unavailable.")
            input.buffered().use { source ->
                FileOutputStream(temporary).use { output ->
                    val header = ByteArray(GgufHeaderValidator.HEADER_BYTES)
                    var headerOffset = 0
                    while (headerOffset < header.size) {
                        val count = source.read(header, headerOffset, header.size - headerOffset)
                        if (count < 0) throw IllegalArgumentException("Selected file is too short to be GGUF.")
                        headerOffset += count
                    }
                    require(GgufHeaderValidator.isValid(header)) { "Selected file does not have a valid bounded GGUF header." }
                    output.write(header)
                    var total = header.size.toLong()
                    val buffer = ByteArray(COPY_BUFFER_BYTES)
                    while (true) {
                        val count = source.read(buffer)
                        if (count < 0) break
                        total += count
                        require(total <= MAX_MODEL_BYTES && total <= usableBytes) {
                            "Model exceeds the configured or available storage limit."
                        }
                        output.write(buffer, 0, count)
                    }
                    output.fd.sync()
                }
            }
            Files.move(
                temporary.toPath(),
                target.toPath(),
                StandardCopyOption.REPLACE_EXISTING,
                StandardCopyOption.ATOMIC_MOVE
            )
            target
        } finally {
            if (temporary.exists()) temporary.delete()
        }
    }

    private fun queryDisplayName(uri: Uri): String? =
        runCatching {
            context.contentResolver.query(
                uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null
            )?.use { cursor ->
                if (cursor.moveToFirst()) {
                    val column = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    if (column >= 0) cursor.getString(column) else null
                } else null
            }
        }.getOrNull()

    private fun hasGgufHeader(file: File): Boolean =
        runCatching {
            file.inputStream().use { input ->
                val header = ByteArray(GgufHeaderValidator.HEADER_BYTES)
                var offset = 0
                while (offset < header.size) {
                    val count = input.read(header, offset, header.size - offset)
                    if (count < 0) return false
                    offset += count
                }
                GgufHeaderValidator.isValid(header)
            }
        }.getOrDefault(false)

    private fun sha256(value: String): String =
        MessageDigest.getInstance("SHA-256")
            .digest(value.toByteArray(Charsets.UTF_8))
            .joinToString("") { byte -> "%02x".format(byte.toInt() and 0xff) }

    companion object {
        const val MAX_MODEL_BYTES = 20L * 1024L * 1024L * 1024L
        private const val RESERVED_DISK_BYTES = 128L * 1024L * 1024L
        private const val COPY_BUFFER_BYTES = 64 * 1024
        private const val MAX_SOURCE_FILENAME_CHARS = 512
        private const val MAX_FILENAME_CHARS = 120
        private val UNSAFE_FILENAME_PATTERN = Regex("[^A-Za-z0-9._-]")
    }
}
