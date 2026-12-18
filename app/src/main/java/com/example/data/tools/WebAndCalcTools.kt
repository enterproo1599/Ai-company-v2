package com.example.data.tools

import com.example.data.room.AppDatabase
import com.example.data.security.KeyVault
import com.example.data.security.ProviderUrlValidator
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import net.objecthunter.exp4j.ExpressionBuilder
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.jsoup.Jsoup
import java.io.IOException
import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import java.util.concurrent.TimeUnit
import kotlin.math.pow
import kotlin.math.sqrt

enum class SearchProviderKind(val id: String, val label: String, val defaultEndpoint: String) {
    TAVILY("tavily", "Tavily Search", "https://api.tavily.com/search"),
    BRAVE("brave", "Brave Search", "https://api.search.brave.com/res/v1/web/search"),
    SERPER("serper", "Serper (Google)", "https://google.serper.dev/search");

    companion object {
        fun fromId(id: String?): SearchProviderKind =
            entries.firstOrNull { it.id.equals(id, ignoreCase = true) } ?: TAVILY
    }
}

@Serializable
data class SearchResultItem(
    val title: String,
    val url: String,
    val snippet: String
)

data class WebSearchReport(
    val items: List<SearchResultItem>,
    val providerUsed: String,
    val attemptedPaths: List<String>
)

/**
 * Fetches and cleans public http(s) web pages using OkHttp + Jsoup.
 * Strictly blocks file://, content://, and loopback/private targets unless explicitly enabled.
 */
class WebReaderTool(
    baseClient: OkHttpClient,
    private val database: AppDatabase,
    private val maxBytes: Long = 256 * 1024L,
    private val maxChars: Int = 12_000
) {
    companion object {
        const val KEY_ALLOW_PRIVATE_URLS = "allow_private_urls"
        private const val MAX_REDIRECTS = 3
    }

    private val client: OkHttpClient = baseClient.newBuilder()
        .connectTimeout(12, TimeUnit.SECONDS)
        .readTimeout(15, TimeUnit.SECONDS)
        .followRedirects(false)
        .followSslRedirects(false)
        .build()

    suspend fun readUrl(rawUrl: String): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            val allowPrivate = database.storageDao().getSetting(KEY_ALLOW_PRIVATE_URLS) == "true"
            var currentUrl = validateTargetUrl(rawUrl, allowPrivate)
            var redirects = 0

            while (true) {
                val request = Request.Builder()
                    .url(currentUrl)
                    .header("User-Agent", "AICompany-ResearchBot/1.0")
                    .get()
                    .build()

                client.newCall(request).execute().use { response ->
                    if (response.isRedirect) {
                        redirects++
                        require(redirects <= MAX_REDIRECTS) {
                            "Exceeded max redirects ($MAX_REDIRECTS) while reading $rawUrl"
                        }
                        val location = response.header("Location")
                            ?: throw IOException("Redirect without Location header")
                        val resolved = currentUrl.toHttpUrlOrNull()?.resolve(location)?.toString()
                            ?: throw IOException("Invalid redirect target '$location'")
                        currentUrl = validateTargetUrl(resolved, allowPrivate)
                        return@use
                    }

                    if (!response.isSuccessful) {
                        throw IOException("HTTP ${response.code} reading $currentUrl")
                    }

                    val body = response.body ?: throw IOException("Empty HTTP body")
                    val bytes = body.source().use { source ->
                        source.request(maxBytes + 1)
                        val buffer = source.buffer.clone()
                        val readCount = buffer.size.coerceAtMost(maxBytes)
                        buffer.readByteArray(readCount)
                    }
                    val html = bytes.toString(StandardCharsets.UTF_8)
                    val doc = Jsoup.parse(html, currentUrl)
                    doc.select("script, style, nav, footer, noscript").remove()
                    val title = doc.title().trim()
                    val text = doc.body()?.text()?.trim().orEmpty()
                    val links = doc.select("a[href]")
                        .mapNotNull { el ->
                            val href = el.absUrl("href").trim()
                            if (href.startsWith("http://") || href.startsWith("https://")) href else null
                        }
                        .distinct()
                        .take(10)

                    return@runCatching buildString {
                        appendLine("URL: $currentUrl")
                        if (title.isNotEmpty()) appendLine("Title: $title")
                        appendLine("Content:")
                        appendLine(text.take(maxChars))
                        if (links.isNotEmpty()) {
                            appendLine("Links:")
                            links.forEach { appendLine("- $it") }
                        }
                    }.trim()
                }
            }
            @Suppress("UNREACHABLE_CODE")
            error("Unreachable")
        }
    }

    private fun validateTargetUrl(rawUrl: String, allowPrivate: Boolean): String {
        val trimmed = rawUrl.trim()
        require(trimmed.isNotEmpty()) { "URL cannot be empty." }
        val lower = trimmed.lowercase()
        require(lower.startsWith("http://") || lower.startsWith("https://")) {
            "Blocked scheme in '$trimmed'. Only http:// and https:// URLs are permitted (file:// and content:// are blocked)."
        }
        val parsed = trimmed.toHttpUrlOrNull()
            ?: throw IllegalArgumentException("Malformed URL '$trimmed'.")
        if (!allowPrivate && ProviderUrlValidator.isLoopbackOrPrivateHost(parsed.host)) {
            throw SecurityException("Blocked loopback/private target '${parsed.host}'. Enable private URLs in Settings if intentional.")
        }
        return parsed.toString()
    }
}

