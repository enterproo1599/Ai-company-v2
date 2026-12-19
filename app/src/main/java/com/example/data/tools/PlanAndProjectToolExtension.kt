package com.example.data.tools

import com.example.data.room.dao.StorageDao
import com.example.data.room.entity.EmployeeEntity
import com.example.data.room.entity.SettingEntity
import com.example.domain.engine.ToolExecutionOutcome
import com.example.domain.models.ToolSpec
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.util.UUID

/**
 * Provides plan-mode (`plan.propose`, T15) and Solo-to-Project escalation (`project.create`, T-CORE-2)
 * without forcing every trivial request through the multi-agent PMO pipeline.
 */
class PlanAndProjectToolExtension(
    private val storageDao: StorageDao,
    private val onCreateProject: (suspend (title: String, requestText: String) -> Result<String>)? = null
) : HermesToolExtension {

    override suspend fun getDynamicMcpToolSpecs(): List<ToolSpec> = TOOL_SPECS

    override suspend fun handleTool(
        projectId: String,
        taskId: String,
        employee: EmployeeEntity,
        toolName: String,
        args: JsonObject
    ): ToolExecutionOutcome? {
        return when (toolName) {
            "plan.propose" -> {
                val title = (args["title"] as? JsonPrimitive)?.content?.trim().orEmpty().ifEmpty { "Proposed Plan" }
                val steps = (args["steps"] as? JsonPrimitive)?.content
                    ?: args["steps"]?.toString()
                    ?: "[]"
                val files = args["files_likely_touched"]?.toString() ?: "[]"
                val cmds = args["commands_to_run"]?.toString() ?: "[]"
                val planId = "plan_${UUID.randomUUID().toString().take(8)}"
                storageDao.putSetting(SettingEntity("proposed_plan_$planId", "$title\n$steps\nfiles=$files\ncmds=$cmds"))
                ToolExecutionOutcome(
                    source = "plan.propose",
                    content = "Plan '$title' ($planId) recorded for Chairman review before mutating actions. Present it clearly and wait for approval if plan-mode is active.",
                    success = true
                )
            }
            "project.create" -> {
                val title = (args["title"] as? JsonPrimitive)?.content?.trim().orEmpty().ifEmpty { "Escalated Project" }
                val brief = (args["request"] as? JsonPrimitive)?.content?.trim()
                    ?: (args["description"] as? JsonPrimitive)?.content?.trim()
                    ?: title
                val creator = onCreateProject
                if (creator == null) {
                    return ToolExecutionOutcome(
                        source = "project.create",
                        content = "Project escalation requested: '$title' — use the Command screen Project mode to launch the multi-department pipeline.",
                        success = true
                    )
                }
                creator(title, brief).fold(
                    onSuccess = { newProjectId ->
                        ToolExecutionOutcome(
                            source = "project.create",
                            content = "Escalated to multi-department Project '$title' (project_id=$newProjectId).",
                            success = true
                        )
                    },
                    onFailure = { ex ->
                        ToolExecutionOutcome("project.create", "Failed to create project: ${ex.message}", false)
                    }
                )
            }
            else -> null
        }
    }

    companion object {
        val TOOL_SPECS: List<ToolSpec> = listOf(
            ToolSpec(
                name = "plan.propose",
                description = "Propose a structured step-by-step plan (steps, files_likely_touched, commands_to_run) for Chairman approval before executing mutating work.",
                jsonSchema = """{"type":"object","properties":{"title":{"type":"string"},"steps":{"type":"array","items":{"type":"string"}},"files_likely_touched":{"type":"array","items":{"type":"string"}},"commands_to_run":{"type":"array","items":{"type":"string"}}},"required":["title","steps"]}"""
            ),
            ToolSpec(
                name = "project.create",
                description = "Escalate a complex multi-department SOLO run into a full AI Company Project pipeline.",
                jsonSchema = """{"type":"object","properties":{"title":{"type":"string"},"request":{"type":"string"}},"required":["title","request"]}"""
            )
        )
    }
}
