package com.example.data.room.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import com.example.data.room.entity.AgentTodoEntity
import com.example.data.room.entity.KanbanCardEntity
import com.example.data.room.entity.RuleViolationEntity
import com.example.data.room.entity.RunCheckpointEntity
import com.example.data.room.entity.SelfTestRunEntity
import kotlinx.coroutines.flow.Flow

@Dao
interface AgentV5Dao {

    // --- Agent Todos ---
    @Query("SELECT * FROM agent_todos WHERE scopeKey = :scopeKey ORDER BY sortOrder ASC, updatedAt ASC")
    suspend fun getTodos(scopeKey: String): List<AgentTodoEntity>

    @Query("SELECT * FROM agent_todos WHERE scopeKey = :scopeKey ORDER BY sortOrder ASC, updatedAt ASC")
    fun observeTodos(scopeKey: String): Flow<List<AgentTodoEntity>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertTodos(items: List<AgentTodoEntity>)

    @Query("DELETE FROM agent_todos WHERE scopeKey = :scopeKey")
    suspend fun clearTodos(scopeKey: String)

    // --- Run Checkpoints ---
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertCheckpoint(checkpoint: RunCheckpointEntity)

    @Query("SELECT * FROM run_checkpoints WHERE id = :id LIMIT 1")
    suspend fun getCheckpoint(id: String): RunCheckpointEntity?

    @Query("SELECT * FROM run_checkpoints WHERE status = 'PAUSED' ORDER BY updatedAt DESC LIMIT :limit")
    suspend fun getPausedCheckpoints(limit: Int = 20): List<RunCheckpointEntity>

    @Query("SELECT * FROM run_checkpoints WHERE status IN ('PAUSED', 'RUNNING', 'INTERRUPTED') ORDER BY updatedAt DESC LIMIT :limit")
    suspend fun getResumableCheckpoints(limit: Int = 20): List<RunCheckpointEntity>

    @Query("SELECT * FROM run_checkpoints ORDER BY updatedAt DESC LIMIT :limit")
    fun observeRecentCheckpoints(limit: Int = 30): Flow<List<RunCheckpointEntity>>

    @Query("UPDATE run_checkpoints SET status = :status, updatedAt = :updatedAt WHERE id = :id")
    suspend fun updateCheckpointStatus(id: String, status: String, updatedAt: Long)

    @Query("DELETE FROM run_checkpoints WHERE id = :id")
    suspend fun deleteCheckpoint(id: String)

    // --- Rule Violations ---
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertViolation(violation: RuleViolationEntity)

    @Query("SELECT COUNT(*) FROM rule_violations WHERE runId = :runId")
    suspend fun countViolationsForRun(runId: String): Int

    @Query("SELECT * FROM rule_violations WHERE runId = :runId ORDER BY createdAt DESC")
    suspend fun getViolationsForRun(runId: String): List<RuleViolationEntity>

    @Query("SELECT * FROM rule_violations ORDER BY createdAt DESC LIMIT :limit")
    fun observeRecentViolations(limit: Int = 100): Flow<List<RuleViolationEntity>>

    // --- Self-Test Runs ---
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertSelfTestRun(run: SelfTestRunEntity)

    @Query("SELECT * FROM self_test_runs ORDER BY startedAt DESC LIMIT :limit")
    fun observeSelfTestRuns(limit: Int = 20): Flow<List<SelfTestRunEntity>>

    @Query("SELECT * FROM self_test_runs ORDER BY startedAt DESC LIMIT 1")
    suspend fun getLatestSelfTestRun(): SelfTestRunEntity?

    // --- Kanban Cards ---
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertKanbanCard(card: KanbanCardEntity)

    @Query("SELECT * FROM kanban_cards WHERE id = :id LIMIT 1")
    suspend fun getKanbanCard(id: String): KanbanCardEntity?

    @Query("SELECT * FROM kanban_cards WHERE projectId = :projectId ORDER BY updatedAt DESC")
    suspend fun getKanbanCards(projectId: String): List<KanbanCardEntity>

    @Query("SELECT * FROM kanban_cards WHERE projectId = :projectId ORDER BY updatedAt DESC")
    fun observeKanbanCards(projectId: String): Flow<List<KanbanCardEntity>>

    @Query("DELETE FROM kanban_cards WHERE id = :id")
    suspend fun deleteKanbanCard(id: String)
}
