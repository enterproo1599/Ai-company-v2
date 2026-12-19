package com.example.domain.learning

/**
 * Lightweight Arabic + English detector for Chairman corrections and explicit "remember" requests (Phase D5).
 */
object CorrectionDetector {
    private val CORRECTION_PHRASES = listOf(
        // Arabic
        "لا مش كده", "لا، مش كده", "مش كده", "قلتلك", "قلت لك", "مش اللي طلبته",
        "مش ده المطلوب", "غلط", "خطأ", "بدل كده", "لا اعمل", "عدّل", "عيد تاني",
        // English
        "i told you", "no, that's wrong", "no that's wrong", "that's wrong",
        "not what i asked", "you misunderstood", "instead,", "instead ", "do it differently",
        "stop doing", "please fix that", "wrong approach"
    )

    private val REMEMBER_PHRASES = listOf(
        "remember this", "remember that", "remember:", "always remember", "don't forget",
        "save to memory", "keep in mind", "from now on",
        "تذكر", "افتكر", "احفظ دي", "متنساش", "من دلوقتي", "دايما استخدم", "دائماً استخدم"
    )

    fun hasCorrection(text: String): Boolean {
        val low = text.lowercase().trim()
        if (low.isEmpty()) return false
        return CORRECTION_PHRASES.any { low.contains(it) }
    }

    fun hasRememberRequest(text: String): Boolean {
        val low = text.lowercase().trim()
        if (low.isEmpty()) return false
        return REMEMBER_PHRASES.any { low.contains(it) }
    }
}
