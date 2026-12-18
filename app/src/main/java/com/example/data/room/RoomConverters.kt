package com.example.data.room

import androidx.room.TypeConverter
import com.example.domain.models.ApprovalKind
import com.example.domain.models.ApprovalStatus
import com.example.domain.models.EmployeeStatus
import com.example.domain.models.MeetingType
import com.example.domain.models.MessageScope
import com.example.domain.models.ProjectStatus
import com.example.domain.models.ProviderType
import com.example.domain.models.ReviewTier
import com.example.domain.models.RiskLevel
import com.example.domain.models.TaskStatus
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

class RoomConverters {
    private val json = Json { ignoreUnknownKeys = true }

    @TypeConverter
    fun fromStringList(value: List<String>?): String? =
        value?.let { json.encodeToString(it) }

    @TypeConverter
    fun toStringList(value: String?): List<String>? =
        value?.let { json.decodeFromString<List<String>>(it) }

    @TypeConverter
    fun fromProviderType(value: ProviderType): String = value.name

    @TypeConverter
    fun toProviderType(value: String): ProviderType = ProviderType.valueOf(value)

    @TypeConverter
    fun fromEmployeeStatus(value: EmployeeStatus): String = value.name

    @TypeConverter
    fun toEmployeeStatus(value: String): EmployeeStatus = EmployeeStatus.valueOf(value)

    @TypeConverter
    fun fromProjectStatus(value: ProjectStatus): String = value.name

    @TypeConverter
    fun toProjectStatus(value: String): ProjectStatus = ProjectStatus.valueOf(value)

    @TypeConverter
    fun fromTaskStatus(value: TaskStatus): String = value.name

    @TypeConverter
    fun toTaskStatus(value: String): TaskStatus = TaskStatus.valueOf(value)

    @TypeConverter
    fun fromRiskLevel(value: RiskLevel): String = value.name

    @TypeConverter
    fun toRiskLevel(value: String): RiskLevel = RiskLevel.valueOf(value)

    @TypeConverter
    fun fromMessageScope(value: MessageScope): String = value.name

    @TypeConverter
    fun toMessageScope(value: String): MessageScope = MessageScope.valueOf(value)

    @TypeConverter
    fun fromMeetingType(value: MeetingType): String = value.name

    @TypeConverter
    fun toMeetingType(value: String): MeetingType = MeetingType.valueOf(value)

    @TypeConverter
    fun fromReviewTier(value: ReviewTier): String = value.name

    @TypeConverter
    fun toReviewTier(value: String): ReviewTier = ReviewTier.valueOf(value)

    @TypeConverter
    fun fromApprovalKind(value: ApprovalKind): String = value.name

    @TypeConverter
    fun toApprovalKind(value: String): ApprovalKind = ApprovalKind.valueOf(value)

    @TypeConverter
    fun fromApprovalStatus(value: ApprovalStatus): String = value.name

    @TypeConverter
    fun toApprovalStatus(value: String): ApprovalStatus = ApprovalStatus.valueOf(value)
}
