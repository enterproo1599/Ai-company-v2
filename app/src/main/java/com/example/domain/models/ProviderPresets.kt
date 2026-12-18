package com.example.domain.models

data class ProviderPreset(
    val id: String,
    val displayName: String,
    val displayNameAr: String,
    val type: ProviderType,
    val defaultBaseUrl: String,
    val requiresApiKey: Boolean = true,
    val defaultModelId: String = "",
    val adapterReady: Boolean = false,
    val requiresNvapiPrefix: Boolean = false
)

object ProviderPresets {
    val all: List<ProviderPreset> = listOf(
        ProviderPreset(
            id = "openrouter",
            displayName = "OpenRouter",
            displayNameAr = "أوبن راوتر (OpenRouter)",
            type = ProviderType.OPENAI_COMPAT,
            defaultBaseUrl = "https://openrouter.ai/api/v1",
            defaultModelId = "openai/gpt-4o-mini",
            adapterReady = true
        ),
        ProviderPreset(
            id = "nvidia_nim",
            displayName = "NVIDIA NIM (Cloud)",
            displayNameAr = "إنفيديا NIM السحابي",
            type = ProviderType.OPENAI_COMPAT,
            defaultBaseUrl = "https://integrate.api.nvidia.com/v1",
            requiresApiKey = true,
            defaultModelId = "meta/llama-3.3-70b-instruct",
            adapterReady = true,
            requiresNvapiPrefix = true
        ),
        ProviderPreset(
            id = "nvidia_nim_local",
            displayName = "Self-Hosted NIM (LAN)",
            displayNameAr = "خادم NIM محلي (LAN)",
            type = ProviderType.LOCAL,
            defaultBaseUrl = "http://192.168.1.100:8000/v1",
            requiresApiKey = false,
            defaultModelId = "meta/llama-3.1-8b-instruct",
            adapterReady = true
        ),
        ProviderPreset(
            id = "openai",
            displayName = "OpenAI",
            displayNameAr = "أوبن إيه آي (OpenAI)",
            type = ProviderType.OPENAI,
            defaultBaseUrl = "https://api.openai.com/v1",
            defaultModelId = "gpt-4o-mini",
            adapterReady = true
        ),
        ProviderPreset(
            id = "anthropic",
            displayName = "Anthropic Claude",
            displayNameAr = "أنثروبيك (Claude)",
            type = ProviderType.ANTHROPIC,
            defaultBaseUrl = "https://api.anthropic.com",
            defaultModelId = "claude-3-5-sonnet-latest",
            adapterReady = true
        ),
        ProviderPreset(
            id = "gemini",
            displayName = "Google Gemini",
            displayNameAr = "جوجل جيميناي (Gemini)",
            type = ProviderType.GEMINI,
            defaultBaseUrl = "https://generativelanguage.googleapis.com",
            defaultModelId = "gemini-2.5-flash",
            adapterReady = true
        ),
        ProviderPreset(
            id = "gemini_openai_compat",
            displayName = "Gemini (OpenAI-Compat)",
            displayNameAr = "جيميناي (توافق OpenAI)",
            type = ProviderType.OPENAI_COMPAT,
            defaultBaseUrl = "https://generativelanguage.googleapis.com/v1beta/openai",
            defaultModelId = "gemini-2.5-flash",
            adapterReady = true
        ),
        ProviderPreset(
            id = "groq",
            displayName = "Groq",
            displayNameAr = "جروك (Groq)",
            type = ProviderType.OPENAI_COMPAT,
            defaultBaseUrl = "https://api.groq.com/openai/v1",
            defaultModelId = "llama-3.3-70b-versatile",
            adapterReady = true
        ),
        ProviderPreset(
            id = "mistral",
            displayName = "Mistral AI",
            displayNameAr = "ميسترال (Mistral)",
            type = ProviderType.OPENAI_COMPAT,
            defaultBaseUrl = "https://api.mistral.ai/v1",
            defaultModelId = "mistral-large-latest",
            adapterReady = true
        ),
        ProviderPreset(
            id = "deepseek",
            displayName = "DeepSeek",
            displayNameAr = "ديب سيك (DeepSeek)",
            type = ProviderType.OPENAI_COMPAT,
            defaultBaseUrl = "https://api.deepseek.com",
            defaultModelId = "deepseek-chat",
            adapterReady = true
        ),
        ProviderPreset(
            id = "xai",
            displayName = "xAI Grok",
            displayNameAr = "إكس إيه آي (Grok)",
            type = ProviderType.OPENAI_COMPAT,
            defaultBaseUrl = "https://api.x.ai/v1",
            requiresApiKey = true,
            defaultModelId = "grok-3-mini",
            adapterReady = true
        ),
        ProviderPreset(
            id = "together",
            displayName = "Together AI",
            displayNameAr = "توجيذر (Together AI)",
            type = ProviderType.OPENAI_COMPAT,
            defaultBaseUrl = "https://api.together.xyz/v1",
            defaultModelId = "meta-llama/Meta-Llama-3.1-70B-Instruct-Turbo",
            adapterReady = true
        ),
        ProviderPreset(
            id = "fireworks",
            displayName = "Fireworks AI",
            displayNameAr = "فايرووركس (Fireworks AI)",
            type = ProviderType.OPENAI_COMPAT,
            defaultBaseUrl = "https://api.fireworks.ai/inference/v1",
            requiresApiKey = true,
            defaultModelId = "accounts/fireworks/models/llama-v3p3-70b-instruct",
            adapterReady = true
        ),
        ProviderPreset(
            id = "cerebras",
            displayName = "Cerebras",
            displayNameAr = "سيريبراس (Cerebras)",
            type = ProviderType.OPENAI_COMPAT,
            defaultBaseUrl = "https://api.cerebras.ai/v1",
            requiresApiKey = true,
            defaultModelId = "llama-3.3-70b",
            adapterReady = true
        ),
        ProviderPreset(
            id = "perplexity",
            displayName = "Perplexity",
            displayNameAr = "بيربلكسيتي (Perplexity)",
            type = ProviderType.OPENAI_COMPAT,
            defaultBaseUrl = "https://api.perplexity.ai",
            requiresApiKey = true,
            defaultModelId = "sonar-pro",
            adapterReady = true
        ),
        ProviderPreset(
            id = "kimi",
            displayName = "Kimi / Moonshot",
            displayNameAr = "كيمي (Moonshot Kimi)",
            type = ProviderType.OPENAI_COMPAT,
            defaultBaseUrl = "https://api.moonshot.ai/v1",
            requiresApiKey = true,
            defaultModelId = "moonshot-v1-8k",
            adapterReady = true
        ),
        ProviderPreset(
            id = "zai",
            displayName = "Z.AI (GLM)",
            displayNameAr = "زد إيه آي (GLM)",
            type = ProviderType.OPENAI_COMPAT,
            defaultBaseUrl = "https://api.z.ai/api/paas/v4",
            requiresApiKey = true,
            defaultModelId = "glm-4.5",
            adapterReady = true
        ),
        ProviderPreset(
            id = "sambanova",
            displayName = "SambaNova",
            displayNameAr = "سامبانوفا (SambaNova)",
            type = ProviderType.OPENAI_COMPAT,
            defaultBaseUrl = "https://api.sambanova.ai/v1",
            requiresApiKey = true,
            defaultModelId = "Meta-Llama-3.3-70B-Instruct",
            adapterReady = true
        ),
        ProviderPreset(
            id = "huggingface",
            displayName = "Hugging Face Router",
            displayNameAr = "هاجينج فيس (Hugging Face)",
            type = ProviderType.OPENAI_COMPAT,
            defaultBaseUrl = "https://router.huggingface.co/v1",
            requiresApiKey = true,
            defaultModelId = "Qwen/Qwen2.5-72B-Instruct",
            adapterReady = true
        ),
        ProviderPreset(
            id = "azure_openai",
            displayName = "Azure OpenAI",
            displayNameAr = "أزور أوبن إيه آي (Azure OpenAI)",
            type = ProviderType.AZURE_OPENAI,
            defaultBaseUrl = "https://YOUR-RESOURCE.openai.azure.com",
            requiresApiKey = true,
            defaultModelId = "gpt-4o",
            adapterReady = true
        ),
        ProviderPreset(
            id = "deepinfra",
            displayName = "DeepInfra",
            displayNameAr = "ديب إنفرا (DeepInfra)",
            type = ProviderType.OPENAI_COMPAT,
            defaultBaseUrl = "https://api.deepinfra.com/v1/openai",
            requiresApiKey = true,
            defaultModelId = "meta-llama/Llama-3.3-70B-Instruct",
            adapterReady = true
        ),
        ProviderPreset(
            id = "novita",
            displayName = "Novita AI",
            displayNameAr = "نوفيتا (Novita AI)",
            type = ProviderType.OPENAI_COMPAT,
            defaultBaseUrl = "https://api.novita.ai/v3/openai",
            requiresApiKey = true,
            defaultModelId = "meta-llama/llama-3.3-70b-instruct",
            adapterReady = true
        ),
        ProviderPreset(
            id = "minimax",
            displayName = "MiniMax",
            displayNameAr = "ميني ماكس (MiniMax)",
            type = ProviderType.OPENAI_COMPAT,
            defaultBaseUrl = "https://api.minimax.io/v1",
            requiresApiKey = true,
            defaultModelId = "MiniMax-M1",
            adapterReady = true
        ),
        ProviderPreset(
            id = "nous",
            displayName = "Nous Portal",
            displayNameAr = "بوابة نوس (Nous Portal)",
            type = ProviderType.OPENAI_COMPAT,
            defaultBaseUrl = "https://inference-api.nousresearch.com/v1",
            requiresApiKey = true,
            defaultModelId = "Hermes-3-Llama-3.1-70B",
            adapterReady = true
        ),
        ProviderPreset(
            id = "ai_gateway",
            displayName = "Vercel AI Gateway",
            displayNameAr = "بوابة فيرسل (AI Gateway)",
            type = ProviderType.OPENAI_COMPAT,
            defaultBaseUrl = "https://ai-gateway.vercel.sh/v1",
            requiresApiKey = true,
            defaultModelId = "openai/gpt-4o-mini",
            adapterReady = true
        ),
        ProviderPreset(
            id = "ollama",
            displayName = "Ollama (Local)",
            displayNameAr = "أولاما المحلي (Ollama)",
            type = ProviderType.LOCAL,
            defaultBaseUrl = "http://localhost:11434/v1",
            requiresApiKey = false,
            defaultModelId = "llama3.2",
            adapterReady = true
        ),
        ProviderPreset(
            id = "lmstudio",
            displayName = "LM Studio (Local)",
            displayNameAr = "LM Studio المحلي",
            type = ProviderType.LOCAL,
            defaultBaseUrl = "http://localhost:1234/v1",
            requiresApiKey = false,
            defaultModelId = "local-model",
            adapterReady = true
        ),
        ProviderPreset(
            id = "hermes_termux_api",
            displayName = "Hermes Termux / Local Bridge",
            displayNameAr = "خادم هرمز المحلي (Termux)",
            type = ProviderType.LOCAL,
            defaultBaseUrl = "http://127.0.0.1:8642/v1",
            requiresApiKey = false,
            defaultModelId = "hermes-agent",
            adapterReady = true
        ),
        ProviderPreset(
            id = "custom_compat",
            displayName = "Custom OpenAI-Compatible",
            displayNameAr = "مزود خارجي مخصص (OpenAI-Compatible)",
            type = ProviderType.OPENAI_COMPAT,
            defaultBaseUrl = "https://",
            requiresApiKey = true,
            defaultModelId = "",
            adapterReady = true
        ),
        ProviderPreset(
            id = "custom_anthropic_compat",
            displayName = "Custom Anthropic-Compatible",
            displayNameAr = "مزود مخصص (Anthropic-Compatible)",
            type = ProviderType.ANTHROPIC_COMPAT,
            defaultBaseUrl = "https://",
            requiresApiKey = true,
            defaultModelId = "",
            adapterReady = true
        ),
        ProviderPreset(
            id = "video_endpoint",
            displayName = "Video Endpoint",
            displayNameAr = "مزود إنتاج الفيديو",
            type = ProviderType.VIDEO_ENDPOINT,
            defaultBaseUrl = "https://",
            requiresApiKey = true,
            defaultModelId = "",
            adapterReady = true
        )
    )

    fun isNvidiaCloudUrl(baseUrl: String): Boolean {
        val lower = baseUrl.trim().lowercase()
        return lower.contains("integrate.api.nvidia.com")
    }
}
