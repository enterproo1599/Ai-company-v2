package com.example.data.room.dao

import androidx.room.Dao
import androidx.room.Query
import androidx.room.Upsert
import com.example.data.room.entity.LearnedAdaptationRuleEntity
import com.example.data.room.entity.LearningTelemetryEventEntity
import kotlinx.coroutines.flow.Flow

@Dao
interface LearningDao {
    @Upsert
    suspend fun upsertTelemetryEvent(event: LearningTelemetryEventEntity)

    @Query("SELECT * FROM learning_telemetry_events ORDER BY createdAt DESC")
    suspend fun getAllTelemetryEvents(): List<LearningTelemetryEventEntity>

    @Query("SELECT * FROM learning_telemetry_events WHERE providerId = :providerId AND modelId = :modelId ORDER BY createdAt DESC")
    suspend fun getTelemetryForModel(providerId: String, modelId: String): List<LearningTelemetryEventEntity>

    @Query("DELETE FROM learning_telemetry_events WHERE createdAt < :cutoffMs")
    suspend fun pruneOldTelemetry(cutoffMs: Long)

    @Upsert
    suspend fun upsertRule(rule: LearnedAdaptationRuleEntity)

    @Query("SELECT * FROM learned_adaptation_rules ORDER BY observationCount DESC")
    fun observeRules(): Flow<List<LearnedAdaptationRuleEntity>>

    @Query("SELECT * FROM learned_adaptation_rules")
    suspend fun getAllRules(): List<LearnedAdaptationRuleEntity>

    @Query("SELECT * FROM learned_adaptation_rules WHERE id = :id")
    suspend fun getRule(id: String): LearnedAdaptationRuleEntity?

    @Query("DELETE FROM learned_adaptation_rules WHERE id = :id")
    suspend fun deleteRule(id: String)

    @Query("DELETE FROM learned_adaptation_rules")
    suspend fun deleteAllRules()

    @Query("DELETE FROM learning_telemetry_events")
    suspend fun deleteAllTelemetry()
}
