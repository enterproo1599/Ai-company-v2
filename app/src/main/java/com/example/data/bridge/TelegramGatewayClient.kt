// Ported/adapted from NousResearch/hermes-agent gateway/platforms/telegram.py & access_policy_mixin.py
// Upstream commit: e84079c39520fd83a678a41cbeaab2c01dc4c114
package com.example.data.bridge

import com.example.data.room.AppDatabase
import com.example.data.room.entity.SettingEntity
import com.example.data.room.entity.TelegramStateEntity
import com.example.data.security.KeyVault
import com.example.data.security.ProviderUrlValidator
import com.example.data.security.ThreatScanner
import com.example.data.security.UrlValidationStatus
import com.example.domain.engine.OperationEventRecorder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.asRequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.File
import java.util.concurrent.TimeUnit

data class TelegramIncomingMessage(
    val updateId: Long,
    val chatId: String,
    val senderName: String,
    val text: String
)

data class TelegramApprovalCallback(
    val updateId: Long,
    val callbackQueryId: String,
    val chatId: String,
    val senderName: String,
    val data: String,
    val approved: Boolean,
    val targetId: String
)

data class TelegramPollBatch(
    val messages: List<TelegramIncomingMessage> = emptyList(),
    val callbacks: List<TelegramApprovalCallback> = emptyList(),
    val nextOffset: Long = 0L,
    val deniedCount: Int = 0
)

/**
 * Telegram Bot API Gateway with KeyVault token storage, strict paired-chat allowlist,
 * Room `telegram_state` offset persistence, long-polling, 4,096-char message splitting,
 * inline-keyboard approval prompts, and document delivery.
 * Unknown/unpaired senders are HARD-DENIED and never answered automatically.
 */
