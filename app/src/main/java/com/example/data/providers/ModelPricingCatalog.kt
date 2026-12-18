package com.example.data.providers

import com.example.data.security.ProviderUrlValidator
import com.example.domain.models.ProviderCapabilities
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

data class ResolvedPricingDefaults(
    val inputPricePer1M: Double,
    val outputPricePer1M: Double,
    val pricingVerified: Boolean
)

/**
 * Provides safe, bounded USD/1M token sanitization and catalog fallbacks
 * so missing, NaN, unknown cloud models, or wildly mistyped prices never corrupt usage tracking or budget gates.
 * Section 3.4: Unknown cloud models always receive a non-zero editable default price (3.00 / 15.00 USD per 1M)
 * with pricingVerified = false ("Estimated").
 */
object ModelPricingCatalog {

    const val MAX_PRICE_PER_1M_USD = 500.0
    const val MAX_SINGLE_CALL_COST_USD = 1_000.0
    const val DEFAULT_FALLBACK_IN_PRICE_PER_1M = 3.00
    const val DEFAULT_FALLBACK_OUT_PRICE_PER_1M = 15.00
    const val KEY_DEFAULT_FALLBACK_IN_PRICE_1M = "pricing_fallback_in_per_1m"
    const val KEY_DEFAULT_FALLBACK_OUT_PRICE_1M = "pricing_fallback_out_per_1m"

    private val knownRatesPer1M: List<Pair<String, Pair<Double, Double>>> = listOf(
        "gpt-4o-mini" to (0.15 to 0.60),
        "gpt-4o" to (2.50 to 10.00),
        "gpt-4.1-mini" to (0.40 to 1.60),
        "gpt-4.1-nano" to (0.10 to 0.40),
        "gpt-4.1" to (2.00 to 8.00),
        "o3-mini" to (1.10 to 4.40),
        "claude-3-5-haiku" to (0.80 to 4.00),
        "claude-3-5-sonnet" to (3.00 to 15.00),
        "claude-3-7-sonnet" to (3.00 to 15.00),
        "gemini-2.5-flash-lite" to (0.10 to 0.40),
        "gemini-2.5-flash" to (0.15 to 0.60),
        "gemini-2.5-pro" to (1.25 to 10.00),
        "deepseek-chat" to (0.27 to 1.10),
        "deepseek-reasoner" to (0.55 to 2.19),
        "llama-3.3-70b-versatile" to (0.59 to 0.79)
    )

    fun sanitizePricePer1M(value: Double): Double {
        if (!value.isFinite() || value < 0.0) return 0.0
        return value.coerceAtMost(MAX_PRICE_PER_1M_USD)
    }

    fun sanitizeCostUsd(costUsd: Double): Double {
        if (!costUsd.isFinite() || costUsd < 0.0) return 0.0
        return costUsd.coerceAtMost(MAX_SINGLE_CALL_COST_USD)
    }

    fun estimateCostUsd(
        inTokens: Int,
        outTokens: Int,
        inPricePer1M: Double,
        outPricePer1M: Double
    ): Double {
        val safeInTokens = inTokens.coerceAtLeast(0).toDouble()
        val safeOutTokens = outTokens.coerceAtLeast(0).toDouble()
        val raw = (safeInTokens / 1_000_000.0) * sanitizePricePer1M(inPricePer1M) +
            (safeOutTokens / 1_000_000.0) * sanitizePricePer1M(outPricePer1M)
        return sanitizeCostUsd(raw)
    }

    fun isLocalHostUrl(baseUrl: String): Boolean {
        val host = baseUrl.trim().toHttpUrlOrNull()?.host ?: return false
        return ProviderUrlValidator.isLoopbackOrPrivateHost(host)
    }

    fun resolveDefaults(
        baseUrl: String,
        modelId: String,
        requestedInPrice: Double,
        requestedOutPrice: Double,
        requestedCaps: ProviderCapabilities,
        fallbackInPricePer1M: Double = DEFAULT_FALLBACK_IN_PRICE_PER_1M,
        fallbackOutPricePer1M: Double = DEFAULT_FALLBACK_OUT_PRICE_PER_1M
    ): ResolvedPricingDefaults {
        val safeIn = sanitizePricePer1M(requestedInPrice)
        val safeOut = sanitizePricePer1M(requestedOutPrice)

        // User explicitly entered prices
        if (safeIn > 0.0 || safeOut > 0.0) {
            return ResolvedPricingDefaults(
                inputPricePer1M = safeIn,
                outputPricePer1M = safeOut,
                pricingVerified = true
            )
        }

        // User explicitly marked model as verified free/local
        if (requestedCaps.pricingVerified) {
            return ResolvedPricingDefaults(0.0, 0.0, pricingVerified = true)
        }

        // Local/LAN hosts (Ollama, LM Studio, Self-hosted NIM) are zero-cost on-prem
        if (isLocalHostUrl(baseUrl)) {
            return ResolvedPricingDefaults(0.0, 0.0, pricingVerified = true)
        }

        // Check conservative reference rates when unpriced cloud model matches catalog
        val normalized = modelId.trim().lowercase()
        val matched = knownRatesPer1M.firstOrNull { (pattern, _) -> normalized.contains(pattern) }?.second
        if (matched != null) {
            return ResolvedPricingDefaults(
                inputPricePer1M = matched.first,
                outputPricePer1M = matched.second,
                pricingVerified = false // Catalog reference estimate until user confirms/edits
            )
        }

        // Any remaining unknown cloud model MUST NOT cost zero: assign editable non-zero defaults
        val safeFallbackIn = sanitizePricePer1M(fallbackInPricePer1M).takeIf { it > 0.0 } ?: DEFAULT_FALLBACK_IN_PRICE_PER_1M
        val safeFallbackOut = sanitizePricePer1M(fallbackOutPricePer1M).takeIf { it > 0.0 } ?: DEFAULT_FALLBACK_OUT_PRICE_PER_1M
        return ResolvedPricingDefaults(
            inputPricePer1M = safeFallbackIn,
            outputPricePer1M = safeFallbackOut,
            pricingVerified = false
        )
    }
}
