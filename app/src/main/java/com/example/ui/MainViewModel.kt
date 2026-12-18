package com.example.ui

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.domain.models.AppLanguage
import com.example.domain.models.AppThemeMode
import com.example.domain.repository.SettingsRepository
import com.example.ui.components.ScreenUiState
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

data class SettingsContentData(
    val language: AppLanguage,
    val themeMode: AppThemeMode,
    val dbHealthy: Boolean,
    val persistedSettingsCount: Int
)

data class MainUiState(
    val language: AppLanguage = AppLanguage.AR,
    val themeMode: AppThemeMode = AppThemeMode.DARK,
    val settingsState: ScreenUiState<SettingsContentData> = ScreenUiState.Loading
)

class MainViewModel(
    private val settingsRepository: SettingsRepository
) : ViewModel() {

    private val dbCheckState = MutableStateFlow<Result<Int>?>(null)

    val uiState: StateFlow<MainUiState> = combine(
        settingsRepository.language,
        settingsRepository.themeMode,
        dbCheckState
    ) { lang, theme, dbResult ->
        val settingsUiState = when {
            dbResult == null -> ScreenUiState.Loading
            dbResult.isFailure -> ScreenUiState.Error(
                dbResult.exceptionOrNull()?.localizedMessage ?: "Database error"
            )
            else -> ScreenUiState.Content(
                SettingsContentData(
                    language = lang,
                    themeMode = theme,
                    dbHealthy = true,
                    persistedSettingsCount = dbResult.getOrDefault(0)
                )
            )
        }
        MainUiState(
            language = lang,
            themeMode = theme,
            settingsState = settingsUiState
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000),
        initialValue = MainUiState()
    )

    init {
        refreshDatabaseHealth()
    }

    fun refreshDatabaseHealth() {
        viewModelScope.launch {
            dbCheckState.value = settingsRepository.verifyDatabaseHealth()
        }
    }

    fun setLanguage(language: AppLanguage) {
        viewModelScope.launch {
            settingsRepository.setLanguage(language)
            refreshDatabaseHealth()
        }
    }

    fun setThemeMode(themeMode: AppThemeMode) {
        viewModelScope.launch {
            settingsRepository.setThemeMode(themeMode)
            refreshDatabaseHealth()
        }
    }
}
