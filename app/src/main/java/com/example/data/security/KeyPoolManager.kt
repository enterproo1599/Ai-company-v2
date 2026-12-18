package com.example.data.security

import com.example.data.room.dao.StorageDao
import com.example.data.room.entity.SettingEntity
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.util.UUID

import java.util.concurrent.ConcurrentHashMap

enum class ProviderKeyStatus {
    VALID,
    INVALID,
    RATE_LIMITED,
    QUOTA_EXHAUSTED
}

@Serializable
data class ProviderKeyEntry(
    val keyId: String,
    val label: String,
    val alias: String,
    val maskedPreview: String,
    val enabled: Boolean = true,
    val lastUsedAt: Long? = null,
    val status: ProviderKeyStatus = ProviderKeyStatus.VALID,
    val rateLimitedUntilMs: Long = 0L
)

data class AcquiredProviderKey(
    val keyId: String,
    val alias: String,
    val plainKey: String
)

data class KeyFailureReport(
    val markedKeyLabel: String?,
    val newStatus: ProviderKeyStatus,
    val hasRemainingUsableKeys: Boolean
)

/**
 * Multi-key credential pool per provider.
 * Stores encrypted secret keys strictly inside [KeyVault] (Android Keystore + DataStore).
 * Only non-secret metadata (label, masked preview, enabled, timestamps, status) lives in Room settings.
 */
