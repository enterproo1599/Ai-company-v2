package com.example.data.security

import android.util.Log
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.Interceptor
import okhttp3.Response
import okhttp3.logging.HttpLoggingInterceptor
import java.io.IOException
import java.net.Inet4Address
import java.net.InetAddress

enum class UrlValidationStatus {
    VALID_HTTPS,
    LOCAL_CLEARTEXT_WARNING,
    PUBLIC_CLEARTEXT_BLOCKED,
    INVALID_URL
}

object ProviderUrlValidator {

    fun validateBaseUrl(rawUrl: String): UrlValidationStatus {
        val trimmed = rawUrl.trim()
        if (trimmed.isEmpty()) return UrlValidationStatus.INVALID_URL
        val parsed = trimmed.toHttpUrlOrNull() ?: return UrlValidationStatus.INVALID_URL
        return when {
            parsed.scheme.equals("https", ignoreCase = true) -> UrlValidationStatus.VALID_HTTPS
            parsed.scheme.equals("http", ignoreCase = true) -> {
                if (isLoopbackOrPrivateHost(parsed.host)) {
                    UrlValidationStatus.LOCAL_CLEARTEXT_WARNING
                } else {
                    UrlValidationStatus.PUBLIC_CLEARTEXT_BLOCKED
                }
            }
            else -> UrlValidationStatus.INVALID_URL
        }
    }

    fun isLoopbackOrPrivateHost(host: String): Boolean {
        val normalized = host.trim().lowercase().trim('[', ']')
        if (normalized == "localhost" || normalized == "::1" || normalized == "10.0.2.2") {
            return true
        }
        if (normalized.endsWith(".local")) return true

        val ipv4Parts = normalized.split('.')
        if (ipv4Parts.size == 4 && ipv4Parts.all { it.toIntOrNull() in 0..255 }) {
            val a = ipv4Parts[0].toInt()
            val b = ipv4Parts[1].toInt()
            if (a == 127) return true
            if (a == 10) return true
            if (a == 192 && b == 168) return true
            if (a == 172 && b in 16..31) return true
            return false
        }

        return runCatching {
            val addr = InetAddress.getByName(normalized)
            addr.isLoopbackAddress || addr.isSiteLocalAddress ||
                (addr is Inet4Address && isPrivateIpv4(addr.address))
        }.getOrDefault(false)
    }

    private fun isPrivateIpv4(bytes: ByteArray): Boolean {
        if (bytes.size != 4) return false
        val a = bytes[0].toInt() and 0xFF
        val b = bytes[1].toInt() and 0xFF
        return a == 127 || a == 10 || (a == 192 && b == 168) || (a == 172 && b in 16..31)
    }
}

/**
 * Enforces HTTPS on all public hosts and permits cleartext HTTP strictly for local/LAN hosts.
 */
class CleartextPolicyInterceptor : Interceptor {
    override fun intercept(chain: Interceptor.Chain): Response {
        val request = chain.request()
        val url = request.url
        if (!url.isHttps) {
            if (!ProviderUrlValidator.isLoopbackOrPrivateHost(url.host)) {
                throw IOException("Cleartext HTTP is blocked for public host '${url.host}'. Use https://")
            }
        }
        return chain.proceed(request)
    }
}

object RedactingHttpLogger {
    private val secretTokenRegex = Regex("""(sk-[A-Za-z0-9_\-]{8,}|AIza[A-Za-z0-9_\-]{12,}|nvapi-[A-Za-z0-9_\-]{8,}|Bearer\s+\S+)""")

    fun sanitize(message: String): String =
        secretTokenRegex.replace(message, "[REDACTED]")

    fun createInterceptor(): HttpLoggingInterceptor {
        val interceptor = HttpLoggingInterceptor { message ->
            Log.d("AiCompanyHttp", sanitize(message))
        }
        interceptor.level = HttpLoggingInterceptor.Level.BASIC
        interceptor.redactHeader("Authorization")
        interceptor.redactHeader("x-api-key")
        interceptor.redactHeader("x-goog-api-key")
        interceptor.redactHeader("api-key")
        interceptor.redactHeader("Cookie")
        interceptor.redactHeader("Set-Cookie")
        return interceptor
    }
}
