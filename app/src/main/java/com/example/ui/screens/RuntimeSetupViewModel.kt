package com.example.ui.screens

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.data.room.dao.StorageDao
import com.example.data.room.entity.RunCheckpointEntity
import com.example.data.room.entity.SettingEntity
import com.example.data.security.KeyVault
import com.example.data.security.ProviderUrlValidator
import com.example.data.security.UrlValidationStatus
import com.example.domain.engine.ExecutionBackendRouter
import com.example.domain.engine.ResumeCoordinator
import com.example.domain.engine.RuntimeBackendMode
import com.example.domain.engine.RuntimeFacts
import com.example.domain.engine.RuntimeManager
import com.example.domain.engine.SmokeCheckItem
import com.example.domain.engine.TermuxEnvironmentStatus
import com.example.domain.engine.TermuxSetupHelper
import com.example.domain.engine.WorkspaceCheckpointInfo
import com.example.domain.engine.WorkspaceCheckpointManager
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class RuntimeSetupUiState(
    val envStatus: TermuxEnvironmentStatus = TermuxEnvironmentStatus(
        termuxInstalled = false,
        termuxBootInstalled = false,
        runCommandPermissionGranted = false,
        batteryOptimizationIgnored = true,
        sidecarUrl = TermuxSetupHelper.DEFAULT_SIDECAR_URL
    ),
    val runtimeFacts: RuntimeFacts = RuntimeFacts(),
    val selectedMode: RuntimeBackendMode = RuntimeBackendMode.AUTO,
    val generatedSetupCommand: String = "",
    val externalAppsCommands: List<String> = TermuxSetupHelper.twoExternalAppsCommands(),
    val termuxBootCommand: String = TermuxSetupHelper.buildTermuxBootCommand(),
    val dockerRecipe: String = TermuxSetupHelper.buildDockerRunRecipe("<YOUR_TOKEN>"),
    val sidecarTokenMask: String = "Not set",
    val remoteUrl: String = "",
    val remotePinnedIp: String = "",
    val remoteTokenMask: String = "Not set",
    val remoteUrlStatus: UrlValidationStatus = UrlValidationStatus.INVALID_URL,
    val isProbing: Boolean = false,
    val pollingHealth: Boolean = false,
    val pollElapsedSec: Int = 0,
    val failingStep: String? = null,
    val logTail: List<String> = emptyList(),
    val smokeResults: List<SmokeCheckItem> = emptyList(),
    val resumableRuns: List<RunCheckpointEntity> = emptyList(),
    val workspaceCheckpoints: List<WorkspaceCheckpointInfo> = emptyList(),
    val statusMessage: String? = null
)

