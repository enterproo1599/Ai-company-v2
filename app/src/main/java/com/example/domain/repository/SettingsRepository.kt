package com.example.domain.repository

import com.example.domain.models.AppLanguage
import com.example.domain.models.AppThemeMode
import kotlinx.coroutines.flow.Flow

interface SettingsRepository {
    val language: Flow<AppLanguage>
    val themeMode: Flow<AppThemeMode>
    suspend fun setLanguage(language: AppLanguage)
    suspend fun setThemeMode(themeMode: AppThemeMode)
    suspend fun verifyDatabaseHealth(): Result<Int>
}
