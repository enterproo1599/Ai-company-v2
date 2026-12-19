package com.example.data.room.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import com.example.data.room.entity.EvalRunEntity
import com.example.data.room.entity.HermesServerEntity
import com.example.data.room.entity.LearningEventEntity
import com.example.data.room.entity.ModelReliabilityEntity
import com.example.data.room.entity.NudgeStateEntity
import com.example.data.room.entity.RuntimeFactsEntity
import com.example.data.room.entity.SessionFtsEntity
import com.example.data.room.entity.SkillStatsEntity
import com.example.data.room.entity.SkillVersionEntity
import com.example.data.room.entity.TelegramStateEntity
import kotlinx.coroutines.flow.Flow

@Dao
interface V6Dao {
    // Learning events (Learning Inbox)
    @Query("SELECT * FROM learning_events ORDER BY createdAt DESC LIMIT :limit")
    fun observeLearningEvents(limit: Int = 200): Flow<List<LearningEventEntity>>

    @Query("SELECT * FROM learning_events WHERE status = :status ORDER BY createdAt DESC LIMIT :limit")
    suspend fun getLearningEventsByStatus(status: String, limit: Int = 200): List<LearningEventEntity>

    @Query("SELECT * FROM learning_events WHERE id = :id LIMIT 1")
    suspend fun getLearningEvent(id: String): LearningEventEntity?

    @Query("SELECT COUNT(*) FROM learning_events WHERE status = 'APPLIED' AND appliedAt >= :sinceMs AND risk = 'LOW'")
    suspend fun countAutoAppliedSince(sinceMs: Long): Int

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertLearningEvent(event: LearningEventEntity)

    @Query("UPDATE learning_events SET status = :status, appliedAt = :appliedAt WHERE id = :id")
    suspend fun updateLearningEventStatus(id: String, status: String, appliedAt: Long?)

    @Query("DELETE FROM learning_events WHERE id = :id")
    suspend fun deleteLearningEvent(id: String)

    // Skill versions
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertSkillVersion(version: SkillVersionEntity): Long

    @Query("SELECT * FROM skill_versions WHERE skillId = :skillId ORDER BY createdAt DESC, id DESC")
    suspend fun getSkillVersions(skillId: String): List<SkillVersionEntity>

    @Query("SELECT * FROM skill_versions WHERE skillId = :skillId ORDER BY createdAt DESC, id DESC LIMIT 1")
    suspend fun getLatestSkillVersion(skillId: String): SkillVersionEntity?

    // Skill stats
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertSkillStats(stats: SkillStatsEntity)

    @Query("SELECT * FROM skill_stats WHERE skillId = :skillId LIMIT 1")
    suspend fun getSkillStats(skillId: String): SkillStatsEntity?

    @Query("SELECT * FROM skill_stats")
    suspend fun getAllSkillStats(): List<SkillStatsEntity>

    // Persisted nudge state
    @Query("SELECT * FROM nudge_state WHERE `key` = :key LIMIT 1")
    suspend fun getNudgeState(key: String): NudgeStateEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertNudgeState(state: NudgeStateEntity)

    // Session FTS4
    @Insert
    suspend fun insertSessionFts(entry: SessionFtsEntity): Long

    @Query("SELECT rowid, runId, kind, title, content, createdAtIso FROM session_fts WHERE session_fts MATCH :ftsQuery LIMIT :limit")
    suspend fun searchSessionFts(ftsQuery: String, limit: Int = 10): List<SessionFtsEntity>

    @Query("DELETE FROM session_fts WHERE runId = :runId")
    suspend fun deleteSessionFtsByRun(runId: String)

    @Query("SELECT COUNT(*) FROM session_fts")
    suspend fun countSessionFts(): Int

    // Eval runs
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertEvalRun(run: EvalRunEntity)

    @Query("SELECT * FROM eval_runs ORDER BY createdAt DESC LIMIT :limit")
    suspend fun getEvalRuns(limit: Int = 200): List<EvalRunEntity>

    @Query("SELECT * FROM eval_runs ORDER BY createdAt DESC LIMIT :limit")
    fun observeEvalRuns(limit: Int = 200): Flow<List<EvalRunEntity>>

    // Model reliability
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertModelReliability(entity: ModelReliabilityEntity)

    @Query("SELECT * FROM model_reliability ORDER BY updatedAt DESC")
    suspend fun getAllModelReliability(): List<ModelReliabilityEntity>

    @Query("SELECT * FROM model_reliability WHERE providerId = :providerId AND modelId = :modelId LIMIT 1")
    suspend fun getModelReliability(providerId: String, modelId: String): ModelReliabilityEntity?

    // Runtime facts cache
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertRuntimeFacts(facts: RuntimeFactsEntity)

    @Query("SELECT * FROM runtime_facts WHERE backend = :backend LIMIT 1")
    suspend fun getRuntimeFacts(backend: String): RuntimeFactsEntity?

    // Hermes servers (schema prepared for Phase G)
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertHermesServer(server: HermesServerEntity)

    @Query("SELECT * FROM hermes_servers ORDER BY createdAt DESC")
    fun observeHermesServers(): Flow<List<HermesServerEntity>>

    @Query("DELETE FROM hermes_servers WHERE id = :id")
    suspend fun deleteHermesServer(id: String)

    // Telegram state (schema prepared for Phase I)
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertTelegramState(state: TelegramStateEntity)

    @Query("SELECT * FROM telegram_state WHERE id = 'default' LIMIT 1")
    suspend fun getTelegramState(): TelegramStateEntity?
}
