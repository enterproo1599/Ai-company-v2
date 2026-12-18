package com.example.data.room.entity

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Fts4
import androidx.room.Index
import androidx.room.PrimaryKey

@Entity(
    tableName = "attachments",
    foreignKeys = [
        ForeignKey(
            entity = ProjectEntity::class,
            parentColumns = ["id"],
            childColumns = ["projectId"],
            onDelete = ForeignKey.CASCADE
        )
    ],
    indices = [Index(value = ["projectId"])]
)
data class AttachmentEntity(
    @PrimaryKey val id: String,
    val projectId: String,
    val uri: String,
    val mime: String,
    val sizeBytes: Long,
    val createdAt: Long
)

@Entity(
    tableName = "file_records",
    foreignKeys = [
        ForeignKey(
            entity = ProjectEntity::class,
            parentColumns = ["id"],
            childColumns = ["projectId"],
            onDelete = ForeignKey.CASCADE
        ),
        ForeignKey(
            entity = TaskEntity::class,
            parentColumns = ["id"],
            childColumns = ["taskId"],
            onDelete = ForeignKey.SET_NULL
        )
    ],
    indices = [
        Index(value = ["projectId"]),
        Index(value = ["taskId"])
    ]
)
data class FileRecordEntity(
    @PrimaryKey val id: String,
    val projectId: String,
    val taskId: String? = null,
    val path: String,
    val mime: String,
    val version: Int,
    val createdBy: String,
    val createdAt: Long
)

@Entity(tableName = "knowledge_docs")
data class KnowledgeDocEntity(
    @PrimaryKey val id: String,
    val title: String,
    val path: String,
    val createdAt: Long
)

@Entity(
    tableName = "knowledge_chunks",
    foreignKeys = [
        ForeignKey(
            entity = KnowledgeDocEntity::class,
            parentColumns = ["id"],
            childColumns = ["docId"],
            onDelete = ForeignKey.CASCADE
        )
    ],
    indices = [Index(value = ["docId"])]
)
data class KnowledgeChunkEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0L,
    val docId: String,
    val chunkIndex: Int,
    val text: String
)

@Fts4(contentEntity = KnowledgeChunkEntity::class)
@Entity(tableName = "knowledge_chunks_fts")
data class KnowledgeChunkFtsEntity(
    @PrimaryKey @ColumnInfo(name = "rowid") val rowId: Long = 0L,
    val text: String
)

@Entity(
    tableName = "audit_logs",
    indices = [Index(value = ["createdAt"])]
)
data class AuditLogEntity(
    @PrimaryKey val id: String,
    val actor: String,
    val action: String,
    val detail: String,
    val createdAt: Long
)

@Entity(
    tableName = "usage_records",
    foreignKeys = [
        ForeignKey(
            entity = EmployeeEntity::class,
            parentColumns = ["id"],
            childColumns = ["employeeId"],
            onDelete = ForeignKey.SET_NULL
        ),
        ForeignKey(
            entity = ProjectEntity::class,
            parentColumns = ["id"],
            childColumns = ["projectId"],
            onDelete = ForeignKey.SET_NULL
        ),
        ForeignKey(
            entity = ProviderEntity::class,
            parentColumns = ["id"],
            childColumns = ["providerId"],
            onDelete = ForeignKey.SET_NULL
        )
    ],
    indices = [
        Index(value = ["employeeId"]),
        Index(value = ["projectId"]),
        Index(value = ["providerId"])
    ]
)
data class UsageRecordEntity(
    @PrimaryKey val id: String,
    val employeeId: String? = null,
    val projectId: String? = null,
    val providerId: String? = null,
    val model: String,
    val inTokens: Int,
    val outTokens: Int,
    val costUsd: Double,
    val createdAt: Long
)

@Entity(tableName = "settings")
data class SettingEntity(
    @PrimaryKey val key: String,
    val value: String
)
