package com.example.data.providers

import com.example.domain.models.LlmRequest
import com.example.domain.models.ModelInfo
import com.example.domain.models.ProviderCapabilities
import com.example.domain.models.StreamEvent
import kotlinx.coroutines.flow.Flow

interface LlmProvider {
    val capabilities: ProviderCapabilities
    fun chat(request: LlmRequest): Flow<StreamEvent>
    suspend fun listModels(): Result<List<ModelInfo>>
    suspend fun testConnection(): Result<String>
}
