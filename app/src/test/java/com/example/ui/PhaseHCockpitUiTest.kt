package com.example.ui

import android.content.Context
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.unit.LayoutDirection
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.data.room.AppDatabase
import com.example.domain.engine.HookEngine
import com.example.domain.engine.PlanArtifact
import com.example.domain.engine.RulesManager
import com.example.domain.models.AppLanguage
import com.example.domain.models.AppThemeMode
import com.example.ui.components.agent.AgentStepItem
import com.example.ui.components.agent.ApprovalDecision
import com.example.ui.components.agent.ApprovalSheet
import com.example.ui.components.agent.ContextMeter
import com.example.ui.components.agent.DiffViewer
import com.example.ui.components.agent.PlanCard
import com.example.ui.components.agent.StepCard
import com.example.ui.components.agent.StepKind
import com.example.ui.components.agent.buildUnifiedDiff
import com.example.ui.components.agent.groupConsecutiveReadOnlySteps
import com.example.ui.theme.AiCompanyTheme
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class PhaseHCockpitUiTest {

    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun stepCard_groupsConsecutiveReadOnlySteps_andExpandsOnTap() {
        val raw = listOf(
            AgentStepItem("s1", 1, StepKind.TOOL, "file.read", """{"path":"a.kt"}""", "hello", durationMs = 12),
            AgentStepItem("s2", 2, StepKind.TOOL, "file.glob", """{"pattern":"*.kt"}""", "a.kt\nb.kt", durationMs = 8),
            AgentStepItem("s3", 3, StepKind.TOOL, "web.read", """{"url":"https://example.com"}""", "ok", durationMs = 20),
            AgentStepItem("s4", 4, StepKind.TOOL, "file.write", """{"path":"out.txt"}""", "written", durationMs = 15)
        )
        val grouped = groupConsecutiveReadOnlySteps(raw, isArabic = false)
        assertEquals(2, grouped.size)
        assertEquals(StepKind.READ_GROUP, grouped[0].kind)
        assertEquals(3, grouped[0].groupedChildren.size)
        assertEquals("Read 3 files/lookups", grouped[0].title)
        assertEquals("file.write", grouped[1].title)

        composeRule.setContent {
            AiCompanyTheme(themeMode = AppThemeMode.DARK, language = AppLanguage.EN) {
                StepCard(item = grouped[1], isArabic = false)
            }
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("step_card_s4").assertIsDisplayed()
        composeRule.onNodeWithTag("step_card_header_s4").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("written", substring = true).assertIsDisplayed()
    }

    @Test
    fun approvalSheet_allFourOutcomes_wireIntoHookEngine() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        try {
            val rulesManager = RulesManager(db.storageDao())
            val hookEngine = HookEngine(db.agentV5Dao(), db.storageDao(), rulesManager)
            val decisions = mutableListOf<ApprovalDecision>()
            val sig = "shell.exec:pytest tests/"
            val cmd = "pytest tests/"

            composeRule.setContent {
                AiCompanyTheme(themeMode = AppThemeMode.DARK, language = AppLanguage.EN) {
                    ApprovalSheet(
                        toolName = "shell.exec",
                        tier = 2,
                        reason = "Runs local unit tests",
                        preview = cmd,
                        onDecision = { d ->
                            decisions.add(d)
                            when (d) {
                                ApprovalDecision.ApproveThisRun -> hookEngine.approveForRun("run_1", sig)
                                ApprovalDecision.ApproveAlwaysPattern -> {
                                    runBlocking { hookEngine.recordAlwaysAllowPattern("pytest") }
                                }
                                is ApprovalDecision.Deny -> {
                                    runBlocking {
                                        hookEngine.recordUserDenial(
                                            runId = "run_1",
                                            projectId = null,
                                            taskId = null,
                                            employeeId = "emp_dev",
                                            toolName = "shell.exec",
                                            reason = d.reason
                                        )
                                    }
                                }
                                ApprovalDecision.ApproveOnce -> Unit
                            }
                        }
                    )
                }
            }
            composeRule.waitForIdle()

            // 1. Once
            composeRule.onNodeWithTag("approval_once_btn").performClick()
            composeRule.waitForIdle()
            assertFalse(hookEngine.isCallApproved("run_1", sig, cmd, emptySet()))

            // 2. This run
            composeRule.onNodeWithTag("approval_this_run_btn").performClick()
            composeRule.waitForIdle()
            assertTrue(hookEngine.isCallApproved("run_1", sig, cmd, emptySet()))
            assertFalse(hookEngine.isCallApproved("run_2", sig, cmd, emptySet()))

            // 3. Always pattern
            composeRule.onNodeWithTag("approval_always_btn").performClick()
            composeRule.waitForIdle()
            assertTrue(hookEngine.getAlwaysAllowPatterns().contains("pytest"))
            assertTrue(hookEngine.isCallApproved("run_99", "other", "pytest -k foo", emptySet()))

            // 4. Deny with reason
            composeRule.onNodeWithTag("approval_deny_btn").performClick()
            composeRule.waitForIdle()
            composeRule.onNodeWithTag("approval_deny_reason_input").performTextReplacement("Do not touch tests")
            composeRule.onNodeWithTag("approval_confirm_deny_btn").performClick()
            composeRule.waitForIdle()

            assertEquals(4, decisions.size)
            assertEquals(ApprovalDecision.ApproveOnce, decisions[0])
            assertEquals(ApprovalDecision.ApproveThisRun, decisions[1])
            assertEquals(ApprovalDecision.ApproveAlwaysPattern, decisions[2])
            assertEquals(ApprovalDecision.Deny("Do not touch tests"), decisions[3])
        } finally {
            db.close()
        }
    }

    @Test
    fun planCard_editAndApprove_returnsUpdatedSteps() {
        var approvedPlan: PlanArtifact? = null
        val initial = PlanArtifact(
            planId = "p1",
            title = "Refactor parser",
            steps = listOf("Read parser", "Fix bug"),
            filesLikelyTouched = listOf("Parser.kt"),
            estimatedSteps = 2,
            estimatedCostUsd = 0.03
        )

        composeRule.setContent {
            AiCompanyTheme(themeMode = AppThemeMode.DARK, language = AppLanguage.EN) {
                PlanCard(
                    plan = initial,
                    onApprove = { approvedPlan = it },
                    onDismiss = {}
                )
            }
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("plan_edit_btn").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("plan_edit_input").performTextReplacement("Step A\nStep B\nStep C")
        composeRule.onNodeWithTag("plan_approve_btn").performClick()
        composeRule.waitForIdle()

        assertEquals(listOf("Step A", "Step B", "Step C"), approvedPlan?.steps)
    }

    @Test
    fun contextMeter_rendersAcrossColorThresholds() {
        composeRule.setContent {
            AiCompanyTheme(themeMode = AppThemeMode.DARK, language = AppLanguage.EN) {
                Box {
                    ContextMeter(estimatedTokens = 30_000, contextWindow = 100_000, modifier = Modifier.testTag("meter_green"))
                    ContextMeter(estimatedTokens = 70_000, contextWindow = 100_000, modifier = Modifier.testTag("meter_amber"))
                    ContextMeter(estimatedTokens = 92_000, contextWindow = 100_000, modifier = Modifier.testTag("meter_red"))
                }
            }
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("meter_green").assertIsDisplayed()
        composeRule.onNodeWithTag("meter_amber").assertIsDisplayed()
        composeRule.onNodeWithTag("meter_red").assertIsDisplayed()
    }

    @Test
    fun arabicRtl_forcesLtrInsideDiffViewer() {
        val diff = buildUnifiedDiff("line1\noldVal", "line1\nnewVal", "sample.kt")
        assertTrue(diff.contains("-oldVal"))
        assertTrue(diff.contains("+newVal"))

        composeRule.setContent {
            AiCompanyTheme(themeMode = AppThemeMode.DARK, language = AppLanguage.AR) {
                CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
                    DiffViewer(unifiedDiff = diff)
                }
            }
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("diff_viewer").assertIsDisplayed()
        composeRule.onNodeWithText("--- a/sample.kt", substring = true).assertIsDisplayed()
        composeRule.onNodeWithText("+++ b/sample.kt", substring = true).assertIsDisplayed()
        composeRule.onNodeWithText("+newVal", substring = true).assertIsDisplayed()
    }

    @Test
    fun traceList_500Steps_rendersSmoothlyWithoutCrash() {
        val items500 = (1..500).map { i ->
            AgentStepItem(
                id = "step_$i",
                step = i,
                kind = if (i % 5 == 0) StepKind.THOUGHT else StepKind.TOOL,
                title = "file.write #$i",
                outputPreview = "ok $i",
                durationMs = i.toLong()
            )
        }
        composeRule.setContent {
            AiCompanyTheme(themeMode = AppThemeMode.DARK, language = AppLanguage.EN) {
                LazyColumn(modifier = Modifier.fillMaxSize().testTag("trace_500_list")) {
                    items(items500, key = { it.id }) { item ->
                        StepCard(item = item, isArabic = false)
                    }
                }
            }
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("trace_500_list").assertIsDisplayed()
        composeRule.onNodeWithTag("step_card_step_1").assertIsDisplayed()
    }
}
