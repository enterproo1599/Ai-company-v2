package com.example.data.hermes

import com.example.data.room.dao.V6Dao
import com.example.data.room.entity.HermesServerEntity
import com.example.data.security.KeyVault
import com.example.data.security.ProviderUrlValidator
import com.example.data.security.UrlValidationStatus
import com.example.domain.models.ChatMessage
import com.example.domain.models.MessageRole
import com.example.domain.models.Part
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.toList
import okhttp3.OkHttpClient
import java.util.UUID

data class HermesServerTestReport(
    val serverId: String,
    val reachable: Boolean,
    val capabilities: HermesCapabilities? = null,
    val outsideTestedRange: Boolean = false,
    val chatSmokeOk: Boolean = false,
    val urlStatus: UrlValidationStatus,
    val statusMessage: String
)

/**
 * Room (`hermes_servers`) + KeyVault registry managing configured Hermes Agent servers (Phase F1/F4).
 */
class HermesServerRegistry(
    private val v6Dao: V6Dao,
    private val keyVault: KeyVault,
    private val httpClient: OkHttpClient
) {
    companion object {
        const val TESTED_VERSION_MIN = "0.2.0"
        const val TESTED_VERSION_MAX = "1.99.99"
        private const val ALIAS_PREFIX = "hermes_server_key_"
    }

    fun observeServers(): Flow<List<HermesServerEntity>> = v6Dao.observeHermesServers()

    suspend fun getServer(serverId: String): HermesServerEntity? =
        v6Dao.observeHermesServers().first().firstOrNull { it.id == serverId }

    suspend fun getFirstEnabledServer(): HermesServerEntity? =
        v6Dao.observeHermesServers().first().firstOrNull { it.enabled }

    fun clientFor(server: HermesServerEntity): HermesHttpClient {
        val alias = server.tokenKeyAlias
        return HermesHttpClient(
            baseHttpClient = httpClient,
            baseUrlProvider = { server.baseUrl },
            apiKeyProvider = { alias?.let { keyVault.getKey(it) } }
        )
    }

    suspend fun saveServer(
        existingId: String? = null,
        name: String,
        baseUrl: String,
        plainToken: String?,
        enabled: Boolean = true
    ): Result<HermesServerEntity> = runCatching {
        val cleanUrl = baseUrl.trim().trimEnd('/')
        val urlStatus = ProviderUrlValidator.validateBaseUrl(cleanUrl)
        require(urlStatus != UrlValidationStatus.INVALID_URL) { "Invalid Hermes server URL '$cleanUrl'." }
        require(urlStatus != UrlValidationStatus.PUBLIC_CLEARTEXT_BLOCKED) {
            "HTTPS is required for public Hermes server host '$cleanUrl'."
        }
        val id = existingId ?: "hermes_${UUID.randomUUID().toString().take(8)}"
        val prior = existingId?.let { getServer(it) }
        val alias = prior?.tokenKeyAlias ?: "$ALIAS_PREFIX$id"
        if (!plainToken.isNullOrBlank()) {
            keyVault.saveKey(alias, plainToken.trim())
        }
        val now = System.currentTimeMillis()
        val entity = HermesServerEntity(
            id = id,
            name = name.trim().ifEmpty { "Hermes Server" },
            baseUrl = cleanUrl,
            tokenKeyAlias = alias,
            enabled = enabled,
            lastStatus = prior?.lastStatus ?: "UNKNOWN",
            lastCheckedAt = prior?.lastCheckedAt,
            createdAt = prior?.createdAt ?: now
        )
        v6Dao.upsertHermesServer(entity)
        entity
    }

    suspend fun deleteServer(serverId: String) {
        val prior = getServer(serverId)
        v6Dao.deleteHermesServer(serverId)
        prior?.tokenKeyAlias?.let { keyVault.deleteKey(it) }
    }

    suspend fun setServerEnabled(serverId: String, enabled: Boolean) {
        val prior = getServer(serverId) ?: return
        v6Dao.upsertHermesServer(prior.copy(enabled = enabled))
    }

    suspend fun testConnection(serverId: String): HermesServerTestReport {
        val server = getServer(serverId) ?: return HermesServerTestReport(
            serverId = serverId,
            reachable = false,
            urlStatus = UrlValidationStatus.INVALID_URL,
            statusMessage = "Hermes server '$serverId' not found."
        )
        val urlStatus = ProviderUrlValidator.validateBaseUrl(server.baseUrl)
        val client = clientFor(server)
        val capRes = client.capabilities()
        if (capRes.isFailure) {
            val msg = capRes.exceptionOrNull()?.message ?: "Capabilities check failed"
            v6Dao.upsertHermesServer(
                server.copy(lastStatus = "ERROR: ${msg.take(120)}", lastCheckedAt = System.currentTimeMillis())
            )
            return HermesServerTestReport(
                serverId = serverId,
                reachable = false,
                urlStatus = urlStatus,
                statusMessage = msg
            )
        }
        val caps = capRes.getOrThrow()
        val outsideRange = !isWithinTestedVersionRange(caps.version)
        val chatOk = runCatching {
            val chunks = client.chat(
                messages = listOf(ChatMessage(MessageRole.USER, listOf(Part.Text("ping")))),
                sessionId = "health_${server.id}",
                stream = false
            ).toList()
            chunks.any { it is HermesChunk.Done || it is HermesChunk.TextDelta }
        }.getOrDefault(false)

        val statusSummary = buildString {
            append("ONLINE v${caps.version}")
            if (outsideRange) append(" (version outside tested range $TESTED_VERSION_MIN..$TESTED_VERSION_MAX)")
            if (!chatOk) append(" [chat probe failed]")
        }
        v6Dao.upsertHermesServer(
            server.copy(lastStatus = statusSummary, lastCheckedAt = System.currentTimeMillis())
        )
        return HermesServerTestReport(
            serverId = serverId,
            reachable = true,
            capabilities = caps,
            outsideTestedRange = outsideRange,
            chatSmokeOk = chatOk,
            urlStatus = urlStatus,
            statusMessage = statusSummary
        )
    }

    suspend fun getMaskedTokenPreview(server: HermesServerEntity): String? =
        server.tokenKeyAlias?.let { keyVault.getMaskedPreview(it) }

    internal fun isWithinTestedVersionRange(version: String): Boolean {
        val parts = version.trim().removePrefix("v").split('.').mapNotNull { it.takeWhile(Char::isDigit).toIntOrNull() }
        if (parts.size < 2) return false
        val major = parts[0]
        val minor = parts[1]
        return (major == 0 && minor >= 2) || major == 1
    }
}
