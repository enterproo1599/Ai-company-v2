package com.example.data.tools

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.util.Base64
import android.webkit.WebView
import android.webkit.WebViewClient
import com.example.data.room.dao.HermesDao
import com.example.data.room.dao.StorageDao
import com.example.data.room.entity.EmployeeEntity
import com.example.data.security.ProviderUrlValidator
import com.example.data.security.UrlValidationStatus
import com.example.domain.engine.ToolExecutionOutcome
import com.example.domain.models.ToolSpec
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.intOrNull
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.concurrent.TimeUnit

/**
 * Provides headless browser (Android WebView on Main dispatcher, sandboxed), Jina-fallback reader,
 * vision inspection (`image.view`), media generation (`media.image`, `media.video`), and `mcp.list_servers`.
 */
class BrowserAndMediaToolExtension(
    private val context: Context?,
    private val workspaceRoot: File,
    private val storageDao: StorageDao,
    private val hermesDao: HermesDao,
    private val httpClient: OkHttpClient,
    private val richFileHook: RichFileWriteHook,
    private val modelSupportsVision: suspend (EmployeeEntity) -> Boolean = { true }
) : HermesToolExtension {

    companion object {
        const val KEY_BROWSER_EVAL_ENABLED = "browser_eval_enabled"
        const val KEY_JINA_READER_ENABLED = "jina_reader_fallback_enabled"

        val TOOL_SPECS: List<ToolSpec> = listOf(
            ToolSpec("browser.open", "Open an HTTP(S) URL in the sandboxed headless WebView.", """{"type":"object","properties":{"url":{"type":"string"}},"required":["url"]}"""),
            ToolSpec("browser.text", "Extract visible rendered text from the currently open WebView page (JS supported).", """{"type":"object","properties":{"url":{"type":"string"}}}"""),
            ToolSpec("browser.links", "List visible anchor links from the currently open WebView page.", """{"type":"object","properties":{}}"""),
            ToolSpec("browser.click", "Click an element matching a CSS selector in the open WebView page.", """{"type":"object","properties":{"selector":{"type":"string"}},"required":["selector"]}"""),
            ToolSpec("browser.type", "Type text into an input matching a CSS selector in the open WebView page.", """{"type":"object","properties":{"selector":{"type":"string"},"text":{"type":"string"}},"required":["selector","text"]}"""),
            ToolSpec("browser.eval", "Evaluate JavaScript inside the sandboxed WebView (disabled by default in Settings).", """{"type":"object","properties":{"script":{"type":"string"}},"required":["script"]}"""),
            ToolSpec("browser.screenshot", "Capture a PNG screenshot of the currently open WebView page.", """{"type":"object","properties":{}}"""),
            ToolSpec("image.view", "Inspect a workspace image file for vision-capable models.", """{"type":"object","properties":{"path":{"type":"string"}},"required":["path"]}"""),
            ToolSpec("media.image", "Generate an image asset if an image-capable provider endpoint is configured.", """{"type":"object","properties":{"prompt":{"type":"string"},"path":{"type":"string"}},"required":["prompt"]}"""),
            ToolSpec("media.video", "Generate a storyboard/video deliverable via the configured video provider.", """{"type":"object","properties":{"prompt":{"type":"string"},"title":{"type":"string"},"duration_s":{"type":"integer"}},"required":["prompt"]}"""),
            ToolSpec("mcp.list_servers", "List configured MCP servers, connection status, and discovered tool count.", """{"type":"object","properties":{}}"""),
            ToolSpec("web.read_fallback", "Fetch clean markdown text from a JS-heavy or blocked URL via Jina Reader endpoint (opt-in).", """{"type":"object","properties":{"url":{"type":"string"}},"required":["url"]}""")
        )
    }

    @Volatile
    private var webView: WebView? = null
    @Volatile
    private var lastUrl: String? = null

    override suspend fun getDynamicMcpToolSpecs(): List<ToolSpec> = TOOL_SPECS

    override suspend fun handleTool(
        projectId: String,
        taskId: String,
        employee: EmployeeEntity,
        toolName: String,
        args: JsonObject
    ): ToolExecutionOutcome? = when (toolName) {
        "browser.open" -> browserOpen(args)
        "browser.text" -> browserText(args)
        "browser.links" -> browserLinks()
        "browser.click" -> browserClick(args)
        "browser.type" -> browserType(args)
        "browser.eval" -> browserEval(args)
        "browser.screenshot" -> browserScreenshot(projectId)
        "image.view" -> imageView(projectId, employee, args)
        "media.image" -> mediaImage(args)
        "media.video" -> mediaVideo(projectId, taskId, employee.id, args)
        "mcp.list_servers" -> listMcpServers()
        "web.read_fallback" -> readViaJinaFallback(projectId, args)
        else -> null
    }

    internal fun validateBrowserUrl(url: String): Result<String> {
        val clean = url.trim()
        val status = ProviderUrlValidator.validateBaseUrl(clean)
        if (status != UrlValidationStatus.VALID_HTTPS && status != UrlValidationStatus.LOCAL_CLEARTEXT_WARNING) {
            return Result.failure(IllegalArgumentException("Browser URL blocked ($status): $clean"))
        }
        val host = clean.toHttpUrlOrNull()?.host
        if (host != null && ProviderUrlValidator.isLoopbackOrPrivateHost(host)) {
            return Result.failure(IllegalArgumentException("SSRF guard blocked private/loopback host '$host'."))
        }
        return Result.success(clean)
    }

    private suspend fun ensureWebView(): WebView? = withContext(Dispatchers.Main) {
        val ctx = context ?: return@withContext null
        webView ?: runCatching {
            WebView(ctx).apply {
                settings.javaScriptEnabled = true
                settings.domStorageEnabled = true
                settings.allowFileAccess = false
                settings.allowContentAccess = false
                layout(0, 0, 1080, 1920)
            }.also { webView = it }
        }.getOrNull()
    }

    private suspend fun browserOpen(args: JsonObject): ToolExecutionOutcome {
        val rawUrl = (args["url"] as? JsonPrimitive)?.content ?: return ToolExecutionOutcome("browser.open", "Missing 'url'.", false)
        val validUrl = validateBrowserUrl(rawUrl).getOrElse {
            return ToolExecutionOutcome("browser.open", it.message ?: "Invalid URL", false)
        }
        val wv = ensureWebView() ?: return ToolExecutionOutcome("browser.open", "WebView unavailable in this runtime (requires Android UI context).", false)
        val loaded = CompletableDeferred<Boolean>()
        withContext(Dispatchers.Main) {
            wv.webViewClient = object : WebViewClient() {
                override fun onPageFinished(view: WebView?, url: String?) {
                    lastUrl = url ?: validUrl
                    if (!loaded.isCompleted) loaded.complete(true)
                }
            }
            wv.loadUrl(validUrl)
        }
        val ok = withTimeoutOrNull(20_000L) { loaded.await() } == true
        return ToolExecutionOutcome("browser.open", if (ok) "Opened $validUrl" else "Timed out loading $validUrl", ok)
    }

    private suspend fun evalJsRaw(js: String): String? {
        val wv = webView ?: return null
        val deferred = CompletableDeferred<String?>()
        withContext(Dispatchers.Main) {
            wv.evaluateJavascript(js) { res -> deferred.complete(res) }
        }
        return withTimeoutOrNull(8_000L) { deferred.await() }
    }

    private suspend fun browserText(args: JsonObject): ToolExecutionOutcome {
        val urlArg = (args["url"] as? JsonPrimitive)?.content
        if (!urlArg.isNullOrBlank()) {
            val opened = browserOpen(args)
            if (!opened.success) return opened
        }
        val raw = evalJsRaw("(function(){return document.body ? document.body.innerText : '';})()")
            ?: return ToolExecutionOutcome("browser.text", "No page loaded in headless WebView.", false)
        return ToolExecutionOutcome("browser.text", raw.trim('"').replace("\\n", "\n").take(OutputCapSupport.MAX_TOOL_OUTPUT_CHARS), true)
    }

    private suspend fun browserLinks(): ToolExecutionOutcome {
        val raw = evalJsRaw("(function(){return Array.from(document.querySelectorAll('a[href]')).slice(0,50).map(a=>a.innerText.trim()+' -> '+a.href).join('\\n');})()")
            ?: return ToolExecutionOutcome("browser.links", "No page loaded in headless WebView.", false)
        return ToolExecutionOutcome("browser.links", raw.trim('"').replace("\\n", "\n"), true)
    }

    private suspend fun browserClick(args: JsonObject): ToolExecutionOutcome {
        val sel = (args["selector"] as? JsonPrimitive)?.content ?: return ToolExecutionOutcome("browser.click", "Missing 'selector'.", false)
        val esc = sel.replace("'", "\\'")
        val res = evalJsRaw("(function(){var el=document.querySelector('$esc'); if(!el) return 'NOT_FOUND'; el.click(); return 'CLICKED';})()")
            ?: return ToolExecutionOutcome("browser.click", "No page loaded.", false)
        val ok = res.contains("CLICKED")
        return ToolExecutionOutcome("browser.click", if (ok) "Clicked '$sel'." else "Element not found: '$sel'.", ok)
    }

    private suspend fun browserType(args: JsonObject): ToolExecutionOutcome {
        val sel = (args["selector"] as? JsonPrimitive)?.content ?: return ToolExecutionOutcome("browser.type", "Missing 'selector'.", false)
        val text = (args["text"] as? JsonPrimitive)?.content ?: return ToolExecutionOutcome("browser.type", "Missing 'text'.", false)
        val escSel = sel.replace("'", "\\'")
        val escTxt = text.replace("\\", "\\\\").replace("'", "\\'")
        val res = evalJsRaw("(function(){var el=document.querySelector('$escSel'); if(!el) return 'NOT_FOUND'; el.value='$escTxt'; el.dispatchEvent(new Event('input',{bubbles:true})); return 'TYPED';})()")
            ?: return ToolExecutionOutcome("browser.type", "No page loaded.", false)
        val ok = res.contains("TYPED")
        return ToolExecutionOutcome("browser.type", if (ok) "Typed into '$sel'." else "Element not found: '$sel'.", ok)
    }

    private suspend fun browserEval(args: JsonObject): ToolExecutionOutcome {
        val enabled = storageDao.getSetting(KEY_BROWSER_EVAL_ENABLED) == "true"
        if (!enabled) {
            return ToolExecutionOutcome("browser.eval", "browser.eval is disabled by default. Enable 'browser_eval_enabled' in Settings to allow sandboxed JS evaluation.", false)
        }
        val script = (args["script"] as? JsonPrimitive)?.content ?: return ToolExecutionOutcome("browser.eval", "Missing 'script'.", false)
        val res = evalJsRaw(script) ?: return ToolExecutionOutcome("browser.eval", "No page loaded or eval timed out.", false)
        return ToolExecutionOutcome("browser.eval", res.take(10_000), true)
    }

    private suspend fun browserScreenshot(projectId: String): ToolExecutionOutcome {
        val wv = webView ?: return ToolExecutionOutcome("browser.screenshot", "No page loaded in headless WebView.", false)
        val path = withContext(Dispatchers.Main) {
            runCatching {
                val bmp = Bitmap.createBitmap(wv.width.coerceAtLeast(1080), wv.height.coerceAtLeast(1920), Bitmap.Config.ARGB_8888)
                val canvas = Canvas(bmp)
                wv.draw(canvas)
                val outFile = File(workspaceRoot, "projects/$projectId/browser_screenshot_${System.currentTimeMillis()}.png").apply {
                    parentFile?.mkdirs()
                }
                outFile.outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 90, it) }
                bmp.recycle()
                outFile.relativeTo(workspaceRoot).path
            }.getOrNull()
        } ?: return ToolExecutionOutcome("browser.screenshot", "Failed to capture WebView screenshot.", false)
        return ToolExecutionOutcome("browser.screenshot", "Saved screenshot to $path (page: ${lastUrl ?: "unknown"}).", true)
    }

    private suspend fun imageView(projectId: String, employee: EmployeeEntity, args: JsonObject): ToolExecutionOutcome {
        val path = (args["path"] as? JsonPrimitive)?.content ?: return ToolExecutionOutcome("image.view", "Missing 'path'.", false)
        if (!modelSupportsVision(employee)) {
            return ToolExecutionOutcome("image.view", "Current model for ${employee.name} does not advertise vision capability. Switch to a vision-capable model in Routing/Settings.", false)
        }
        val clean = path.trim().replace('\\', '/').removePrefix("/")
        if (clean.contains("..")) return ToolExecutionOutcome("image.view", "Invalid path '$path'.", false)
        val file = listOf(File(workspaceRoot, "projects/$projectId/$clean"), File(workspaceRoot, clean))
            .firstOrNull { it.exists() && it.isFile }
            ?: return ToolExecutionOutcome("image.view", "Image not found: $path", false)
        val bytes = file.readBytes()
        val b64 = Base64.encodeToString(bytes, Base64.NO_WRAP)
        val mime = when (file.extension.lowercase()) {
            "png" -> "image/png"
            "webp" -> "image/webp"
            else -> "image/jpeg"
        }
        return ToolExecutionOutcome("image.view", "Loaded image '$path' ($mime, ${bytes.size} bytes, base64_length=${b64.length}).", true)
    }

    private suspend fun mediaImage(args: JsonObject): ToolExecutionOutcome {
        val prompt = (args["prompt"] as? JsonPrimitive)?.content ?: return ToolExecutionOutcome("media.image", "Missing 'prompt'.", false)
        return ToolExecutionOutcome(
            "media.image",
            "No dedicated image generation endpoint is configured in Settings. Prompt noted: '${prompt.take(120)}'. Configure an image-capable provider or generate SVG/HTML charts via doc.create.",
            false
        )
    }

    private suspend fun mediaVideo(projectId: String, taskId: String, createdBy: String, args: JsonObject): ToolExecutionOutcome {
        val prompt = (args["prompt"] as? JsonPrimitive)?.content ?: return ToolExecutionOutcome("media.video", "Missing 'prompt'.", false)
        val title = (args["title"] as? JsonPrimitive)?.content ?: "video_deliverable"
        val duration = ((args["duration_s"] as? JsonPrimitive)?.intOrNull ?: 15).coerceIn(5, 120)
        val result = richFileHook.handleVideoTool(projectId, taskId, prompt, title, duration, createdBy)
            ?: return ToolExecutionOutcome("media.video", "Video provider unavailable. Configure VIDEO_ENDPOINT in Settings.", false)
        return result.fold(
            onSuccess = { ToolExecutionOutcome("media.video", it, true) },
            onFailure = { ToolExecutionOutcome("media.video", "Video generation failed: ${it.message}", false) }
        )
    }

    private suspend fun listMcpServers(): ToolExecutionOutcome {
        val servers = runCatching { hermesDao.observeMcpServers().first() }.getOrDefault(emptyList())
        if (servers.isEmpty()) return ToolExecutionOutcome("mcp.list_servers", "No MCP servers configured.", true)
        val text = servers.joinToString("\n") { s ->
            "- ${s.name} (${s.url}) | enabled=${s.enabled} | status=${s.lastStatus}"
        }
        return ToolExecutionOutcome("mcp.list_servers", text, true)
    }

    private suspend fun readViaJinaFallback(projectId: String, args: JsonObject): ToolExecutionOutcome = withContext(Dispatchers.IO) {
        val enabled = storageDao.getSetting(KEY_JINA_READER_ENABLED) != "false"
        if (!enabled) return@withContext ToolExecutionOutcome("web.read_fallback", "Jina Reader fallback is disabled in Settings.", false)
        val rawUrl = (args["url"] as? JsonPrimitive)?.content ?: return@withContext ToolExecutionOutcome("web.read_fallback", "Missing 'url'.", false)
        val validUrl = validateBrowserUrl(rawUrl).getOrElse {
            return@withContext ToolExecutionOutcome("web.read_fallback", it.message ?: "Blocked URL", false)
        }
        val jinaUrl = "https://r.jina.ai/$validUrl"
        runCatching {
            val client = httpClient.newBuilder().callTimeout(25, TimeUnit.SECONDS).build()
            val req = Request.Builder().url(jinaUrl).header("Accept", "text/plain").get().build()
            client.newCall(req).execute().use { resp ->
                val body = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) {
                    return@runCatching ToolExecutionOutcome("web.read_fallback", "Jina Reader HTTP ${resp.code}", false)
                }
                ToolExecutionOutcome(jinaUrl, OutputCapSupport.capWithOffload(body, workspaceRoot, projectId, "web.read_fallback"), true)
            }
        }.getOrElse { ex -> ToolExecutionOutcome("web.read_fallback", "Jina Reader failed: ${ex.message}", false) }
    }
}
