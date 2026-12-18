// Ported/adapted from NousResearch/hermes-agent tools/file_tools_paths.py (commit e84079c39520fd83a678a41cbeaab2c01dc4c114)
package com.example.data.tools

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.DocumentsContract
import com.example.data.room.AppDatabase
import com.example.data.room.entity.MountedFolderEntity
import java.io.ByteArrayOutputStream
import java.nio.charset.StandardCharsets
import java.util.UUID

data class MountedEntryInfo(
    val name: String,
    val isDirectory: Boolean,
    val sizeBytes: Long,
    val mimeType: String,
    val documentUri: String
)

/**
 * Play-compliant Storage Access Framework (OpenDocumentTree) file bridge giving
 * AI Company employees safe access to Chairman-mounted phone folders without broad permissions.
 */
class DeviceFileTools(
    private val context: Context?,
    private val database: AppDatabase
) {
    suspend fun mountFolder(uri: Uri, label: String? = null, readOnly: Boolean = false): MountedFolderEntity {
        val ctx = context
        if (ctx != null && uri.scheme == "content") {
            val flags = Intent.FLAG_GRANT_READ_URI_PERMISSION or
                (if (!readOnly) Intent.FLAG_GRANT_WRITE_URI_PERMISSION else 0)
            runCatching {
                ctx.contentResolver.takePersistableUriPermission(uri, flags)
            }
        }
        val folderLabel = label?.takeIf { it.isNotBlank() }
            ?: uri.lastPathSegment?.substringAfterLast(':')?.substringAfterLast('/')?.ifBlank { "Phone Folder" }
            ?: "Phone Folder"
        val entity = MountedFolderEntity(
            id = "mnt_${UUID.randomUUID().toString().take(8)}",
            label = folderLabel,
            treeUri = uri.toString(),
            readOnly = readOnly,
            addedAt = System.currentTimeMillis()
        )
        database.hermesDao().upsertMountedFolder(entity)
        return entity
    }

    suspend fun listDirectory(folderIdOrLabel: String? = null, subPath: String? = null): Result<List<MountedEntryInfo>> = runCatching {
        val folders = database.hermesDao().getMountedFolders()
        if (folders.isEmpty()) {
            throw IllegalStateException("No phone folders mounted yet. Ask Chairman to add a folder in Settings > Phone Folders.")
        }
        val target = resolveFolder(folders, folderIdOrLabel)
        val treeUri = Uri.parse(target.treeUri)
        if (treeUri.scheme == "file") {
            val rootDir = java.io.File(treeUri.path ?: throw IllegalArgumentException("Invalid file URI"))
            val resolved = resolveLocalSubpath(rootDir, subPath)
            require(resolved.exists() && resolved.isDirectory) { "Directory not found: $subPath" }
            return@runCatching resolved.listFiles().orEmpty()
                .sortedBy { it.name.lowercase() }
                .take(200)
                .map { f ->
                    MountedEntryInfo(
                        name = f.name,
                        isDirectory = f.isDirectory,
                        sizeBytes = if (f.isFile) f.length() else 0L,
                        mimeType = if (f.isDirectory) "inode/directory" else "application/octet-stream",
                        documentUri = Uri.fromFile(f).toString()
                    )
                }
        }

        val ctx = context ?: throw IllegalStateException("Context required for SAF content:// access")
        val docUri = resolveSafDocumentUri(ctx, treeUri, subPath)
        val docId = DocumentsContract.getDocumentId(docUri)
        val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, docId)
        val entries = mutableListOf<MountedEntryInfo>()
        ctx.contentResolver.query(
            childrenUri,
            arrayOf(
                DocumentsContract.Document.COLUMN_DOCUMENT_ID,
                DocumentsContract.Document.COLUMN_DISPLAY_NAME,
                DocumentsContract.Document.COLUMN_MIME_TYPE,
                DocumentsContract.Document.COLUMN_SIZE
            ),
            null,
            null,
            null
        )?.use { cursor ->
            while (cursor.moveToNext() && entries.size < 200) {
                val childId = cursor.getString(0) ?: continue
                val name = cursor.getString(1) ?: childId
                val mime = cursor.getString(2) ?: "application/octet-stream"
                val size = if (!cursor.isNull(3)) cursor.getLong(3) else 0L
                val isDir = mime == DocumentsContract.Document.MIME_TYPE_DIR
                val childUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, childId)
                entries.add(MountedEntryInfo(name, isDir, size, mime, childUri.toString()))
            }
        }
        entries.sortedWith(compareBy<MountedEntryInfo> { !it.isDirectory }.thenBy { it.name.lowercase() })
    }

    suspend fun readFile(folderIdOrLabel: String?, relativePath: String): Result<String> = runCatching {
        require(relativePath.isNotBlank()) { "Missing 'path'" }
        val folders = database.hermesDao().getMountedFolders()
        val target = resolveFolder(folders, folderIdOrLabel)
        val treeUri = Uri.parse(target.treeUri)
        if (treeUri.scheme == "file") {
            val rootDir = java.io.File(treeUri.path ?: throw IllegalArgumentException("Invalid file URI"))
            val f = resolveLocalSubpath(rootDir, relativePath)
            require(f.exists() && f.isFile) { "File not found: $relativePath" }
            val bytes = f.readBytes()
            return@runCatching String(bytes.take(200_000).toByteArray(), StandardCharsets.UTF_8)
        }
        val ctx = context ?: throw IllegalStateException("Context required for SAF content:// access")
        val docUri = resolveSafDocumentUri(ctx, treeUri, relativePath)
        ctx.contentResolver.openInputStream(docUri)?.use { input ->
            val buf = ByteArrayOutputStream()
            val tmp = ByteArray(8192)
            var total = 0
            while (total < 200_000) {
                val read = input.read(tmp)
                if (read <= 0) break
                buf.write(tmp, 0, read)
                total += read
            }
            String(buf.toByteArray(), StandardCharsets.UTF_8)
        } ?: throw IllegalStateException("Cannot open SAF file stream for $relativePath")
    }

    suspend fun writeFile(folderIdOrLabel: String?, relativePath: String, content: String, mime: String = "text/plain"): Result<String> = runCatching {
        require(relativePath.isNotBlank()) { "Missing 'path'" }
        val folders = database.hermesDao().getMountedFolders()
        val target = resolveFolder(folders, folderIdOrLabel)
        require(!target.readOnly) { "Mounted folder '${target.label}' is read-only." }
        val treeUri = Uri.parse(target.treeUri)
        if (treeUri.scheme == "file") {
            val rootDir = java.io.File(treeUri.path ?: throw IllegalArgumentException("Invalid file URI"))
            val f = resolveLocalSubpath(rootDir, relativePath)
            f.parentFile?.mkdirs()
            f.writeText(content, StandardCharsets.UTF_8)
            return@runCatching "Wrote ${content.length} chars to ${f.name} in mounted folder '${target.label}'."
        }
        val ctx = context ?: throw IllegalStateException("Context required for SAF content:// access")
        val parts = relativePath.trim('/').split('/').filter { it.isNotBlank() && it != "." }
        require(parts.isNotEmpty() && parts.none { it == ".." }) { "Invalid relative path: $relativePath" }
        var parentUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, DocumentsContract.getTreeDocumentId(treeUri))
        for (i in 0 until parts.size - 1) {
            val dirName = parts[i]
            val existing = findChildDocument(ctx, treeUri, DocumentsContract.getDocumentId(parentUri), dirName)
            parentUri = existing ?: DocumentsContract.createDocument(
                ctx.contentResolver,
                parentUri,
                DocumentsContract.Document.MIME_TYPE_DIR,
                dirName
            ) ?: throw IllegalStateException("Failed to create folder $dirName")
        }
        val fileName = parts.last()
        val existingFile = findChildDocument(ctx, treeUri, DocumentsContract.getDocumentId(parentUri), fileName)
        val fileUri = existingFile ?: DocumentsContract.createDocument(
            ctx.contentResolver,
            parentUri,
            mime,
            fileName
        ) ?: throw IllegalStateException("Failed to create SAF file $fileName")

        ctx.contentResolver.openOutputStream(fileUri, "wt")?.use { out ->
            out.write(content.toByteArray(StandardCharsets.UTF_8))
        } ?: throw IllegalStateException("Failed to open output stream for $fileName")

        "Wrote ${content.length} chars to $relativePath in mounted folder '${target.label}'."
    }

    private fun resolveFolder(folders: List<MountedFolderEntity>, hint: String?): MountedFolderEntity {
        if (folders.isEmpty()) throw IllegalStateException("No mounted folders available.")
        if (hint.isNullOrBlank()) return folders.first()
        return folders.firstOrNull {
            it.id == hint || it.label.equals(hint, ignoreCase = true)
        } ?: throw IllegalArgumentException("Mounted folder '$hint' not found.")
    }

    private fun resolveLocalSubpath(root: java.io.File, subPath: String?): java.io.File {
        val clean = subPath?.trim('/')?.takeIf { it.isNotEmpty() } ?: return root
        require(!clean.contains("..")) { "Path traversal '..' is forbidden." }
        val resolved = java.io.File(root, clean).canonicalFile
        require(resolved.path.startsWith(root.canonicalPath)) { "Path escapes mounted folder boundary." }
        return resolved
    }

    private fun resolveSafDocumentUri(ctx: Context, treeUri: Uri, subPath: String?): Uri {
        var currentDocId = DocumentsContract.getTreeDocumentId(treeUri)
        var currentUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, currentDocId)
        val segments = subPath?.trim('/')?.split('/')?.filter { it.isNotBlank() && it != "." }.orEmpty()
        for (seg in segments) {
            require(seg != "..") { "Path traversal '..' is forbidden." }
            val next = findChildDocument(ctx, treeUri, currentDocId, seg)
                ?: throw IllegalArgumentException("Path segment '$seg' not found.")
            currentUri = next
            currentDocId = DocumentsContract.getDocumentId(next)
        }
        return currentUri
    }

    private fun findChildDocument(ctx: Context, treeUri: Uri, parentDocId: String, name: String): Uri? {
        val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, parentDocId)
        ctx.contentResolver.query(
            childrenUri,
            arrayOf(DocumentsContract.Document.COLUMN_DOCUMENT_ID, DocumentsContract.Document.COLUMN_DISPLAY_NAME),
            null,
            null,
            null
        )?.use { c ->
            while (c.moveToNext()) {
                val docId = c.getString(0) ?: continue
                val display = c.getString(1) ?: continue
                if (display.equals(name, ignoreCase = false)) {
                    return DocumentsContract.buildDocumentUriUsingTree(treeUri, docId)
                }
            }
        }
        return null
    }
}
