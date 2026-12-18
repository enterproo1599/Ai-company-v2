package com.example.data.room.entity

import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey
import com.example.domain.models.ProviderType

@Entity(tableName = "providers")
data class ProviderEntity(
    @PrimaryKey val id: String,
    val type: ProviderType,
    val name: String,
    val baseUrl: String,
    val keyAlias: String,
    val enabled: Boolean = true,
    val createdAt: Long = 0L
)

@Entity(
    tableName = "model_infos",
    foreignKeys = [
        ForeignKey(
            entity = ProviderEntity::class,
            parentColumns = ["id"],
            childColumns = ["providerId"],
            onDelete = ForeignKey.CASCADE
        )
    ],
    indices = [
        Index(value = ["providerId"]),
        Index(value = ["providerId", "modelId"], unique = true)
    ]
)
data class ModelInfoEntity(
    @PrimaryKey val id: String,
    val providerId: String,
    val modelId: String,
    val capabilitiesJson: String,
    val inputPricePer1M: Double,
    val outputPricePer1M: Double
)
