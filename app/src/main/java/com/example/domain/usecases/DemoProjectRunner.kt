package com.example.domain.usecases

import com.example.data.room.AppDatabase
import com.example.data.room.entity.AuditLogEntity
import com.example.data.room.entity.MessageEntity
import com.example.domain.models.AppLanguage
import com.example.domain.models.MessageScope
import com.example.domain.models.ProjectStatus
import com.example.domain.repository.OrganizationRepository
import com.example.domain.repository.ProjectRepository
import com.example.domain.repository.ProviderRepository
import kotlinx.coroutines.flow.first
import java.util.UUID

/**
 * Executes a real end-to-end demo project across the live BYOK pipeline:
 * Intake (CEO) -> Routing (COO) -> Planning & Validation (PMO) -> Auto-Lock ->
 * Background DAG Execution -> Risk-Based Review -> Final QA & Executive Summary.
 *
 * Requires at least 1 enabled LLM provider with a valid API key and configured model
 * (zero mock responses in production code).
 */
class DemoProjectRunner(
    private val database: AppDatabase,
    private val organizationRepository: OrganizationRepository,
    private val providerRepository: ProviderRepository,
    private val projectRepository: ProjectRepository
) {
    suspend fun launchDemoProject(language: AppLanguage): Result<String> = runCatching {
        val providers = providerRepository.observeProviders().first()
        val readyProvider = providers.firstOrNull { it.provider.enabled && it.hasKey && it.models.isNotEmpty() }
        val defaultSelection = providerRepository.observeDefaultModel().first()
        val hasValidDefault = !defaultSelection.providerId.isNullOrBlank() &&
            !defaultSelection.modelId.isNullOrBlank() &&
            providers.any { it.provider.id == defaultSelection.providerId && it.provider.enabled && it.hasKey }

        require(readyProvider != null || hasValidDefault) {
            if (language == AppLanguage.AR) {
                "يرجى إضافة وتفعيل مزود LLM ومفتاح API واحد على الأقل مع نموذج في الإعدادات قبل تشغيل المشروع التجريبي."
            } else {
                "Please add and enable at least one LLM provider, API key, and model in Settings before running the demo project."
            }
        }

        organizationRepository.ensureSeeded()

        val demoPrompt = if (language == AppLanguage.AR) {
            "إعداد حزمة إطلاق تنافسية لزجاجة مياه ذكية صديقة للبيئة: بحث اتجاهين في السوق، جدول تسعير واقتصاديات الوحدة، رسم بياني PNG للمبيعات المتوقعة للربع الأول-الرابع، وملخص تنفيذي بصيغتي Markdown و DOCX."
        } else {
            "Prepare a concise competitive launch kit for an eco-friendly smart water bottle: research 2 market trends, build a pricing and unit-economics table, generate a bar chart PNG of projected Q1-Q4 units, and deliver a Markdown & DOCX executive brief."
        }

        val projectId = projectRepository.createProject(
            rawRequest = demoPrompt,
            language = language.code,
            attachments = emptyList()
        ).getOrThrow()

        var project = projectRepository.getProject(projectId)
            ?: throw IllegalStateException("Demo project vanished after intake.")

        if (project.status == ProjectStatus.CLARIFYING) {
            val questions = projectRepository.getPendingClarifications(projectId)
            val autoAnswers = questions.associate { q ->
                val defaultAnswer = if (language == AppLanguage.AR) {
                    "الجمهور المستهدف: الرياضيون والمهنيون في المدن؛ النطاق: سوق الخليج وأوروبا؛ السقف السعري المستهدف 49 دولاراً."
                } else {
                    "Target audience: urban professionals & fitness enthusiasts; Geography: US & EU; Target retail price: $49."
                }
                q.questionNumber to defaultAnswer
            }
            if (autoAnswers.isNotEmpty()) {
                projectRepository.submitClarificationAnswers(projectId, autoAnswers).getOrThrow()
            }
        }

        project = projectRepository.getProject(projectId)
            ?: throw IllegalStateException("Demo project missing after clarification.")

        if (project.status == ProjectStatus.ROUTING || project.status == ProjectStatus.DRAFT) {
            projectRepository.executeCooRouting(projectId).getOrThrow()
        }

        projectRepository.generatePlan(projectId).getOrThrow()

        project = projectRepository.getProject(projectId)
            ?: throw IllegalStateException("Demo project missing after plan generation.")

        if (!project.planLocked) {
            projectRepository.approveAndLockPlan(projectId, "Demo project auto-locked by Chairman").getOrThrow()
        }

        projectRepository.startExecution(projectId).getOrThrow()

        val now = System.currentTimeMillis()
        database.storageDao().insertAuditLog(
            AuditLogEntity(
                id = UUID.randomUUID().toString(),
                actor = "chairman",
                action = "DEMO_PROJECT_STARTED",
                detail = "Launched end-to-end demo project '${project.title}' ($projectId) via live BYOK pipeline.",
                createdAt = now
            )
        )
        database.collaborationDao().insertMessage(
            MessageEntity(
                id = UUID.randomUUID().toString(),
                scope = MessageScope.OPS,
                scopeId = projectId,
                authorId = "emp_ceo",
                content = "Demo project '${project.title}' routed, planned, locked, and started on live DAG scheduler.",
                createdAt = now
            )
        )

        projectId
    }
}
