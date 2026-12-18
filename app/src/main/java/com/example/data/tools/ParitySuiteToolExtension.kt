package com.example.data.tools

import android.content.Context
import android.speech.SpeechRecognizer
import android.speech.tts.TextToSpeech
import com.example.data.bridge.TelegramGatewayClient
import com.example.data.room.dao.AgentV5Dao
import com.example.data.room.entity.EmployeeEntity
import com.example.data.room.entity.KanbanCardEntity
import com.example.domain.engine.ToolExecutionOutcome
import com.example.domain.models.ToolSpec
import com.example.service.NotificationHelper
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.util.Locale
import java.util.UUID

/**
 * Implements remaining v5 parity tools:
 * - T27: speech.say (TextToSpeech) and speech.listen (SpeechRecognizer status/readiness)
 * - T29: notify.send (local notification + optional Telegram gateway)
 * - T32: board.list, board.create, board.update, board.move (persisted Kanban cards in Room)
 */
class ParitySuiteToolExtension(
    private val context: Context?,
    private val agentV5Dao: AgentV5Dao,
    private val notificationHelper: NotificationHelper? = null,
    private val telegramGatewayClient: TelegramGatewayClient? = null
) : HermesToolExtension {

    companion object {
        val VALID_COLUMNS = setOf("TODO", "IN_PROGRESS", "REVIEW", "DONE", "BLOCKED")

        val TOOL_SPECS: List<ToolSpec> = listOf(
            ToolSpec("speech.say", "Speak text aloud via Android TextToSpeech.", """{"type":"object","properties":{"text":{"type":"string"},"lang":{"type":"string"}},"required":["text"]}"""),
            ToolSpec("speech.listen", "Check Android SpeechRecognizer availability for voice input.", """{"type":"object","properties":{"lang":{"type":"string"}}}"""),
            ToolSpec("notify.send", "Send a notification to the Chairman (local notification or Telegram gateway).", """{"type":"object","properties":{"title":{"type":"string"},"message":{"type":"string"},"target":{"type":"string","enum":["local","telegram"]}},"required":["message"]}"""),
            ToolSpec("board.list", "List Kanban board cards for the current project or global board.", """{"type":"object","properties":{"project_id":{"type":"string"},"column":{"type":"string"}}}"""),
            ToolSpec("board.create", "Create a Kanban card in the persistent board.", """{"type":"object","properties":{"title":{"type":"string"},"description":{"type":"string"},"column":{"type":"string"},"priority":{"type":"string"},"project_id":{"type":"string"}},"required":["title"]}"""),
            ToolSpec("board.update", "Update a Kanban card's title, description, assignee, or priority.", """{"type":"object","properties":{"card_id":{"type":"string"},"title":{"type":"string"},"description":{"type":"string"},"assignee":{"type":"string"},"priority":{"type":"string"}},"required":["card_id"]}"""),
            ToolSpec("board.move", "Move a Kanban card to another column (TODO, IN_PROGRESS, REVIEW, DONE, BLOCKED).", """{"type":"object","properties":{"card_id":{"type":"string"},"column":{"type":"string"}},"required":["card_id","column"]}""")
        )
    }

    override suspend fun getDynamicMcpToolSpecs(): List<ToolSpec> = TOOL_SPECS

    override suspend fun handleTool(
        projectId: String,
        taskId: String,
        employee: EmployeeEntity,
        toolName: String,
        args: JsonObject
    ): ToolExecutionOutcome? = when (toolName) {
        "speech.say" -> speechSay(args)
        "speech.listen" -> speechListen()
        "notify.send" -> notifySend(args)
        "board.list" -> boardList(projectId, args)
        "board.create" -> boardCreate(projectId, args)
        "board.update" -> boardUpdate(args)
        "board.move" -> boardMove(args)
        else -> null
    }

    private fun speechSay(args: JsonObject): ToolExecutionOutcome {
        val text = (args["text"] as? JsonPrimitive)?.content?.trim()
            ?: return ToolExecutionOutcome("speech.say", "Missing 'text'.", false)
        val lang = (args["lang"] as? JsonPrimitive)?.content?.trim() ?: "en"
        val ctx = context ?: return ToolExecutionOutcome("speech.say", "TextToSpeech requires Android Context.", false)
        return runCatching {
            var tts: TextToSpeech? = null
            tts = TextToSpeech(ctx) { status ->
                if (status == TextToSpeech.SUCCESS) {
                    tts?.language = Locale.forLanguageTag(lang)
                    tts?.speak(text.take(500), TextToSpeech.QUEUE_FLUSH, null, "ai_company_tts")
                }
            }
            ToolExecutionOutcome("speech.say", "Queued TTS playback (${text.length} chars, lang=$lang).", true)
        }.getOrElse { ex -> ToolExecutionOutcome("speech.say", "TTS failed: ${ex.message}", false) }
    }

    private fun speechListen(): ToolExecutionOutcome {
        val ctx = context ?: return ToolExecutionOutcome("speech.listen", "SpeechRecognizer requires Android Context.", false)
        val available = runCatching { SpeechRecognizer.isRecognitionAvailable(ctx) }.getOrDefault(false)
        return ToolExecutionOutcome(
            "speech.listen",
            if (available) "SpeechRecognizer is available on this device. Trigger microphone capture from the UI composer."
            else "SpeechRecognizer is not available on this device.",
            available
        )
    }

    private suspend fun notifySend(args: JsonObject): ToolExecutionOutcome {
        val title = (args["title"] as? JsonPrimitive)?.content?.trim().orEmpty().ifEmpty { "AI Company" }
        val message = (args["message"] as? JsonPrimitive)?.content?.trim()
            ?: return ToolExecutionOutcome("notify.send", "Missing 'message'.", false)
        val target = ((args["target"] as? JsonPrimitive)?.content ?: "local").lowercase()
        return if (target == "telegram" && telegramGatewayClient != null) {
            val chatId = (args["chat_id"] as? JsonPrimitive)?.content?.trim()?.takeIf { it.isNotEmpty() }
            val result = if (chatId != null) {
                telegramGatewayClient.sendMessage(chatId, "$title\n$message")
            } else {
                telegramGatewayClient.broadcastToPaired("$title\n$message").map { Unit }
            }
            result.fold(
                onSuccess = { ToolExecutionOutcome("notify.send:telegram", "Sent Telegram message: '$title'.", true) },
                onFailure = { ex -> ToolExecutionOutcome("notify.send:telegram", "Telegram send failed: ${ex.message}", false) }
            )
        } else {
            notificationHelper?.notifyApprovalNeeded(UUID.randomUUID().toString(), title, message)
            ToolExecutionOutcome("notify.send:local", "Dispatched local notification '$title'.", true)
        }
    }

    private suspend fun boardList(defaultProjectId: String, args: JsonObject): ToolExecutionOutcome {
        val pid = (args["project_id"] as? JsonPrimitive)?.content?.trim()?.takeIf { it.isNotEmpty() } ?: defaultProjectId
        val colFilter = (args["column"] as? JsonPrimitive)?.content?.trim()?.uppercase()
        val cards = agentV5Dao.getKanbanCards(pid).filter { colFilter.isNullOrBlank() || it.column == colFilter }
        if (cards.isEmpty()) return ToolExecutionOutcome("board.list", "No Kanban cards for project '$pid'.", true)
        val out = cards.joinToString("\n") { c ->
            "- [${c.column}] ${c.id}: ${c.title} (priority=${c.priority}${c.assigneeEmployeeId?.let { ", assignee=$it" }.orEmpty()})"
        }
        return ToolExecutionOutcome("board.list", out, true)
    }

    private suspend fun boardCreate(defaultProjectId: String, args: JsonObject): ToolExecutionOutcome {
        val title = (args["title"] as? JsonPrimitive)?.content?.trim()
            ?: return ToolExecutionOutcome("board.create", "Missing 'title'.", false)
        val pid = (args["project_id"] as? JsonPrimitive)?.content?.trim()?.takeIf { it.isNotEmpty() } ?: defaultProjectId
        val col = ((args["column"] as? JsonPrimitive)?.content ?: "TODO").uppercase().takeIf { it in VALID_COLUMNS } ?: "TODO"
        val prio = ((args["priority"] as? JsonPrimitive)?.content ?: "MEDIUM").uppercase()
        val now = System.currentTimeMillis()
        val card = KanbanCardEntity(
            id = "card_${UUID.randomUUID().toString().take(8)}",
            projectId = pid,
            title = title,
            description = (args["description"] as? JsonPrimitive)?.content.orEmpty(),
            column = col,
            assigneeEmployeeId = (args["assignee"] as? JsonPrimitive)?.content,
            priority = prio,
            updatedAt = now,
            createdAt = now
        )
        agentV5Dao.upsertKanbanCard(card)
        return ToolExecutionOutcome("board.create", "Created card ${card.id} '${card.title}' in $col.", true)
    }

    private suspend fun boardUpdate(args: JsonObject): ToolExecutionOutcome {
        val cardId = (args["card_id"] as? JsonPrimitive)?.content?.trim()
            ?: return ToolExecutionOutcome("board.update", "Missing 'card_id'.", false)
        val existing = agentV5Dao.getKanbanCard(cardId)
            ?: return ToolExecutionOutcome("board.update", "Card not found: $cardId", false)
        val updated = existing.copy(
            title = (args["title"] as? JsonPrimitive)?.content?.trim()?.takeIf { it.isNotEmpty() } ?: existing.title,
            description = (args["description"] as? JsonPrimitive)?.content ?: existing.description,
            assigneeEmployeeId = (args["assignee"] as? JsonPrimitive)?.content ?: existing.assigneeEmployeeId,
            priority = (args["priority"] as? JsonPrimitive)?.content?.uppercase() ?: existing.priority,
            updatedAt = System.currentTimeMillis()
        )
        agentV5Dao.upsertKanbanCard(updated)
        return ToolExecutionOutcome("board.update", "Updated card ${updated.id} '${updated.title}'.", true)
    }

    private suspend fun boardMove(args: JsonObject): ToolExecutionOutcome {
        val cardId = (args["card_id"] as? JsonPrimitive)?.content?.trim()
            ?: return ToolExecutionOutcome("board.move", "Missing 'card_id'.", false)
        val col = (args["column"] as? JsonPrimitive)?.content?.trim()?.uppercase()
            ?: return ToolExecutionOutcome("board.move", "Missing 'column'.", false)
        if (col !in VALID_COLUMNS) {
            return ToolExecutionOutcome("board.move", "Invalid column '$col'. Allowed: ${VALID_COLUMNS.joinToString(", ")}.", false)
        }
        val existing = agentV5Dao.getKanbanCard(cardId)
            ?: return ToolExecutionOutcome("board.move", "Card not found: $cardId", false)
        agentV5Dao.upsertKanbanCard(existing.copy(column = col, updatedAt = System.currentTimeMillis()))
        return ToolExecutionOutcome("board.move", "Moved card $cardId from ${existing.column} to $col.", true)
    }
}