/**
 * Executes real web searches via Tavily, Brave, or Serper using KeyVault keys,
 * and gracefully falls back through public web endpoints (DuckDuckGo HTML / Wikipedia OpenSearch)
 * when primary search providers are unconfigured or fail. Never fabricates results.
 */
class WebSearchTool(
    baseClient: OkHttpClient,
    private val database: AppDatabase,
    private val keyVault: KeyVault,
    private val endpointOverrides: Map<SearchProviderKind, String> = emptyMap(),
    private val fallbackDdgEndpoint: String = "https://html.duckduckgo.com/html/",
    private val fallbackWikiEndpoint: String = "https://en.wikipedia.org/w/api.php"
) {
    companion object {
        const val KEY_SEARCH_PROVIDER = "search_provider_kind"
        const val SEARCH_KEY_ALIAS = "search_api_key"
        private val jsonMediaType = "application/json; charset=utf-8".toMediaType()
    }

    private val json = Json { ignoreUnknownKeys = true; isLenient = true }
    private val client: OkHttpClient = baseClient.newBuilder()
        .connectTimeout(12, TimeUnit.SECONDS)
        .readTimeout(15, TimeUnit.SECONDS)
        .build()

    suspend fun search(query: String, maxResults: Int = 5): Result<List<SearchResultItem>> = withContext(Dispatchers.IO) {
        runCatching {
            val cleanQuery = query.trim()
            require(cleanQuery.isNotEmpty()) { "Search query cannot be empty." }
            val apiKey = keyVault.getKey(SEARCH_KEY_ALIAS)?.takeIf { it.isNotBlank() }
                ?: throw IllegalStateException(
                    "No Search API key configured. Open Settings -> Search API Key to configure Tavily, Brave, or Serper."
                )
            val kind = SearchProviderKind.fromId(database.storageDao().getSetting(KEY_SEARCH_PROVIDER))
            val endpoint = endpointOverrides[kind] ?: kind.defaultEndpoint
            val limit = maxResults.coerceIn(1, 10)

            when (kind) {
                SearchProviderKind.TAVILY -> searchTavily(endpoint, apiKey, cleanQuery, limit)
                SearchProviderKind.BRAVE -> searchBrave(endpoint, apiKey, cleanQuery, limit)
                SearchProviderKind.SERPER -> searchSerper(endpoint, apiKey, cleanQuery, limit)
            }
        }
    }

    suspend fun searchResilient(query: String, maxResults: Int = 5): WebSearchReport = withContext(Dispatchers.IO) {
        val cleanQuery = query.trim()
        val limit = maxResults.coerceIn(1, 10)
        val attempted = mutableListOf<String>()
        if (cleanQuery.isEmpty()) {
            return@withContext WebSearchReport(emptyList(), "none", listOf("validation: empty query"))
        }

        val kind = SearchProviderKind.fromId(database.storageDao().getSetting(KEY_SEARCH_PROVIDER))
        val apiKey = keyVault.getKey(SEARCH_KEY_ALIAS)?.takeIf { it.isNotBlank() }
        if (apiKey != null) {
            val endpoint = endpointOverrides[kind] ?: kind.defaultEndpoint
            val primaryAttempt = runCatching {
                when (kind) {
                    SearchProviderKind.TAVILY -> searchTavily(endpoint, apiKey, cleanQuery, limit)
                    SearchProviderKind.BRAVE -> searchBrave(endpoint, apiKey, cleanQuery, limit)
                    SearchProviderKind.SERPER -> searchSerper(endpoint, apiKey, cleanQuery, limit)
                }
            }
            val items = primaryAttempt.getOrNull().orEmpty()
            if (primaryAttempt.isSuccess && items.isNotEmpty()) {
                attempted.add("${kind.label}: ${items.size} results")
                return@withContext WebSearchReport(items, kind.label, attempted)
            }
            val err = primaryAttempt.exceptionOrNull()?.message ?: "0 results"
            attempted.add("${kind.label}: unavailable ($err)")
        } else {
            attempted.add("${kind.label}: no API key configured")
        }

        // Public fallback 1: DuckDuckGo HTML
        val ddgAttempt = runCatching { searchDuckDuckGoHtml(cleanQuery, limit) }
        val ddgItems = ddgAttempt.getOrNull().orEmpty()
        if (ddgAttempt.isSuccess && ddgItems.isNotEmpty()) {
            attempted.add("DuckDuckGo HTML fallback: ${ddgItems.size} results")
            return@withContext WebSearchReport(ddgItems, "DuckDuckGo HTML fallback", attempted)
        }
        attempted.add("DuckDuckGo HTML fallback: ${ddgAttempt.exceptionOrNull()?.message ?: "0 results"}")

        // Public fallback 2: Wikipedia OpenSearch API
        val wikiAttempt = runCatching { searchWikipedia(cleanQuery, limit) }
        val wikiItems = wikiAttempt.getOrNull().orEmpty()
        if (wikiAttempt.isSuccess && wikiItems.isNotEmpty()) {
            attempted.add("Wikipedia OpenSearch fallback: ${wikiItems.size} results")
            return@withContext WebSearchReport(wikiItems, "Wikipedia OpenSearch", attempted)
        }
        attempted.add("Wikipedia OpenSearch fallback: ${wikiAttempt.exceptionOrNull()?.message ?: "0 results"}")

        WebSearchReport(
            items = emptyList(),
            providerUsed = "unavailable",
            attemptedPaths = attempted
        )
    }

    private fun searchDuckDuckGoHtml(query: String, limit: Int): List<SearchResultItem> {
        val encoded = URLEncoder.encode(query, "UTF-8")
        val url = "$fallbackDdgEndpoint?q=$encoded"
        val req = Request.Builder()
            .url(url)
            .header("User-Agent", "AICompany-ResearchBot/1.0")
            .get()
            .build()
        client.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) throw IOException("DuckDuckGo HTTP ${resp.code}")
            val doc = Jsoup.parse(resp.body?.string().orEmpty(), url)
            val results = mutableListOf<SearchResultItem>()
            for (el in doc.select("div.result, div.results_links")) {
                val anchor = el.selectFirst("a.result__a") ?: continue
                val href = anchor.absUrl("href").ifBlank { anchor.attr("href") }.trim()
                if (!href.startsWith("http://") && !href.startsWith("https://")) continue
                val title = anchor.text().trim()
                val snippet = el.selectFirst("a.result__snippet, div.result__snippet")?.text()?.trim().orEmpty()
                results.add(SearchResultItem(title = title.ifBlank { href }, url = href, snippet = snippet))
                if (results.size >= limit) break
            }
            return results
        }
    }

    private fun searchWikipedia(query: String, limit: Int): List<SearchResultItem> {
        val encoded = URLEncoder.encode(query, "UTF-8")
        val url = "$fallbackWikiEndpoint?action=opensearch&search=$encoded&limit=$limit&namespace=0&format=json"
        val req = Request.Builder()
            .url(url)
            .header("User-Agent", "AICompany-ResearchBot/1.0")
            .get()
            .build()
        client.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) throw IOException("Wikipedia HTTP ${resp.code}")
            val arr = json.parseToJsonElement(resp.body?.string().orEmpty()).jsonArray
            if (arr.size < 4) return emptyList()
            val titles = arr[1].jsonArray
            val snippets = arr[2].jsonArray
            val urls = arr[3].jsonArray
            val count = minOf(titles.size, urls.size, limit)
            return (0 until count).mapNotNull { i ->
                val resUrl = urls[i].jsonPrimitive.content.trim()
                if (!resUrl.startsWith("http")) null else SearchResultItem(
                    title = titles[i].jsonPrimitive.content.trim(),
                    url = resUrl,
                    snippet = snippets.getOrNull(i)?.jsonPrimitive?.content?.trim().orEmpty()
                )
            }
        }
    }

    private fun searchTavily(endpoint: String, apiKey: String, query: String, limit: Int): List<SearchResultItem> {
        val payload = JsonObject(
            mapOf(
                "api_key" to JsonPrimitive(apiKey),
                "query" to JsonPrimitive(query),
                "max_results" to JsonPrimitive(limit)
            )
        )
        val req = Request.Builder()
            .url(endpoint)
            .post(json.encodeToString(JsonObject.serializer(), payload).toRequestBody(jsonMediaType))
            .build()
        client.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) throw IOException("Tavily search failed (${resp.code})")
            val root = json.parseToJsonElement(resp.body?.string().orEmpty()).jsonObject
            return root["results"]?.jsonArray.orEmpty().mapNotNull { item ->
                val obj = item.jsonObject
                val url = obj["url"]?.jsonPrimitive?.content.orEmpty()
                if (url.isBlank()) null else SearchResultItem(
                    title = obj["title"]?.jsonPrimitive?.content.orEmpty(),
                    url = url,
                    snippet = obj["content"]?.jsonPrimitive?.content.orEmpty()
                )
            }
        }
    }

    private fun searchBrave(endpoint: String, apiKey: String, query: String, limit: Int): List<SearchResultItem> {
        val encodedQ = URLEncoder.encode(query, "UTF-8")
        val url = "$endpoint?q=$encodedQ&count=$limit"
        val req = Request.Builder()
            .url(url)
            .header("X-Subscription-Token", apiKey)
            .header("Accept", "application/json")
            .get()
            .build()
        client.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) throw IOException("Brave search failed (${resp.code})")
            val root = json.parseToJsonElement(resp.body?.string().orEmpty()).jsonObject
            val results = root["web"]?.jsonObject?.get("results")?.jsonArray.orEmpty()
            return results.mapNotNull { item ->
                val obj = item.jsonObject
                val resUrl = obj["url"]?.jsonPrimitive?.content.orEmpty()
                if (resUrl.isBlank()) null else SearchResultItem(
                    title = obj["title"]?.jsonPrimitive?.content.orEmpty(),
                    url = resUrl,
                    snippet = obj["description"]?.jsonPrimitive?.content.orEmpty()
                )
            }
        }
    }

    private fun searchSerper(endpoint: String, apiKey: String, query: String, limit: Int): List<SearchResultItem> {
        val payload = JsonObject(
            mapOf(
                "q" to JsonPrimitive(query),
                "num" to JsonPrimitive(limit)
            )
        )
        val req = Request.Builder()
            .url(endpoint)
            .header("X-API-KEY", apiKey)
            .post(json.encodeToString(JsonObject.serializer(), payload).toRequestBody(jsonMediaType))
            .build()
        client.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) throw IOException("Serper search failed (${resp.code})")
            val root = json.parseToJsonElement(resp.body?.string().orEmpty()).jsonObject
            return root["organic"]?.jsonArray.orEmpty().mapNotNull { item ->
                val obj = item.jsonObject
                val resUrl = obj["link"]?.jsonPrimitive?.content.orEmpty()
                if (resUrl.isBlank()) null else SearchResultItem(
                    title = obj["title"]?.jsonPrimitive?.content.orEmpty(),
                    url = resUrl,
                    snippet = obj["snippet"]?.jsonPrimitive?.content.orEmpty()
                )
            }
        }
    }
}

