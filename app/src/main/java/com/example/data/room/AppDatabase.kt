package com.example.data.room

import androidx.room.Database
import androidx.room.RoomDatabase
import androidx.room.TypeConverters
import com.example.data.room.dao.CollaborationDao
import com.example.data.room.dao.OrganizationDao
import com.example.data.room.dao.ProjectDao
import com.example.data.room.dao.ProviderDao
import com.example.data.room.dao.StorageDao
import com.example.data.room.entity.ApprovalEntity
import com.example.data.room.entity.AttachmentEntity
import com.example.data.room.entity.AuditLogEntity
import com.example.data.room.entity.ChangeRequestEntity
import com.example.data.room.entity.DepartmentEntity
import com.example.data.room.entity.EmployeeEntity
import com.example.data.room.entity.EmployeeMemoryEntity
import com.example.data.room.entity.EmployeeMemoryFtsEntity
import com.example.data.room.entity.FileRecordEntity
import com.example.data.room.entity.KnowledgeChunkEntity
import com.example.data.room.entity.KnowledgeChunkFtsEntity
import com.example.data.room.entity.KnowledgeDocEntity
import com.example.data.room.entity.MeetingEntity
import com.example.data.room.entity.MessageEntity
import com.example.data.room.entity.ModelInfoEntity
import com.example.data.room.entity.ProjectEntity
import com.example.data.room.entity.ProviderEntity
import com.example.data.room.entity.ReviewEntity
import com.example.data.room.entity.SettingEntity
import com.example.data.room.entity.TaskDependencyEntity
import com.example.data.room.entity.TaskEntity
import com.example.data.room.entity.UsageRecordEntity
import com.example.data.room.entity.VoteEntity

import com.example.data.room.dao.AgentV5Dao
import com.example.data.room.dao.HermesDao
import com.example.data.room.dao.LearningDao
import com.example.data.room.dao.V6Dao
import com.example.data.room.entity.AgentTodoEntity
import com.example.data.room.entity.AutomationEntity
import com.example.data.room.entity.AutomationRunEntity
import com.example.data.room.entity.EvalRunEntity
import com.example.data.room.entity.HermesServerEntity
import com.example.data.room.entity.KanbanCardEntity
import com.example.data.room.entity.LearnedAdaptationRuleEntity
import com.example.data.room.entity.LearningEventEntity
import com.example.data.room.entity.LearningTelemetryEventEntity
import com.example.data.room.entity.McpServerEntity
import com.example.data.room.entity.ModelReliabilityEntity
import com.example.data.room.entity.MountedFolderEntity
import com.example.data.room.entity.NudgeStateEntity
import com.example.data.room.entity.OperationEventEntity
import com.example.data.room.entity.RuleViolationEntity
import com.example.data.room.entity.RunCheckpointEntity
import com.example.data.room.entity.RuntimeFactsEntity
import com.example.data.room.entity.SelfTestRunEntity
import com.example.data.room.entity.SessionFtsEntity
import com.example.data.room.entity.SessionMessageFtsEntity
import com.example.data.room.entity.SkillEntity
import com.example.data.room.entity.SkillStatsEntity
import com.example.data.room.entity.SkillVersionEntity
import com.example.data.room.entity.TelegramStateEntity

@Database(
    entities = [
        ProviderEntity::class,
        ModelInfoEntity::class,
        DepartmentEntity::class,
        EmployeeEntity::class,
        EmployeeMemoryEntity::class,
        EmployeeMemoryFtsEntity::class,
        ProjectEntity::class,
        TaskEntity::class,
        TaskDependencyEntity::class,
        MessageEntity::class,
        SessionMessageFtsEntity::class,
        MeetingEntity::class,
        VoteEntity::class,
        ReviewEntity::class,
        ApprovalEntity::class,
        ChangeRequestEntity::class,
        AttachmentEntity::class,
        FileRecordEntity::class,
        KnowledgeDocEntity::class,
        KnowledgeChunkEntity::class,
        KnowledgeChunkFtsEntity::class,
        AuditLogEntity::class,
        UsageRecordEntity::class,
        SettingEntity::class,
        LearningTelemetryEventEntity::class,
        LearnedAdaptationRuleEntity::class,
        SkillEntity::class,
        AutomationEntity::class,
        AutomationRunEntity::class,
        McpServerEntity::class,
        MountedFolderEntity::class,
        OperationEventEntity::class,
        AgentTodoEntity::class,
        RunCheckpointEntity::class,
        RuleViolationEntity::class,
        SelfTestRunEntity::class,
        KanbanCardEntity::class,
        LearningEventEntity::class,
        SkillVersionEntity::class,
        SkillStatsEntity::class,
        NudgeStateEntity::class,
        SessionFtsEntity::class,
        EvalRunEntity::class,
        ModelReliabilityEntity::class,
        RuntimeFactsEntity::class,
        HermesServerEntity::class,
        TelegramStateEntity::class
    ],
    version = 6,
    exportSchema = true
)
@TypeConverters(RoomConverters::class)
abstract class AppDatabase : RoomDatabase() {
    abstract fun providerDao(): ProviderDao
    abstract fun organizationDao(): OrganizationDao
    abstract fun projectDao(): ProjectDao
    abstract fun collaborationDao(): CollaborationDao
    abstract fun storageDao(): StorageDao
    abstract fun learningDao(): LearningDao
    abstract fun hermesDao(): HermesDao
    abstract fun agentV5Dao(): AgentV5Dao
    abstract fun v6Dao(): V6Dao
}
