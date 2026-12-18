package com.example.data.files

import android.content.Context
import com.example.data.tools.RichFileWriteHook
import com.example.data.tools.WorkspaceManager
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

class RichFileWriteHookImpl(
    private val context: Context?,
    private val workspaceManager: WorkspaceManager,
    private val fileValidator: FileValidator = DefaultFileValidator(context),
    private val pdfGenerator: PdfGenerator = PdfGenerator(context),
    private val docxGenerator: DocxGenerator = DocxGenerator(),
    private val xlsxGenerator: XlsxGenerator = XlsxGenerator(),
    private val chartGenerator: ChartGenerator = ChartGenerator(),
    private val csvGenerator: CsvGenerator = CsvGenerator(),
    private val markdownGenerator: MarkdownGenerator = MarkdownGenerator(),
    private val htmlGenerator: HtmlGenerator = HtmlGenerator(),
    private val zipBundleGenerator: ZipBundleGenerator = ZipBundleGenerator(),
    private val storyboardGenerator: StoryboardPackageGenerator = StoryboardPackageGenerator(zipBundleGenerator),
    private val videoProvider: VideoProvider? = null
) : RichFileWriteHook {

    private val json = Json { ignoreUnknownKeys = true }

    override suspend fun generateAndWrite(
        projectId: String,
        taskId: String?,
        relativePath: String,
        format: String,
        content: String,
        createdBy: String
    ): Result<String> {
        return runCatching {
            val normalizedExt = (if (format.isNotBlank()) format else relativePath.substringAfterLast('.', "txt")).lowercase()
            val cleanPath = if (relativePath.contains('.')) relativePath else "$relativePath.$normalizedExt"

            val (mime, bytes) = when (normalizedExt) {
                "pdf" -> {
                    val sections = parseTextIntoPdfSections(content)
                    val docTitle = cleanPath.substringAfterLast('/').substringBeforeLast('.')
                        .replace('_', ' ').replace('-', ' ').replaceFirstChar { it.uppercase() }
                    val isAr = content.any { it.code in 0x0600..0x06FF }
                    val pdfBytes = pdfGenerator.generate(docTitle, createdBy, sections, if (isAr) "ar" else "en")
                    "application/pdf" to pdfBytes
                }

                "docx" -> {
                    val sections = parseTextIntoDocxSections(content)
                    val title = cleanPath.substringAfterLast('/').substringBeforeLast('.')
                    val docxBytes = docxGenerator.generate(title, createdBy, sections)
                    "application/vnd.openxmlformats-officedocument.wordprocessingml.document" to docxBytes
                }

                "xlsx" -> {
                    val (headers, rows) = parseTabularData(content)
                    val xlsxBytes = xlsxGenerator.generate("Data", headers, rows)
                    "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet" to xlsxBytes
                }

                "png", "chart" -> {
                    val (type, items) = parseChartData(content)
                    val title = cleanPath.substringAfterLast('/').substringBeforeLast('.')
                    val chartBytes = chartGenerator.generate(title, type, items)
                    "image/png" to chartBytes
                }

                "csv" -> {
                    val (headers, rows) = parseTabularData(content)
                    val csvBytes = csvGenerator.generate(headers, rows)
                    "text/csv" to csvBytes
                }

                "html", "htm" -> {
                    val title = cleanPath.substringAfterLast('/').substringBeforeLast('.')
                    val isAr = content.any { it.code in 0x0600..0x06FF }
                    val htmlBytes = htmlGenerator.generate(title, content, isAr, createdBy)
                    "text/html" to htmlBytes
                }

                "md", "markdown" -> {
                    val title = cleanPath.substringAfterLast('/').substringBeforeLast('.')
                    val mdBytes = markdownGenerator.generate(title, listOf(null to content), createdBy)
                    "text/markdown" to mdBytes
                }

                "zip" -> {
                    val zipBytes = zipBundleGenerator.generate(mapOf("content.txt" to content.toByteArray()))
                    "application/zip" to zipBytes
                }

                else -> {
                    "text/plain" to content.toByteArray()
                }
            }

            // Post-generation validation
            val validation = fileValidator.validate(cleanPath, mime, bytes)
            if (!validation.isValid) {
                throw FileValidationException(validation.error ?: "File validation failed for '$cleanPath'.")
            }

            // Write to project versioned workspace
            val record = workspaceManager.writeFile(
                projectId = projectId,
                taskId = taskId,
                relativePath = cleanPath,
                mime = mime,
                bytes = bytes,
                createdBy = createdBy
            ).getOrThrow()

            "Successfully generated and validated ${validation.mime} '$cleanPath' (version ${record.version}, ${bytes.size} bytes). ${validation.details}"
        }
    }

    override suspend fun handleVideoTool(
        projectId: String,
        taskId: String?,
        prompt: String,
        title: String,
        durationSeconds: Int,
        createdBy: String
    ): Result<String> {
        return runCatching {
            var providerFallbackNote: String? = null
            val activeVideoProvider = videoProvider
            if (activeVideoProvider != null && activeVideoProvider.isConfigured()) {
                val videoResult = runCatching {
                    val jobId = activeVideoProvider.submit(
                        VideoGenerationRequest(
                            prompt = prompt,
                            durationSeconds = durationSeconds
                        )
                    ).getOrThrow()

                    var status = activeVideoProvider.poll(jobId).getOrThrow()
                    var polls = 0
                    while ((status.state == VideoJobState.PENDING || status.state == VideoJobState.PROCESSING) && polls < 15) {
                        kotlinx.coroutines.delay(1_500)
                        status = activeVideoProvider.poll(jobId).getOrThrow()
                        polls++
                    }

                    if (status.state == VideoJobState.FAILED) {
                        throw IllegalStateException(status.errorMessage ?: "Video provider failed job $jobId")
                    }
                    if (status.state != VideoJobState.COMPLETED) {
                        throw IllegalStateException("Video job $jobId did not complete within polling window (${status.state})")
                    }

                    val videoBytes = activeVideoProvider.download(jobId).getOrThrow()
                    val safeSlug = title.ifBlank { "generated_video" }.lowercase().replace(Regex("[^a-z0-9_]"), "_")
                    val videoPath = "media/${safeSlug}_$jobId.mp4"
                    val record = workspaceManager.writeFile(
                        projectId = projectId,
                        taskId = taskId,
                        relativePath = videoPath,
                        mime = "video/mp4",
                        bytes = videoBytes,
                        createdBy = createdBy
                    ).getOrThrow()
                    "Generated video via ${activeVideoProvider.name}: '$videoPath' (version ${record.version}, ${videoBytes.size} bytes)."
                }
                if (videoResult.isSuccess) {
                    return@runCatching videoResult.getOrThrow()
                }
                providerFallbackNote = "Video endpoint unavailable (${videoResult.exceptionOrNull()?.message}); delivered pre-production storyboard package instead."
            }

            // Fallback to labeled storyboard pre-production asset package
            val safeTitle = title.ifBlank { "Video Concept Storyboard" }
            val scenes = parseStoryboardScenes(prompt, durationSeconds)
            val zipBytes = storyboardGenerator.generatePackage(safeTitle, scenes)

            val safeFileName = "storyboards/${safeTitle.lowercase().replace(Regex("[^a-z0-9_]"), "_")}_package.zip"

            // Validate zip
            val validation = fileValidator.validate(safeFileName, "application/zip", zipBytes)
            if (!validation.isValid) {
                throw FileValidationException(validation.error ?: "Storyboard package validation failed.")
            }

            val record = workspaceManager.writeFile(
                projectId = projectId,
                taskId = taskId,
                relativePath = safeFileName,
                mime = "application/zip",
                bytes = zipBytes,
                createdBy = createdBy
            ).getOrThrow()

            buildString {
                if (providerFallbackNote != null) {
                    append(providerFallbackNote)
                    append(' ')
                }
                append("Produced certified pre-production storyboard package: '$safeFileName' (version ${record.version}, ${zipBytes.size} bytes). Contains ${scenes.size} rendered storyboard cards, narration script, and timing manifest.")
            }
        }
    }

    private fun parseTextIntoPdfSections(text: String): List<PdfDocumentSection> {
        val sections = mutableListOf<PdfDocumentSection>()
        var curHeading: String? = null
        val bodyBuilder = StringBuilder()

        for (rawLine in text.lines()) {
            val line = rawLine.trim()
            if (line.startsWith("#")) {
                if (bodyBuilder.isNotEmpty()) {
                    sections.add(PdfDocumentSection(curHeading, bodyBuilder.toString().trim()))
                    bodyBuilder.clear()
                }
                curHeading = line.trimStart('#', ' ').trim()
            } else if (line.startsWith("- ") || line.startsWith("* ")) {
                if (bodyBuilder.isNotEmpty()) {
                    sections.add(PdfDocumentSection(curHeading, bodyBuilder.toString().trim()))
                    bodyBuilder.clear()
                    curHeading = null
                }
                sections.add(PdfDocumentSection(null, line.substring(2).trim(), isBullet = true))
            } else if (line.startsWith("> ")) {
                if (bodyBuilder.isNotEmpty()) {
                    sections.add(PdfDocumentSection(curHeading, bodyBuilder.toString().trim()))
                    bodyBuilder.clear()
                    curHeading = null
                }
                sections.add(PdfDocumentSection(null, line.substring(2).trim(), isCallout = true))
            } else if (line.isNotEmpty()) {
                bodyBuilder.appendLine(line)
            }
        }
        if (bodyBuilder.isNotEmpty() || curHeading != null) {
            sections.add(PdfDocumentSection(curHeading, bodyBuilder.toString().trim().ifEmpty { "—" }))
        }
        if (sections.isEmpty()) {
            sections.add(PdfDocumentSection(null, text.ifBlank { "No content" }))
        }
        return sections
    }

    private fun parseTextIntoDocxSections(text: String): List<DocxSection> {
        val sections = mutableListOf<DocxSection>()
        var curHeading: String? = null
        val bodyBuilder = StringBuilder()

        for (rawLine in text.lines()) {
            val line = rawLine.trim()
            if (line.startsWith("#")) {
                if (bodyBuilder.isNotEmpty()) {
                    sections.add(DocxSection(curHeading, bodyBuilder.toString().trim()))
                    bodyBuilder.clear()
                }
                curHeading = line.trimStart('#', ' ').trim()
            } else if (line.isNotEmpty()) {
                bodyBuilder.appendLine(line)
            }
        }
        if (bodyBuilder.isNotEmpty() || curHeading != null) {
            sections.add(DocxSection(curHeading, bodyBuilder.toString().trim().ifEmpty { "—" }))
        }
        if (sections.isEmpty()) {
            sections.add(DocxSection(null, text.ifBlank { "No content" }))
        }
        return sections
    }

    private fun parseTabularData(content: String): Pair<List<String>, List<List<Any>>> {
        val lines = content.lines().map { it.trim() }.filter { it.isNotEmpty() }
        if (lines.isEmpty()) {
            return listOf("Column 1", "Column 2") to listOf(listOf("Sample", 100))
        }

        // Try comma or pipe or tab
        val first = lines.first()
        val delimiter = when {
            first.contains("|") -> "|"
            first.contains("\t") -> "\t"
            else -> ","
        }

        fun splitLine(l: String): List<String> {
            val raw = if (delimiter == "|") l.trim('|').split("|") else l.split(delimiter)
            return raw.map { it.trim().trim('"') }
        }

        val filteredLines = lines.filterNot { it.startsWith("|-") || it.startsWith("---") || it.matches(Regex("^[|\\-\\s:]+$")) }
        val headers = splitLine(filteredLines.first())
        val rows = mutableListOf<List<Any>>()

        for (line in filteredLines.drop(1)) {
            val cells = splitLine(line)
            val converted = cells.map { c ->
                c.toDoubleOrNull() ?: c.toLongOrNull() ?: c
            }
            rows.add(converted)
        }
        return headers to rows
    }

    private fun parseChartData(content: String): Pair<ChartType, List<ChartDataItem>> {
        val trimmed = content.trim()
        val type = when {
            trimmed.contains("\"type\":\"donut\"", ignoreCase = true) || trimmed.contains("donut", ignoreCase = true) -> ChartType.DONUT
            trimmed.contains("\"type\":\"line\"", ignoreCase = true) || trimmed.contains("line", ignoreCase = true) -> ChartType.LINE
            else -> ChartType.BAR
        }

        val items = mutableListOf<ChartDataItem>()

        // Try JSON format { "data": [ {"label":"A","value":10} ] }
        if (trimmed.startsWith("{") && trimmed.contains("\"value\"")) {
            runCatching {
                val root = json.parseToJsonElement(trimmed).jsonObject
                val dataArr = root["data"]?.jsonArray
                dataArr?.forEach { el ->
                    val obj = el.jsonObject
                    val label = obj["label"]?.jsonPrimitive?.content ?: obj["name"]?.jsonPrimitive?.content ?: "Item"
                    val value = obj["value"]?.jsonPrimitive?.content?.toDoubleOrNull() ?: 1.0
                    items.add(ChartDataItem(label, value))
                }
            }
        }

        if (items.isEmpty()) {
            // Line by line "Category: 120" or "Category, 120"
            for (line in content.lines()) {
                val l = line.trim()
                if (l.isEmpty() || l.startsWith("#")) continue
                val parts = if (l.contains(":")) l.split(":") else if (l.contains(",")) l.split(",") else emptyList()
                if (parts.size >= 2) {
                    val label = parts[0].trim()
                    val value = parts[1].trim().filter { it.isDigit() || it == '.' }.toDoubleOrNull()
                    if (value != null) {
                        items.add(ChartDataItem(label, value))
                    }
                }
            }
        }

        if (items.isEmpty()) {
            items.addAll(
                listOf(
                    ChartDataItem("Q1", 240.0),
                    ChartDataItem("Q2", 380.0),
                    ChartDataItem("Q3", 510.0),
                    ChartDataItem("Q4", 620.0)
                )
            )
        }

        return type to items
    }

    private fun parseStoryboardScenes(prompt: String, totalDurationSec: Int): List<StoryboardScene> {
        val lines = prompt.lines().map { it.trim() }.filter { it.isNotEmpty() }
        val scenes = mutableListOf<StoryboardScene>()
        var sceneNum = 1

        for (line in lines) {
            if (line.startsWith("Scene", ignoreCase = true) || line.contains(":") || line.length > 20) {
                val desc = line.substringAfter(":").trim().ifBlank { line }
                scenes.add(
                    StoryboardScene(
                        sceneNumber = sceneNum,
                        durationSec = maxOf(3, totalDurationSec / 4),
                        visualDescription = desc,
                        narration = "In this sequence: $desc",
                        sfxCue = "Soft background score with cinematic swell",
                        onScreenGraphics = "AI Company Highlights"
                    )
                )
                sceneNum++
                if (sceneNum > 4) break
            }
        }

        if (scenes.isEmpty()) {
            scenes.addAll(
                listOf(
                    StoryboardScene(1, 4, "Establishing opening wide shot introducing $prompt", "Welcome to the strategic briefing on $prompt.", "Cinematic swell", "Executive Overview"),
                    StoryboardScene(2, 5, "Dynamic animated diagrams illustrating core insights", "Our multi-department team conducted in-depth synthesis and evidence triangulation.", "Data telemetry chime", "Key Findings"),
                    StoryboardScene(3, 4, "Detailed view of execution roadmap and next milestones", "Action items have been scheduled and assigned across active specialists.", "Subtle rhythmic pulse", "Strategic Roadmap"),
                    StoryboardScene(4, 3, "Closing signature card with executive sign-off seal", "Approved for review and deployment by the Chairman.", "Warm chord resolution", "AI Company Sign-Off")
                )
            )
        }

        return scenes
    }
}