/**
 * Exact calculation helpers using exp4j + pure Kotlin statistical & unit conversion functions.
 */
object CalcTools {

    fun evalExpression(expression: String): Result<Double> = runCatching {
        val clean = expression.trim()
        require(clean.isNotEmpty()) { "Expression cannot be empty." }
        ExpressionBuilder(clean).build().evaluate()
    }

    fun computeStats(values: List<Double>): Map<String, Double> {
        require(values.isNotEmpty()) { "Values list cannot be empty." }
        val sorted = values.sorted()
        val count = values.size.toDouble()
        val sum = values.sum()
        val avg = sum / count
        val median = if (sorted.size % 2 == 1) {
            sorted[sorted.size / 2]
        } else {
            (sorted[sorted.size / 2 - 1] + sorted[sorted.size / 2]) / 2.0
        }
        val variance = values.sumOf { (it - avg).pow(2) } / count
        return linkedMapOf(
            "count" to count,
            "sum" to sum,
            "avg" to avg,
            "min" to sorted.first(),
            "max" to sorted.last(),
            "median" to median,
            "stdev" to sqrt(variance)
        )
    }

    fun groupSumCsv(csvText: String, groupColumn: String, valueColumn: String): Map<String, Double> {
        val lines = csvText.lines().map { it.trim() }.filter { it.isNotEmpty() }
        require(lines.size >= 2) { "CSV must contain a header row and at least one data row." }
        val headers = lines.first().split(',').map { it.trim() }
        val gIdx = headers.indexOfFirst { it.equals(groupColumn.trim(), ignoreCase = true) }
        val vIdx = headers.indexOfFirst { it.equals(valueColumn.trim(), ignoreCase = true) }
        require(gIdx >= 0 && vIdx >= 0) { "Column '$groupColumn' or '$valueColumn' not found in CSV headers $headers." }

        val sums = linkedMapOf<String, Double>()
        lines.drop(1).forEach { line ->
            val cols = line.split(',').map { it.trim() }
            if (cols.size > maxOf(gIdx, vIdx)) {
                val key = cols[gIdx]
                val num = cols[vIdx].toDoubleOrNull()
                    ?: throw IllegalArgumentException("Non-numeric value '${cols[vIdx]}' in column '$valueColumn'")
                sums[key] = (sums[key] ?: 0.0) + num
            }
        }
        return sums
    }

