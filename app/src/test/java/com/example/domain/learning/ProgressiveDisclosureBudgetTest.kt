package com.example.domain.learning

import com.example.data.room.entity.SkillEntity
import com.example.domain.engine.PromptAssembler
import com.example.domain.engine.SkillManager
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class ProgressiveDisclosureBudgetTest {

    @Test
    fun twoHundredSkills_indexStaysUnder40LinesAnd1200Tokens() {
        val skills = (1..200).map { i ->
            SkillEntity(
                id = "s_$i",
                name = "workflow-skill-$i",
                description = "Detailed reusable workflow number $i covering analysis, formatting, verification, and export steps",
                category = if (i % 2 == 0) "engineering" else "finance",
                tagsJson = """["tag$i","workflow","automation"]""",
                markdownBody = "# Skill $i\n" + "long body ".repeat(200),
                usageCount = i % 10,
                successCount = i % 7,
                enabled = true,
                trusted = true,
                updatedAt = System.currentTimeMillis() - (i * 1000L)
            )
        }

        val lines = SkillManager.buildSkillIndex("finance workflow export", skills)
        val totalTokens = PromptAssembler.approxTokens(lines.joinToString("\n"))

        assertTrue("Expected <= 40 lines, got ${lines.size}", lines.size <= 40)
        assertTrue("Expected <= 1200 tokens, got $totalTokens", totalTokens <= 1_200)
    }

    @Test
    fun bm25Index_ranksMatchingSkillAboveIrrelevantSkills() {
        val now = System.currentTimeMillis()
        val skills = listOf(
            SkillEntity("s1", "generic-notes", "Take meeting notes", "ops", """["notes"]""", markdownBody = "notes", updatedAt = now),
            SkillEntity("s2", "kubernetes-pod-debug", "Debug failing Kubernetes pods and inspect container logs", "eng", """["k8s","kubernetes","pods","logs"]""", markdownBody = "k8s", updatedAt = now - 1_000L),
            SkillEntity("s3", "invoice-generator", "Create PDF invoices", "finance", """["invoice","pdf"]""", markdownBody = "pdf", updatedAt = now)
        )

        val lines = SkillManager.buildSkillIndex("fix failing kubernetes pod logs", skills, nowMs = now)
        assertTrue(lines.first().startsWith("- kubernetes-pod-debug"))
    }
}
