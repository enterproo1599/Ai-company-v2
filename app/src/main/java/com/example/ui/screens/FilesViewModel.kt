package com.example.ui.screens

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.pdf.PdfRenderer
import android.net.Uri
import android.os.ParcelFileDescriptor
import androidx.core.content.FileProvider
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.data.room.AppDatabase
import com.example.data.room.entity.FileRecordEntity
import com.example.data.room.entity.ProjectEntity
import com.example.data.tools.FileReaders
import com.example.data.tools.WorkspaceManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.nio.charset.StandardCharsets

enum class FileCategory(val labelEn: String, val labelAr: String) {
    ALL("All Files", "جميع الملفات"),
    DOCUMENTS("Documents", "المستندات"),
    SPREADSHEETS("Spreadsheets", "الجداول"),
    MEDIA_CHARTS("Media & Charts", "الرسوم والوسائط"),
    ARCHIVES("Archives", "الحزم والمجلدات"),
    TEXT_CODE("Text & Code", "النصوص والترميز")
}

data class FilePreviewData(
    val record: FileRecordEntity,
    val textContent: String? = null,
    val bitmap: Bitmap? = null,
    val error: String? = null
)

data class FilesScreenUiState(
    val projects: List<ProjectEntity> = emptyList(),
    val selectedProjectId: String? = null,
    val files: List<FileRecordEntity> = emptyList(),
    val activeCategory: FileCategory = FileCategory.ALL,
    val searchQuery: String = "",
    val selectedFile: FileRecordEntity? = null,
    val fileVersions: List<FileRecordEntity> = emptyList(),
    val previewData: FilePreviewData? = null,
    val isLoading: Boolean = false,
    val message: String? = null
)