class KeyPoolManager(
    private val keyVault: KeyVault,
    private val storageDao: StorageDao?
) {
    private val json = Json { ignoreUnknownKeys = true; isLenient = true }
    private val mutex = Mutex()
    private val lastAcquiredKeys = ConcurrentHashMap<String, AcquiredProviderKey>()

    companion object {
        const val KEY_POOL_PREFIX = "provider_key_pool_"
    }

    suspend fun getPool(providerId: String, fallbackAlias: String): List<ProviderKeyEntry> = mutex.withLock {
        loadPoolLocked(providerId, fallbackAlias)
    }

    suspend fun addKey(
        providerId: String,
        primaryAlias: String,
        label: String,
        plainKey: String,
        overwritePrimaryIfSingle: Boolean = false
    ): ProviderKeyEntry = mutex.withLock {
        val trimmed = plainKey.trim()
        require(trimmed.isNotEmpty()) { "API key cannot be blank." }
        val pool = loadPoolLocked(providerId, primaryAlias).toMutableList()
        val now = System.currentTimeMillis()

        val targetEntry = if (overwritePrimaryIfSingle && pool.size <= 1) {
            val existing = pool.firstOrNull()
            val alias = existing?.alias ?: primaryAlias
            val keyId = existing?.keyId ?: "primary"
            keyVault.saveKey(alias, trimmed)
            keyVault.saveKey(primaryAlias, trimmed)
            val updated = ProviderKeyEntry(
                keyId = keyId,
                label = label.trim().ifBlank { existing?.label ?: "Primary" },
                alias = alias,
                maskedPreview = keyVault.getMaskedPreview(alias) ?: maskFallback(trimmed),
                enabled = true,
                lastUsedAt = existing?.lastUsedAt,
                status = ProviderKeyStatus.VALID,
                rateLimitedUntilMs = 0L
            )
            pool.clear()
            pool.add(updated)
            updated
        } else {
            val keyId = "k_${UUID.randomUUID().toString().take(8)}"
            val alias = if (pool.isEmpty()) primaryAlias else "${primaryAlias}_$keyId"
            keyVault.saveKey(alias, trimmed)
            if (pool.isEmpty()) {
                keyVault.saveKey(primaryAlias, trimmed)
            }
            val entry = ProviderKeyEntry(
                keyId = keyId,
                label = label.trim().ifBlank { "Key #${pool.size + 1}" },
                alias = alias,
                maskedPreview = keyVault.getMaskedPreview(alias) ?: maskFallback(trimmed),
                enabled = true,
                lastUsedAt = null,
                status = ProviderKeyStatus.VALID,
                rateLimitedUntilMs = 0L
            )
            pool.add(entry)
            entry
        }

        savePoolLocked(providerId, pool)
        targetEntry
    }

    suspend fun toggleKeyEnabled(providerId: String, primaryAlias: String, keyId: String, enabled: Boolean) = mutex.withLock {
        val pool = loadPoolLocked(providerId, primaryAlias).map {
            if (it.keyId == keyId) it.copy(enabled = enabled) else it
        }
        savePoolLocked(providerId, pool)
        syncPrimaryAliasLocked(primaryAlias, pool)
    }

    suspend fun deleteKey(providerId: String, primaryAlias: String, keyId: String) = mutex.withLock {
        val pool = loadPoolLocked(providerId, primaryAlias).toMutableList()
        val removed = pool.firstOrNull { it.keyId == keyId } ?: return@withLock
        keyVault.deleteKey(removed.alias)
        pool.removeAll { it.keyId == keyId }
        savePoolLocked(providerId, pool)
        syncPrimaryAliasLocked(primaryAlias, pool)
    }

    suspend fun deleteAllForProvider(providerId: String, primaryAlias: String) = mutex.withLock {
        val pool = loadPoolLocked(providerId, primaryAlias)
        pool.forEach { keyVault.deleteKey(it.alias) }
        keyVault.deleteKey(primaryAlias)
        storageDao?.putSetting(SettingEntity("$KEY_POOL_PREFIX$providerId", ""))
    }

    suspend fun acquireActiveKey(providerId: String, primaryAlias: String): AcquiredProviderKey? = mutex.withLock {
        val now = System.currentTimeMillis()
        val pool = loadPoolLocked(providerId, primaryAlias).map { entry ->
            if (entry.status == ProviderKeyStatus.RATE_LIMITED && entry.rateLimitedUntilMs <= now) {
                entry.copy(status = ProviderKeyStatus.VALID, rateLimitedUntilMs = 0L)
            } else {
                entry
            }
        }.toMutableList()

        // Prefer enabled VALID keys sorted by least recently used for natural rotation
        val candidates = pool
            .filter { it.enabled && it.status == ProviderKeyStatus.VALID }
            .sortedBy { it.lastUsedAt ?: 0L }

        for (candidate in candidates) {
            val secret = keyVault.getKey(candidate.alias)?.trim()
            if (!secret.isNullOrBlank()) {
                val idx = pool.indexOfFirst { it.keyId == candidate.keyId }
                if (idx >= 0) {
                    pool[idx] = candidate.copy(lastUsedAt = now)
                    savePoolLocked(providerId, pool)
                }
                return@withLock AcquiredProviderKey(candidate.keyId, candidate.alias, secret).also {
                    lastAcquiredKeys[providerId] = it
                }
            }
        }

        // Legacy fallback ONLY when no pool has been initialized yet
        if (pool.isEmpty()) {
            val direct = keyVault.getKey(primaryAlias)?.trim()
            if (!direct.isNullOrBlank()) {
                return@withLock AcquiredProviderKey("primary", primaryAlias, direct).also {
                    lastAcquiredKeys[providerId] = it
                }
            }
        }
        null
    }

    suspend fun reportLastKeyFailure(
        providerId: String,
        primaryAlias: String,
        status: ProviderKeyStatus,
        rateLimitedUntilMs: Long = 0L
    ): KeyFailureReport = mutex.withLock {
        val now = System.currentTimeMillis()
        val pool = loadPoolLocked(providerId, primaryAlias)
        if (pool.isEmpty()) {
            return@withLock KeyFailureReport(
                markedKeyLabel = null,
                newStatus = status,
                hasRemainingUsableKeys = false
            )
        }
        val last = lastAcquiredKeys[providerId]
        val targetId = last?.keyId
            ?: pool.filter { it.enabled && it.status == ProviderKeyStatus.VALID }
                .maxByOrNull { it.lastUsedAt ?: 0L }?.keyId
            ?: pool.firstOrNull { it.enabled }?.keyId
        val otherUsableExists = pool.any { entry ->
            entry.keyId != targetId &&
                entry.enabled &&
                (entry.status == ProviderKeyStatus.VALID ||
                    (entry.status == ProviderKeyStatus.RATE_LIMITED && entry.rateLimitedUntilMs <= now))
        }
        val shouldPersistStatus = otherUsableExists || status == ProviderKeyStatus.RATE_LIMITED
        var markedLabel: String? = null
        val updatedPool = pool.map { entry ->
            if (entry.keyId == targetId) {
                if (shouldPersistStatus) {
                    markedLabel = entry.label
                    entry.copy(
                        status = status,
                        rateLimitedUntilMs = if (status == ProviderKeyStatus.RATE_LIMITED) rateLimitedUntilMs else 0L
                    )
                } else {
                    entry
                }
            } else if (entry.status == ProviderKeyStatus.RATE_LIMITED && entry.rateLimitedUntilMs <= now) {
                entry.copy(status = ProviderKeyStatus.VALID, rateLimitedUntilMs = 0L)
            } else {
                entry
            }
        }
        savePoolLocked(providerId, updatedPool)
        syncPrimaryAliasLocked(primaryAlias, updatedPool)
        KeyFailureReport(
            markedKeyLabel = markedLabel,
            newStatus = status,
            hasRemainingUsableKeys = otherUsableExists
        )
    }

    suspend fun markKeyStatus(
        providerId: String,
        primaryAlias: String,
        keyId: String,
        status: ProviderKeyStatus,
        rateLimitedUntilMs: Long = 0L
    ): ProviderKeyEntry? = mutex.withLock {
        var updatedEntry: ProviderKeyEntry? = null
        val pool = loadPoolLocked(providerId, primaryAlias).map { entry ->
            if (entry.keyId == keyId) {
                entry.copy(
                    status = status,
                    rateLimitedUntilMs = if (status == ProviderKeyStatus.RATE_LIMITED) rateLimitedUntilMs else 0L
                ).also { updatedEntry = it }
            } else {
                entry
            }
        }
        savePoolLocked(providerId, pool)
        syncPrimaryAliasLocked(primaryAlias, pool)
        updatedEntry
    }

    suspend fun hasAnyUsableKey(providerId: String, primaryAlias: String): Boolean = mutex.withLock {
        val pool = loadPoolLocked(providerId, primaryAlias)
        if (pool.isEmpty()) {
            return@withLock keyVault.hasKey(primaryAlias)
        }
        val now = System.currentTimeMillis()
        pool.any { entry ->
            entry.enabled &&
                (entry.status == ProviderKeyStatus.VALID ||
                    (entry.status == ProviderKeyStatus.RATE_LIMITED && entry.rateLimitedUntilMs <= now))
        }
    }

    /**
     * Returns a scoped [KeyVault] view whose `getKey` acquires the next healthy key in [providerId]'s pool
     * and preserves backward compatibility for adapters expecting a single [KeyVault].
     */
    fun asScopedKeyVault(providerId: String, primaryAlias: String): KeyVault = object : KeyVault {
        override suspend fun saveKey(alias: String, plainKey: String) {
            keyVault.saveKey(alias, plainKey)
        }

        override suspend fun getKey(alias: String): String? {
            return if (alias == primaryAlias) {
                acquireActiveKey(providerId, primaryAlias)?.plainKey
            } else {
                keyVault.getKey(alias)
            }
        }

        override suspend fun deleteKey(alias: String) {
            keyVault.deleteKey(alias)
        }

        override suspend fun hasKey(alias: String): Boolean {
            return if (alias == primaryAlias) hasAnyUsableKey(providerId, primaryAlias) else keyVault.hasKey(alias)
        }

        override suspend fun getMaskedPreview(alias: String): String? {
            return keyVault.getMaskedPreview(alias)
        }
    }

    private suspend fun loadPoolLocked(providerId: String, fallbackAlias: String): List<ProviderKeyEntry> {
        val raw = storageDao?.getSetting("$KEY_POOL_PREFIX$providerId")
        val decoded = if (!raw.isNullOrBlank()) {
            runCatching { json.decodeFromString<List<ProviderKeyEntry>>(raw) }.getOrDefault(emptyList())
        } else {
            emptyList()
        }
        if (decoded.isNotEmpty()) return decoded

        // Migrate single-key providers seamlessly
        if (keyVault.hasKey(fallbackAlias)) {
            val mask = keyVault.getMaskedPreview(fallbackAlias) ?: "••••"
            val entry = ProviderKeyEntry(
                keyId = "primary",
                label = "Primary",
                alias = fallbackAlias,
                maskedPreview = mask,
                enabled = true,
                status = ProviderKeyStatus.VALID
            )
            savePoolLocked(providerId, listOf(entry))
            return listOf(entry)
        }
        return emptyList()
    }

    private suspend fun savePoolLocked(providerId: String, pool: List<ProviderKeyEntry>) {
        storageDao?.putSetting(
            SettingEntity(
                key = "$KEY_POOL_PREFIX$providerId",
                value = json.encodeToString(pool)
            )
        )
    }

    private suspend fun syncPrimaryAliasLocked(primaryAlias: String, pool: List<ProviderKeyEntry>) {
        val preferred = pool.firstOrNull { it.enabled && it.status == ProviderKeyStatus.VALID }
            ?: pool.firstOrNull { it.enabled }
        if (preferred != null && preferred.alias != primaryAlias) {
            val secret = keyVault.getKey(preferred.alias)
            if (!secret.isNullOrBlank()) {
                keyVault.saveKey(primaryAlias, secret)
            }
        }
    }

    private fun maskFallback(plainKey: String): String =
        if (plainKey.length >= 8) "••••${plainKey.takeLast(4)}" else "••••"
}
