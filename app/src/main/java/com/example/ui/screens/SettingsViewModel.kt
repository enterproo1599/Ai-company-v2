package com.example.ui.screens

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.data.room.AppDatabase
import com.example.data.room.entity.KnowledgeDocEntity
import com.example.data.room.entity.SettingEntity
import com.example.data.security.KeyVault
import com.example.data.tools.FileReaders
import com.example.data.tools.KnowledgeBaseManager
import com.example.data.tools.KnowledgeSearchHit
import com.example.data.tools.SearchProviderKind
import com.example.data.tools.WebReaderTool
import com.example.data.tools.WebSearchTool
import com.example.domain.models.CompanyLimitsConfig
import com.example.domain.models.ProjectStatus
import com.example.domain.models.ProviderCapabilities
import com.example.domain.models.ProviderType
import com.example.domain.repository.ModelSelection
import com.example.domain.repository.ProviderRepository
import com.example.domain.repository.ProviderWithDetails
import com.example.domain.usecases.CompanyPortabilityManager
import com.example.service.BackgroundExecutionController
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

import com.example.data.bridge.TelegramGatewayClient
import com.example.data.bridge.TermuxBridgeClient
import com.example.data.mcp.McpToolRegistryAdapter
import com.example.data.room.entity.McpServerEntity
import com.example.data.room.entity.MountedFolderEntity
import com.example.data.tools.DeviceFileTools
import com.example.data.tools.RoleScopedToolExecutor
import com.example.domain.engine.HermesMemoryEngine
import com.example.domain.engine.SkillManager

data class ToolsSettingsState(
    val searchKind: SearchProviderKind = SearchProviderKind.TAVILY,
    val searchKeyMask: String? = null,
    val allowPrivateUrls: Boolean = false,
    val knowledgeDocs: List<KnowledgeDocEntity> = emptyList(),
    val kbSearchResults: List<KnowledgeSearchHit> = emptyList()
)

data class HermesSettingsState(
    val hermesBrainEnabled: Boolean = true,
    val skillsEnabled: Boolean = true,
    val autoSkillCreate: Boolean = true,
    val memoryNudgeEnabled: Boolean = true,
    val mcpEnabled: Boolean = true,
    val mountedFolders: List<MountedFolderEntity> = emptyList(),
    val requireDeviceWriteApproval: Boolean = false,
    val mcpServers: List<McpServerEntity> = emptyList(),
    val termuxEnabled: Boolean = false,
    val termuxRequireApproval: Boolean = false,
    val termuxMode: String = "INTERNAL",
    val termuxInstalled: Boolean = false,
    val bridgeUrl: String = TermuxBridgeClient.DEFAULT_BRIDGE_URL,
    val termuxAllowlist: String = TermuxBridgeClient.DEFAULT_ALLOWLIST,
    val bridgeTokenMask: String? = null,
    val telegramEnabled: Boolean = false,
    val telegramAllowedChats: String = "",
    val telegramTokenMask: String? = null
)

data class ProviderDashboardState(
    val providers: List<ProviderWithDetails> = emptyList(),
    val defaultModel: ModelSelection = ModelSelection(),
    val utilityModel: ModelSelection = ModelSelection(),
    val totalSpendUsd: Double = 0.0,
    val totalTokens: Long = 0L,
    val isBusy: Boolean = false,
    val toolsState: ToolsSettingsState = ToolsSettingsState(),
    val limitsConfig: CompanyLimitsConfig = CompanyLimitsConfig(),
    val hermesState: HermesSettingsState = HermesSettingsState()
)

