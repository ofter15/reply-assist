package com.replyassist.generation

import com.replyassist.data.TokenUsageSummary
import java.math.BigDecimal
import java.time.LocalDate
import org.json.JSONArray
import org.json.JSONObject

internal fun isUsageQuestion(question: String): Boolean =
    Regex("token|用量|消耗|花费|花了|多少钱|费用|账单|用掉|用了多少|计费|支出", RegexOption.IGNORE_CASE).containsMatchIn(question)

internal fun usagePeriod(question: String, today: LocalDate): Pair<LocalDate, LocalDate> {
    val dates = Regex("""\d{4}-\d{2}-\d{2}""").findAll(question).mapNotNull { match ->
        runCatching { LocalDate.parse(match.value) }.getOrNull()
    }.take(2).sorted().toList()
    if (dates.isNotEmpty()) return dates.first() to dates.last()
    return when {
        "昨天" in question -> today.minusDays(1).let { it to it }
        "上个月" in question || "上月" in question -> today.withDayOfMonth(1).minusDays(1).let { it.withDayOfMonth(1) to it }
        "最近一周" in question || "最近7天" in question || "近7天" in question -> today.minusDays(6) to today
        "本周" in question || "这周" in question -> today.minusDays((today.dayOfWeek.value - 1).toLong()) to today
        "本月" in question || "这个月" in question -> today.withDayOfMonth(1) to today
        "累计" in question || "总共" in question || "一共" in question -> LocalDate.of(1, 1, 1) to today
        else -> today to today
    }
}

private data class Tariff(val input: String, val output: String) {
    fun estimate(row: TokenUsageSummary): String =
        ((input.toBigDecimal() * BigDecimal.valueOf(row.inputTokens)) +
            (output.toBigDecimal() * BigDecimal.valueOf(row.outputTokens))).movePointLeft(6).stripTrailingZeros().toPlainString()
}

internal fun usageFacts(start: LocalDate, end: LocalDate, rows: List<TokenUsageSummary>, standardQwen: Boolean): JSONObject {
    val entries = JSONArray()
    for (row in rows) {
        val tariffs = when {
            standardQwen && row.provider.contains("阿里云百炼") && row.model == QWEN_FLASH_CHARACTER -> Tariff("0.18", "1.5") to Tariff("0.18", "1.5")
            standardQwen && row.provider.contains("阿里云百炼") && row.model == QWEN_PLUS_CHARACTER -> Tariff("0.8", "2") to Tariff("0.8", "2")
            row.provider.startsWith("豆包") && row.model == "doubao-seed-character-260628" -> Tariff("0.8", "2") to Tariff("1.2", "6")
            row.provider == "DeepSeek" && row.model == "deepseek-flash" -> Tariff("1", "4") to Tariff("2", "8")
            row.provider == "DeepSeek" && row.model == "deepseek-v4-pro" -> Tariff("4.5", "13.5") to Tariff("9", "27")
            else -> null
        }
        val item = JSONObject().put("purpose", row.purpose).put("provider", row.provider)
            .put("model", redactCredentials(row.model)).put("inputTokens", row.inputTokens)
            .put("outputTokens", row.outputTokens).put("requests", row.requests)
        tariffs?.let { (low, high) ->
            item.put("estimateCnyMin", low.estimate(row)).put("estimateCnyMax", high.estimate(row))
        }
        entries.put(item)
    }
    return JSONObject().put("start", start.toString()).put("end", end.toString())
        .put("pricingCheckedOn", "2026-12-08").put("byModelAndPurpose", entries)
}

internal fun officialPlatforms(): JSONObject = JSONObject()
    .put("千问（阿里云百炼）", JSONObject().put("platform", "https://bailian.console.aliyun.com/")
        .put("pricing", "https://help.aliyun.com/zh/model-studio/role-play"))
    .put("豆包（火山方舟）", JSONObject().put("platform", "https://console.volcengine.com/ark/")
        .put("pricing", "https://docs.volcengine.com/docs/ark/model-pricing?lang=zh"))
    .put("DeepSeek", JSONObject().put("platform", "https://platform.deepseek.com/")
        .put("pricing", "https://api-docs.deepseek.com/zh-cn/quick_start/pricing/"))
    .put("Gemini", JSONObject().put("platform", "https://aistudio.google.com/")
        .put("pricing", "https://ai.google.dev/gemini-api/docs/pricing"))