class FilesViewModel(
    private val database: AppDatabase,
    private val workspaceManager: WorkspaceManager,
    private val fileReaders: FileReaders
) : ViewModel() {

    private val _uiState = MutableStateFlow(FilesScreenUiState(isLoading = true))
    val uiState: StateFlow<FilesScreenUiState> = _uiState.asStateFlow()

    init {
        viewModelScope.launch {
            database.projectDao().observeProjects().collectLatest { projects ->
                _uiState.update { current ->
                    val projId = current.selectedProjectId ?: projects.firstOrNull()?.id
                    current.copy(projects = projects, selectedProjectId = projId, isLoading = false)
                }
                observeFilesForCurrentProject()
            }
        }
    }

    fun selectProject(projectId: String) {
        _uiState.update { it.copy(selectedProjectId = projectId, selectedFile = null, previewData = null) }
        observeFilesForCurrentProject()
    }

    fun setCategory(category: FileCategory) {
        _uiState.update { it.copy(activeCategory = category) }
    }

    fun setSearchQuery(query: String) {
        _uiState.update { it.copy(searchQuery = query) }
    }

    fun selectFile(record: FileRecordEntity) {
        viewModelScope.launch {
            val versions = database.storageDao().getFileHistory(record.projectId, record.path)
            _uiState.update { it.copy(selectedFile = record, fileVersions = versions) }
            loadPreview(record)
        }
    }

    fun selectVersion(version: Int) {
        val cur = _uiState.value.selectedFile ?: return
        viewModelScope.launch {
            val matching = _uiState.value.fileVersions.firstOrNull { it.version == version }
                ?: cur.copy(version = version)
            _uiState.update { it.copy(selectedFile = matching) }
            loadPreview(matching)
        }
    }

    fun closePreview() {
        _uiState.update { it.copy(selectedFile = null, previewData = null) }
    }

    private fun loadPreview(record: FileRecordEntity) {
        viewModelScope.launch(Dispatchers.IO) {
            val fileRes = workspaceManager.getWorkspaceFile(record.projectId, record.path, record.version)
            if (fileRes.isFailure) {
                _uiState.update {
                    it.copy(
                        previewData = FilePreviewData(
                            record = record,
                            error = "File version not found on disk: ${fileRes.exceptionOrNull()?.message}"
                        )
                    )
                }
                return@launch
            }

            val file = fileRes.getOrThrow()
            val bytes = file.readBytes()
            val ext = record.path.substringAfterLast('.', "").lowercase()

            when {
                ext in listOf("png", "jpg", "jpeg", "webp") || record.mime.startsWith("image/") -> {
                    val bitmap = BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
                    _uiState.update {
                        it.copy(previewData = FilePreviewData(record, bitmap = bitmap))
                    }
                }

                ext == "pdf" || record.mime == "application/pdf" -> {
                    val previewBitmap = renderPdfFirstPage(file)
                    val textSummary = "PDF Document: ${record.path} (${bytes.size / 1024} KB)"
                    _uiState.update {
                        it.copy(previewData = FilePreviewData(record, textContent = textSummary, bitmap = previewBitmap))
                    }
                }

                else -> {
                    // Multi-format read
                    val parsed = fileReaders.readBytes(record.path, record.mime, bytes)
                    val text = if (parsed.isSuccess) {
                        parsed.getOrThrow().text
                    } else {
                        String(bytes.take(8192).toByteArray(), StandardCharsets.UTF_8)
                    }
                    _uiState.update {
                        it.copy(previewData = FilePreviewData(record, textContent = text))
                    }
                }
            }
        }
    }

    private fun renderPdfFirstPage(file: File): Bitmap? {
        return try {
            ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY).use { pfd ->
                val renderer = PdfRenderer(pfd)
                if (renderer.pageCount > 0) {
                    val page = renderer.openPage(0)
                    val bitmap = Bitmap.createBitmap(page.width, page.height, Bitmap.Config.ARGB_8888)
                    page.render(bitmap, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                    page.close()
                    renderer.close()
                    bitmap
                } else {
                    renderer.close()
                    null
                }
            }
        } catch (_: Exception) {
            null
        }
    }

    fun shareFile(context: Context, record: FileRecordEntity) {
        viewModelScope.launch(Dispatchers.IO) {
            val fileRes = workspaceManager.getWorkspaceFile(record.projectId, record.path, record.version)
            if (fileRes.isFailure) return@launch
            val file = fileRes.getOrThrow()

            withContext(Dispatchers.Main) {
                try {
                    val uri = FileProvider.getUriForFile(
                        context,
                        "${context.packageName}.fileprovider",
                        file
                    )
                    val shareIntent = Intent(Intent.ACTION_SEND).apply {
                        type = record.mime
                        putExtra(Intent.EXTRA_STREAM, uri)
                        putExtra(Intent.EXTRA_SUBJECT, record.path.substringAfterLast('/'))
                        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    }
                    context.startActivity(Intent.createChooser(shareIntent, "Share ${record.path}"))
                } catch (e: Exception) {
                    _uiState.update { it.copy(message = "Share failed: ${e.message}") }
                }
            }
        }
    }

    fun exportFileToUri(context: Context, record: FileRecordEntity, targetUri: Uri) {
        viewModelScope.launch(Dispatchers.IO) {
            val fileRes = workspaceManager.getWorkspaceFile(record.projectId, record.path, record.version)
            if (fileRes.isFailure) {
                _uiState.update { it.copy(message = "Export failed: ${fileRes.exceptionOrNull()?.message}") }
                return@launch
            }
            val file = fileRes.getOrThrow()
            runCatching {
                val out = context.contentResolver.openOutputStream(targetUri)
                    ?: throw IllegalStateException("Cannot open output stream for selected location")
                out.use { stream ->
                    file.inputStream().use { input -> input.copyTo(stream) }
                }
            }.onSuccess {
                _uiState.update {
                    it.copy(message = "Saved ${record.path.substringAfterLast('/')} (v${record.version})")
                }
            }.onFailure { ex ->
                _uiState.update { it.copy(message = "Export failed: ${ex.message}") }
            }
        }
    }

    fun clearMessage() {
        _uiState.update { it.copy(message = null) }
    }

    private fun observeFilesForCurrentProject() {
        val projId = _uiState.value.selectedProjectId ?: return
        viewModelScope.launch {
            database.storageDao().observeFileRecords(projId).collectLatest { records ->
                _uiState.update { it.copy(files = records) }
            }
        }
    }
}
