package com.example.data.room.entity

import androidx.room.Entity
import androidx.room.PrimaryKey

@Entity(tableName = "learning_telemetry_events")
data class LearningTelemetryEventEntity(
    @PrimaryKey val id: String,
    val providerId: String,
    val modelId: String,
    val taskType: String,
    val roleClass: String,
    val latencyMs: Long,
    val success: Boolean,
    val reviewScore: Double,
    val costUsd: Double,
    val createdAt: Long
)

@Entity(tableName = "learned_adaptation_rules")
data class LearnedAdaptationRuleEntity(
    @PrimaryKey val id: String,
    val scopeKey: String, // e.g. company workspace or project
    val ruleType: String, // MODEL_ROUTE_BIAS, PROMPT_PATTERN, FAILURE_GUARDRAIL, USER_PREFERENCE
    val ruleKey: String,
    val ruleValueJson: String,
    val observationCount: Int,
    val confidence: Double,
    val enabled: Boolean,
    val updatedAt: Long
)
