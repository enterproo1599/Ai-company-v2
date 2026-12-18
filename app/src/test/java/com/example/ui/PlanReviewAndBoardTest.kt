package com.example.ui

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextInput
import com.example.data.room.entity.ApprovalEntity
import com.example.data.room.entity.ChangeRequestEntity
import com.example.data.room.entity.EmployeeEntity
import com.example.data.room.entity.ProjectEntity
import com.example.data.room.entity.TaskDependencyEntity
import com.example.data.room.entity.TaskEntity
import com.example.domain.models.AppLanguage
import com.example.domain.models.AppThemeMode
import com.example.domain.models.ApprovalKind
import com.example.domain.models.ApprovalStatus
import com.example.domain.models.EmployeeStatus
import com.example.domain.models.PlannedTaskDto
import com.example.domain.models.ProjectPlanDto
import com.example.domain.models.ProjectStatus
import com.example.domain.models.RiskLevel
import com.example.domain.models.TaskStatus
import com.example.ui.components.ScreenUiState
import com.example.ui.screens.PlanReviewContentData
import com.example.ui.screens.ProjectsTabScreen
import com.example.ui.theme.AiCompanyTheme
import com.example.ui.theme.rememberAppStrings
import kotlinx.coroutines.flow.emptyFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class PlanReviewAndBoardTest {

    @get:Rule
    val composeRule = createComposeRule()

    private fun employee(id: String, name: String) = EmployeeEntity(
        id = id,
        departmentId = "dept_eng",
        managerId = null,
        name = name,
        nameAr = name,
        avatarSeed = id,
        title = "Engineer",
        titleAr = "مهندس",
        bio = "Bio",
        experienceYears = 5,
        expertiseJson = "[]",
        personality = "Analytical",
        commStyle = "Clear",
        authority = "Normal",
        allowedToolsJson = "[]",
        providerId = null,
        modelId = null,
        fallbackProviderId = null,
        fallbackModelId = null,
        temperature = 0.3,
        rolePrompt = "Role",
        status = EmployeeStatus.ACTIVE
    )

    @Test
    fun planReview_showsCostWarning_allowsEditAndLock_andRendersKanbanDependenciesAndChangeRequests() {
        var lockedProjectId: String? = null
        var autoApproveToggled = false

        val project = ProjectEntity(
            id = "proj_1",
            title = "Q4 Analytics",
            request = "Build Q4 analytics report",
            status = ProjectStatus.AWAITING_APPROVAL,
            language = "en",
            briefJson = null,
            planJson = null,
            planLocked = false,
            budgetCapUsd = 1.00,
            spentUsd = 0.0,
            createdAt = 100L
        )
        val plan = ProjectPlanDto(
            tasks = listOf(
                PlannedTaskDto(
                    id = "t1",
                    title = "Ingest CSV",
                    description = "Parse input CSV",
                    ownerId = "emp_swe",
                    reviewerId = "emp_cqo",
                    riskLevel = RiskLevel.LOW,
                    acceptanceCriteria = "Valid rows",
                    dependsOnIds = emptyList(),
                    estimatedCostUsd = 0.70
                ),
                PlannedTaskDto(
                    id = "t2",
                    title = "Render Report",
                    description = "Generate PDF",
                    ownerId = "emp_head_research",
                    reviewerId = "emp_cqo",
                    riskLevel = RiskLevel.MEDIUM,
                    acceptanceCriteria = "PDF valid",
                    dependsOnIds = listOf("t1"),
                    estimatedCostUsd = 0.80
                )
            ),
            totalEstimatedCostUsd = 1.50,
            summary = "Two-stage analytics pipeline",
            budgetWarning = "Estimated total cost ($1.50) exceeds budget cap ($1.00)."
        )
        val tasks = listOf(
            TaskEntity("t1", "proj_1", "Ingest CSV", "Parse input CSV", "emp_swe", "emp_cqo", RiskLevel.LOW, "Valid rows", TaskStatus.Backlog, createdAt = 1L, updatedAt = 1L),
            TaskEntity("t2", "proj_1", "Render Report", "Generate PDF", "emp_head_research", "emp_cqo", RiskLevel.MEDIUM, "PDF valid", TaskStatus.Backlog, createdAt = 2L, updatedAt = 2L)
        )
        val deps = listOf(TaskDependencyEntity(taskId = "t2", dependsOnTaskId = "t1"))
        val employees = listOf(
            employee("emp_swe", "Omar"),
            employee("emp_head_research", "Salma"),
            employee("emp_cqo", "Nadia")
        )

        composeRule.setContent {
            AiCompanyTheme(themeMode = AppThemeMode.DARK, language = AppLanguage.EN) {
                val strings = rememberAppStrings(AppLanguage.EN)
                ProjectsTabScreen(
                    strings = strings,
                    language = AppLanguage.EN,
                    state = ScreenUiState.Content(
                        PlanReviewContentData(
                            projects = listOf(project),
                            project = project,
                            plan = plan,
                            tasks = tasks,
                            dependencies = deps,
                            approvals = emptyList(),
                            changeRequests = emptyList(),
                            activeEmployees = employees,
                            autoApprovePlans = false,
                            isPlanning = false
                        )
                    ),
                    events = emptyFlow(),
                    onRetry = {},
                    onGeneratePlan = {},
                    onLockPlan = { lockedProjectId = it },
                    onToggleAutoApprove = { autoApproveToggled = it }
                )
            }
        }

        composeRule.waitForIdle()
        composeRule.onNodeWithTag("plan_cost_summary_card").assertIsDisplayed()
        composeRule.onNodeWithText("Estimated total cost ($1.50) exceeds budget cap ($1.00).").assertIsDisplayed()
        composeRule.onNodeWithTag("auto_approve_switch").performClick()
        assertTrue(autoApproveToggled)

        composeRule.onNodeWithTag("projects_lazy_list").performScrollToNode(hasTestTag("task_card_t1"))
        composeRule.onNodeWithTag("task_card_t1").assertIsDisplayed()
        composeRule.onNodeWithTag("projects_lazy_list").performScrollToNode(hasTestTag("lock_plan_btn"))
        composeRule.onNodeWithTag("lock_plan_btn").performClick()
        assertEquals("proj_1", lockedProjectId)

        // Switch to Kanban Board sub-tab
        composeRule.onNodeWithTag("projects_lazy_list").performScrollToNode(hasTestTag("projects_subtab_1"))
        composeRule.onNodeWithTag("projects_subtab_1").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("projects_lazy_list").performScrollToNode(hasTestTag("kanban_board_section"))
        composeRule.onNodeWithTag("kanban_board_section").assertIsDisplayed()
        composeRule.onNodeWithTag("kanban_column_Backlog").assertIsDisplayed()
        composeRule.onNodeWithTag("kanban_task_t1").assertIsDisplayed()

        // Switch to Dependencies sub-tab
        composeRule.onNodeWithTag("projects_lazy_list").performScrollToNode(hasTestTag("projects_subtab_2"))
        composeRule.onNodeWithTag("projects_subtab_2").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("projects_lazy_list").performScrollToNode(hasTestTag("dependency_dag_section"))
        composeRule.onNodeWithTag("dependency_dag_section").assertIsDisplayed()
        composeRule.onNodeWithTag("dependency_wave_0").assertIsDisplayed()
        composeRule.onNodeWithTag("dependency_wave_1").assertIsDisplayed()

        // Switch to Change Requests sub-tab (unlocked state prompt)
        composeRule.onNodeWithTag("projects_lazy_list").performScrollToNode(hasTestTag("projects_subtab_3"))
        composeRule.onNodeWithTag("projects_subtab_3").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("projects_lazy_list").performScrollToNode(hasTestTag("change_requests_section"))
        composeRule.onNodeWithTag("change_requests_section").assertIsDisplayed()
    }

    @Test
    fun lockedProject_submitsAndDecidesChangeRequest() {
        var submittedCr: Pair<String, String>? = null
        var decidedCr: Pair<String, Boolean>? = null

        val lockedProject = ProjectEntity(
            id = "proj_locked",
            title = "Locked Project",
            request = "Request",
            status = ProjectStatus.EXECUTING,
            language = "en",
            planJson = null,
            planLocked = true,
            budgetCapUsd = 2.00,
            spentUsd = 0.0,
            createdAt = 100L
        )
        val pendingCr = ChangeRequestEntity(
            id = "cr_1",
            projectId = "proj_locked",
            description = "Add Arabic executive slide",
            impactJson = "{\"summary\":\"+$0.10\",\"addedTasks\":[]}",
            status = ApprovalStatus.PENDING,
            createdAt = 200L
        )

        val blockedTask = TaskEntity(
            id = "t_blk",
            projectId = "proj_locked",
            title = "Blocked Task",
            description = "Desc",
            ownerId = "emp_swe",
            reviewerId = "emp_cqo",
            riskLevel = RiskLevel.LOW,
            acceptanceCriteria = "Done",
            status = TaskStatus.Blocked,
            blockedReason = "401 Unauthorized",
            createdAt = 100L,
            updatedAt = 100L
        )
        var unblockedTaskId: String? = null

        composeRule.setContent {
            AiCompanyTheme(themeMode = AppThemeMode.DARK, language = AppLanguage.EN) {
                val strings = rememberAppStrings(AppLanguage.EN)
                ProjectsTabScreen(
                    strings = strings,
                    language = AppLanguage.EN,
                    state = ScreenUiState.Content(
                        PlanReviewContentData(
                            projects = listOf(lockedProject),
                            project = lockedProject,
                            plan = ProjectPlanDto(emptyList(), 0.0, "Locked"),
                            tasks = listOf(blockedTask),
                            dependencies = emptyList(),
                            approvals = listOf(
                                ApprovalEntity("ap_1", "proj_locked", ApprovalKind.PLAN, "proj_locked", ApprovalStatus.APPROVED, 150L, 160L, "Locked")
                            ),
                            changeRequests = listOf(pendingCr),
                            activeEmployees = emptyList(),
                            autoApprovePlans = false,
                            isPlanning = false
                        )
                    ),
                    events = emptyFlow(),
                    onRetry = {},
                    onGeneratePlan = {},
                    onLockPlan = {},
                    onSubmitChangeRequest = { _, d, i -> submittedCr = d to i },
                    onDecideChangeRequest = { id, ok -> decidedCr = id to ok },
                    onUnblockTask = { _, taskId -> unblockedTaskId = taskId }
                )
            }
        }

        composeRule.waitForIdle()
        composeRule.onNodeWithTag("execute_project_btn").assertIsDisplayed()
        composeRule.onNodeWithTag("pause_project_btn").assertIsDisplayed()
        composeRule.onNodeWithTag("projects_lazy_list").performScrollToNode(hasTestTag("unblock_plan_task_t_blk"))
        composeRule.onNodeWithTag("unblock_plan_task_t_blk").performClick()
        assertEquals("t_blk", unblockedTaskId)

        composeRule.onNodeWithTag("projects_lazy_list").performScrollToNode(hasTestTag("projects_subtab_3"))
        composeRule.onNodeWithTag("projects_subtab_3").performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("new_change_request_btn").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("cr_description_input").performTextInput("Extra chart")
        composeRule.onNodeWithTag("cr_impact_input").performTextInput("Low impact")
        composeRule.onNodeWithTag("submit_cr_dialog_btn").performClick()
        assertEquals("Extra chart" to "Low impact", submittedCr)

        composeRule.onNodeWithTag("approve_cr_cr_1").performScrollTo().performClick()
        assertEquals("cr_1" to true, decidedCr)
    }
}
