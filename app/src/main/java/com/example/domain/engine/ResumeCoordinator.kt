package com.example.domain.engine

import com.example.data.room.dao.AgentV5Dao
import com.example.data.room.dao.StorageDao
import com.example.data.room.entity.RunCheckpointEntity
import com.example.data.room.entity.SettingEntity
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

/**
 * Tracks interrupted and paused long runs across process restarts, offers resume cards,
 * and manages one-time battery optimization prompt state (Phase E5).
 */
class ResumeCoordinator(
    private val agentV5Dao: AgentV5Dao,
    private val storageDao: StorageDao? = null
) {
    private val resumableStatuses = setOf("PAUSED", "RUNNING", "INTERRUPTED")

    suspend fun listResumableRuns(limit: Int = 20): List<RunCheckpointEntity> =
        agentV5Dao.getResumableCheckpoints(limit)

    fun observeResumableRuns(limit: Int = 20): Flow<List<RunCheckpointEntity>> =
        agentV5Dao.observeRecentCheckpoints(limit).map { list ->
            list.filter { it.status in resumableStatuses }
        }

    suspend fun markInterruptedRunsIfAny(now: Long = System.currentTimeMillis()): Int {
        val staleRunning = agentV5Dao.getResumableCheckpoints(30).filter { it.status == "RUNNING" }
        staleRunning.forEach { cp ->
            agentV5Dao.updateCheckpointStatus(cp.id, "INTERRUPTED", now)
        }
        return staleRunning.size
    }

    suspend fun dismissRun(runId: String, now: Long = System.currentTimeMillis()) {
        agentV5Dao.updateCheckpointStatus(runId, "DISMISSED", now)
    }

    suspend fun shouldPromptBatteryOptimizationOnce(): Boolean {
        return storageDao?.getSetting(TermuxSetupHelper.KEY_BATTERY_EXEMPT_PROMPTED) != "true"
    }

    suspend fun markBatteryOptimizationPrompted() {
        storageDao?.putSetting(SettingEntity(TermuxSetupHelper.KEY_BATTERY_EXEMPT_PROMPTED, "true"))
    }
}
