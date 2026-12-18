package com.example.data.room.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Update
import androidx.room.Upsert
import com.example.data.room.entity.ModelInfoEntity
import com.example.data.room.entity.ProviderEntity
import kotlinx.coroutines.flow.Flow

@Dao
interface ProviderDao {
    @Query("SELECT * FROM providers ORDER BY name ASC")
    fun observeProviders(): Flow<List<ProviderEntity>>

    @Query("SELECT * FROM providers ORDER BY name ASC")
    suspend fun getAllProviders(): List<ProviderEntity>

    @Query("SELECT * FROM providers WHERE id = :id")
    suspend fun getProvider(id: String): ProviderEntity?

    @Upsert
    suspend fun upsertProvider(provider: ProviderEntity)

    @Update
    suspend fun updateProvider(provider: ProviderEntity)

    @Query("DELETE FROM providers WHERE id = :id")
    suspend fun deleteProvider(id: String)

    @Query("SELECT * FROM model_infos ORDER BY modelId ASC")
    fun observeAllModels(): Flow<List<ModelInfoEntity>>

    @Query("SELECT * FROM model_infos ORDER BY modelId ASC")
    suspend fun getAllModels(): List<ModelInfoEntity>

    @Query("SELECT * FROM model_infos WHERE providerId = :providerId ORDER BY modelId ASC")
    fun observeModelsForProvider(providerId: String): Flow<List<ModelInfoEntity>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertModels(models: List<ModelInfoEntity>)

    @Query("DELETE FROM model_infos WHERE id = :id")
    suspend fun deleteModel(id: String)

    @Query("DELETE FROM model_infos WHERE providerId = :providerId")
    suspend fun deleteModelsForProvider(providerId: String)
}
