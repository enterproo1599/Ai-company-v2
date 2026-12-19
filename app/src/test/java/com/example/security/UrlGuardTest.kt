package com.example.security

import com.example.data.hermes.HermesApiException
import com.example.data.hermes.HermesErrorKind
import com.example.data.hermes.HermesHttpClient
import com.example.data.mcp.McpHttpClient
import com.example.data.security.ProviderUrlValidator
import com.example.data.security.UrlValidationStatus
import com.example.domain.engine.RemoteSidecarBackend
import kotlinx.coroutines.test.runTest
import okhttp3.OkHttpClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class UrlGuardTest {

    @Test
    fun validatorAllowsHttpsAndLocalLanButBlocksPublicCleartext() {
        assertEquals(UrlValidationStatus.VALID_HTTPS, ProviderUrlValidator.validateBaseUrl("https://api.example.com/v1"))
        assertEquals(UrlValidationStatus.LOCAL_CLEARTEXT_WARNING, ProviderUrlValidator.validateBaseUrl("http://127.0.0.1:8643"))
        assertEquals(UrlValidationStatus.LOCAL_CLEARTEXT_WARNING, ProviderUrlValidator.validateBaseUrl("http://192.168.1.50:8643"))
        assertEquals(UrlValidationStatus.LOCAL_CLEARTEXT_WARNING, ProviderUrlValidator.validateBaseUrl("http://10.0.2.2:8643"))
        assertEquals(UrlValidationStatus.PUBLIC_CLEARTEXT_BLOCKED, ProviderUrlValidator.validateBaseUrl("http://example.com:8080"))
        assertEquals(UrlValidationStatus.INVALID_URL, ProviderUrlValidator.validateBaseUrl("ftp://example.com"))
    }

    @Test
    fun remoteSidecarHermesAndMcpBlockPublicCleartext() = runTest {
        val http = OkHttpClient()
        val remote = RemoteSidecarBackend(
            httpClient = http,
            baseUrlProvider = { "http://public-vps.example.com:8643" }
        )
        val remoteRes = remote.healthCheck()
        assertTrue("Expected public HTTP remote runner to be blocked", remoteRes.isFailure)
        assertTrue(remoteRes.exceptionOrNull()?.message.orEmpty().contains("HTTPS"))

        val hermes = HermesHttpClient(
            baseHttpClient = http,
            baseUrlProvider = { "http://public-hermes.example.com" }
        )
        val hermesRes = hermes.capabilities()
        assertTrue("Expected failure Result", hermesRes.isFailure)
        val hermesErr = hermesRes.exceptionOrNull()
        assertTrue("Expected HermesApiException, got $hermesErr", hermesErr is HermesApiException)
        assertEquals(HermesErrorKind.TLS_BLOCKED, (hermesErr as HermesApiException).kind)

        val mcp = McpHttpClient(http)
        val mcpRes = mcp.listTools("http://evil-public-mcp.example.com/rpc")
        assertTrue(mcpRes.isFailure)
        assertTrue(mcpRes.exceptionOrNull() is SecurityException)
    }
}
