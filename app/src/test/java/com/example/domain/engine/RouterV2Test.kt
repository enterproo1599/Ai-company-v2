package com.example.domain.engine

import com.example.data.room.entity.EmployeeEntity
import com.example.domain.models.EmployeeStatus
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.atomic.AtomicInteger

class RouterV2Test {

    private fun emp(id: String, title: String, expertise: String = "[]", dept: String = "dept_1"): EmployeeEntity =
        EmployeeEntity(
            id = id,
            departmentId = dept,
            name = title,
            nameAr = title,
            avatarSeed = id,
            title = title,
            titleAr = title,
            bio = "",
            experienceYears = 5,
            expertiseJson = expertise,
            personality = "",
            commStyle = "",
            authority = "",
            allowedToolsJson = "[]",
            rolePrompt = "",
            status = EmployeeStatus.ACTIVE
        )

    private val customRoster = listOf(
        emp("custom_alpha", "Founder CEO", "[\"strategy\",\"executive\"]", "dept_exec"),
        emp("custom_beta", "Mobile Backend Developer", "[\"kotlin\",\"python\",\"api\",\"testing\"]", "dept_eng"),
        emp("custom_gamma", "Financial Modeling Analyst", "[\"excel\",\"budget\",\"csv\",\"pricing\"]", "dept_fin"),
        emp("custom_delta", "Market Intelligence Researcher", "[\"research\",\"competitor\",\"citation\"]", "dept_res"),
        emp("custom_eps", "Brand Content Writer", "[\"copywriting\",\"blog\",\"pdf\",\"marketing\"]", "dept_mkt")
    )

    @Test
    fun slashCommandsAndProjectFastPath_bypassLlmTriage() = runTest {
        val calls = AtomicInteger(0)
        val router = RouterV2(triageLlm = RouterTriageLlm { _, _ ->
            calls.incrementAndGet()
            """{"mode":"SOLO","employee":"custom_beta"}"""
        })

        val planRes = router.route("/plan Build offline-first Kotlin sync cache", customRoster)
        assertEquals(RouterV2Mode.SOLO, planRes.mode)
        assertTrue(planRes.planMode)
        assertEquals("custom_beta", planRes.employeeId)

        val projRes = router.route("Create a full project company plan with roadmap and deliverables", customRoster)
        assertEquals(RouterV2Mode.PROJECT, projRes.mode)
        assertEquals("custom_alpha", projRes.employeeId)

        assertEquals("Fast paths must not burn utility LLM triage calls", 0, calls.get())
    }

    @Test
    fun triageLlmJsonAndNormalizedCache_routeCorrectlyAndFallbackCleanly() = runTest {
        val calls = AtomicInteger(0)
        val router = RouterV2(triageLlm = RouterTriageLlm { _, prompt ->
            calls.incrementAndGet()
            when {
                prompt.contains("ambiguous", ignoreCase = true) ->
                    """{"mode":"CLARIFY","employee":"custom_delta","toolsets":["web+"],"risk":"low","clarify":"Which region should we benchmark first?","reason":"Missing scope"}"""
                prompt.contains("corrupt", ignoreCase = true) ->
                    "NOT VALID JSON AT ALL"
                else ->
                    """{"mode":"SOLO","employee":"custom_gamma","toolsets":["docs","core"],"risk":"med","clarify":null,"reason":"Spreadsheet budget task"}"""
            }
        })

        val first = router.route("Build a pricing CSV and budget forecast", customRoster)
        assertEquals(RouterV2Mode.SOLO, first.mode)
        assertEquals("custom_gamma", first.employeeId)
        assertTrue(first.usedLlmTriage)
        assertFalse(first.fromCache)
        assertEquals(1, calls.get())

        // Same prompt with extra whitespace & different casing hits normalized cache without LLM call
        val second = router.route("  build a   PRICING csv and budget forecast ", customRoster)
        assertTrue(second.fromCache)
        assertEquals("custom_gamma", second.employeeId)
        assertEquals(1, calls.get())

        val clarify = router.route("Ambiguous market compare request", customRoster)
        assertEquals(RouterV2Mode.CLARIFY, clarify.mode)
        assertNotNull(clarify.clarifyQuestion)

        // Malformed LLM output falls back deterministically by capability profile (not hardcoded emp_dev)
        val fallback = router.route("Corrupt response test for Python API bug", customRoster)
        assertEquals(RouterV2Mode.SOLO, fallback.mode)
        assertFalse(fallback.usedLlmTriage)
        assertEquals("custom_beta", fallback.employeeId)
    }

    @Test
    fun tenPromptLabeledBenchmark_hitsAtLeast8OutOf10WithoutHardcodedDefaults() = runTest {
        val router = RouterV2(triageLlm = null)
        val benchmark = listOf(
            "Write a Python script and pytest tests for CSV parsing" to ("custom_beta" to RouterV2Mode.SOLO),
            "Build a pricing spreadsheet and revenue budget in Excel" to ("custom_gamma" to RouterV2Mode.SOLO),
            "Research top 5 mobile competitors and cite URLs" to ("custom_delta" to RouterV2Mode.SOLO),
            "Write a marketing blog article PDF for launch" to ("custom_eps" to RouterV2Mode.SOLO),
            "/plan Refactor the database migration pipeline cleanly" to ("custom_beta" to RouterV2Mode.SOLO),
            "/solo Calculate quarterly margin forecast from CSV" to ("custom_gamma" to RouterV2Mode.SOLO),
            "Launch a full project multi-department business plan" to ("custom_alpha" to RouterV2Mode.PROJECT),
            "/project Build marketing, engineering, and finance launch plan" to ("custom_alpha" to RouterV2Mode.PROJECT),
            "Debug Kotlin coroutine crash in API client" to ("custom_beta" to RouterV2Mode.SOLO),
            "Compare cloud pricing benchmarks with source citations" to ("custom_delta" to RouterV2Mode.SOLO)
        )

        var hits = 0
        benchmark.forEach { (prompt, expected) ->
            val decision = router.route(prompt, customRoster)
            if (decision.employeeId == expected.first && decision.mode == expected.second) {
                hits++
            }
        }
        assertTrue("Expected >= 8/10 benchmark accuracy on custom roster, got $hits/10", hits >= 8)
    }
}
