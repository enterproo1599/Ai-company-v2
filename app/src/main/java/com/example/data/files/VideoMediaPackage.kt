package com.example.data.files

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.ByteArrayOutputStream
import java.nio.charset.StandardCharsets

data class VideoGenerationRequest(
    val prompt: String,
    val durationSeconds: Int = 15,
    val aspectRatio: String = "16:9",
    val style: String = "cinematic"
)

enum class VideoJobState {
    PENDING,
    PROCESSING,
    COMPLETED,
    FAILED
}

data class VideoJobStatus(
    val jobId: String,
    val state: VideoJobState,
    val progressPercent: Int = 0,
    val downloadUrl: String? = null,
    val errorMessage: String? = null
)

interface VideoProvider {
    val id: String
    val name: String
    suspend fun isConfigured(): Boolean
    suspend fun submit(request: VideoGenerationRequest): Result<String>
    suspend fun poll(jobId: String): Result<VideoJobStatus>
    suspend fun download(jobId: String): Result<ByteArray>
}

@Serializable
data class StoryboardScene(
    val sceneNumber: Int,
    val durationSec: Int,
    val visualDescription: String,
    val narration: String,
    val sfxCue: String = "Ambient sound",
    val onScreenGraphics: String = ""
)

@Serializable
data class StoryboardManifest(
    val title: String,
    val packageType: String = "STORYBOARD_PRE_PRODUCTION_PACKAGE",
    val notice: String = "Honest Pre-Production Asset Bundle — Not a rendered MP4 video",
    val totalScenes: Int,
    val totalDurationSec: Int,
    val scenes: List<StoryboardScene>
)

