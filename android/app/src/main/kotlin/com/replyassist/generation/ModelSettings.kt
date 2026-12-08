package com.replyassist.generation

import android.content.Context
import com.replyassist.reply.DOUBAO_CHARACTER_MODEL
import com.replyassist.reply.ReplyService

internal data class ModelSelection(val service: ReplyService, val model: String, val qwenBaseUrl: String)

internal enum class ModelUse(val label: String) {
    ADVICE("AI 建议"),
    DRAFT("回复草稿"),
}

internal class ModelSettings(context: Context) {
    private val preferences = context.getSharedPreferences("reply_model_settings", Context.MODE_PRIVATE)

    fun active(use: ModelUse): ModelSelection {
        val savedService = preferences.getString("service_${use.name}", null)
        val service = ReplyService.entries.firstOrNull {
            it.name == (savedService ?: preferences.getString("active_service", null))
        } ?: ReplyService.DEEPSEEK
        val configured = forService(service)
        return configured.copy(model = preferences.getString("selected_model_${use.name}", null) ?: configured.model)
    }

    fun forService(service: ReplyService) = ModelSelection(
        service,
        preferences.getString("model_" + service.name, null) ?: service.presets.first(),
        preferences.getString("qwen_base_url", null) ?: DEFAULT_QWEN_URL,
    )

    fun save(selection: ModelSelection, use: ModelUse?) {
        val current = ModelUse.entries.associateWith(::active)
        check(preferences.edit().apply {
            // Record both choices before changing the legacy provider defaults.
            for ((slot, previous) in current) {
                val chosen = if (slot == use) selection else previous
                putString("service_${slot.name}", chosen.service.name)
                putString("selected_model_${slot.name}", chosen.model)
            }
            if (selection.service == ReplyService.QWEN) putString("qwen_base_url", selection.qwenBaseUrl)
        }
            .putString("model_" + selection.service.name, selection.model)
            .commit())
    }
}

internal val ReplyService.displayName: String
    get() = when (this) {
        ReplyService.DEEPSEEK -> "DeepSeek"
        ReplyService.QWEN -> "千问（阿里云百炼）"
        ReplyService.GEMINI -> "Google Gemini"
        ReplyService.DOUBAO -> "豆包（火山方舟）"
    }

internal val ReplyService.presets: List<String>
    get() = when (this) {
        ReplyService.DEEPSEEK -> listOf("deepseek-flash", "deepseek-v4-pro")
        ReplyService.QWEN -> listOf(QWEN_FLASH_CHARACTER, QWEN_PLUS_CHARACTER, "qwen3.8-flash", "qwen3.7-plus", "qwen4-max")
        ReplyService.GEMINI -> listOf("gemini-3.5-flash-lite", "gemini-3.8-flash", "gemini-4-hydrogen")
        ReplyService.DOUBAO -> listOf(DOUBAO_CHARACTER_MODEL)
    }

internal const val DEFAULT_QWEN_URL = "https://dashscope.aliyuncs.com/compatible-mode/v1"
internal const val QWEN_FLASH_CHARACTER = "qwen-flash-character-2026-02-26"
internal const val QWEN_PLUS_CHARACTER = "qwen-plus-character"
