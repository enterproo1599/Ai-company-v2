package com.example.ui

import android.content.ContentResolver
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.OpenableColumns
import java.io.File
import java.util.UUID

data class SharedAttachment(
    val displayName: String,
    val relativePath: String,
    val mimeType: String,
    val sizeBytes: Long
)

data class SharedPayload(
    val text: String = "",
    val subject: String = "",
    val attachments: List<SharedAttachment> = emptyList()
) {
    val isEmpty: Boolean get() = text.isBlank() && attachments.isEmpty()

    fun toSoloPrompt(): String = buildString {
        if (subject.isNotBlank()) appendLine("Shared subject: $subject")
        if (text.isNotBlank()) appendLine(text.trim())
        if (attachments.isNotEmpty()) {
            if (isNotEmpty()) appendLine()
            appendLine("Attached files saved in workspace:")
            attachments.forEach { att ->
                appendLine("- ${att.relativePath} (${att.mimeType}, ${att.sizeBytes} bytes)")
            }
        }
    }.trim()
}

/**
 * Parses Android ACTION_SEND / ACTION_SEND_MULTIPLE share-in intents using ContentResolver
 * (zero broad storage permissions) and copies shared streams safely into `<workspace>/shared_in/`.
 */
object ShareIntentParser {

    const val MAX_ATTACHMENT_BYTES = 20L * 1024L * 1024L
    const val SHARED_DIR_NAME = "shared_in"

    fun parse(
        intent: Intent?,
        contentResolver: ContentResolver,
        workspaceRoot: File
    ): SharedPayload? {
        if (intent == null) return null
        val action = intent.action ?: return null
        if (action != Intent.ACTION_SEND && action != Intent.ACTION_SEND_MULTIPLE) return null

        val subject = intent.getStringExtra(Intent.EXTRA_SUBJECT).orEmpty().trim()
        val sharedText = intent.getCharSequenceExtra(Intent.EXTRA_TEXT)?.toString().orEmpty().trim()
        val uris = extractUris(intent, action)
        val mimeFallback = intent.type ?: "application/octet-stream"

        val attachments = uris.mapNotNull { uri ->
            copyUriToWorkspace(uri, mimeFallback, contentResolver, workspaceRoot)
        }
        val payload = SharedPayload(text = sharedText, subject = subject, attachments = attachments)
        return payload.takeUnless { it.isEmpty }
    }

    @Suppress("DEPRECATION")
    private fun extractUris(intent: Intent, action: String): List<Uri> = when (action) {
        Intent.ACTION_SEND -> {
            val uri = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                intent.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java)
            } else {
                intent.getParcelableExtra(Intent.EXTRA_STREAM) as? Uri
            }
            listOfNotNull(uri)
        }
        Intent.ACTION_SEND_MULTIPLE -> {
            val list = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                intent.getParcelableArrayListExtra(Intent.EXTRA_STREAM, Uri::class.java)
            } else {
                intent.getParcelableArrayListExtra<Uri>(Intent.EXTRA_STREAM)
            }
            list.orEmpty().filterNotNull()
        }
        else -> emptyList()
    }

    private fun copyUriToWorkspace(
        uri: Uri,
        mimeFallback: String,
        contentResolver: ContentResolver,
        workspaceRoot: File
    ): SharedAttachment? = runCatching {
        val dir = File(workspaceRoot, SHARED_DIR_NAME).apply { mkdirs() }
        val rawName = queryDisplayName(contentResolver, uri)
            ?: uri.lastPathSegment?.substringAfterLast('/')
            ?: "shared_${UUID.randomUUID().toString().take(8)}"
        val safeName = sanitizeFilename(rawName)
        val target = File(dir, "${System.currentTimeMillis()}_${UUID.randomUUID().toString().take(4)}_$safeName")
        val canonicalRoot = dir.canonicalPath + File.separator
        if (!target.canonicalPath.startsWith(canonicalRoot)) return@runCatching null

        var totalBytes = 0L
        contentResolver.openInputStream(uri)?.use { input ->
            target.outputStream().use { output ->
                val buf = ByteArray(8192)
                while (true) {
                    val read = input.read(buf)
                    if (read <= 0) break
                    totalBytes += read
                    if (totalBytes > MAX_ATTACHMENT_BYTES) {
                        output.close()
                        target.delete()
                        return@runCatching null
                    }
                    output.write(buf, 0, read)
                }
            }
        } ?: return@runCatching null

        val mime = contentResolver.getType(uri) ?: mimeFallback
        SharedAttachment(
            displayName = safeName,
            relativePath = "$SHARED_DIR_NAME/${target.name}",
            mimeType = mime,
            sizeBytes = totalBytes
        )
    }.getOrNull()

    private fun queryDisplayName(contentResolver: ContentResolver, uri: Uri): String? = runCatching {
        contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
            if (cursor.moveToFirst()) {
                val idx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                if (idx >= 0) cursor.getString(idx) else null
            } else null
        }
    }.getOrNull()

    fun sanitizeFilename(raw: String): String =
        raw.substringAfterLast('/')
            .substringAfterLast('\\')
            .replace(Regex("[^a-zA-Z0-9._-]"), "_")
            .trim('_')
            .take(80)
            .ifBlank { "attachment.bin" }
}
