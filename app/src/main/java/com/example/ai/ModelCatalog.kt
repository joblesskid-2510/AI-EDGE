package com.example.ai

import java.util.Locale

enum class ModelTier(
    val displayName: String,
    val subtitle: String
) {
    COMPACT("Compact", "Fastest & lightest for 4 GB+ devices"),
    STANDARD("Standard", "Balanced speed and reasoning for 6 GB+ devices"),
    BALANCED("Balanced", "High capability & multilingual understanding for 8 GB+ devices"),
    FLAGSHIP("Flagship", "Strongest planning & multi-step reasoning for 12 GB+ devices")
}

enum class PreferredBackend {
    CPU,
    GPU_WITH_CPU_FALLBACK
}

data class LocalModelSpec(
    val id: String,
    val tier: ModelTier,
    val displayName: String,
    val family: String,
    val fileName: String,
    val downloadUrl: String,
    val sizeBytes: Long,
    val minRamGb: Int,
    val maxContextTokens: Int,
    val preferredBackend: PreferredBackend,
    val supportsThinking: Boolean,
    val license: String,
    val description: String
)

object ModelCatalog {
    val specs: List<LocalModelSpec> = listOf(
        LocalModelSpec(
            id = "qwen3_5_0_8b_int8",
            tier = ModelTier.COMPACT,
            displayName = "Compact (Qwen 3.5 · 0.8B)",
            family = "Qwen3.5",
            fileName = "Qwen3.5-0.8B_int8.litertlm",
            downloadUrl = "https://huggingface.co/litert-community/Qwen3.5-0.8B/resolve/main/Qwen3.5-0.8B_int8.litertlm",
            sizeBytes = 964_657_152L,
            minRamGb = 4,
            maxContextTokens = 2048,
            preferredBackend = PreferredBackend.CPU,
            supportsThinking = true,
            license = "Apache 2.0",
            description = "Ultra-lightweight model tuned for fast offline responses on 4 GB RAM devices."
        ),
        LocalModelSpec(
            id = "qwen3_1_7b_int4",
            tier = ModelTier.STANDARD,
            displayName = "Standard (Qwen 3 · 1.7B)",
            family = "Qwen3",
            fileName = "Qwen3-1.7B_dynamic_wi4b32_afp32.litertlm",
            downloadUrl = "https://huggingface.co/litert-community/Qwen3-1.7B/resolve/main/Qwen3-1.7B_dynamic_wi4b32_afp32.litertlm",
            sizeBytes = 977_184_032L,
            minRamGb = 6,
            maxContextTokens = 4096,
            preferredBackend = PreferredBackend.GPU_WITH_CPU_FALLBACK,
            supportsThinking = true,
            license = "Apache 2.0",
            description = "Compact 1.7B model with reliable tool calling and low memory usage."
        ),
        LocalModelSpec(
            id = "gemma4_e2b_it",
            tier = ModelTier.BALANCED,
            displayName = "Balanced (Gemma 4 · E2B)",
            family = "Gemma4",
            fileName = "gemma-4-E2B-it.litertlm",
            downloadUrl = "https://huggingface.co/litert-community/gemma-4-E2B-it-litert-lm/resolve/main/gemma-4-E2B-it.litertlm",
            sizeBytes = 2_481_831_936L,
            minRamGb = 8,
            maxContextTokens = 4096,
            preferredBackend = PreferredBackend.GPU_WITH_CPU_FALLBACK,
            supportsThinking = true,
            license = "Apache 2.0",
            description = "Mobile-quantized Gemma 4 model with strong natural language reasoning and tool use."
        ),
        LocalModelSpec(
            id = "qwen3_5_4b_int4",
            tier = ModelTier.FLAGSHIP,
            displayName = "Flagship (Qwen 3.5 · 4B)",
            family = "Qwen3.5",
            fileName = "Qwen3.5-4B_mixed_int4.litertlm",
            downloadUrl = "https://huggingface.co/litert-community/Qwen3.5-4B/resolve/main/Qwen3.5-4B_mixed_int4.litertlm",
            sizeBytes = 2_754_166_784L,
            minRamGb = 12,
            maxContextTokens = 4096,
            preferredBackend = PreferredBackend.GPU_WITH_CPU_FALLBACK,
            supportsThinking = true,
            license = "Apache 2.0",
            description = "Highest accuracy for complex multi-step planning and multilingual requests."
        )
    )

    fun findById(id: String?): LocalModelSpec? = specs.firstOrNull { it.id == id }

    fun defaultForTier(tier: ModelTier): LocalModelSpec =
        specs.firstOrNull { it.tier == tier } ?: specs.first()

    fun formatSize(bytes: Long): String {
        if (bytes <= 0L) return "0 MB"
        return when {
            bytes >= 1_073_741_824L -> String.format(Locale.US, "%.1f GB", bytes / 1_073_741_824.0)
            bytes >= 1_048_576L -> String.format(Locale.US, "%.0f MB", bytes / 1_048_576.0)
            else -> "${(bytes / 1024L).coerceAtLeast(1L)} KB"
        }
    }
}
