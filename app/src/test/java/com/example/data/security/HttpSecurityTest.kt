package com.example.data.security

import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

class HttpSecurityTest {

    @Test
    fun urlValidator_enforcesHttpsOnPublicAndWarnsOnLocal() {
        assertEquals(
            UrlValidationStatus.VALID_HTTPS,
            ProviderUrlValidator.validateBaseUrl("https://openrouter.ai/api/v1")
        )
        assertEquals(
            UrlValidationStatus.LOCAL_CLEARTEXT_WARNING,
            ProviderUrlValidator.validateBaseUrl("http://localhost:11434/v1")
        )
        assertEquals(
            UrlValidationStatus.LOCAL_CLEARTEXT_WARNING,
            ProviderUrlValidator.validateBaseUrl("http://10.0.2.2:11434/v1")
        )
        assertEquals(
            UrlValidationStatus.LOCAL_CLEARTEXT_WARNING,
            ProviderUrlValidator.validateBaseUrl("http://192.168.1.42:1234/v1")
        )
        assertEquals(
            UrlValidationStatus.PUBLIC_CLEARTEXT_BLOCKED,
            ProviderUrlValidator.validateBaseUrl("http://api.openai.com/v1")
        )
        assertEquals(
            UrlValidationStatus.INVALID_URL,
            ProviderUrlValidator.validateBaseUrl("ftp://example.com")
        )
    }

    @Test
    fun cleartextInterceptor_blocksPublicHttpAndAllowsLoopback() {
        val client = OkHttpClient.Builder()
            .addInterceptor(CleartextPolicyInterceptor())
            .addInterceptor { chain ->
                Response.Builder()
                    .request(chain.request())
                    .protocol(Protocol.HTTP_1_1)
                    .code(200)
                    .message("OK")
                    .body("{}".toResponseBody())
                    .build()
            }
            .build()

        val localReq = Request.Builder().url("http://127.0.0.1:11434/v1/models").build()
        client.newCall(localReq).execute().use { resp ->
            assertEquals(200, resp.code)
        }

        val publicHttpReq = Request.Builder().url("http://example.com/v1/models").build()
        var threw = false
        try {
            client.newCall(publicHttpReq).execute().close()
        } catch (_: IOException) {
            threw = true
        }
        assertTrue("Public cleartext HTTP request must be blocked", threw)
    }

    @Test
    fun redactingLogger_stripsSecrets() {
        val sanitized = RedactingHttpLogger.sanitize(
            "Authorization: Bearer sk-proj-abc1234567890 key=AIzaSyD1234567890abcdef"
        )
        assertFalse(sanitized.contains("sk-proj-abc1234567890"))
        assertFalse(sanitized.contains("AIzaSyD1234567890abcdef"))
        assertTrue(sanitized.contains("[REDACTED]"))
    }
}
