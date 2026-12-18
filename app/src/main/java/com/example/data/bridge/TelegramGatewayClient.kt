// Ported/adapted from NousResearch/hermes-agent gateway/platforms/telegram.py & access_policy_mixin.py
// Upstream commit: e84079c39520fd83a678a41cbeaab2c01dc4c114
package com.example.data.bridge

import com.example.data.room.AppDatabase
import com.example.data.room.entity.SettingEntity
import com.example.data.security.KeyVault
import com.example.data.security.ThreatScanner
import com.example.domain.engine.OperationEventRecorder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody

data class TelegramIncomingMessage(
    val updateId: Long,
    val chatId: String,
    val senderName: String,
    val text: String
)

/**
 * Optional Telegram Bot API Gateway with KeyVault token storage and strict paired-chat allowlist.
 * Unknown senders are NEVER answered automatically.
 */
class TelegramGatewayClient(
    private val database: AppDatabase,
    private val keyVault: KeyVault,
    private val httpClient: OkHttpClient,
    private val operationRecorder: OperationEventRecorder? = null
) {
    private val json = Json { ignoreUnknownKeys = true; isLenient = true }
    private val jsonMedia = "application/json; charset=utf-8".toMediaType()

    companion object {
        const val ALIAS_TELEGRAM_TOKEN = "hermes_telegram_bot_token"
        const val KEY_TELEGRAM_ENABLED = "hermes_telegram_enabled"
        const val KEY_TELEGRAM_ALLOWED_CHATS = "hermes_telegram_allowed_chats"
        const val KEY_TELEGRAM_LAST_UPDATE_ID = "hermes_telegram_last_update_id"
        const val DEFAULT_API_BASE = "https://api.telegram.org"
    }

    suspend fun getAllowedChatIds(): Set<String> {
        val raw = database.storageDao().getSetting(KEY_TELEGRAM_ALLOWED_CHATS).orEmpty()
        return raw.split(',').map { it.trim() }.filter { it.isNotBlank() }.toSet()
    }

    suspend fun testConnection(apiBase: String = DEFAULT_API_BASE): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            val token = keyVault.getKey(ALIAS_TELEGRAM_TOKEN)
                ?: throw IllegalStateException("Telegram Bot token not set in KeyVault.")
            val req = Request.Builder()
                .url("${apiBase.trimEnd('/')}/bot$token/getMe")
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
            val allowed = getAllowedChatIds()
            require(chatId in allowed) {
                "Blocked outbound Telegram send: chat '$chatId' is not in Chairman paired allowlist."
            }
            val token = keyVault.getKey(ALIAS_TELEGRAM_TOKEN)
                ?: throw IllegalStateException("Telegram Bot token not configured in KeyVault.")
            val payload = buildJsonObject {
                put("chat_id", chatId)
                put("text", text.take(4000))
            }.toString()
            val req = Request.Builder()
                .url("${apiBase.trimEnd('/')}/bot$token/sendMessage")
                .post(payload.toRequestBody(jsonMedia))
                .build()
            httpClient.newCall(req).execute().use { resp ->
                val body = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) {
                    throw IllegalStateException("Telegram sendMessage HTTP ${resp.code}: ${body.take(180)}")
                }
            }
            operationRecorder?.recordInstant(
                category = "BRIDGE",
                title = "Telegram message sent ($chatId)",
                detail = text.take(200),
                status = "SUCCESS"
            )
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

    suspend fun pollAllowlistedMessages(apiBase: String = DEFAULT_API_BASE): Result<List<TelegramIncomingMessage>> =
        withContext(Dispatchers.IO) {
            runCatching {
                val enabled = database.storageDao().getSetting(KEY_TELEGRAM_ENABLED) == "true"
                require(enabled) { "Telegram bridge is disabled in Settings." }
                val token = keyVault.getKey(ALIAS_TELEGRAM_TOKEN)
                    ?: throw IllegalStateException("Telegram Bot token missing from KeyVault.")
                val allowed = getAllowedChatIds()
                val lastId = database.storageDao().getSetting(KEY_TELEGRAM_LAST_UPDATE_ID)?.toLongOrNull() ?: 0L
                val url = "${apiBase.trimEnd('/')}/bot$token/getUpdates?offset=${lastId + 1}&timeout=1"
                val req = Request.Builder().url(url).get().build()

                val accepted = mutableListOf<TelegramIncomingMessage>()
                var maxUpdateId = lastId
                httpClient.newCall(req).execute().use { resp ->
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
                        val msg = upd["message"]?.jsonObject ?: continue
                        val chatId = msg["chat"]?.jsonObject?.get("id")?.jsonPrimitive?.content ?: continue
                        val sender = msg["from"]?.jsonObject?.get("username")?.jsonPrimitive?.content
                            ?: msg["from"]?.jsonObject?.get("first_name")?.jsonPrimitive?.content
                            ?: "unknown"
                        val text = msg["text"]?.jsonPrimitive?.content.orEmpty()

                        if (chatId !in allowed) {
                            // Never auto-reply to unpaired/unknown senders; log security warning instead
                            operationRecorder?.recordInstant(
                                category = "BRIDGE",
                                title = "Blocked unknown Telegram sender ($chatId)",
                                detail = "User=@$sender (unpaired). Add chat ID to Settings > Telegram Allowed Chats to pair.",
                                status = "WARNING"
                            )
                            continue
                        }
                        if (ThreatScanner.scanText(text, ThreatScanner.Scope.ALL) != null) {
                            operationRecorder?.recordInstant(
                                category = "BRIDGE",
                                title = "ThreatScanner blocked Telegram message ($chatId)",
                                detail = text.take(160),
                                status = "FAILED"
                            )
                            continue
                        }
                        if (text.isNotBlank()) {
                            accepted.add(TelegramIncomingMessage(uid, chatId, sender, text))
                        }
                    }
                }
                if (maxUpdateId > lastId) {
                    database.storageDao().putSetting(SettingEntity(KEY_TELEGRAM_LAST_UPDATE_ID, maxUpdateId.toString()))
                }
                accepted
            }
        }
}