class SettingsViewModel(
    private val providerRepository: ProviderRepository,
    private val database: AppDatabase? = null,
    private val keyVault: KeyVault? = null,
    private val knowledgeBaseManager: KnowledgeBaseManager? = null,
    private val fileReaders: FileReaders? = null,
    private val portabilityManager: CompanyPortabilityManager? = null,
    private val backgroundExecutionController: BackgroundExecutionController? = null,
    private val deviceFileTools: DeviceFileTools? = null,
    private val mcpAdapter: McpToolRegistryAdapter? = null,
    private val termuxBridgeClient: TermuxBridgeClient? = null,
    private val telegramGatewayClient: TelegramGatewayClient? = null
) : ViewModel() {

    private val busyFlag = MutableStateFlow(false)
    private val searchMaskFlow = MutableStateFlow<String?>(null)
    private val bridgeMaskFlow = MutableStateFlow<String?>(null)
    private val telegramMaskFlow = MutableStateFlow<String?>(null)
    private val kbResultsFlow = MutableStateFlow<List<KnowledgeSearchHit>>(emptyList())
    private val limitsFlow = MutableStateFlow(CompanyLimitsConfig())
    private val hermesConfigSnapshotFlow = MutableStateFlow(HermesSettingsState())
    private val _events = MutableSharedFlow<String>()
    val events = _events.asSharedFlow()

    init {
        viewModelScope.launch {
            if (keyVault != null) {
                searchMaskFlow.value = keyVault.getMaskedPreview(WebSearchTool.SEARCH_KEY_ALIAS)
                bridgeMaskFlow.value = keyVault.getMaskedPreview(TermuxBridgeClient.ALIAS_BRIDGE_TOKEN)
                telegramMaskFlow.value = keyVault.getMaskedPreview(TelegramGatewayClient.ALIAS_TELEGRAM_TOKEN)
            }
            refreshLimits()
            refreshHermesSettings()
        }
    }

    private suspend fun refreshLimits() {
        val dao = database?.storageDao() ?: return
        limitsFlow.value = CompanyLimitsConfig.load(dao)
    }

    private suspend fun refreshHermesSettings() {
        val dao = database?.storageDao() ?: return
        hermesConfigSnapshotFlow.value = HermesSettingsState(
            hermesBrainEnabled = dao.getSetting(RoleScopedToolExecutor.KEY_HERMES_BRAIN_ENABLED) != "false",
            skillsEnabled = dao.getSetting(SkillManager.KEY_SKILLS_ENABLED) != "false",
            autoSkillCreate = dao.getSetting(SkillManager.KEY_AUTO_SKILL_CREATE) != "false",
            memoryNudgeEnabled = dao.getSetting(HermesMemoryEngine.KEY_MEMORY_NUDGE_ENABLED) != "false",
            mcpEnabled = dao.getSetting(McpToolRegistryAdapter.KEY_MCP_ENABLED) != "false",
            requireDeviceWriteApproval = dao.getSetting(RoleScopedToolExecutor.KEY_REQUIRE_DEVICE_WRITE_APPROVAL) == "true",
            termuxEnabled = dao.getSetting(RoleScopedToolExecutor.KEY_TERMUX_ENABLED) != "false",
            termuxRequireApproval = dao.getSetting(TermuxBridgeClient.KEY_TERMUX_REQUIRE_APPROVAL) == "true",
            termuxMode = dao.getSetting(TermuxBridgeClient.KEY_TERMUX_MODE)?.ifBlank { null } ?: "INTERNAL",
            termuxInstalled = termuxBridgeClient?.isTermuxInstalled() == true,
            bridgeUrl = dao.getSetting(TermuxBridgeClient.KEY_BRIDGE_URL)?.ifBlank { null } ?: TermuxBridgeClient.DEFAULT_BRIDGE_URL,
            termuxAllowlist = dao.getSetting(TermuxBridgeClient.KEY_TERMUX_ALLOWLIST)?.ifBlank { null } ?: TermuxBridgeClient.DEFAULT_ALLOWLIST,
            telegramEnabled = dao.getSetting(TelegramGatewayClient.KEY_TELEGRAM_ENABLED) == "true",
            telegramAllowedChats = dao.getSetting(TelegramGatewayClient.KEY_TELEGRAM_ALLOWED_CHATS).orEmpty()
        )
    }

    private val hermesStateFlow: StateFlow<HermesSettingsState> = combine(
        hermesConfigSnapshotFlow,
        database?.hermesDao()?.observeMountedFolders() ?: flowOf(emptyList()),
        database?.hermesDao()?.observeMcpServers() ?: flowOf(emptyList()),
        bridgeMaskFlow,
        telegramMaskFlow
    ) { cfg, folders, servers, bridgeMask, tgMask ->
        cfg.copy(
            mountedFolders = folders,
            mcpServers = servers,
            bridgeTokenMask = bridgeMask,
            telegramTokenMask = tgMask
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000),
        initialValue = HermesSettingsState()
    )

    private val toolsStateFlow: StateFlow<ToolsSettingsState> = combine(
        database?.storageDao()?.observeSetting(WebSearchTool.KEY_SEARCH_PROVIDER) ?: flowOf(null),
        searchMaskFlow,
        database?.storageDao()?.observeSetting(WebReaderTool.KEY_ALLOW_PRIVATE_URLS) ?: flowOf(null),
        knowledgeBaseManager?.observeDocs() ?: flowOf(emptyList()),
        kbResultsFlow
    ) { kindRaw, mask, allowPrivateRaw, docs, results ->
        ToolsSettingsState(
            searchKind = SearchProviderKind.fromId(kindRaw),
            searchKeyMask = mask,
            allowPrivateUrls = allowPrivateRaw == "true",
            knowledgeDocs = docs,
            kbSearchResults = results
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000),
        initialValue = ToolsSettingsState()
    )

    val dashboardState: StateFlow<ProviderDashboardState> = combine(
        providerRepository.observeProviders(),
        providerRepository.observeDefaultModel(),
        providerRepository.observeUtilityModel(),
        providerRepository.observeTotalSpendUsd(),
        database?.storageDao()?.observeTotalTokens() ?: flowOf(0L),
        busyFlag,
        toolsStateFlow,
        limitsFlow,
        hermesStateFlow
    ) { values ->
        @Suppress("UNCHECKED_CAST")
        val providers = values[0] as List<ProviderWithDetails>
        val defaultModel = values[1] as ModelSelection
        val utilityModel = values[2] as ModelSelection
        val spend = values[3] as Double
        val tokens = values[4] as Long
        val busy = values[5] as Boolean
        val tools = values[6] as ToolsSettingsState
        val limits = values[7] as CompanyLimitsConfig
        val hermes = values[8] as HermesSettingsState
        ProviderDashboardState(
            providers = providers,
            defaultModel = defaultModel,
            utilityModel = utilityModel,
            totalSpendUsd = spend,
            totalTokens = tokens,
            isBusy = busy,
            toolsState = tools,
            limitsConfig = limits,
            hermesState = hermes
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000),
        initialValue = ProviderDashboardState()
    )

    fun saveProvider(
        existingId: String?,
        type: ProviderType,
        name: String,
        baseUrl: String,
        plainApiKey: String?,
        enabled: Boolean,
        initialModelId: String?
    ) {
        viewModelScope.launch {
            busyFlag.value = true
            val result = providerRepository.saveProvider(
                existingId = existingId,
                type = type,
                name = name,
                baseUrl = baseUrl,
                plainApiKey = plainApiKey,
                enabled = enabled,
                initialModelId = initialModelId
            )
            busyFlag.value = false
            result.onFailure { ex ->
                _events.emit(ex.message ?: "Failed to save provider")
            }
        }
    }

    fun deleteProvider(providerId: String) {
        viewModelScope.launch { providerRepository.deleteProvider(providerId) }
    }

    fun toggleEnabled(providerId: String, enabled: Boolean) {
        viewModelScope.launch { providerRepository.toggleProviderEnabled(providerId, enabled) }
    }

    fun addProviderKey(providerId: String, label: String, plainApiKey: String) {
        viewModelScope.launch {
            val result = providerRepository.addProviderKey(providerId, label, plainApiKey)
            result.onSuccess { entry ->
                _events.emit("Added key '${entry.label}' (${entry.maskedPreview})")
            }.onFailure { ex ->
                _events.emit(ex.message ?: "Failed to add API key")
            }
        }
    }

    fun toggleProviderKey(providerId: String, keyId: String, enabled: Boolean) {
        viewModelScope.launch { providerRepository.toggleProviderKey(providerId, keyId, enabled) }
    }

    fun deleteProviderKey(providerId: String, keyId: String) {
        viewModelScope.launch {
            providerRepository.deleteProviderKey(providerId, keyId)
            _events.emit("Removed key from pool.")
        }
    }

    fun testConnection(providerId: String) {
        viewModelScope.launch {
            val result = providerRepository.testConnection(providerId)
            result.onSuccess { msg -> _events.emit(msg) }
            result.onFailure { ex -> _events.emit(ex.message ?: "Connection failed") }
        }
    }

    fun fetchModels(providerId: String) {
        viewModelScope.launch {
            busyFlag.value = true
            val result = providerRepository.fetchModels(providerId)
            busyFlag.value = false
            result.onSuccess { list -> _events.emit("Loaded ${list.size} models") }
            result.onFailure { ex -> _events.emit(ex.message ?: "Failed to load models") }
        }
    }

    fun saveModel(
        providerId: String,
        modelId: String,
        capabilities: ProviderCapabilities,
        inputPricePer1M: Double,
        outputPricePer1M: Double
    ) {
        viewModelScope.launch {
            providerRepository.saveModel(providerId, modelId, capabilities, inputPricePer1M, outputPricePer1M)
        }
    }

    fun deleteModel(modelEntityId: String) {
        viewModelScope.launch { providerRepository.deleteModel(modelEntityId) }
    }

    fun setDefaultModel(providerId: String, modelId: String) {
        viewModelScope.launch { providerRepository.setDefaultModel(providerId, modelId) }
    }

    fun setUtilityModel(providerId: String, modelId: String) {
        viewModelScope.launch { providerRepository.setUtilityModel(providerId, modelId) }
    }

    fun probeModelCapabilities(providerId: String, modelId: String, includeVision: Boolean = false) {
        viewModelScope.launch {
            busyFlag.value = true
            val result = providerRepository.probeModelCapabilities(providerId, modelId, includeVision)
            busyFlag.value = false
            result.onSuccess { updated ->
                val summary = updated.capabilities.probeSummary ?: "Capabilities verified"
                _events.emit("Probed $modelId: $summary")
            }.onFailure { ex ->
                _events.emit("Probe failed ($modelId): ${ex.message ?: "Unknown error"}")
            }
        }
    }

    fun saveSearchSettings(kind: SearchProviderKind, plainKey: String?) {
        viewModelScope.launch {
            database?.storageDao()?.putSetting(SettingEntity(WebSearchTool.KEY_SEARCH_PROVIDER, kind.id))
            if (!plainKey.isNullOrBlank() && keyVault != null) {
                keyVault.saveKey(WebSearchTool.SEARCH_KEY_ALIAS, plainKey.trim())
                searchMaskFlow.value = keyVault.getMaskedPreview(WebSearchTool.SEARCH_KEY_ALIAS)
            }
            _events.emit("Search settings updated (${kind.label}).")
        }
    }

    fun setAllowPrivateUrls(allow: Boolean) {
        viewModelScope.launch {
            database?.storageDao()?.putSetting(SettingEntity(WebReaderTool.KEY_ALLOW_PRIVATE_URLS, allow.toString()))
        }
    }

    fun uploadKnowledgeDocument(context: Context, uri: Uri) {
        viewModelScope.launch {
            val kb = knowledgeBaseManager ?: return@launch
            val readers = fileReaders ?: return@launch
            runCatching {
                val mime = context.contentResolver.getType(uri)
                val fileName = resolveFileName(context, uri)
                val bytes = context.contentResolver.openInputStream(uri)?.use { it.readBytes() }
                    ?: throw IllegalStateException("Could not open selected document.")
                val parsed = readers.readBytes(fileName, mime, bytes, context.cacheDir).getOrThrow()
                kb.ingestDocument(title = fileName, path = uri.toString(), rawText = parsed.text)
            }.onSuccess { doc ->
                _events.emit("Indexed '${doc.title}' into Knowledge Base.")
            }.onFailure { ex ->
                _events.emit(ex.message ?: "Failed to index document")
            }
        }
    }

    fun deleteKnowledgeDoc(docId: String) {
        viewModelScope.launch {
            knowledgeBaseManager?.deleteDocument(docId)
        }
    }

    fun searchKnowledge(query: String) {
        viewModelScope.launch {
            val kb = knowledgeBaseManager ?: return@launch
            kbResultsFlow.value = kb.search(query)
        }
    }

    fun saveLimits(config: CompanyLimitsConfig) {
        viewModelScope.launch {
            val dao = database?.storageDao() ?: return@launch
            CompanyLimitsConfig.saveLimits(dao, config)
            refreshLimits()
            _events.emit("Operational limits saved.")
        }
    }

    fun setCompanyPaused(paused: Boolean) {
        viewModelScope.launch {
            val db = database ?: return@launch
            db.storageDao().putSetting(
                SettingEntity(com.example.domain.engine.AgentTurnLoop.KEY_COMPANY_PAUSED, paused.toString())
            )
            db.storageDao().insertAuditLog(
                com.example.data.room.entity.AuditLogEntity(
                    id = java.util.UUID.randomUUID().toString(),
                    actor = "chairman",
                    action = if (paused) "COMPANY_PAUSED" else "COMPANY_RESUMED",
                    detail = if (paused) "Chairman paused all company execution." else "Chairman resumed company execution.",
                    createdAt = System.currentTimeMillis()
                )
            )
            refreshLimits()
            if (!paused && backgroundExecutionController != null) {
                db.projectDao().getProjectsByStatus(ProjectStatus.EXECUTING).forEach { proj ->
                    if (proj.planLocked) {
                        backgroundExecutionController.startProjectExecution(proj.id)
                    }
                }
            }
            _events.emit(if (paused) "Company execution paused." else "Company execution resumed.")
        }
    }

    fun setBiometricLock(enabled: Boolean) {
        viewModelScope.launch {
            val dao = database?.storageDao() ?: return@launch
            dao.putSetting(SettingEntity(CompanyLimitsConfig.KEY_BIOMETRIC_LOCK, enabled.toString()))
            dao.insertAuditLog(
                com.example.data.room.entity.AuditLogEntity(
                    id = java.util.UUID.randomUUID().toString(),
                    actor = "chairman",
                    action = if (enabled) "BIOMETRIC_LOCK_ENABLED" else "BIOMETRIC_LOCK_DISABLED",
                    detail = "Biometric lock ${if (enabled) "enabled" else "disabled"} by Chairman.",
                    createdAt = System.currentTimeMillis()
                )
            )
            refreshLimits()
            _events.emit(if (enabled) "Biometric lock enabled." else "Biometric lock disabled.")
        }
    }

    fun exportCompanyZip(context: Context, uri: Uri, keyPassphrase: String? = null) {
        viewModelScope.launch {
            val manager = portabilityManager ?: return@launch
            busyFlag.value = true
            val result = runCatching {
                context.contentResolver.openOutputStream(uri)?.use { os ->
                    manager.exportToZip(os, keyPassphrase).getOrThrow()
                } ?: throw IllegalStateException("Could not open destination ZIP stream.")
            }
            busyFlag.value = false
            result.onSuccess { summary ->
                val keyNote = if (summary.encryptedKeysCount > 0) {
                    "${summary.encryptedKeysCount} passphrase-encrypted keys included"
                } else {
                    "API keys excluded"
                }
                _events.emit("Exported ${summary.projectsCount} projects & ${summary.workspaceFilesCount} files ($keyNote).")
            }.onFailure { ex ->
                _events.emit(ex.message ?: "Export failed")
            }
        }
    }

    fun importCompanyZip(context: Context, uri: Uri, keyPassphrase: String? = null) {
        viewModelScope.launch {
            val manager = portabilityManager ?: return@launch
            busyFlag.value = true
            val result = runCatching {
                context.contentResolver.openInputStream(uri)?.use { ins ->
                    manager.importFromZip(ins, keyPassphrase).getOrThrow()
                } ?: throw IllegalStateException("Could not open ZIP input stream.")
            }
            busyFlag.value = false
            result.onSuccess { summary ->
                refreshLimits()
                val keyMsg = when {
                    summary.keysRestoredCount > 0 -> "Restored ${summary.keysRestoredCount} encrypted API key(s)."
                    summary.encryptedKeysLocked -> "Encrypted keys skipped (no passphrase provided); re-enter keys in Settings."
                    else -> "Re-enter API keys in Settings."
                }
                _events.emit("Imported ${summary.projectsRestored} projects & ${summary.workspaceFilesRestored} files. $keyMsg")
            }.onFailure { ex ->
                _events.emit(ex.message ?: "Import failed")
            }
        }
    }

    fun setHermesBooleanSetting(key: String, enabled: Boolean) {
        viewModelScope.launch {
            database?.storageDao()?.putSetting(SettingEntity(key, enabled.toString()))
            refreshHermesSettings()
        }
    }

    fun mountPhoneFolder(uri: Uri, label: String? = null, readOnly: Boolean = false) {
        viewModelScope.launch {
            val dft = deviceFileTools ?: return@launch
            runCatching {
                dft.mountFolder(uri, label, readOnly)
            }.onSuccess { mounted ->
                _events.emit("Mounted folder '${mounted.label}' (${if (mounted.readOnly) "Read-Only" else "Read/Write"}). Employees can now use device.* tools.")
            }.onFailure { ex ->
                _events.emit(ex.message ?: "Failed to mount phone folder")
            }
        }
    }

    fun unmountPhoneFolder(folderId: String) {
        viewModelScope.launch {
            database?.hermesDao()?.deleteMountedFolder(folderId)
            _events.emit("Unmounted phone folder.")
        }
    }

    fun saveMcpServer(name: String, url: String, transport: String, bearerToken: String?) {
        viewModelScope.launch {
            val adapter = mcpAdapter ?: return@launch
            busyFlag.value = true
            val res = adapter.saveServer(name = name, url = url, transport = transport, bearerToken = bearerToken)
            res.onSuccess { server ->
                val syncRes = adapter.discoverAndSyncTools(server.id)
                syncRes.onSuccess { tools ->
                    _events.emit("Connected MCP '${server.name}' (${tools.size} tool(s) registered).")
                }.onFailure { err ->
                    _events.emit("Saved MCP '${server.name}', sync warning: ${err.message}")
                }
            }.onFailure { err ->
                _events.emit(err.message ?: "Failed to save MCP server")
            }
            busyFlag.value = false
        }
    }

    fun syncMcpServer(serverId: String) {
        viewModelScope.launch {
            val adapter = mcpAdapter ?: return@launch
            busyFlag.value = true
            val res = adapter.discoverAndSyncTools(serverId)
            busyFlag.value = false
            res.onSuccess { tools ->
                _events.emit("Synced ${tools.size} MCP tool(s).")
            }.onFailure { err ->
                _events.emit("MCP sync failed: ${err.message}")
            }
        }
    }

    fun toggleMcpServer(serverId: String, enabled: Boolean) {
        viewModelScope.launch {
            mcpAdapter?.toggleServer(serverId, enabled)
        }
    }

    fun deleteMcpServer(serverId: String) {
        viewModelScope.launch {
            mcpAdapter?.deleteServer(serverId)
            _events.emit("Deleted MCP server.")
        }
    }

    fun saveTermuxBridgeSettings(
        mode: String,
        bridgeUrl: String,
        allowlist: String,
        bridgeToken: String?,
        requireApproval: Boolean
    ) {
        viewModelScope.launch {
            val dao = database?.storageDao() ?: return@launch
            dao.putSetting(SettingEntity(TermuxBridgeClient.KEY_TERMUX_MODE, mode))
            dao.putSetting(
                SettingEntity(
                    TermuxBridgeClient.KEY_BRIDGE_URL,
                    bridgeUrl.trim().ifBlank { TermuxBridgeClient.DEFAULT_BRIDGE_URL }
                )
            )
            dao.putSetting(
                SettingEntity(
                    TermuxBridgeClient.KEY_TERMUX_ALLOWLIST,
                    allowlist.trim().ifBlank { TermuxBridgeClient.DEFAULT_ALLOWLIST }
                )
            )
            dao.putSetting(SettingEntity(TermuxBridgeClient.KEY_TERMUX_REQUIRE_APPROVAL, requireApproval.toString()))
            if (!bridgeToken.isNullOrBlank() && keyVault != null) {
                keyVault.saveKey(TermuxBridgeClient.ALIAS_BRIDGE_TOKEN, bridgeToken.trim())
                bridgeMaskFlow.value = keyVault.getMaskedPreview(TermuxBridgeClient.ALIAS_BRIDGE_TOKEN)
            }
            refreshHermesSettings()
            _events.emit("Saved Termux & Bridge settings.")
        }
    }

    fun buildTermuxSetupText(): String = termuxBridgeClient?.buildTermuxSetupCommands().orEmpty()

    fun testTermuxOrBridge() {
        viewModelScope.launch {
            val client = termuxBridgeClient ?: return@launch
            busyFlag.value = true
            val res = client.testBridgeConnection()
            busyFlag.value = false
            _events.emit(res.getOrElse { it.message ?: "Bridge test failed" })
        }
    }

    fun saveTelegramSettings(enabled: Boolean, allowedChats: String, botToken: String?) {
        viewModelScope.launch {
            val dao = database?.storageDao() ?: return@launch
            dao.putSetting(SettingEntity(TelegramGatewayClient.KEY_TELEGRAM_ENABLED, enabled.toString()))
            dao.putSetting(SettingEntity(TelegramGatewayClient.KEY_TELEGRAM_ALLOWED_CHATS, allowedChats.trim()))
            if (!botToken.isNullOrBlank() && keyVault != null) {
                keyVault.saveKey(TelegramGatewayClient.ALIAS_TELEGRAM_TOKEN, botToken.trim())
                telegramMaskFlow.value = keyVault.getMaskedPreview(TelegramGatewayClient.ALIAS_TELEGRAM_TOKEN)
            }
            refreshHermesSettings()
            _events.emit("Saved Telegram bridge settings.")
        }
    }

    fun testTelegramBot() {
        viewModelScope.launch {
            val tg = telegramGatewayClient ?: return@launch
            busyFlag.value = true
            val res = tg.testConnection()
            busyFlag.value = false
            _events.emit(res.getOrElse { it.message ?: "Telegram connection failed" })
        }
    }

    fun pollTelegramOnce() {
        viewModelScope.launch {
            val tg = telegramGatewayClient ?: return@launch
            busyFlag.value = true
            val res = tg.pollAllowlistedMessages()
            busyFlag.value = false
            res.onSuccess { msgs ->
                _events.emit("Polled Telegram: ${msgs.size} paired message(s).")
            }.onFailure { err ->
                _events.emit("Telegram poll failed: ${err.message}")
            }
        }
    }

    fun emitMessage(message: String) {
        viewModelScope.launch { _events.emit(message) }
    }

    private fun resolveFileName(context: Context, uri: Uri): String {
        context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
            ?.use { cursor ->
                if (cursor.moveToFirst()) {
                    val idx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    if (idx >= 0) {
                        val name = cursor.getString(idx)
                        if (!name.isNullOrBlank()) return name
                    }
                }
            }
        return uri.lastPathSegment?.substringAfterLast('/') ?: "document.txt"
    }
}
