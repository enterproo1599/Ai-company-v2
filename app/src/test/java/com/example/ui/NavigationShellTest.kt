package com.example.ui

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.LayoutDirection
import com.example.domain.models.AppLanguage
import com.example.domain.models.AppThemeMode
import com.example.ui.components.ScreenUiState
import com.example.ui.theme.AiCompanyTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class NavigationShellTest {

    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun allFiveCockpitTabsAndSettingsGearOpen_andLanguageSwitchesRtlToLtr() {
        var currentLanguage by mutableStateOf(AppLanguage.AR)
        var currentTheme by mutableStateOf(AppThemeMode.DARK)
        var observedLayoutDirection: LayoutDirection? = null

        composeRule.setContent {
            AiCompanyTheme(
                themeMode = currentTheme,
                language = currentLanguage
            ) {
                observedLayoutDirection = LocalLayoutDirection.current
                AiCompanyShell(
                    uiState = MainUiState(
                        language = currentLanguage,
                        themeMode = currentTheme,
                        settingsState = ScreenUiState.Content(
                            SettingsContentData(
                                language = currentLanguage,
                                themeMode = currentTheme,
                                dbHealthy = true,
                                persistedSettingsCount = 2
                            )
                        )
                    ),
                    onLanguageChange = { currentLanguage = it },
                    onThemeModeChange = { currentTheme = it },
                    onRetrySettings = {}
                )
            }
        }

        composeRule.waitForIdle()
        assertEquals(LayoutDirection.Rtl, observedLayoutDirection)
        composeRule.onNodeWithTag("screen_agent_cockpit").assertIsDisplayed()

        composeRule.onNodeWithTag("nav_work").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("screen_work_hub").assertIsDisplayed()

        composeRule.onNodeWithTag("nav_team").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("screen_company").assertIsDisplayed()

        composeRule.onNodeWithTag("nav_library").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("screen_library_hub").assertIsDisplayed()

        composeRule.onNodeWithTag("nav_runtime").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("screen_runtime_hub").assertIsDisplayed()

        composeRule.onNodeWithTag("topbar_settings_button").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("screen_settings").assertIsDisplayed()

        composeRule.onNodeWithTag("add_provider_button").assertIsDisplayed()
        composeRule.onNodeWithTag("open_playground_button").assertIsDisplayed()

        composeRule.onNodeWithTag("lang_chip_en").performScrollTo().performClick()
        composeRule.waitForIdle()
        assertEquals(AppLanguage.EN, currentLanguage)
        assertEquals(LayoutDirection.Ltr, observedLayoutDirection)

        composeRule.onNodeWithTag("theme_btn_light").performScrollTo().performClick()
        composeRule.waitForIdle()
        assertEquals(AppThemeMode.LIGHT, currentTheme)

        composeRule.onNodeWithTag("settings_back_button").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("screen_runtime_hub").assertIsDisplayed()
    }
}
