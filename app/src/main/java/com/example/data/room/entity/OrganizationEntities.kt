package com.example.data.room.entity

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Fts4
import androidx.room.Index
import androidx.room.PrimaryKey
import com.example.domain.models.EmployeeStatus

@Entity(tableName = "departments")
data class DepartmentEntity(
    @PrimaryKey val id: String,
    val name: String,
    val nameAr: String,
    val charter: String,
    val kpis: String,
    val headEmployeeId: String? = null
)

@Entity(
    tableName = "employees",
    foreignKeys = [
        ForeignKey(
            entity = DepartmentEntity::class,
            parentColumns = ["id"],
            childColumns = ["departmentId"],
            onDelete = ForeignKey.RESTRICT
        ),
        ForeignKey(
            entity = EmployeeEntity::class,
            parentColumns = ["id"],
            childColumns = ["managerId"],
            onDelete = ForeignKey.SET_NULL
        ),
        ForeignKey(
            entity = ProviderEntity::class,
            parentColumns = ["id"],
            childColumns = ["providerId"],
            onDelete = ForeignKey.SET_NULL
        ),
        ForeignKey(
            entity = ProviderEntity::class,
            parentColumns = ["id"],
            childColumns = ["fallbackProviderId"],
            onDelete = ForeignKey.SET_NULL
        )
    ],
    indices = [
        Index(value = ["departmentId"]),
        Index(value = ["managerId"]),
        Index(value = ["providerId"]),
        Index(value = ["fallbackProviderId"])
    ]
)
data class EmployeeEntity(
    @PrimaryKey val id: String,
    val departmentId: String,
    val managerId: String? = null,
    val name: String,
    val nameAr: String,
    val avatarSeed: String,
    val title: String,
    val titleAr: String,
    val bio: String,
    val experienceYears: Int,
    val expertiseJson: String,
    val personality: String,
    val commStyle: String,
    val authority: String,
    val allowedToolsJson: String,
    val providerId: String? = null,
    val modelId: String? = null,
    val fallbackProviderId: String? = null,
    val fallbackModelId: String? = null,
    val temperature: Double = 0.4,
    val rolePrompt: String,
    val status: EmployeeStatus,
    val engine: String = "NATIVE",
    val engineRef: String? = null,
    val hermesTrusted: Boolean = false
)

@Entity(
    tableName = "employee_memories",
    foreignKeys = [
        ForeignKey(
            entity = EmployeeEntity::class,
            parentColumns = ["id"],
            childColumns = ["employeeId"],
            onDelete = ForeignKey.CASCADE
        )
    ],
    indices = [Index(value = ["employeeId"])]
)
data class EmployeeMemoryEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0L,
    val employeeId: String,
    val kind: String,
    val content: String,
    val createdAt: Long
)

@Fts4(contentEntity = EmployeeMemoryEntity::class)
@Entity(tableName = "employee_memories_fts")
data class EmployeeMemoryFtsEntity(
    @PrimaryKey @ColumnInfo(name = "rowid") val rowId: Long = 0L,
    val content: String
)
