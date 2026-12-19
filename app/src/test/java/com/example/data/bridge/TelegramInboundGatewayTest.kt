package com.example.data.bridge

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.data.room.AppDatabase
import com.example.data.room.entity.SettingEntity
import com.example.data.security.KeyVault
import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.test.runTest
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.net.InetSocketAddress
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.LinkedBlockingQueue

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class TelegramInboundGatewayTest {

    private lateinit var db: AppDatabase
    private lateinit var server: HttpServer
    private lateinit var baseUrl: String
    private lateinit var vault: InMemoryKeyVault
    private lateinit var client: TelegramGatewayClient
    private val responseQueue = LinkedBlockingQueue<String>()
    private val recordedPaths = CopyOnWriteArrayList<String>()
    private val recordedBodies = CopyOnWriteArrayList<String>()

    private class InMemoryKeyVault : KeyVault {
        private val map = mutableMapOf<String, String>()
        override suspend fun saveKey(alias: String, plainKey: String) { map[alias] = plainKey }
        override suspend fun getKey(alias: String): String? = map[alias]
        override suspend fun deleteKey(alias: String) { map.remove(alias) }
        override suspend fun hasKey(alias: String): Boolean = map.containsKey(alias)
        override suspend fun getMaskedPreview(alias: String): String? = map[alias]?.let { "••••${it.takeLast(4)}" }
    }

    @Before
    fun setUp() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        db = Room.inMemoryDatabaseBuilder(ctx, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        responseQueue.clear()
        recordedPaths.clear()
        recordedBodies.clear()
        server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/") { ex ->
            val path = ex.requestURI.rawPath + (ex.requestURI.rawQuery?.let { "?$it" } ?: "")
            val reqBody = ex.requestBody.bufferedReader().use { it.readText() }
            recordedPaths.add(path)
            recordedBodies.add(reqBody)
            val resp = (responseQueue.poll() ?: """{"ok":true,"result":{}}""").toByteArray(Charsets.UTF_8)
            ex.responseHeaders.add("Content-Type", "application/json")
            ex.sendResponseHeaders(200, resp.size.toLong())
            ex.responseBody.use { it.write(resp) }
        }
        server.start()
        baseUrl = "http://127.0.0.1:${server.address.port}"
        vault = InMemoryKeyVault()
        client = TelegramGatewayClient(db, vault, OkHttpClient())
    }

    @After
    fun tearDown() {
        server.stop(0)
        db.close()
    }

    @Test
    fun offsetPersistedInTelegramStateTableAndAllowlistHardDeniesUnpaired() = runTest {
        vault.saveKey(TelegramGatewayClient.ALIAS_TELEGRAM_TOKEN, "123:TESTTOKEN")
        db.storageDao().putSetting(SettingEntity(TelegramGatewayClient.KEY_TELEGRAM_ENABLED, "true"))
        db.storageDao().putSetting(SettingEntity(TelegramGatewayClient.KEY_TELEGRAM_ALLOWED_CHATS, "1001"))

        val body = """
            {
              "ok": true,
              "result": [
                {
                  "update_id": 41,
                  "message": { "chat": { "id": 9999 }, "from": { "username": "intruder" }, "text": "hack" }
                },
                {
                  "update_id": 42,
                  "message": { "chat": { "id": 1001 }, "from": { "username": "chairman" }, "text": "/status" }
                }
              ]
            }
        """.trimIndent()
        responseQueue.add(body)

        val batch = client.pollUpdates(apiBase = baseUrl, timeoutSeconds = 25).getOrThrow()
        assertEquals(1, batch.messages.size)
        assertEquals("1001", batch.messages.first().chatId)
        assertEquals("/status", batch.messages.first().text)
        assertEquals(1, batch.deniedCount)

        val persisted = db.v6Dao().getTelegramState()
        assertNotNull(persisted)
        assertEquals(42L, persisted!!.lastOffset)
        assertTrue(persisted.enabled)

        assertTrue(recordedPaths[0].contains("timeout=25"))
        assertTrue(recordedPaths[0].contains("offset=1"))

        // Second poll advances offset to 43
        responseQueue.add("""{"ok":true,"result":[]}""")
        client.pollUpdates(apiBase = baseUrl, timeoutSeconds = 25).getOrThrow()
        assertTrue(recordedPaths[1].contains("offset=43"))
    }

    @Test
    fun approvalInlineKeyboardAndCallbackQueryParsingWork() = runTest {
        vault.saveKey(TelegramGatewayClient.ALIAS_TELEGRAM_TOKEN, "123:TESTTOKEN")
        db.storageDao().putSetting(SettingEntity(TelegramGatewayClient.KEY_TELEGRAM_ENABLED, "true"))
        db.storageDao().putSetting(SettingEntity(TelegramGatewayClient.KEY_TELEGRAM_ALLOWED_CHATS, "1001"))

        responseQueue.add("""{"ok":true,"result":{"message_id":7}}""")
        client.sendApprovalPrompt("1001", "ap-99", "shell.exec", "Needs approval", "ls -la", apiBase = baseUrl).getOrThrow()
        val sentBody = recordedBodies[0]
        assertTrue(sentBody.contains("inline_keyboard"))
        assertTrue(sentBody.contains("approve:ap-99"))
        assertTrue(sentBody.contains("deny:ap-99"))

        // Unpaired callback denied, paired callback accepted
        val updates = """
            {
              "ok": true,
              "result": [
                {
                  "update_id": 50,
                  "callback_query": {
                    "id": "cb_bad",
                    "from": { "id": 9999, "username": "eve" },
                    "message": { "chat": { "id": 9999 } },
                    "data": "approve:ap-99"
                  }
                },
                {
                  "update_id": 51,
                  "callback_query": {
                    "id": "cb_ok",
                    "from": { "id": 1001, "username": "owner" },
                    "message": { "chat": { "id": 1001 } },
                    "data": "approve:ap-99"
                  }
                }
              ]
            }
        """.trimIndent()
        responseQueue.add(updates)
        val batch = client.pollUpdates(apiBase = baseUrl, timeoutSeconds = 1).getOrThrow()
        assertEquals(1, batch.deniedCount)
        assertEquals(1, batch.callbacks.size)
        assertTrue(batch.callbacks.first().approved)
        assertEquals("ap-99", batch.callbacks.first().targetId)
        assertFalse(TelegramGatewayClient.parseCallbackDecision("deny:abc")!!.first)
    }

    @Test
    fun longMessagesSplitAt4096CharsAndRejectUnpairedOutbound() = runTest {
        vault.saveKey(TelegramGatewayClient.ALIAS_TELEGRAM_TOKEN, "123:TESTTOKEN")
        db.storageDao().putSetting(SettingEntity(TelegramGatewayClient.KEY_TELEGRAM_ALLOWED_CHATS, "1001"))

        val blocked = client.sendMessage("9999", "hi", apiBase = baseUrl)
        assertTrue(blocked.isFailure)

        val longText = "A".repeat(4096) + "B".repeat(4096) + "C".repeat(100)
        val chunks = TelegramGatewayClient.splitMessage(longText)
        assertEquals(3, chunks.size)
        assertEquals(4096, chunks[0].length)
        assertEquals(4096, chunks[1].length)
        assertEquals(100, chunks[2].length)

        repeat(3) { responseQueue.add("""{"ok":true,"result":{}}""") }
        client.sendMessage("1001", longText, apiBase = baseUrl).getOrThrow()
        assertEquals(3, recordedPaths.size)
    }
}
