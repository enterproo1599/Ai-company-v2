package com.example.domain.usecases

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/**
 * Validated natural-language automation proposal returned to the user for confirmation
 * before registering in AutomationScheduler.
 */
@Serializable
data class NlScheduleProposal(
    val title: String,
    val prompt: String,
    val cronExpression: String,
    val scheduleKind: String, // PERIODIC_HOURS, DAILY, ONE_SHOT
    val intervalHours: Int,
    val deliveryTarget: String, // IN_APP, NOTIFICATION, TELEGRAM
    val humanSummary: String
)

fun interface NlScheduleTriageLlm {
    suspend fun completeJson(systemPrompt: String, userPrompt: String): String?
}

/**
 * Parses natural-language schedule requests (e.g., "every weekday at 9 send me a news digest")
 * via the utility/triage LLM returning strictly validated cron JSON, with a deterministic
 * offline fallback for common patterns when no LLM is reachable.
 */
class NlScheduleParser(
    private val triageLlm: NlScheduleTriageLlm? = null
) {
    private val json = Json { ignoreUnknownKeys = true; isLenient = true }

    companion object {
        val VALID_DELIVERY_TARGETS = setOf("IN_APP", "NOTIFICATION", "TELEGRAM")
        val VALID_SCHEDULE_KINDS = setOf("PERIODIC_HOURS", "DAILY", "ONE_SHOT")
        private val CRON_5_FIELDS = Regex("""^(\S+)\s+(\S+)\s+(\S+)\s+(\S+)\s+(\S+)$""")

        private const val SYSTEM_PROMPT = """Convert the user's scheduling request into JSON ONLY:
{"title":"short title","prompt":"task prompt","cron":"0 9 * * 1-5","scheduleKind":"DAILY","intervalHours":24,"deliveryTarget":"NOTIFICATION","humanSummary":"Every weekday at 09:00"}
Allowed scheduleKind: PERIODIC_HOURS, DAILY, ONE_SHOT.
Allowed deliveryTarget: IN_APP, NOTIFICATION, TELEGRAM.
intervalHours must be an integer 1..720.
cron must be a valid 5-field cron expression."""

        fun isValidCron(expr: String): Boolean {
            val trimmed = expr.trim()
            val match = CRON_5_FIELDS.matchEntire(trimmed) ?: return false
            val fields = match.groupValues.drop(1)
            val ranges = listOf(0..59, 0..23, 1..31, 1..12, 0..7)
            return fields.zip(ranges).all { (token, range) -> isValidCronField(token, range) }
        }

        private fun isValidCronField(token: String, range: IntRange): Boolean {
            if (token == "*") return true
            return token.split(',').all { part ->
                when {
                    part.startsWith("*/") -> {
                        val step = part.removePrefix("*/").toIntOrNull()
                        step != null && step in 1..(range.last + 1)
                    }
                    part.contains('-') -> {
                        val bounds = part.split('-', limit = 2)
                        val start = bounds[0].toIntOrNull()
                        val end = bounds.getOrNull(1)?.toIntOrNull()
                        start != null && end != null && start in range && end in range && start <= end
                    }
                    else -> part.toIntOrNull() in range
                }
            }
        }
    }

    suspend fun parse(naturalText: String, defaultDeliveryTarget: String = "NOTIFICATION"): Result<NlScheduleProposal> {
        val clean = naturalText.trim()
        if (clean.isBlank()) {
            return Result.failure(IllegalArgumentException("Enter a schedule description first."))
        }
        val llmRaw = runCatching { triageLlm?.completeJson(SYSTEM_PROMPT, clean) }.getOrNull()
        if (!llmRaw.isNullOrBlank()) {
            val validated = validateAndBuild(llmRaw, clean, defaultDeliveryTarget)
            if (validated.isSuccess) return validated
        }
        return Result.success(parseDeterministicFallback(clean, defaultDeliveryTarget))
    }

    fun validateAndBuild(
        rawJson: String,
        originalText: String,
        defaultDeliveryTarget: String = "NOTIFICATION"
    ): Result<NlScheduleProposal> = runCatching {
        val stripped = rawJson.trim()
            .removePrefix("```json")
            .removePrefix("```")
            .removeSuffix("```")
            .trim()
        val obj = json.parseToJsonElement(stripped).jsonObject
        val cron = obj["cron"]?.jsonPrimitive?.content?.trim().orEmpty()
        require(isValidCron(cron)) { "Invalid cron expression: '$cron'" }
        val kindRaw = obj["scheduleKind"]?.jsonPrimitive?.content?.trim()?.uppercase().orEmpty()
        val kind = if (kindRaw in VALID_SCHEDULE_KINDS) kindRaw else "DAILY"
        val deliveryRaw = obj["deliveryTarget"]?.jsonPrimitive?.content?.trim()?.uppercase().orEmpty()
        val delivery = when {
            deliveryRaw in VALID_DELIVERY_TARGETS -> deliveryRaw
            defaultDeliveryTarget.uppercase() in VALID_DELIVERY_TARGETS -> defaultDeliveryTarget.uppercase()
            else -> "NOTIFICATION"
        }
        val hours = (obj["intervalHours"]?.jsonPrimitive?.intOrNull ?: 24).coerceIn(1, 720)
        val title = obj["title"]?.jsonPrimitive?.content?.trim().orEmpty()
            .ifBlank { originalText.take(48) }
        val prompt = obj["prompt"]?.jsonPrimitive?.content?.trim().orEmpty()
            .ifBlank { originalText }
        val summary = obj["humanSummary"]?.jsonPrimitive?.content?.trim().orEmpty()
            .ifBlank { "$kind • cron '$cron' -> $delivery" }
        NlScheduleProposal(
            title = title.take(80),
            prompt = prompt,
            cronExpression = cron,
            scheduleKind = kind,
            intervalHours = hours,
            deliveryTarget = delivery,
            humanSummary = summary
        )
    }

    private fun parseDeterministicFallback(raw: String, defaultDeliveryTarget: String): NlScheduleProposal {
        val lower = raw.lowercase()
        val delivery = when {
            "telegram" in lower || "تيليجرام" in lower || "تليجرام" in lower -> "TELEGRAM"
            "in-app" in lower || "in app" in lower || "داخل التطبيق" in lower -> "IN_APP"
            defaultDeliveryTarget.uppercase() in VALID_DELIVERY_TARGETS -> defaultDeliveryTarget.uppercase()
            else -> "NOTIFICATION"
        }
        val hourMatch = Regex("""(?:at|الساعة)\s*(\d{1,2})(?::(\d{2}))?\s*(am|pm)?""").find(lower)
        val parsedHour = hourMatch?.let { m ->
            var h = m.groupValues[1].toIntOrNull() ?: 9
            val meridiem = m.groupValues[3]
            if (meridiem == "pm" && h < 12) h += 12
            if (meridiem == "am" && h == 12) h = 0
            h.coerceIn(0, 23)
        } ?: 9
        val parsedMin = hourMatch?.groupValues?.getOrNull(2)?.toIntOrNull()?.coerceIn(0, 59) ?: 0

        val everyHours = Regex("""every\s+(\d+)\s*h""").find(lower)?.groupValues?.getOrNull(1)?.toIntOrNull()
        val (cron, kind, hours, summary) = when {
            everyHours != null -> {
                val safeH = everyHours.coerceIn(1, 720)
                listOf("0 */${safeH.coerceAtMost(23)} * * *", "PERIODIC_HOURS", safeH, "Every ${safeH}h -> $delivery")
            }
            "weekday" in lower || "workday" in lower || "أيام العمل" in lower -> {
                listOf("$parsedMin $parsedHour * * 1-5", "DAILY", 24, "Weekdays at %02d:%02d -> %s".format(parsedHour, parsedMin, delivery))
            }
            "weekly" in lower || "أسبوع" in lower -> {
                listOf("$parsedMin $parsedHour * * 1", "PERIODIC_HOURS", 168, "Weekly at %02d:%02d -> %s".format(parsedHour, parsedMin, delivery))
            }
            "once" in lower || "tomorrow" in lower || "مرة واحدة" in lower -> {
                listOf("$parsedMin $parsedHour * * *", "ONE_SHOT", 24, "Once at %02d:%02d -> %s".format(parsedHour, parsedMin, delivery))
            }
            else -> {
                listOf("$parsedMin $parsedHour * * *", "DAILY", 24, "Daily at %02d:%02d -> %s".format(parsedHour, parsedMin, delivery))
            }
        }
        return NlScheduleProposal(
            title = raw.take(48).trim(),
            prompt = raw,
            cronExpression = cron as String,
            scheduleKind = kind as String,
            intervalHours = hours as Int,
            deliveryTarget = delivery,
            humanSummary = summary as String
        )
    }
}
