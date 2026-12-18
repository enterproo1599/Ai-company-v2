package com.example.domain.usecases

import com.example.data.room.dao.OrganizationDao
import com.example.data.room.dao.ProjectDao
import com.example.domain.models.ModelRoute
import com.example.domain.models.ProviderType
import com.example.domain.models.RoutingProfile
import com.example.domain.repository.ProviderRepository
import com.example.domain.repository.ProviderWithDetails
import kotlinx.coroutines.flow.first

sealed class SlashCommandOutcome {
    data object NotACommand : SlashCommandOutcome()
    data class Handled(
        val message: String,
        val canUndo: Boolean = false,
        val matchedRoute: ModelRoute? = null
    ) : SlashCommandOutcome()
    data class Error(val message: String) : SlashCommandOutcome()
}

enum class SlashCommandContext {
    COMMAND_DESK,
    EMPLOYEE_DM,
    PLAYGROUND
}

/**
 * Parses and executes `/model` and `/switch` live routing commands across
 * Command Desk, Employee DM, and Playground without creating spurious projects or billable LLM calls.
 */
class RoutingSlashCommandHandler(
    private val providerRouter: ProviderRouter,
    private val providerRepository: ProviderRepository,
    private val organizationDao: OrganizationDao,
    private val projectDao: ProjectDao? = null
) {

    fun isRoutingSlashCommand(rawInput: String): Boolean {
        val trimmed = rawInput.trim()
        return trimmed.equals("/model", ignoreCase = true) ||
            trimmed.startsWith("/model ", ignoreCase = true) ||
            trimmed.equals("/switch", ignoreCase = true) ||
            trimmed.startsWith("/switch ", ignoreCase = true) ||
            trimmed.equals("/profile", ignoreCase = true) ||
            trimmed.startsWith("/profile ", ignoreCase = true) ||
            trimmed.equals("/route", ignoreCase = true) ||
            trimmed.startsWith("/route ", ignoreCase = true)
    }

    suspend fun handleIfCommand(
        rawInput: String,
        context: SlashCommandContext,
        activeEmployeeId: String? = null,
        activeProjectId: String? = null,
        onPlaygroundRouteSelected: (suspend (providerId: String, modelId: String) -> Unit)? = null
    ): SlashCommandOutcome {
        if (!isRoutingSlashCommand(rawInput)) return SlashCommandOutcome.NotACommand

        val tokens = tokenize(rawInput.trim())
        if (tokens.isEmpty()) return SlashCommandOutcome.NotACommand
        val cmd = tokens[0].lowercase()
        val args = tokens.drop(1)

        val providers = providerRepository.observeProviders().first()
            .filter { it.provider.enabled && it.provider.type != ProviderType.VIDEO_ENDPOINT }

        return when (cmd) {
            "/model" -> handleModelCommand(args, providers, context, activeEmployeeId, onPlaygroundRouteSelected)
            "/switch", "/route" -> handleSwitchCommand(args, providers, activeProjectId)
            "/profile" -> {
                val target = args.firstOrNull()
                if (target.isNullOrBlank()) {
                    val active = providerRouter.getRoutingProfile()
                    SlashCommandOutcome.Handled("Active routing profile: ${active.labelEn} (${active.id}). Use /profile <balanced|quality|cost|local>")
                } else {
                    handleSwitchCommand(listOf("profile", target), providers, activeProjectId)
                }
            }
            else -> SlashCommandOutcome.NotACommand
        }
    }

    private suspend fun handleModelCommand(
        args: List<String>,
        providers: List<ProviderWithDetails>,
        context: SlashCommandContext,
        activeEmployeeId: String?,
        onPlaygroundRouteSelected: (suspend (providerId: String, modelId: String) -> Unit)?
    ): SlashCommandOutcome {
        if (args.isEmpty()) {
            val snap = providerRouter.observeLiveSnapshot().first()
            val defLabel = snap.defaultRoute?.let { "${snap.defaultProviderName}:${it.modelId}" } ?: "Not set"
            val available = providers.flatMap { p ->
                p.models.map { "${p.provider.name}:${it.entity.modelId}" }
            }.take(8).joinToString(", ")
            return SlashCommandOutcome.Handled(
                message = "Active profile: ${snap.activeProfile.labelEn} | Default: $defLabel" +
                    if (available.isNotEmpty()) "\nAvailable: $available\nUsage: /model <modelId> or /switch <default|utility|dept|emp|project|profile|all|reset|undo> ..." else ""
            )
        }

        val query = args.joinToString(" ")
        val matched = resolveModelQuery(query, providers)
            ?: return SlashCommandOutcome.Error("No enabled model matched '$query'. Configure or fetch models in Settings first.")

        return when (context) {
            SlashCommandContext.COMMAND_DESK -> {
                providerRouter.setDefaultRoute(matched.first.provider.id, matched.second)
                SlashCommandOutcome.Handled(
                    message = "Switched Company Default to ${matched.first.provider.name} / ${matched.second}",
                    canUndo = true,
                    matchedRoute = ModelRoute(matched.first.provider.id, matched.second)
                )
            }
            SlashCommandContext.EMPLOYEE_DM -> {
                val empId = activeEmployeeId
                    ?: return SlashCommandOutcome.Error("No active specialist selected for /model.")
                providerRouter.setEmployeeRoute(empId, matched.first.provider.id, matched.second)
                SlashCommandOutcome.Handled(
                    message = "Switched specialist model to ${matched.first.provider.name} / ${matched.second}",
                    canUndo = true,
                    matchedRoute = ModelRoute(matched.first.provider.id, matched.second)
                )
            }
            SlashCommandContext.PLAYGROUND -> {
                onPlaygroundRouteSelected?.invoke(matched.first.provider.id, matched.second)
                SlashCommandOutcome.Handled(
                    message = "Playground active model set to ${matched.first.provider.name} / ${matched.second}",
                    canUndo = false,
                    matchedRoute = ModelRoute(matched.first.provider.id, matched.second)
                )
            }
        }
    }

    private suspend fun handleSwitchCommand(
        args: List<String>,
        providers: List<ProviderWithDetails>,
        activeProjectId: String?
    ): SlashCommandOutcome {
        if (args.isEmpty()) {
            return SlashCommandOutcome.Handled(
                message = "Usage:\n" +
                    "/switch default <model>\n" +
                    "/switch utility <model>\n" +
                    "/switch dept <deptNameOrId> <model>\n" +
                    "/switch emp <empNameOrId> <model>\n" +
                    "/switch project [projectId] <model>\n" +
                    "/switch profile <balanced|quality|cost|local>\n" +
                    "/switch all <model>\n" +
                    "/switch reset | /switch undo"
            )
        }

        return when (val scope = args[0].lowercase()) {
            "undo" -> {
                providerRouter.undoLastSwitch().fold(
                    onSuccess = { msg -> SlashCommandOutcome.Handled(msg, canUndo = false) },
                    onFailure = { ex -> SlashCommandOutcome.Error(ex.message ?: "Nothing to undo") }
                )
            }
            "reset" -> {
                val count = providerRouter.resetAllOverrides()
                SlashCommandOutcome.Handled(
                    message = "Reset $count scope overrides back to company defaults.",
                    canUndo = true
                )
            }
            "profile" -> {
                val target = args.getOrNull(1)
                    ?: return SlashCommandOutcome.Error("Specify profile: balanced, quality, cost, or local.")
                val profile = when (target.lowercase()) {
                    "balanced" -> RoutingProfile.BALANCED
                    "quality", "quality_first" -> RoutingProfile.QUALITY_FIRST
                    "cost", "cost_saver", "cheap" -> RoutingProfile.COST_SAVER
                    "local", "speed", "speed_local", "fast" -> RoutingProfile.SPEED_LOCAL
                    else -> RoutingProfile.fromId(target)
                }
                providerRouter.setRoutingProfile(profile)
                SlashCommandOutcome.Handled("Routing profile switched to ${profile.labelEn}.")
            }
            "default" -> {
                val query = args.drop(1).joinToString(" ")
                val matched = resolveModelQuery(query, providers)
                    ?: return SlashCommandOutcome.Error("Model '$query' not found among enabled providers.")
                providerRouter.setDefaultRoute(matched.first.provider.id, matched.second)
                SlashCommandOutcome.Handled(
                    message = "Default route -> ${matched.first.provider.name} / ${matched.second}",
                    canUndo = true,
                    matchedRoute = ModelRoute(matched.first.provider.id, matched.second)
                )
            }
            "utility" -> {
                val query = args.drop(1).joinToString(" ")
                val matched = resolveModelQuery(query, providers)
                    ?: return SlashCommandOutcome.Error("Model '$query' not found among enabled providers.")
                providerRouter.setUtilityRoute(matched.first.provider.id, matched.second)
                SlashCommandOutcome.Handled(
                    message = "Utility route -> ${matched.first.provider.name} / ${matched.second}",
                    canUndo = true,
                    matchedRoute = ModelRoute(matched.first.provider.id, matched.second)
                )
            }
            "all" -> {
                val query = args.drop(1).joinToString(" ")
                val matched = resolveModelQuery(query, providers)
                    ?: return SlashCommandOutcome.Error("Model '$query' not found among enabled providers.")
                val count = providerRouter.applyToAllActiveEmployees(matched.first.provider.id, matched.second)
                SlashCommandOutcome.Handled(
                    message = "Applied ${matched.second} to $count active specialists.",
                    canUndo = true,
                    matchedRoute = ModelRoute(matched.first.provider.id, matched.second)
                )
            }
            "dept", "department" -> {
                val deptQuery = args.getOrNull(1)
                    ?: return SlashCommandOutcome.Error("Usage: /switch dept <department> <model>")
                val modelQuery = args.drop(2).joinToString(" ")
                if (modelQuery.isBlank()) {
                    return SlashCommandOutcome.Error("Usage: /switch dept <department> <model>")
                }
                val depts = organizationDao.getAllDepartments()
                val dept = depts.firstOrNull {
                    it.id.equals(deptQuery, ignoreCase = true) ||
                        it.id.contains(deptQuery, ignoreCase = true) ||
                        it.name.contains(deptQuery, ignoreCase = true) ||
                        it.nameAr.contains(deptQuery, ignoreCase = true)
                } ?: return SlashCommandOutcome.Error("Department '$deptQuery' not found.")
                val matched = resolveModelQuery(modelQuery, providers)
                    ?: return SlashCommandOutcome.Error("Model '$modelQuery' not found.")
                providerRouter.setDepartmentRoute(dept.id, matched.first.provider.id, matched.second)
                SlashCommandOutcome.Handled(
                    message = "Department ${dept.name} -> ${matched.first.provider.name} / ${matched.second}",
                    canUndo = true,
                    matchedRoute = ModelRoute(matched.first.provider.id, matched.second)
                )
            }
            "emp", "employee", "specialist" -> {
                val empQuery = args.getOrNull(1)
                    ?: return SlashCommandOutcome.Error("Usage: /switch emp <nameOrId> <model>")
                val modelQuery = args.drop(2).joinToString(" ")
                if (modelQuery.isBlank()) {
                    return SlashCommandOutcome.Error("Usage: /switch emp <nameOrId> <model>")
                }
                val emps = organizationDao.getAllEmployees()
                val emp = emps.firstOrNull {
                    it.id.equals(empQuery, ignoreCase = true) ||
                        it.id.contains(empQuery, ignoreCase = true) ||
                        it.name.contains(empQuery, ignoreCase = true) ||
                        it.nameAr.contains(empQuery, ignoreCase = true) ||
                        it.title.contains(empQuery, ignoreCase = true)
                } ?: return SlashCommandOutcome.Error("Specialist '$empQuery' not found.")
                val matched = resolveModelQuery(modelQuery, providers)
                    ?: return SlashCommandOutcome.Error("Model '$modelQuery' not found.")
                providerRouter.setEmployeeRoute(emp.id, matched.first.provider.id, matched.second)
                SlashCommandOutcome.Handled(
                    message = "${emp.name} -> ${matched.first.provider.name} / ${matched.second}",
                    canUndo = true,
                    matchedRoute = ModelRoute(matched.first.provider.id, matched.second)
                )
            }
            "project" -> {
                if (args.size == 2 && !activeProjectId.isNullOrBlank()) {
                    val matched = resolveModelQuery(args[1], providers)
                        ?: return SlashCommandOutcome.Error("Model '${args[1]}' not found.")
                    providerRouter.setProjectRoute(activeProjectId, matched.first.provider.id, matched.second)
                    SlashCommandOutcome.Handled(
                        message = "Active project -> ${matched.first.provider.name} / ${matched.second}",
                        canUndo = true,
                        matchedRoute = ModelRoute(matched.first.provider.id, matched.second)
                    )
                } else {
                    val projQuery = args.getOrNull(1)
                        ?: return SlashCommandOutcome.Error("Usage: /switch project [projectId] <model>")
                    val modelQuery = args.drop(2).joinToString(" ")
                    if (modelQuery.isBlank()) {
                        return SlashCommandOutcome.Error("Usage: /switch project [projectId] <model>")
                    }
                    val projects = projectDao?.getAllProjects().orEmpty()
                    val resolvedProjId = projects.firstOrNull {
                        it.id.equals(projQuery, ignoreCase = true) || it.title.contains(projQuery, ignoreCase = true)
                    }?.id ?: projQuery
                    val matched = resolveModelQuery(modelQuery, providers)
                        ?: return SlashCommandOutcome.Error("Model '$modelQuery' not found.")
                    providerRouter.setProjectRoute(resolvedProjId, matched.first.provider.id, matched.second)
                    SlashCommandOutcome.Handled(
                        message = "Project $resolvedProjId -> ${matched.first.provider.name} / ${matched.second}",
                        canUndo = true,
                        matchedRoute = ModelRoute(matched.first.provider.id, matched.second)
                    )
                }
            }
            else -> SlashCommandOutcome.Error("Unknown /switch scope '$scope'. Use default, utility, dept, emp, project, profile, all, reset, or undo.")
        }
    }

    internal fun resolveModelQuery(
        rawQuery: String,
        providers: List<ProviderWithDetails>
    ): Pair<ProviderWithDetails, String>? {
        val clean = rawQuery.trim()
        if (clean.isEmpty()) return null

        // Check explicit provider:model syntax (only treat ':' before '/' as provider separator if left side matches provider)
        val colonIdx = clean.indexOf(':')
        if (colonIdx > 0 && colonIdx < clean.length - 1) {
            val provPart = clean.substring(0, colonIdx).trim()
            val modelPart = clean.substring(colonIdx + 1).trim()
            val matchedProv = providers.firstOrNull {
                it.provider.id.equals(provPart, ignoreCase = true) ||
                    it.provider.name.equals(provPart, ignoreCase = true) ||
                    it.provider.name.contains(provPart, ignoreCase = true) ||
                    it.provider.type.name.equals(provPart, ignoreCase = true)
            }
            if (matchedProv != null) {
                val exactModel = matchedProv.models.firstOrNull {
                    it.entity.modelId.equals(modelPart, ignoreCase = true)
                }?.entity?.modelId
                val partialModel = matchedProv.models.firstOrNull {
                    it.entity.modelId.contains(modelPart, ignoreCase = true)
                }?.entity?.modelId
                return matchedProv to (exactModel ?: partialModel ?: modelPart)
            }
        }

        // Exact model ID match
        providers.forEach { p ->
            p.models.firstOrNull { it.entity.modelId.equals(clean, ignoreCase = true) }?.let {
                return p to it.entity.modelId
            }
        }
        // Suffix match (e.g. llama-3.3-70b matches meta/llama-3.3-70b-instruct)
        providers.forEach { p ->
            p.models.firstOrNull { it.entity.modelId.endsWith("/$clean", ignoreCase = true) }?.let {
                return p to it.entity.modelId
            }
        }
        // Contains match
        providers.forEach { p ->
            p.models.firstOrNull { it.entity.modelId.contains(clean, ignoreCase = true) }?.let {
                return p to it.entity.modelId
            }
        }
        return null
    }

    private fun tokenize(input: String): List<String> {
        val result = mutableListOf<String>()
        val current = StringBuilder()
        var inQuotes = false
        for (ch in input) {
            when {
                ch == '"' -> inQuotes = !inQuotes
                ch.isWhitespace() && !inQuotes -> {
                    if (current.isNotEmpty()) {
                        result.add(current.toString())
                        current.clear()
                    }
                }
                else -> current.append(ch)
            }
        }
        if (current.isNotEmpty()) result.add(current.toString())
        return result
    }
}
