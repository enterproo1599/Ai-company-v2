package com.example.data.room.entity

import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey
import com.example.domain.models.MeetingType
import com.example.domain.models.MessageScope
import com.example.domain.models.ReviewTier

@Entity(
    tableName = "messages",
    indices = [
        Index(value = ["scope", "scopeId", "createdAt"])
    ]
)
data class MessageEntity(
    @PrimaryKey val id: String,
    val scope: MessageScope,
    val scopeId: String,
    val authorId: String,
    val content: String,
    val toolCallsJson: String? = null,
    val createdAt: Long
)

@Entity(
    tableName = "meetings",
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
data class MeetingEntity(
    @PrimaryKey val id: String,
    val projectId: String,
    val type: MeetingType,
    val agenda: String,
    val participantsJson: String,
    val status: String,
    val summaryCompaction: String? = null,
    val minutesJson: String? = null,
    val createdAt: Long
)

@Entity(
    tableName = "votes",
    foreignKeys = [
        ForeignKey(
            entity = MeetingEntity::class,
            parentColumns = ["id"],
            childColumns = ["meetingId"],
            onDelete = ForeignKey.CASCADE
        ),
        ForeignKey(
            entity = EmployeeEntity::class,
            parentColumns = ["id"],
            childColumns = ["employeeId"],
            onDelete = ForeignKey.CASCADE
        )
    ],
    indices = [
        Index(value = ["meetingId"]),
        Index(value = ["employeeId"])
    ]
)
data class VoteEntity(
    @PrimaryKey val id: String,
    val meetingId: String,
    val round: Int,
    val employeeId: String,
    val option: String,
    val rationale: String
)

@Entity(
    tableName = "reviews",
    foreignKeys = [
        ForeignKey(
            entity = TaskEntity::class,
            parentColumns = ["id"],
            childColumns = ["taskId"],
            onDelete = ForeignKey.CASCADE
        ),
        ForeignKey(
            entity = EmployeeEntity::class,
            parentColumns = ["id"],
            childColumns = ["reviewerId"],
            onDelete = ForeignKey.SET_NULL
        )
    ],
    indices = [
        Index(value = ["taskId"]),
        Index(value = ["reviewerId"])
    ]
)
data class ReviewEntity(
    @PrimaryKey val id: String,
    val taskId: String,
    val tier: ReviewTier,
    val reviewerId: String? = null,
    val accuracy: Int,
    val completeness: Int,
    val usability: Int,
    val professionalism: Int,
    val average: Double,
    val verdict: String,
    val fixesJson: String,
    val createdAt: Long
)