class TelegramGatewayClient(
    private val database: AppDatabase,
    private val keyVault: KeyVault,
    private val httpClient: OkHttpClient,
    private val operationRecorder: OperationEventRecorder? = null
) {
    private val json = Json { ignoreUnknownKeys = true; isLenient = true }
    private val jsonMedia = "application/json; charset=utf-8".toMediaType()
    private val longPollClient: OkHttpClient = httpClient.newBuilder()
        .readTimeout(40, TimeUnit.SECONDS)
        .callTimeout(45, TimeUnit.SECONDS)
        .build()

    companion object {
        const val ALIAS_TELEGRAM_TOKEN = "hermes_telegram_bot_token"
        const val KEY_TELEGRAM_ENABLED = "hermes_telegram_enabled"
        const val KEY_TELEGRAM_ALLOWED_CHATS = "hermes_telegram_allowed_chats"
        const val KEY_TELEGRAM_LAST_UPDATE_ID = "hermes_telegram_last_update_id"
        const val DEFAULT_API_BASE = "https://api.telegram.org"
        const val DEFAULT_LONG_POLL_TIMEOUT_S = 25
        const val MAX_MESSAGE_CHARS = 4096

        fun splitMessage(text: String, maxChars: Int = MAX_MESSAGE_CHARS): List<String> {
            val safeMax = maxChars.coerceAtLeast(1)
            if (text.isEmpty()) return listOf("")
            if (text.length <= safeMax) return listOf(text)
            val chunks = mutableListOf<String>()
            var idx = 0
            while (idx < text.length) {
                val end = (idx + safeMax).coerceAtMost(text.length)
                if (end < text.length) {
                    val lastNewline = text.lastIndexOf('\n', end - 1)
                    val splitAt = if (lastNewline > idx + safeMax / 2) lastNewline + 1 else end
                    chunks.add(text.substring(idx, splitAt))
                    idx = splitAt
                } else {
                    chunks.add(text.substring(idx, end))
                    idx = end
                }
            }
            return chunks
        }

        fun parseCallbackDecision(data: String): Pair<Boolean, String>? {
            val trimmed = data.trim()
            return when {
                trimmed.startsWith("approve:") -> true to trimmed.removePrefix("approve:").trim()
                trimmed.startsWith("deny:") -> false to trimmed.removePrefix("deny:").trim()
                else -> null
            }
        }
    }

    private fun validateApiBase(apiBase: String): String {
        val clean = apiBase.trim().trimEnd('/')
        when (ProviderUrlValidator.validateBaseUrl(clean)) {
            UrlValidationStatus.VALID_HTTPS,
            UrlValidationStatus.LOCAL_CLEARTEXT_WARNING -> return clean
            UrlValidationStatus.PUBLIC_CLEARTEXT_BLOCKED ->
                throw SecurityException("Telegram API base must use HTTPS for public hosts: $clean")
            UrlValidationStatus.INVALID_URL ->
                throw IllegalArgumentException("Invalid Telegram API base URL: $clean")
        }
    }

    suspend fun getAllowedChatIds(): Set<String> {
        val fromSettings = database.storageDao().getSetting(KEY_TELEGRAM_ALLOWED_CHATS).orEmpty()
            .split(',').map { it.trim() }.filter { it.isNotBlank() }.toSet()
        if (fromSettings.isNotEmpty()) return fromSettings
        val stateJson = database.v6Dao().getTelegramState()?.allowlistedChatIdsJson ?: "[]"
        return runCatching {
            json.decodeFromString<List<String>>(stateJson).map { it.trim() }.filter { it.isNotBlank() }.toSet()
        }.getOrDefault(emptySet())
    }

    suspend fun getPersistedOffset(): Long {
        val state = database.v6Dao().getTelegramState()
        if (state != null && state.lastOffset > 0L) return state.lastOffset
        return database.storageDao().getSetting(KEY_TELEGRAM_LAST_UPDATE_ID)?.toLongOrNull() ?: 0L
    }

    suspend fun persistOffset(offset: Long, enabled: Boolean? = null) {
        val existing = database.v6Dao().getTelegramState()
        val isEnabled = enabled ?: (database.storageDao().getSetting(KEY_TELEGRAM_ENABLED) == "true")
        val allowedList = getAllowedChatIds().sorted()
        val now = System.currentTimeMillis()
        database.v6Dao().upsertTelegramState(
            TelegramStateEntity(
                id = "default",
                enabled = isEnabled,
                lastOffset = offset.coerceAtLeast(existing?.lastOffset ?: 0L),
                allowlistedChatIdsJson = json.encodeToString(allowedList),
                updatedAt = now
            )
        )
        database.storageDao().putSetting(
            SettingEntity(KEY_TELEGRAM_LAST_UPDATE_ID, offset.toString())
        )
    }

    suspend fun testConnection(apiBase: String = DEFAULT_API_BASE): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            val base = validateApiBase(apiBase)
            val token = keyVault.getKey(ALIAS_TELEGRAM_TOKEN)
                ?: throw IllegalStateException("Telegram Bot token not set in KeyVault.")
            val req = Request.Builder()
                .url("$base/bot$token/getMe")
                .get()
                .build()
            httpClient.newCall(req).execute().use { resp ->
                val body = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) {
                    throw IllegalStateException("Telegram getMe HTTP ${resp.code}: ${body.take(180)}")
                }
                val root = json.parseToJsonElement(body).jsonObject
                val username = root["result"]?.jsonObject?.get("username")?.jsonPrimitive?.content ?: "bot"
                "Connected as @$username"
            }
        }
    }

    suspend fun sendMessage(
        chatId: String,
        text: String,
        apiBase: String = DEFAULT_API_BASE
    ): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            val base = validateApiBase(apiBase)
            val allowed = getAllowedChatIds()
            require(chatId in allowed) {
                "Blocked outbound Telegram send: chat '$chatId' is not in Chairman paired allowlist."
            }
            val token = keyVault.getKey(ALIAS_TELEGRAM_TOKEN)
                ?: throw IllegalStateException("Telegram Bot token not configured in KeyVault.")
            val chunks = splitMessage(text, MAX_MESSAGE_CHARS)
            for (chunk in chunks) {
                val payload = buildJsonObject {
                    put("chat_id", chatId)
                    put("text", chunk)
                }.toString()
                val req = Request.Builder()
                    .url("$base/bot$token/sendMessage")
                    .post(payload.toRequestBody(jsonMedia))
                    .build()
                httpClient.newCall(req).execute().use { resp ->
                    val body = resp.body?.string().orEmpty()
                    if (!resp.isSuccessful) {
                        throw IllegalStateException("Telegram sendMessage HTTP ${resp.code}: ${body.take(180)}")
                    }
                }
            }
            operationRecorder?.recordInstant(
                category = "BRIDGE",
                title = "Telegram message sent ($chatId, ${chunks.size} part(s))",
                detail = text.take(200),
                status = "SUCCESS"
            )
            Unit
        }
    }

    suspend fun sendApprovalPrompt(
        chatId: String,
        approvalId: String,
        toolName: String,
        reason: String,
        preview: String,
        apiBase: String = DEFAULT_API_BASE
    ): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            val base = validateApiBase(apiBase)
            val allowed = getAllowedChatIds()
            require(chatId in allowed) {
                "Blocked outbound approval prompt: chat '$chatId' is not in paired allowlist."
            }
            val token = keyVault.getKey(ALIAS_TELEGRAM_TOKEN)
                ?: throw IllegalStateException("Telegram Bot token not configured in KeyVault.")
            val text = buildString {
                appendLine("Approval required: $toolName")
                if (reason.isNotBlank()) appendLine("Reason: ${reason.take(300)}")
                if (preview.isNotBlank()) appendLine(preview.take(2000))
            }.take(MAX_MESSAGE_CHARS)
            val payload = buildJsonObject {
                put("chat_id", chatId)
                put("text", text)
                putJsonObject("reply_markup") {
                    putJsonArray("inline_keyboard") {
                        add(buildJsonArray {
                            add(buildJsonObject {
                                put("text", "Approve")
                                put("callback_data", "approve:$approvalId")
                            })
                            add(buildJsonObject {
                                put("text", "Deny")
                                put("callback_data", "deny:$approvalId")
                            })
                        })
                    }
                }
            }.toString()
            val req = Request.Builder()
                .url("$base/bot$token/sendMessage")
                .post(payload.toRequestBody(jsonMedia))
                .build()
            httpClient.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) {
                    val body = resp.body?.string().orEmpty()
                    throw IllegalStateException("Telegram sendApprovalPrompt HTTP ${resp.code}: ${body.take(180)}")
                }
            }
            Unit
        }
    }

    suspend fun answerCallbackQuery(
        callbackQueryId: String,
        text: String,
        apiBase: String = DEFAULT_API_BASE
    ): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            val base = validateApiBase(apiBase)
            val token = keyVault.getKey(ALIAS_TELEGRAM_TOKEN)
                ?: throw IllegalStateException("Telegram Bot token not configured in KeyVault.")
            val payload = buildJsonObject {
                put("callback_query_id", callbackQueryId)
                put("text", text.take(180))
            }.toString()
            val req = Request.Builder()
                .url("$base/bot$token/answerCallbackQuery")
                .post(payload.toRequestBody(jsonMedia))
                .build()
            httpClient.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) {
                    throw IllegalStateException("Telegram answerCallbackQuery HTTP ${resp.code}")
                }
            }
            Unit
        }
    }

    suspend fun sendDocument(
        chatId: String,
        file: File,
        caption: String = "",
        apiBase: String = DEFAULT_API_BASE
    ): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            val base = validateApiBase(apiBase)
            val allowed = getAllowedChatIds()
            require(chatId in allowed) {
                "Blocked outbound Telegram document: chat '$chatId' is not in paired allowlist."
            }
            require(file.exists() && file.isFile) { "Document file does not exist: ${file.name}" }
            require(file.length() <= 20L * 1024 * 1024) { "Document exceeds 20 MB Telegram send limit." }
            val token = keyVault.getKey(ALIAS_TELEGRAM_TOKEN)
                ?: throw IllegalStateException("Telegram Bot token not configured in KeyVault.")
            val body = MultipartBody.Builder()
                .setType(MultipartBody.FORM)
                .addFormDataPart("chat_id", chatId)
                .apply {
                    if (caption.isNotBlank()) addFormDataPart("caption", caption.take(1024))
                }
                .addFormDataPart(
                    "document",
                    file.name,
                    file.asRequestBody("application/octet-stream".toMediaType())
                )
                .build()
            val req = Request.Builder()
                .url("$base/bot$token/sendDocument")
                .post(body)
                .build()
            httpClient.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) {
                    throw IllegalStateException("Telegram sendDocument HTTP ${resp.code}")
                }
            }
            Unit
        }
    }

    suspend fun broadcastToPaired(text: String, apiBase: String = DEFAULT_API_BASE): Result<Int> = runCatching {
        val allowed = getAllowedChatIds()
        require(allowed.isNotEmpty()) { "No paired Telegram chat IDs configured in Settings." }
        var sent = 0
        for (chatId in allowed) {
            if (sendMessage(chatId, text, apiBase).isSuccess) sent++
        }
        sent
    }

    suspend fun pollUpdates(
        apiBase: String = DEFAULT_API_BASE,
        timeoutSeconds: Int = DEFAULT_LONG_POLL_TIMEOUT_S
    ): Result<TelegramPollBatch> = withContext(Dispatchers.IO) {
        runCatching {
            val base = validateApiBase(apiBase)
            val enabled = database.storageDao().getSetting(KEY_TELEGRAM_ENABLED) == "true"
            require(enabled) { "Telegram bridge is disabled in Settings." }
            val token = keyVault.getKey(ALIAS_TELEGRAM_TOKEN)
                ?: throw IllegalStateException("Telegram Bot token missing from KeyVault.")
            val allowed = getAllowedChatIds()
            val lastOffset = getPersistedOffset()
            val safeTimeout = timeoutSeconds.coerceIn(0, 50)
            val url = "$base/bot$token/getUpdates?offset=${lastOffset + 1}&timeout=$safeTimeout"
            val req = Request.Builder().url(url).get().build()

            val acceptedMessages = mutableListOf<TelegramIncomingMessage>()
            val acceptedCallbacks = mutableListOf<TelegramApprovalCallback>()
            var deniedCount = 0
            var maxUpdateId = lastOffset

            val client = if (safeTimeout > 5) longPollClient else httpClient
            client.newCall(req).execute().use { resp ->
                val body = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) {
                    throw IllegalStateException("Telegram getUpdates HTTP ${resp.code}: ${body.take(180)}")
                }
                val root = json.parseToJsonElement(body).jsonObject
                val results = root["result"]?.jsonArray.orEmpty()
                for (item in results) {
                    val upd = item.jsonObject
                    val uid = upd["update_id"]?.jsonPrimitive?.longOrNull ?: continue
                    if (uid > maxUpdateId) maxUpdateId = uid

                    val cb = upd["callback_query"]?.jsonObject
                    if (cb != null) {
                        val cbId = cb["id"]?.jsonPrimitive?.content ?: continue
                        val data = cb["data"]?.jsonPrimitive?.content.orEmpty()
                        val chatId = cb["message"]?.jsonObject?.get("chat")?.jsonObject?.get("id")?.jsonPrimitive?.content
                            ?: cb["from"]?.jsonObject?.get("id")?.jsonPrimitive?.content
                            ?: continue
                        val sender = cb["from"]?.jsonObject?.get("username")?.jsonPrimitive?.content
                            ?: cb["from"]?.jsonObject?.get("first_name")?.jsonPrimitive?.content
                            ?: "unknown"
                        if (chatId !in allowed) {
                            deniedCount++
                            operationRecorder?.recordInstant(
                                category = "BRIDGE",
                                title = "Hard-denied unpaired Telegram callback ($chatId)",
                                detail = "User=@$sender (unpaired). Callback ignored.",
                                status = "WARNING"
                            )
                            continue
                        }
                        val parsedDecision = parseCallbackDecision(data) ?: continue
                        acceptedCallbacks.add(
                            TelegramApprovalCallback(
                                updateId = uid,
                                callbackQueryId = cbId,
                                chatId = chatId,
                                senderName = sender,
                                data = data,
                                approved = parsedDecision.first,
                                targetId = parsedDecision.second
                            )
                        )
                        continue
                    }

                    val msg = upd["message"]?.jsonObject ?: continue
                    val chatId = msg["chat"]?.jsonObject?.get("id")?.jsonPrimitive?.content ?: continue
                    val sender = msg["from"]?.jsonObject?.get("username")?.jsonPrimitive?.content
                        ?: msg["from"]?.jsonObject?.get("first_name")?.jsonPrimitive?.content
                        ?: "unknown"
                    val text = msg["text"]?.jsonPrimitive?.content.orEmpty()

                    if (chatId !in allowed) {
                        deniedCount++
                        operationRecorder?.recordInstant(
                            category = "BRIDGE",
                            title = "Blocked unknown Telegram sender ($chatId)",
                            detail = "User=@$sender (unpaired). Add chat ID to Settings > Telegram Allowed Chats to pair.",
                            status = "WARNING"
                        )
                        continue
                    }
                    if (ThreatScanner.scanText(text, ThreatScanner.Scope.ALL) != null) {
                        deniedCount++
                        operationRecorder?.recordInstant(
                            category = "BRIDGE",
                            title = "ThreatScanner blocked Telegram message ($chatId)",
                            detail = text.take(160),
                            status = "FAILED"
                        )
                        continue
                    }
                    if (text.isNotBlank()) {
                        acceptedMessages.add(TelegramIncomingMessage(uid, chatId, sender, text))
                    }
                }
            }
            if (maxUpdateId > lastOffset) {
                persistOffset(maxUpdateId, enabled = true)
            }
            TelegramPollBatch(
                messages = acceptedMessages,
                callbacks = acceptedCallbacks,
                nextOffset = maxUpdateId,
                deniedCount = deniedCount
            )
        }
    }

    suspend fun pollAllowlistedMessages(apiBase: String = DEFAULT_API_BASE): Result<List<TelegramIncomingMessage>> =
        pollUpdates(apiBase = apiBase, timeoutSeconds = 1).map { it.messages }
}
