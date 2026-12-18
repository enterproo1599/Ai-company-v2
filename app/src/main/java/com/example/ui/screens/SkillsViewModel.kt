// Ported/adapted from NousResearch/hermes-agent tools/skills_tool.py & tools/skill_manager_tool.py
// Upstream commit: e84079c39520fd83a678a41cbeaab2c01dc4c114
package com.example.ui.screens

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.data.room.entity.SkillEntity
import com.example.domain.engine.SkillManager
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import java.nio.charset.StandardCharsets

data class SkillsUiState(
    val allSkills: List<SkillEntity> = emptyList(),
    val filteredSkills: List<SkillEntity> = emptyList(),
    val selectedCategory: String = "all",
    val searchQuery: String = ""
)

class SkillsViewModel(
    private val skillManager: SkillManager
) : ViewModel() {

    private val categoryFlow = MutableStateFlow("all")
    private val queryFlow = MutableStateFlow("")
    private val _events = MutableSharedFlow<String>()
    val events = _events.asSharedFlow()

    init {
        viewModelScope.launch {
            skillManager.ensureSeeded()
        }
    }

    val uiState: StateFlow<SkillsUiState> = combine(
        skillManager.observeSkills(),
        categoryFlow,
        queryFlow
    ) { skills, cat, q ->
        val filtered = skills.filter { skill ->
            val catOk = cat == "all" || skill.category.equals(cat, ignoreCase = true)
            val qOk = q.isBlank() ||
                skill.name.contains(q, ignoreCase = true) ||
                skill.description.contains(q, ignoreCase = true) ||
                skill.markdownBody.contains(q, ignoreCase = true)
            catOk && qOk
        }
        SkillsUiState(
            allSkills = skills,
            filteredSkills = filtered,
            selectedCategory = cat,
            searchQuery = q
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000),
        initialValue = SkillsUiState()
    )

    fun selectCategory(category: String) {
        categoryFlow.value = category
    }

    fun setSearchQuery(query: String) {
        queryFlow.value = query
    }

    fun saveSkill(
        name: String,
        description: String,
        category: String,
        markdownBody: String
    ) {
        viewModelScope.launch {
            val res = skillManager.createOrUpdateSkill(
                name = name,
                description = description,
                category = category.ifBlank { "general" },
                markdownBody = markdownBody
            )
            _events.emit(
                res.fold(
                    onSuccess = { "Saved SKILL.md '${it.name}'" },
                    onFailure = { it.message ?: "Failed to save skill" }
                )
            )
        }
    }

    fun toggleSkill(skillId: String, enabled: Boolean) {
        viewModelScope.launch {
            skillManager.toggleSkill(skillId, enabled)
        }
    }

    fun deleteSkill(skillId: String) {
        viewModelScope.launch {
            skillManager.deleteSkill(skillId)
            _events.emit("Skill deleted.")
        }
    }

    fun importFromUri(context: Context, uri: Uri) {
        viewModelScope.launch {
            val res = runCatching {
                val displayName = resolveName(context, uri)
                val bytes = context.contentResolver.openInputStream(uri)?.use { it.readBytes() }
                    ?: throw IllegalStateException("Unable to open selected skill file.")
                if (displayName.endsWith(".zip", ignoreCase = true)) {
                    val imported = skillManager.importFromZipBytes(bytes)
                    val ok = imported.count { it.isSuccess }
                    val fail = imported.count { it.isFailure }
                    "Imported $ok skill(s) from ZIP" + if (fail > 0) " ($fail rejected by scanner)" else "."
                } else {
                    val raw = String(bytes, StandardCharsets.UTF_8)
                    val saved = skillManager.importSkillMarkdown(raw).getOrThrow()
                    "Imported SKILL.md '${saved.name}' (${saved.category})."
                }
            }
            _events.emit(res.getOrElse { it.message ?: "Import failed" })
        }
    }

    fun exportAllToUri(context: Context, uri: Uri) {
        viewModelScope.launch {
            val res = runCatching {
                val bytes = skillManager.exportAllSkillsZip()
                context.contentResolver.openOutputStream(uri)?.use { it.write(bytes) }
                    ?: throw IllegalStateException("Unable to open export file.")
                "Exported all active SKILL.md playbooks to ZIP (${bytes.size} bytes)."
            }
            _events.emit(res.getOrElse { it.message ?: "Export failed" })
        }
    }

    private fun resolveName(context: Context, uri: Uri): String {
        context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
            ?.use { c ->
                if (c.moveToFirst()) {
                    val idx = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    if (idx >= 0) {
                        val v = c.getString(idx)
                        if (!v.isNullOrBlank()) return v
                    }
                }
            }
        return uri.lastPathSegment ?: "SKILL.md"
    }
}
