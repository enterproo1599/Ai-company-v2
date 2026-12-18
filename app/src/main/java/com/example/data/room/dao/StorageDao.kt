package com.example.data.room.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Upsert
import com.example.data.room.entity.AttachmentEntity
import com.example.data.room.entity.AuditLogEntity
import com.example.data.room.entity.FileRecordEntity
import com.example.data.room.entity.KnowledgeChunkEntity
import com.example.data.room.entity.KnowledgeDocEntity
import com.example.data.room.entity.SettingEntity
import com.example.data.room.entity.UsageRecordEntity
import kotlinx.coroutines.flow.Flow

data class UsageBreakdownRow(
    val groupId: String?,
    val callCount: Int,
    val totalInTokens: Long,
    val totalOutTokens: Long,
    val totalCostUsd: Double
)

@Dao
interface StorageDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertAttachment(attachment: AttachmentEntity)

    @Query("SELECT * FROM attachments ORDER BY createdAt DESC")
    suspend fun getAllAttachments(): List<AttachmentEntity>

    @Query("SELECT * FROM attachments WHERE projectId = :projectId ORDER BY createdAt DESC")
    fun observeAttachments(projectId: String): Flow<List<AttachmentEntity>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertFileRecord(fileRecord: FileRecordEntity)

    @Query("SELECT * FROM file_records ORDER BY createdAt DESC")
    suspend fun getAllFileRecords(): List<FileRecordEntity>

    @Query("SELECT * FROM file_records WHERE projectId = :projectId ORDER BY createdAt DESC")
    fun observeFileRecords(projectId: String): Flow<List<FileRecordEntity>>

    @Query("SELECT * FROM file_records WHERE projectId = :projectId AND path = :path ORDER BY version ASC")
    suspend fun getFileHistory(projectId: String, path: String): List<FileRecordEntity>

    @Query("SELECT * FROM file_records ORDER BY createdAt DESC")
    fun observeAllFileRecords(): Flow<List<FileRecordEntity>>

    @Upsert
    suspend fun insertKnowledgeDoc(doc: KnowledgeDocEntity)

    @Query("SELECT * FROM knowledge_docs ORDER BY createdAt DESC")
    fun observeKnowledgeDocs(): Flow<List<KnowledgeDocEntity>>

    @Query("SELECT * FROM knowledge_docs ORDER BY createdAt DESC")
    suspend fun getAllKnowledgeDocs(): List<KnowledgeDocEntity>

    @Query("DELETE FROM knowledge_docs WHERE id = :docId")
    suspend fun deleteKnowledgeDoc(docId: String)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertKnowledgeChunks(chunks: List<KnowledgeChunkEntity>)

    @Query("SELECT * FROM knowledge_chunks ORDER BY id ASC")
    suspend fun getAllKnowledgeChunks(): List<KnowledgeChunkEntity>

    @Query(
        """
        SELECT kc.* FROM knowledge_chunks kc
        JOIN knowledge_chunks_fts fts ON kc.id = fts.rowid
        WHERE knowledge_chunks_fts MATCH :query
        LIMIT :limit
        """
    )
    suspend fun searchKnowledgeChunks(query: String, limit: Int = 8): List<KnowledgeChunkEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertAuditLog(log: AuditLogEntity)

    @Query("SELECT * FROM audit_logs ORDER BY createdAt DESC LIMIT :limit")
    fun observeAuditLogs(limit: Int = 200): Flow<List<AuditLogEntity>>

    @Query("SELECT * FROM audit_logs ORDER BY createdAt DESC")
    suspend fun getAllAuditLogs(): List<AuditLogEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertUsageRecord(usage: UsageRecordEntity)

    @Query("SELECT * FROM usage_records ORDER BY createdAt DESC")
    suspend fun getAllUsageRecords(): List<UsageRecordEntity>

    @Query("SELECT COALESCE(SUM(costUsd), 0.0) FROM usage_records")
    fun observeTotalSpendUsd(): Flow<Double>

    @Query("SELECT COALESCE(SUM(inTokens + outTokens), 0) FROM usage_records")
    fun observeTotalTokens(): Flow<Long>

    @Query(
        """
        SELECT projectId AS groupId,
               COUNT(*) AS callCount,
               COALESCE(SUM(inTokens), 0) AS totalInTokens,
               COALESCE(SUM(outTokens), 0) AS totalOutTokens,
               COALESCE(SUM(costUsd), 0.0) AS totalCostUsd
        FROM usage_records
        GROUP BY projectId
        ORDER BY totalCostUsd DESC
        """
    )
    fun observeUsageByProject(): Flow<List<UsageBreakdownRow>>

    @Query(
        """
        SELECT providerId AS groupId,
               COUNT(*) AS callCount,
               COALESCE(SUM(inTokens), 0) AS totalInTokens,
               COALESCE(SUM(outTokens), 0) AS totalOutTokens,
               COALESCE(SUM(costUsd), 0.0) AS totalCostUsd
        FROM usage_records
        GROUP BY providerId
        ORDER BY totalCostUsd DESC
        """
    )
    fun observeUsageByProvider(): Flow<List<UsageBreakdownRow>>

    @Query(
        """
        SELECT employeeId AS groupId,
               COUNT(*) AS callCount,
               COALESCE(SUM(inTokens), 0) AS totalInTokens,
               COALESCE(SUM(outTokens), 0) AS totalOutTokens,
               COALESCE(SUM(costUsd), 0.0) AS totalCostUsd
        FROM usage_records
        GROUP BY employeeId
        ORDER BY totalCostUsd DESC
        """
    )
    fun observeUsageByEmployee(): Flow<List<UsageBreakdownRow>>

    @Query("SELECT COALESCE(SUM(costUsd), 0.0) FROM usage_records WHERE projectId = :projectId")
    suspend fun getProjectSpendUsd(projectId: String): Double

    @Query("SELECT COALESCE(SUM(costUsd), 0.0) FROM usage_records WHERE projectId = :projectId AND employeeId = :employeeId")
    suspend fun getEmployeeProjectSpendUsd(projectId: String, employeeId: String): Double

    @Query("SELECT COALESCE(SUM(costUsd), 0.0) FROM usage_records WHERE createdAt >= :sinceMs")
    suspend fun getSpendSinceUsd(sinceMs: Long): Double

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun putSetting(setting: SettingEntity)

    @Query("SELECT * FROM settings ORDER BY `key` ASC")
    suspend fun getAllSettings(): List<SettingEntity>

    @Query("SELECT value FROM settings WHERE `key` = :key")
    suspend fun getSetting(key: String): String?

    @Query("SELECT value FROM settings WHERE `key` = :key")
    fun observeSetting(key: String): Flow<String?>

    @Query("SELECT * FROM settings WHERE `key` LIKE :prefix || '%' ORDER BY `key` ASC")
    suspend fun getSettingsByPrefix(prefix: String): List<SettingEntity>

    @Query("SELECT * FROM settings WHERE `key` LIKE :prefix || '%' ORDER BY `key` ASC")
    fun observeSettingsByPrefix(prefix: String): Flow<List<SettingEntity>>

    @Query("DELETE FROM settings WHERE `key` = :key")
    suspend fun deleteSetting(key: String)

    @Query("DELETE FROM settings WHERE `key` LIKE :prefix || '%'")
    suspend fun deleteSettingsByPrefix(prefix: String)

    @Query("SELECT COUNT(*) FROM settings")
    suspend fun countSettings(): Int
}
