package com.example.data.repositories

import com.example.data.room.dao.StorageDao
import com.example.data.room.entity.SettingEntity
import com.example.domain.models.AppLanguage
import com.example.domain.models.AppThemeMode
import com.example.domain.repository.SettingsRepository
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

class SettingsRepositoryImpl(
    private val storageDao: StorageDao
) : SettingsRepository {

    override val language: Flow<AppLanguage> =
        storageDao.observeSetting(KEY_LANGUAGE).map { AppLanguage.fromCode(it) }

    override val themeMode: Flow<AppThemeMode> =
        storageDao.observeSetting(KEY_THEME_MODE).map { AppThemeMode.fromCode(it) }

    override suspend fun setLanguage(language: AppLanguage) {
        storageDao.putSetting(SettingEntity(key = KEY_LANGUAGE, value = language.code))
    }

    override suspend fun setThemeMode(themeMode: AppThemeMode) {
        storageDao.putSetting(SettingEntity(key = KEY_THEME_MODE, value = themeMode.code))
    }

    override suspend fun verifyDatabaseHealth(): Result<Int> = runCatching {
        storageDao.countSettings()
    }

    companion object {
        const val KEY_LANGUAGE = "app_language"
        const val KEY_THEME_MODE = "app_theme_mode"
    }
}
