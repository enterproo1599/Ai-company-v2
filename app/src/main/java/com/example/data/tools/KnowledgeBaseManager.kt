package com.example.data.tools

import com.example.data.room.AppDatabase
import com.example.data.room.entity.KnowledgeChunkEntity
import com.example.data.room.entity.KnowledgeDocEntity
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.firstOrNull
import java.util.UUID

data class KnowledgeSearchHit(
    val docId: String,
    val docTitle: String,
    val chunkIndex: Int,
    val text: String
)

/**
 * Chunks Chairman-uploaded documents into Room FTS4 `knowledge_chunks_fts`
 * and executes full-text searches for agents.
 */
class KnowledgeBaseManager(
    private val database: AppDatabase
) {
    fun observeDocs(): Flow<List<KnowledgeDocEntity>> =
        database.storageDao().observeKnowledgeDocs()

    suspend fun ingestDocument(
        title: String,
        path: String,
        rawText: String,
        chunkSizeChars: Int = 500,
        overlapChars: Int = 80
    ): KnowledgeDocEntity {
        val cleanText = rawText.trim()
        val docId = "kdoc_${UUID.randomUUID().toString().take(8)}"
        val doc = KnowledgeDocEntity(
            id = docId,
            title = title.trim().ifEmpty { path.substringAfterLast('/') },
            path = path,
            createdAt = System.currentTimeMillis()
        )
        database.storageDao().insertKnowledgeDoc(doc)

        val chunksText = chunkText(cleanText, chunkSizeChars, overlapChars)
        val entities = chunksText.mapIndexed { idx, chunk ->
            KnowledgeChunkEntity(
                docId = docId,
                chunkIndex = idx,
                text = chunk
            )
        }
        if (entities.isNotEmpty()) {
            database.storageDao().insertKnowledgeChunks(entities)
        }
        return doc
    }

    suspend fun deleteDocument(docId: String) {
        database.storageDao().deleteKnowledgeDoc(docId)
    }

    suspend fun search(query: String, limit: Int = 6): List<KnowledgeSearchHit> {
        val ftsQuery = buildSafeFtsQuery(query)
        if (ftsQuery.isBlank()) return emptyList()

        val matches = runCatching {
            database.storageDao().searchKnowledgeChunks(ftsQuery, limit)
        }.getOrElse {
            emptyList()
        }
        if (matches.isEmpty()) return emptyList()

        val docsMap = database.storageDao().observeKnowledgeDocs().firstOrNull()
            ?.associateBy { it.id }
            .orEmpty()

        return matches.map { chunk ->
            val docTitle = docsMap[chunk.docId]?.title ?: chunk.docId
            KnowledgeSearchHit(
                docId = chunk.docId,
                docTitle = docTitle,
                chunkIndex = chunk.chunkIndex,
                text = chunk.text
            )
        }
    }

    companion object {
        fun chunkText(text: String, chunkSize: Int = 500, overlap: Int = 80): List<String> {
            if (text.isBlank()) return emptyList()
            if (text.length <= chunkSize) return listOf(text)
            val result = mutableListOf<String>()
            var start = 0
            val step = (chunkSize - overlap).coerceAtLeast(100)
            while (start < text.length) {
                val end = (start + chunkSize).coerceAtMost(text.length)
                result.add(text.substring(start, end).trim())
                if (end >= text.length) break
                start += step
            }
            return result
        }

        fun buildSafeFtsQuery(raw: String): String {
            val tokens = raw.trim()
                .split(Regex("[^\\p{L}\\p{N}_]+"))
                .map { it.trim() }
                .filter { it.length >= 2 }
                .distinct()
                .take(8)
            if (tokens.isEmpty()) return ""
            return tokens.joinToString(" OR ") { "$it*" }
        }
    }
}
