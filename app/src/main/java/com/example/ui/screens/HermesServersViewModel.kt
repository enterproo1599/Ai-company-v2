package com.example.ui.screens

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.data.hermes.HermesCapabilities
import com.example.data.hermes.HermesJob
import com.example.data.hermes.HermesServerRegistry
import com.example.data.hermes.HermesServerTestReport
import com.example.data.room.entity.HermesServerEntity
import com.example.data.security.ProviderUrlValidator
import com.example.data.security.UrlValidationStatus
import com.example.domain.engine.SkillManager
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.io.File

data class HermesRecipe(
    val id: String,
    val title: String,
    val summary: String,
    val commandOrTemplate: String,
    val experimentalWarning: String? = null
)

data class HermesServerRowUi(
    val entity: HermesServerEntity,
    val maskedKeyPreview: String,
    val urlStatus: UrlValidationStatus,
    val lastReport: HermesServerTestReport? = null,
    val capabilities: HermesCapabilities? = null,
    val jobs: List<HermesJob> = emptyList()
)

data class HermesServersUiState(
    val servers: List<HermesServerRowUi> = emptyList(),
    val isTestingServerId: String? = null,
    val statusMessage: String? = null,
    val errorMessage: String? = null,
    val exportedZipPath: String? = null,
    val recipes: List<HermesRecipe> = DEFAULT_RECIPES
) {
    companion object {
        val DEFAULT_RECIPES: List<HermesRecipe> = listOf(
            HermesRecipe(
                id = "docker_vps",
                title = "1. Docker on VPS / Home PC (Recommended)",
                summary = "Run the official NousResearch Hermes Agent API Server container behind HTTPS or Tailscale and set your API key.",
                commandOrTemplate = """
                    docker run -d --name hermes-agent \
                      -p 8642:8642 \
                      -e HERMES_API_KEY="change-me-strong-token" \
                      -v hermes_data:/root/.hermes \
                      ghcr.io/nousresearch/hermes-agent:latest api-server --host 0.0.0.0 --port 8642
                """.trimIndent()
            ),
            HermesRecipe(
                id = "termux_local",
                title = "2. Same Phone via Termux (Experimental)",
                summary = "Install Hermes CLI + API server directly inside Termux on this device.",
                commandOrTemplate = """
                    pkg install -y python git && pip install -U hermes-agent
                    export HERMES_API_KEY="local-device-token"
                    hermes gateway api-server --host 127.0.0.1 --port 8642
                """.trimIndent(),
                experimentalWarning = "Experimental: verify the install works on your device; Android may kill background Termux processes."
            ),
            HermesRecipe(
                id = "existing_url",
                title = "3. Existing Hermes Server URL",
                summary = "Connect to any already running Hermes API Server over HTTPS (or localhost/LAN http:// with warning).",
                commandOrTemplate = "https://hermes.example.com"
            )
        )
    }
}

