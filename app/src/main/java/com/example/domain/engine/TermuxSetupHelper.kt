package com.example.domain.engine

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import androidx.core.content.ContextCompat
import java.security.SecureRandom

data class TermuxEnvironmentStatus(
    val termuxInstalled: Boolean,
    val termuxBootInstalled: Boolean,
    val runCommandPermissionGranted: Boolean,
    val batteryOptimizationIgnored: Boolean,
    val sidecarUrl: String
)

/**
 * Generates Termux bootstrap scripts (supervisor + termux-wake-lock + random SecureRandom token),
 * Termux:Boot recipe, Docker remote runner recipe, and checks Termux environment/permissions (Phase E2).
 */
object TermuxSetupHelper {
    const val KEY_SIDECAR_URL = "termux_sidecar_url"
    const val KEY_SIDECAR_TOKEN = "termux_sidecar_token"
    const val KEY_SIDECAR_TOKEN_ALIAS = "termux_sidecar_token_vault"
    const val KEY_BATTERY_EXEMPT_PROMPTED = "battery_exempt_prompted"
    const val DEFAULT_SIDECAR_URL = "http://127.0.0.1:8643"
    const val TERMUX_PACKAGE = "com.termux"
    const val TERMUX_BOOT_PACKAGE = "com.termux.boot"
    const val PERMISSION_RUN_COMMAND = "com.termux.permission.RUN_COMMAND"
    const val TERMUX_FDROID_URL = "https://f-droid.org/en/packages/com.termux/"
    const val TERMUX_GITHUB_RELEASES_URL = "https://github.com/termux/termux-app/releases"

    private const val TOKEN_ALPHABET = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789-_"

    fun generateSecureToken(length: Int = 36): String {
        val rng = SecureRandom()
        return buildString(length) {
            repeat(length) {
                append(TOKEN_ALPHABET[rng.nextInt(TOKEN_ALPHABET.length)])
            }
        }
    }

    fun twoExternalAppsCommands(): List<String> = listOf(
        "mkdir -p ~/.termux",
        "grep -q 'allow-external-apps' ~/.termux/termux.properties 2>/dev/null || echo 'allow-external-apps = true' >> ~/.termux/termux.properties"
    )

    fun inspectEnvironment(context: Context, sidecarUrl: String = DEFAULT_SIDECAR_URL): TermuxEnvironmentStatus {
        val pm = context.packageManager
        val termuxInstalled = runCatching { pm.getPackageInfo(TERMUX_PACKAGE, 0) }.isSuccess
        val bootInstalled = runCatching { pm.getPackageInfo(TERMUX_BOOT_PACKAGE, 0) }.isSuccess
        val permGranted = ContextCompat.checkSelfPermission(context, PERMISSION_RUN_COMMAND) ==
            PackageManager.PERMISSION_GRANTED
        val power = context.getSystemService(Context.POWER_SERVICE) as? PowerManager
        val ignoringBattery = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M && power != null) {
            power.isIgnoringBatteryOptimizations(context.packageName)
        } else {
            true
        }
        return TermuxEnvironmentStatus(
            termuxInstalled = termuxInstalled,
            termuxBootInstalled = bootInstalled,
            runCommandPermissionGranted = permGranted,
            batteryOptimizationIgnored = ignoringBattery,
            sidecarUrl = sidecarUrl
        )
    }

    fun buildOpenTermuxIntent(context: Context): Intent? =
        context.packageManager.getLaunchIntentForPackage(TERMUX_PACKAGE)?.apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }

    fun buildBatteryOptimizationIntent(context: Context): Intent {
        val direct = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS).apply {
                data = Uri.parse("package:${context.packageName}")
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
        } else null
        return direct?.takeIf { it.resolveActivity(context.packageManager) != null }
            ?: Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
    }

    fun buildBootstrapCommand(context: Context, token: String): String {
        val script = runCatching {
            context.assets.open("termux_agent_server.py").bufferedReader().readText()
        }.getOrDefault("# Missing termux_agent_server.py asset")
        val encoded = android.util.Base64.encodeToString(script.toByteArray(Charsets.UTF_8), android.util.Base64.NO_WRAP)
        val safeToken = token.replace("'", "")
        return buildString {
            appendLine("pkg update -y && pkg install -y python git nodejs")
            appendLine("mkdir -p ~/.termux && grep -q 'allow-external-apps' ~/.termux/termux.properties 2>/dev/null || echo 'allow-external-apps = true' >> ~/.termux/termux.properties")
            appendLine("echo '$encoded' | base64 -d > ~/termux_agent_server.py")
            appendLine("cat > ~/start_sidecar.sh << 'EOF'")
            appendLine("#!/data/data/com.termux/files/usr/bin/bash")
            appendLine("termux-wake-lock 2>/dev/null || true")
            appendLine("export AI_COMPANY_TOKEN='$safeToken'")
            appendLine("while true; do")
            appendLine("  python3 ~/termux_agent_server.py >> ~/.ai_company_sidecar.log 2>&1")
            appendLine("  sleep 2")
            appendLine("done")
            appendLine("EOF")
            appendLine("chmod +x ~/start_sidecar.sh")
            appendLine("termux-wake-lock 2>/dev/null || true")
            append("nohup ~/start_sidecar.sh >/dev/null 2>&1 &")
        }.trim()
    }

    fun buildTermuxBootCommand(): String = """
        mkdir -p ~/.termux/boot
        cat > ~/.termux/boot/start_ai_company.sh << 'EOF'
        #!/data/data/com.termux/files/usr/bin/bash
        nohup ~/start_sidecar.sh >/dev/null 2>&1 &
        EOF
        chmod +x ~/.termux/boot/start_ai_company.sh
    """.trimIndent()

    fun buildDockerRunRecipe(token: String): String {
        val safeToken = token.replace("'", "")
        return """
            docker build -f runner/Dockerfile -t aicompany-runner .
            docker run -d --name aicompany-runner --restart unless-stopped \
              -p 8643:8643 \
              -v "${'$'}(pwd)/workspace:/workspace" \
              -e AI_COMPANY_TOKEN='$safeToken' \
              aicompany-runner
        """.trimIndent()
    }
}