class RuntimeSetupViewModel(
    private val context: Context,
    private val runtimeManager: RuntimeManager,
    private val backendRouter: ExecutionBackendRouter,
    private val storageDao: StorageDao,
    private val keyVault: KeyVault,
    private val resumeCoordinator: ResumeCoordinator,
    private val workspaceCheckpointManager: WorkspaceCheckpointManager
) : ViewModel() {

    private val _uiState = MutableStateFlow(RuntimeSetupUiState())
    val uiState: StateFlow<RuntimeSetupUiState> = _uiState.asStateFlow()
    private var pollJob: Job? = null

    init {
        refreshAll(forceProbe = false)
    }

    fun refreshAll(forceProbe: Boolean = false, projectId: String = "solo_workspace") {
        viewModelScope.launch {
            _uiState.update { it.copy(isProbing = true) }
            val sidecarUrl = storageDao.getSetting(TermuxSetupHelper.KEY_SIDECAR_URL)
                ?.takeIf { it.isNotBlank() } ?: TermuxSetupHelper.DEFAULT_SIDECAR_URL
            val env = TermuxSetupHelper.inspectEnvironment(context, sidecarUrl)
            val mode = runtimeManager.getProjectMode(null)
            val tokenMask = keyVault.getMaskedPreview(TermuxSetupHelper.KEY_SIDECAR_TOKEN_ALIAS)
                .takeIf { it != "Not set" }
                ?: storageDao.getSetting(TermuxSetupHelper.KEY_SIDECAR_TOKEN)?.takeIf { it.isNotBlank() }?.let { "Set (****${it.takeLast(4)})" }
                ?: "Not set"
            val remoteUrl = storageDao.getSetting(RuntimeManager.KEY_REMOTE_URL).orEmpty()
            val remotePinned = storageDao.getSetting(RuntimeManager.KEY_REMOTE_PINNED_IP).orEmpty()
            val remoteMask = keyVault.getMaskedPreview(RuntimeManager.KEY_REMOTE_TOKEN_ALIAS) ?: "Not set"
            val facts = if (forceProbe) {
                runtimeManager.probe(projectId = null, forceRefresh = true)
            } else {
                val persisted = runtimeManager.getLastPersistedFacts("termux_http_sidecar")
                    ?: runtimeManager.getLastPersistedFacts("remote_sidecar")
                    ?: runtimeManager.getLastPersistedFacts("internal_sandbox")
                if (persisted != null) {
                    RuntimeFacts(
                        backendName = persisted.backend,
                        pythonVersion = persisted.pythonVersion,
                        nodeVersion = persisted.nodeVersion,
                        gitVersion = persisted.gitVersion,
                        diskFreeMb = persisted.diskFreeMb,
                        os = persisted.os,
                        pipVersion = persisted.pipVersion,
                        sidecarVersion = persisted.sidecarVersion,
                        internetOk = persisted.internetOk,
                        supportsBackgroundJobs = persisted.backend == "termux_http_sidecar" || persisted.backend == "remote_sidecar"
                    )
                } else {
                    runtimeManager.probe(projectId = null, forceRefresh = false)
                }
            }
            val resumables = runCatching { resumeCoordinator.listResumableRuns() }.getOrDefault(emptyList())
            val wsCheckpoints = runCatching { workspaceCheckpointManager.listCheckpoints(projectId) }.getOrDefault(emptyList())
            _uiState.update {
                it.copy(
                    envStatus = env,
                    runtimeFacts = facts,
                    selectedMode = mode,
                    sidecarTokenMask = tokenMask,
                    remoteUrl = remoteUrl,
                    remotePinnedIp = remotePinned,
                    remoteTokenMask = remoteMask,
                    remoteUrlStatus = ProviderUrlValidator.validateBaseUrl(remoteUrl),
                    isProbing = false,
                    resumableRuns = resumables,
                    workspaceCheckpoints = wsCheckpoints
                )
            }
        }
    }

    fun generateTokenAndBuildSetupCommand(onReady: (String) -> Unit = {}) {
        viewModelScope.launch {
            val token = TermuxSetupHelper.generateSecureToken()
            keyVault.saveKey(TermuxSetupHelper.KEY_SIDECAR_TOKEN_ALIAS, token)
            storageDao.putSetting(SettingEntity(RuntimeManager.KEY_TERMUX_SIDECAR_EXPECTED, "true"))
            val cmd = TermuxSetupHelper.buildBootstrapCommand(context, token)
            val mask = keyVault.getMaskedPreview(TermuxSetupHelper.KEY_SIDECAR_TOKEN_ALIAS) ?: "Not set"
            _uiState.update {
                it.copy(
                    generatedSetupCommand = cmd,
                    sidecarTokenMask = mask,
                    statusMessage = "Generated fresh bearer token ($mask) and prepared Termux setup command."
                )
            }
            onReady(cmd)
        }
    }

    /** Rotates the Termux sidecar bearer token stored in KeyVault and rebuilds the bootstrap command. */
    fun rotateSidecarToken(onReady: (String) -> Unit = {}) {
        generateTokenAndBuildSetupCommand(onReady)
    }

    fun startHealthPolling() {
        pollJob?.cancel()
        pollJob = viewModelScope.launch {
            _uiState.update { it.copy(pollingHealth = true, pollElapsedSec = 0, failingStep = null, logTail = emptyList()) }
            val sidecar = backendRouter.getLocalSidecar()
            for (sec in 0..60 step 2) {
                _uiState.update { it.copy(pollElapsedSec = sec) }
                val res = sidecar?.healthCheck()
                if (res != null && res.isSuccess) {
                    val facts = runtimeManager.probe(forceRefresh = true)
                    _uiState.update {
                        it.copy(
                            pollingHealth = false,
                            runtimeFacts = facts,
                            failingStep = null,
                            statusMessage = "Termux sidecar healthy (${facts.sidecarVersion ?: "v6"})."
                        )
                    }
                    return@launch
                }
                delay(2_000L)
            }
            val tail = sidecar?.fetchLogs(40)?.getOrDefault(emptyList()).orEmpty()
            val env = TermuxSetupHelper.inspectEnvironment(context)
            val failedAt = when {
                !env.termuxInstalled -> "Step 1: Termux is not installed."
                !env.runCommandPermissionGranted -> "Step 3: RUN_COMMAND permission not granted."
                else -> "Step 5: /health on ${env.sidecarUrl} did not respond within 60s. Ensure ~/start_sidecar.sh is running in Termux."
            }
            _uiState.update {
                it.copy(
                    pollingHealth = false,
                    failingStep = failedAt,
                    logTail = tail,
                    statusMessage = failedAt
                )
            }
        }
    }

    fun stopHealthPolling() {
        pollJob?.cancel()
        _uiState.update { it.copy(pollingHealth = false) }
    }

    fun runSmokeTest() {
        viewModelScope.launch {
            _uiState.update { it.copy(isProbing = true) }
            val results = runtimeManager.runSmokeTest()
            val passed = results.count { it.passed }
            _uiState.update {
                it.copy(
                    isProbing = false,
                    smokeResults = results,
                    statusMessage = "Smoke test finished: $passed/${results.size} passed."
                )
            }
        }
    }

    fun selectRuntimeMode(mode: RuntimeBackendMode) {
        viewModelScope.launch {
            runtimeManager.setProjectMode(null, mode)
            runtimeManager.invalidateCache()
            val facts = runtimeManager.probe(forceRefresh = true)
            _uiState.update {
                it.copy(
                    selectedMode = mode,
                    runtimeFacts = facts,
                    statusMessage = "Active runtime mode set to ${mode.settingValue} (${facts.backendName})."
                )
            }
        }
    }

    fun saveRemoteRunner(url: String, token: String, pinnedIp: String) {
        viewModelScope.launch {
            val cleanUrl = url.trim()
            val status = ProviderUrlValidator.validateBaseUrl(cleanUrl)
            if (status == UrlValidationStatus.INVALID_URL || status == UrlValidationStatus.PUBLIC_CLEARTEXT_BLOCKED) {
                _uiState.update {
                    it.copy(
                        remoteUrlStatus = status,
                        statusMessage = if (status == UrlValidationStatus.PUBLIC_CLEARTEXT_BLOCKED)
                            "Public HTTP is blocked for Remote Runner. Use https:// (or LAN/localhost http://)."
                        else "Invalid URL."
                    )
                }
                return@launch
            }
            storageDao.putSetting(SettingEntity(RuntimeManager.KEY_REMOTE_URL, cleanUrl))
            storageDao.putSetting(SettingEntity(RuntimeManager.KEY_REMOTE_PINNED_IP, pinnedIp.trim()))
            if (token.isNotBlank()) {
                keyVault.saveKey(RuntimeManager.KEY_REMOTE_TOKEN_ALIAS, token.trim())
            }
            val mask = keyVault.getMaskedPreview(RuntimeManager.KEY_REMOTE_TOKEN_ALIAS) ?: "Not set"
            _uiState.update {
                it.copy(
                    remoteUrl = cleanUrl,
                    remotePinnedIp = pinnedIp.trim(),
                    remoteTokenMask = mask,
                    remoteUrlStatus = status,
                    dockerRecipe = TermuxSetupHelper.buildDockerRunRecipe(if (token.isNotBlank()) token.trim() else "<YOUR_TOKEN>"),
                    statusMessage = if (status == UrlValidationStatus.LOCAL_CLEARTEXT_WARNING)
                        "Saved LAN/local Remote Runner (cleartext HTTP warning applies)."
                    else "Saved HTTPS Remote Runner."
                )
            }
        }
    }

    fun testRemoteConnection() {
        viewModelScope.launch {
            val remote = backendRouter.getRemoteSidecar()
            if (remote == null) {
                _uiState.update { it.copy(statusMessage = "Remote runner backend unavailable.") }
                return@launch
            }
            val res = remote.healthCheck()
            _uiState.update {
                it.copy(
                    statusMessage = res.fold(
                        onSuccess = { body -> "Remote runner reachable: ${body.take(120)}" },
                        onFailure = { ex -> "Remote check failed: ${ex.message}" }
                    )
                )
            }
        }
    }

    fun dismissResumableRun(runId: String) {
        viewModelScope.launch {
            resumeCoordinator.dismissRun(runId)
            val updated = resumeCoordinator.listResumableRuns()
            _uiState.update { it.copy(resumableRuns = updated) }
        }
    }

    fun rewindWorkspace(projectId: String, checkpointId: String) {
        viewModelScope.launch {
            val backend = backendRouter.activeBackend(projectId)
            val res = workspaceCheckpointManager.rewind(projectId, checkpointId, backend)
            val updated = workspaceCheckpointManager.listCheckpoints(projectId)
            _uiState.update {
                it.copy(
                    workspaceCheckpoints = updated,
                    statusMessage = res.getOrElse { ex -> "Rewind failed: ${ex.message}" }
                )
            }
        }
    }

    override fun onCleared() {
        pollJob?.cancel()
        super.onCleared()
    }
}