class HermesServersViewModel(
    private val serverRegistry: HermesServerRegistry,
    private val skillManager: SkillManager,
    private val exportDir: File? = null
) : ViewModel() {

    private val _uiState = MutableStateFlow(HermesServersUiState())
    val uiState: StateFlow<HermesServersUiState> = _uiState.asStateFlow()

    private val reportsByServer = mutableMapOf<String, HermesServerTestReport>()
    private val jobsByServer = mutableMapOf<String, List<HermesJob>>()

    init {
        viewModelScope.launch {
            serverRegistry.observeServers().collect { entities ->
                val maskedById = entities.associate { e ->
                    e.id to (serverRegistry.getMaskedTokenPreview(e) ?: "None")
                }
                _uiState.update { state ->
                    state.copy(
                        servers = entities.map { entity ->
                            val rep = reportsByServer[entity.id]
                            HermesServerRowUi(
                                entity = entity,
                                maskedKeyPreview = maskedById[entity.id] ?: "None",
                                urlStatus = ProviderUrlValidator.validateBaseUrl(entity.baseUrl),
                                lastReport = rep,
                                capabilities = rep?.capabilities,
                                jobs = jobsByServer[entity.id].orEmpty()
                            )
                        }
                    )
                }
            }
        }
    }

    fun saveServer(existingId: String? = null, name: String, baseUrl: String, apiKey: String) {
        viewModelScope.launch {
            val res = serverRegistry.saveServer(
                existingId = existingId,
                name = name,
                baseUrl = baseUrl,
                plainToken = apiKey.takeIf { it.isNotBlank() },
                enabled = true
            )
            res.fold(
                onSuccess = { saved ->
                    _uiState.update {
                        it.copy(
                            statusMessage = "Saved Hermes server '${saved.name}' (${saved.baseUrl}).",
                            errorMessage = null
                        )
                    }
                },
                onFailure = { ex ->
                    _uiState.update {
                        it.copy(errorMessage = ex.message ?: "Failed to save Hermes server.")
                    }
                }
            )
        }
    }

    fun testServer(serverId: String) {
        viewModelScope.launch {
            _uiState.update { it.copy(isTestingServerId = serverId, errorMessage = null) }
            val report = serverRegistry.testConnection(serverId)
            reportsByServer[serverId] = report
            if (report.reachable && report.capabilities?.supportsJobs == true) {
                val server = serverRegistry.getServer(serverId)
                if (server != null) {
                    val jobsRes = serverRegistry.clientFor(server).listJobs()
                    if (jobsRes.isSuccess) {
                        jobsByServer[serverId] = jobsRes.getOrDefault(emptyList())
                    }
                }
            }
            _uiState.update { state ->
                state.copy(
                    isTestingServerId = null,
                    statusMessage = if (report.reachable) report.statusMessage else null,
                    errorMessage = if (!report.reachable) report.statusMessage else null,
                    servers = state.servers.map { row ->
                        if (row.entity.id == serverId) {
                            row.copy(
                                lastReport = report,
                                capabilities = report.capabilities,
                                jobs = jobsByServer[serverId].orEmpty()
                            )
                        } else row
                    }
                )
            }
        }
    }

    fun toggleEnabled(serverId: String, enabled: Boolean) {
        viewModelScope.launch {
            serverRegistry.setServerEnabled(serverId, enabled)
        }
    }

    fun deleteServer(serverId: String) {
        viewModelScope.launch {
            reportsByServer.remove(serverId)
            jobsByServer.remove(serverId)
            serverRegistry.deleteServer(serverId)
            _uiState.update { it.copy(statusMessage = "Removed Hermes server.") }
        }
    }

    fun exportSkillsZip() {
        viewModelScope.launch {
            runCatching {
                val bytes = skillManager.exportAllSkillsZip()
                val dir = exportDir ?: File(System.getProperty("java.io.tmpdir") ?: "/tmp")
                dir.mkdirs()
                val outFile = File(dir, "ai_company_hermes_skills.zip")
                outFile.writeBytes(bytes)
                outFile
            }.fold(
                onSuccess = { outFile ->
                    _uiState.update {
                        it.copy(
                            exportedZipPath = outFile.absolutePath,
                            statusMessage = "Exported SKILL.md zip to ${outFile.absolutePath}. Unzip into ~/.hermes/skills/ on your Hermes host.",
                            errorMessage = null
                        )
                    }
                },
                onFailure = { ex ->
                    _uiState.update { it.copy(errorMessage = "Skill export failed: ${ex.message}") }
                }
            )
        }
    }

    fun importSkillsZip(zipBytes: ByteArray) {
        viewModelScope.launch {
            val results = runCatching { skillManager.importFromZipBytes(zipBytes) }
                .getOrElse { ex ->
                    _uiState.update { it.copy(errorMessage = "Import failed: ${ex.message}") }
                    return@launch
                }
            val importedCount = results.count { it.isSuccess }
            val rejectedCount = results.count { it.isFailure }
            _uiState.update {
                it.copy(
                    statusMessage = "Imported $importedCount Hermes skill(s) cleanly ($rejectedCount rejected by ThreatScanner/validation).",
                    errorMessage = null
                )
            }
        }
    }
}