    fun convertUnit(value: Double, fromUnit: String, toUnit: String): Result<Double> = runCatching {
        val f = fromUnit.trim().lowercase()
        val t = toUnit.trim().lowercase()
        if (f == t) return@runCatching value

        val lengthToMeters = mapOf(
            "m" to 1.0, "km" to 1000.0, "cm" to 0.01, "mm" to 0.001,
            "mi" to 1609.344, "ft" to 0.3048, "in" to 0.0254
        )
        val weightToKg = mapOf(
            "kg" to 1.0, "g" to 0.001, "lb" to 0.45359237, "oz" to 0.0283495231
        )
        val timeToSeconds = mapOf(
            "s" to 1.0, "sec" to 1.0, "min" to 60.0, "h" to 3600.0, "hr" to 3600.0, "day" to 86400.0
        )

        when {
            f in lengthToMeters && t in lengthToMeters ->
                value * lengthToMeters.getValue(f) / lengthToMeters.getValue(t)
            f in weightToKg && t in weightToKg ->
                value * weightToKg.getValue(f) / weightToKg.getValue(t)
            f in timeToSeconds && t in timeToSeconds ->
                value * timeToSeconds.getValue(f) / timeToSeconds.getValue(t)
            else -> throw IllegalArgumentException("Unsupported conversion from '$fromUnit' to '$toUnit'.")
        }
    }
}
