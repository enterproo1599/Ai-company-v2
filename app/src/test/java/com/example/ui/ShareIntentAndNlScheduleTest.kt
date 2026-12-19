package com.example.ui

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import com.example.domain.usecases.NlScheduleParser
import com.example.domain.usecases.NlScheduleTriageLlm
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class ShareIntentAndNlScheduleTest {

    @Test
    fun parsesActionSendTextAndFileAttachmentSafely() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val ws = java.nio.file.Files.createTempDirectory("share_in_ws").toFile()
        try {
            val sourceFile = File(ws, "notes.txt").apply { writeText("Hello shared world") }
            val sendIntent = Intent(Intent.ACTION_SEND).apply {
                type = "text/plain"
                putExtra(Intent.EXTRA_SUBJECT, "Meeting Notes")
                putExtra(Intent.EXTRA_TEXT, "Summarize this please")
                putExtra(Intent.EXTRA_STREAM, Uri.fromFile(sourceFile))
            }
            val parsed = ShareIntentParser.parse(sendIntent, ctx.contentResolver, ws)
            assertNotNull(parsed)
            assertEquals("Meeting Notes", parsed!!.subject)
            assertEquals("Summarize this please", parsed.text)
            assertEquals(1, parsed.attachments.size)
            val prompt = parsed.toSoloPrompt()
            assertTrue(prompt.contains("Meeting Notes"))
            assertTrue(prompt.contains("shared_in/"))
            assertEquals("safe_name.pdf", ShareIntentParser.sanitizeFilename("../../evil/safe name.pdf"))
        } finally {
            ws.deleteRecursively()
        }
    }

    @Test
    fun parsesActionSendMultipleAttachments() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val ws = java.nio.file.Files.createTempDirectory("share_multi_ws").toFile()
        try {
            val f1 = File(ws, "a.txt").apply { writeText("one") }
            val f2 = File(ws, "b.txt").apply { writeText("two") }
            val intent = Intent(Intent.ACTION_SEND_MULTIPLE).apply {
                type = "text/plain"
                putParcelableArrayListExtra(
                    Intent.EXTRA_STREAM,
                    arrayListOf(Uri.fromFile(f1), Uri.fromFile(f2))
                )
            }
            val parsed = ShareIntentParser.parse(intent, ctx.contentResolver, ws)
            assertNotNull(parsed)
            assertEquals(2, parsed!!.attachments.size)
        } finally {
            ws.deleteRecursively()
        }
    }

    @Test
    fun nlScheduleParserValidatesCronJsonAndDeterministicFallback() = runTest {
        assertTrue(NlScheduleParser.isValidCron("0 9 * * 1-5"))
        assertTrue(NlScheduleParser.isValidCron("*/15 * * * *"))
        assertFalse(NlScheduleParser.isValidCron("99 25 * * *"))
        assertFalse(NlScheduleParser.isValidCron("not a cron"))

        val parserWithLlm = NlScheduleParser(
            triageLlm = NlScheduleTriageLlm { _, _ ->
                """{"title":"Weekday News","prompt":"Send news digest","cron":"0 9 * * 1-5","scheduleKind":"DAILY","intervalHours":24,"deliveryTarget":"TELEGRAM","humanSummary":"Weekdays at 09:00"}"""
            }
        )
        val proposal = parserWithLlm.parse("every weekday at 9 send me a news digest").getOrThrow()
        assertEquals("0 9 * * 1-5", proposal.cronExpression)
        assertEquals("TELEGRAM", proposal.deliveryTarget)
        assertEquals("DAILY", proposal.scheduleKind)

        // Fallback works when LLM returns nothing
        val offlineParser = NlScheduleParser()
        val offline = offlineParser.parse("every weekday at 9 send me a news digest on Telegram").getOrThrow()
        assertEquals("0 9 * * 1-5", offline.cronExpression)
        assertEquals("TELEGRAM", offline.deliveryTarget)
        assertTrue(offlineParser.validateAndBuild("""{"cron":"bad cron"}""", "x").isFailure)
    }
}
