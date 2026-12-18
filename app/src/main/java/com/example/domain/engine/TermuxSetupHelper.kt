package com.example.domain.engine

import android.content.Context

/**
 * Generates the one-tap Termux bootstrap command that installs python3, writes the sidecar script,
 * enables allow-external-apps, and starts the bearer-protected HTTP sidecar on 127.0.0.1:8643.
 */
object TermuxSetupHelper {
    const val KEY_SIDECAR_URL = "termux_sidecar_url"
    const val KEY_SIDECAR_TOKEN = "termux_sidecar_token"
    const val DEFAULT_SIDECAR_URL = "http://127.0.0.1:8643"

    fun buildBootstrapCommand(context: Context, token: String): String {
        val script = runCatching {
            context.assets.open("termux_agent_server.py").bufferedReader().readText()
        }.getOrDefault("# Missing termux_agent_server.py asset")
        val encoded = android.util.Base64.encodeToString(script.toByteArray(Charsets.UTF_8), android.util.Base64.NO_WRAP)
        return buildString {
            appendLine("pkg update -y && pkg install -y python git nodejs")
            appendLine("mkdir -p ~/.termux && grep -q 'allow-external-apps' ~/.termux/termux.properties 2>/dev/null || echo 'allow-external-apps = true' >> ~/.termux/termux.properties")
            appendLine("echo '$encoded' | base64 -d > ~/termux_agent_server.py")
            appendLine("export AI_COMPANY_TOKEN='$token'")
            append("python3 ~/termux_agent_server.py")
        }.trim()
    }
}