class StoryboardPackageGenerator(
    private val zipBundleGenerator: ZipBundleGenerator = ZipBundleGenerator()
) {
    private val json = Json { prettyPrint = true }

    fun generatePackage(
        title: String,
        scenes: List<StoryboardScene>
    ): ByteArray {
        val totalSec = scenes.sumOf { it.durationSec }
        val manifest = StoryboardManifest(
            title = title,
            totalScenes = scenes.size,
            totalDurationSec = totalSec,
            scenes = scenes
        )

        val entries = mutableMapOf<String, ByteArray>()

        // 1. README.txt
        val readme = """============================================================
AI COMPANY — STORYBOARD PRE-PRODUCTION PACKAGE
============================================================
Package Type: [Storyboard Package — Pre-Production Assets]
Project Title: $title
Total Scenes: ${scenes.size}
Target Runtime: $totalSec seconds

NOTE: This is a verified pre-production creative package
containing storyboard frames, voiceover script, and scene
manifest. It is NOT an encoded video file.

Files Included:
- storyboard_manifest.json : Structured scene timing & prompts
- script_narration.txt      : Complete narrator voiceover script
- scenes_manifest.csv       : Production spreadsheet
- scenes/scene_XX.png       : Visual storyboard cards
============================================================""".trimIndent()
        entries["README.txt"] = readme.toByteArray(StandardCharsets.UTF_8)

        // 2. storyboard_manifest.json
        val jsonStr = json.encodeToString(manifest)
        entries["storyboard_manifest.json"] = jsonStr.toByteArray(StandardCharsets.UTF_8)

        // 3. script_narration.txt
        val script = buildString {
            appendLine("=== VOICEOVER & NARRATION SCRIPT ===")
            appendLine("Title: $title")
            appendLine("Target Duration: $totalSec seconds")
            appendLine()
            scenes.forEach { sc ->
                appendLine("SCENE ${sc.sceneNumber} (${sc.durationSec}s)")
                appendLine("Visual: ${sc.visualDescription}")
                appendLine("Voiceover: \"${sc.narration}\"")
                appendLine("SFX: ${sc.sfxCue}")
                if (sc.onScreenGraphics.isNotBlank()) {
                    appendLine("Graphics/Text Overlay: ${sc.onScreenGraphics}")
                }
                appendLine("------------------------------------------------------------")
            }
        }
        entries["script_narration.txt"] = script.toByteArray(StandardCharsets.UTF_8)

        // 4. scenes_manifest.csv
        val csv = buildString {
            appendLine("Scene,Duration_Sec,Visual_Description,Narration,SFX,On_Screen_Graphics")
            scenes.forEach { sc ->
                val v = escapeCsv(sc.visualDescription)
                val n = escapeCsv(sc.narration)
                val s = escapeCsv(sc.sfxCue)
                val g = escapeCsv(sc.onScreenGraphics)
                appendLine("${sc.sceneNumber},${sc.durationSec},$v,$n,$s,$g")
            }
        }
        entries["scenes_manifest.csv"] = csv.toByteArray(StandardCharsets.UTF_8)

        // 5. Render Scene Cards as PNG bitmaps
        scenes.forEach { sc ->
            val frameBytes = renderSceneCard(title, sc)
            val fileName = "scenes/scene_%02d.png".format(sc.sceneNumber)
            entries[fileName] = frameBytes
        }

        return zipBundleGenerator.generate(entries)
    }

    private fun renderSceneCard(projectTitle: String, scene: StoryboardScene): ByteArray {
        val width = 960
        val height = 540 // 16:9 ratio
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)

        // Background
        canvas.drawColor(Color.rgb(15, 23, 42)) // Slate 900

        // Top Header Bar
        val headerPaint = Paint().apply {
            color = Color.rgb(30, 41, 59) // Slate 800
            style = Paint.Style.FILL
        }
        canvas.drawRect(0f, 0f, width.toFloat(), 55f, headerPaint)

        val headerTextPaint = Paint().apply {
            color = Color.rgb(226, 232, 240)
            textSize = 18f
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
            isAntiAlias = true
        }
        canvas.drawText("${projectTitle.take(35)} • Scene ${scene.sceneNumber} (${scene.durationSec}s)", 30f, 36f, headerTextPaint)

        // Storyboard Frame Window (Mock Viewport)
        val frameRect = RectF(30f, 75f, 620f, 400f)
        val framePaint = Paint().apply {
            color = Color.rgb(2, 6, 23) // Pitch black viewport
            style = Paint.Style.FILL
        }
        canvas.drawRoundRect(frameRect, 10f, 10f, framePaint)

        val frameBorderPaint = Paint().apply {
            color = Color.rgb(51, 65, 85)
            style = Paint.Style.STROKE
            strokeWidth = 2f
        }
        canvas.drawRoundRect(frameRect, 10f, 10f, frameBorderPaint)

        // Viewport visual description sketch placeholder
        val visualPaint = Paint().apply {
            color = Color.rgb(148, 163, 184)
            textSize = 16f
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.NORMAL)
            isAntiAlias = true
        }
        drawWrappedText(canvas, "[Visual Action Frame]\n" + scene.visualDescription, 50f, 120f, 540, visualPaint)

        // Right side info panel
        val rightLeft = 650f
        val infoTitlePaint = Paint().apply {
            color = Color.rgb(13, 148, 136) // Teal
            textSize = 15f
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
            isAntiAlias = true
        }
        val infoBodyPaint = Paint().apply {
            color = Color.rgb(241, 245, 249)
            textSize = 13f
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.NORMAL)
            isAntiAlias = true
        }

        canvas.drawText("VOICEOVER / NARRATION", rightLeft, 100f, infoTitlePaint)
        drawWrappedText(canvas, "\"${scene.narration}\"", rightLeft, 125f, 280, infoBodyPaint)

        canvas.drawText("AUDIO CUES & SFX", rightLeft, 260f, infoTitlePaint)
        drawWrappedText(canvas, scene.sfxCue, rightLeft, 285f, 280, infoBodyPaint)

        if (scene.onScreenGraphics.isNotBlank()) {
            canvas.drawText("ON-SCREEN TEXT", rightLeft, 340f, infoTitlePaint)
            drawWrappedText(canvas, scene.onScreenGraphics, rightLeft, 365f, 280, infoBodyPaint)
        }

        // Bottom Banner
        val bannerPaint = Paint().apply {
            color = Color.rgb(30, 41, 59)
            style = Paint.Style.FILL
        }
        canvas.drawRect(0f, height - 50f, width.toFloat(), height.toFloat(), bannerPaint)

        val bannerTextPaint = Paint().apply {
            color = Color.rgb(148, 163, 184)
            textSize = 12f
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.ITALIC)
            isAntiAlias = true
        }
        canvas.drawText("AI Company Storyboard Generator • Certified Pre-Production Artifact", 30f, height - 20f, bannerTextPaint)

        val out = ByteArrayOutputStream()
        bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)
        bitmap.recycle()
        return out.toByteArray()
    }

    private fun drawWrappedText(canvas: Canvas, text: String, x: Float, y: Float, maxWidth: Int, paint: Paint) {
        var curY = y
        val lines = text.lines()
        for (line in lines) {
            val words = line.split(" ")
            var curLine = ""
            for (word in words) {
                val testLine = if (curLine.isEmpty()) word else "$curLine $word"
                if (paint.measureText(testLine) > maxWidth && curLine.isNotEmpty()) {
                    canvas.drawText(curLine, x, curY, paint)
                    curY += paint.textSize * 1.35f
                    curLine = word
                } else {
                    curLine = testLine
                }
            }
            if (curLine.isNotEmpty()) {
                canvas.drawText(curLine, x, curY, paint)
                curY += paint.textSize * 1.35f
            }
        }
    }

    private fun escapeCsv(cell: String): String {
        return if (cell.contains(",") || cell.contains("\"") || cell.contains("\n")) {
            "\"" + cell.replace("\"", "\"\"") + "\""
        } else {
            cell
        }
    }
}
