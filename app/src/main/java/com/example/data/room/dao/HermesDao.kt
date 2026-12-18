// Ported/adapted from NousResearch/hermes-agent (commit e84079c39520fd83a678a41cbeaab2c01dc4c114)
package com.example.data.room.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import com.example.data.room.entity.AutomationEntity
import com.example.data.room.entity.AutomationRunEntity
import com.example.data.room.entity.McpServerEntity
import com.example.data.room.entity.MessageEntity
import com.example.data.room.entity.MountedFolderEntity
import com.example.data.room.entity.OperationEventEntity
import com.example.data.room.entity.SkillEntity
import kotlinx.coroutines.flow.Flow

@Dao
interface HermesDao {
    // Skills
    @Query("SELECT * FROM skills ORDER BY usageCount DESC, updatedAt DESC")
    fun observeSkills(): Flow<List<SkillEntity>>

    @Query("SELECT * FROM skills WHERE enabled = 1 ORDER BY usageCount DESC, updatedAt DESC")
    suspend fun getEnabledSkills(): List<SkillEntity>

    @Query("SELECT * FROM skills WHERE name = :name LIMIT 1")
    suspend fun getSkillByName(name: String): SkillEntity?

    @Query("SELECT * FROM skills WHERE id = :id LIMIT 1")
    suspend fun getSkillById(id: String): SkillEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertSkill(skill: SkillEntity)

    @Query("DELETE FROM skills WHERE id = :id")
    suspend fun deleteSkill(id: String)

    // FTS4 Session Search over MessageEntity
    @Query(
        """
        SELECT messages.* FROM messages
        JOIN session_messages_fts ON messages.rowid = session_messages_fts.rowid
        WHERE session_messages_fts MATCH :query
        ORDER BY messages.createdAt DESC
        LIMIT :limit
        """
    )
    suspend fun searchSessionMessagesFts(query: String, limit: Int = 25): List<MessageEntity>

    @Query("INSERT INTO session_messages_fts(session_messages_fts) VALUES('rebuild')")
    suspend fun rebuildSessionFtsIndex()

    // Automations
    @Query("SELECT * FROM automations ORDER BY createdAt DESC")
    fun observeAutomations(): Flow<List<AutomationEntity>>

    @Query("SELECT * FROM automations WHERE enabled = 1")
    suspend fun getEnabledAutomations(): List<AutomationEntity>

    @Query("SELECT * FROM automations WHERE id = :id LIMIT 1")
    suspend fun getAutomation(id: String): AutomationEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertAutomation(automation: AutomationEntity)

    @Query("DELETE FROM automations WHERE id = :id")
    suspend fun deleteAutomation(id: String)

    @Query("SELECT * FROM automation_runs ORDER BY startedAt DESC LIMIT :limit")
    fun observeAutomationRuns(limit: Int = 100): Flow<List<AutomationRunEntity>>

    @Query("SELECT * FROM automation_runs WHERE automationId = :automationId ORDER BY startedAt DESC LIMIT :limit")
    suspend fun getRunsForAutomation(automationId: String, limit: Int = 20): List<AutomationRunEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertAutomationRun(run: AutomationRunEntity)

    // Cloud MCP Servers
    @Query("SELECT * FROM mcp_servers ORDER BY createdAt DESC")
    fun observeMcpServers(): Flow<List<McpServerEntity>>

    @Query("SELECT * FROM mcp_servers WHERE enabled = 1")
    suspend fun getEnabledMcpServers(): List<McpServerEntity>

    @Query("SELECT * FROM mcp_servers WHERE id = :id LIMIT 1")
    suspend fun getMcpServer(id: String): McpServerEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertMcpServer(server: McpServerEntity)

    @Query("DELETE FROM mcp_servers WHERE id = :id")
    suspend fun deleteMcpServer(id: String)

    // SAF Mounted Phone Folders
    @Query("SELECT * FROM mounted_folders ORDER BY addedAt DESC")
    fun observeMountedFolders(): Flow<List<MountedFolderEntity>>

    @Query("SELECT * FROM mounted_folders ORDER BY addedAt DESC")
    suspend fun getMountedFolders(): List<MountedFolderEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertMountedFolder(folder: MountedFolderEntity)

    @Query("DELETE FROM mounted_folders WHERE id = :id")
    suspend fun deleteMountedFolder(id: String)

    // Live Operations Events
    @Query("SELECT * FROM operation_events ORDER BY createdAt DESC LIMIT :limit")
    fun observeOperationEvents(limit: Int = 300): Flow<List<OperationEventEntity>>

    @Query("SELECT * FROM operation_events WHERE status = 'RUNNING' ORDER BY createdAt DESC")
    fun observeRunningOperations(): Flow<List<OperationEventEntity>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertOperationEvent(event: OperationEventEntity)

    @Query("DELETE FROM operation_events")
    suspend fun clearOperationEvents()
}
