package com.replyassist.generation

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.replyassist.data.BackupReport
import com.replyassist.data.ImportReport
import com.replyassist.reply.ReplyFailureCode
import com.replyassist.reply.ReplyService
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class StewardDiagnosticsTest {
    @Test
    fun usageEstimateUsesExactModelRateAndRequestedDates() {
        val today = java.time.LocalDate.of(2026, 12, 8)
        val (start, end) = usagePeriod("本月用了多少 token", today)
        assertEquals(today.withDayOfMonth(1), start)
        assertEquals(today, end)
        val json = usageFacts(start, end, listOf(
            com.replyassist.data.TokenUsageSummary("AI 建议", "千问（阿里云百炼）", QWEN_PLUS_CHARACTER, 1_000_000, 500_000, 4),
            com.replyassist.data.TokenUsageSummary("AI 建议", "Google Gemini", "custom-test", 10, 5, 1),
        ), standardQwen = true).getJSONArray("byModelAndPurpose")
        assertEquals("1.8", json.getJSONObject(0).getString("estimateCnyMin"))
        assertFalse(json.getJSONObject(1).has("estimateCnyMin"))
        assertTrue(officialPlatforms().getJSONObject("Gemini").getString("platform").startsWith("https://"))
    }

    @Test
    fun geminiChecksTheOfficialMetadataEndpointAndUsesProviderModelIds() {
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            assertEquals("GET", request.method)
            assertEquals("generativelanguage.googleapis.com", request.url.host)
            assertEquals("/v1beta/models", request.url.encodedPath)
            assertEquals("fake_key", request.header("x-goog-api-key"))
            Response.Builder().request(request).protocol(Protocol.HTTP_1_1)
                .code(200).message("OK")
                .body("""{"models":[{"name":"models/gemini-test","supportedGenerationMethods":["generateContent"]}]}""".toResponseBody())
                .build()
        }.build()
        val network = PhoneNetwork(true, "虚构 Wi-Fi")
        val check = GeminiDiagnostics(client).check(network, "gemini-test", "fake_key")
        assertEquals(GeminiCheck.READY, check.check)
        assertEquals(listOf("gemini-test"), check.availableModels)
        assertEquals(GeminiCheck.REGION_OR_BILLING, classifyGeminiError(400, "User location is not supported"))
        assertEquals(GeminiCheck.KEY_ACCESS, classifyGeminiError(403, """{"reason":"API_KEY_INVALID"}"""))
    }

    @Test
    fun stewardRequestUsesAppStatusAndOmitsCredentialsAndRawImportErrors() {
        val fakeKey = "sk" + "-" + "SYNTHETIC_TEST_VALUE_1234"
        val arkKey = "ark" + "-" + "SYNTHETIC_TEST_VALUE_1234"
        val network = PhoneNetwork(true, "测试网络")
        val model = "doubao-test"
        val models = ReplyService.entries.associateWith { ModelSelection(it, it.presets.first(), "synthetic-private-url") } +
            (ReplyService.DOUBAO to ModelSelection(ReplyService.DOUBAO, model, "synthetic-private-url"))
        val prompt = stewardPrompt(
            "密钥 $fakeKey，另一个是${arkKey}，填写在哪里",
            emptyList(),
            StewardSnapshot(
                version = "0.6.2", network = network, data = StewardDataStatus(2, 23, 1),
                activeModels = ModelUse.entries.associateWith { models.getValue(ReplyService.DOUBAO) },
                models = models, configuredKeys = mapOf(ReplyService.DOUBAO to true),
                tests = mapOf(ReplyService.DOUBAO to ModelTestResult(model, ReplyFailureCode.RATE_LIMITED, 429)),
                gemini = GeminiDiagnosis(GeminiCheck.KEY_ACCESS, network, "gemini-test", 403),
                importing = false, importFailed = false,
                imported = ImportReport(2, 1, 2, 23, 0, 1, listOf("synthetic-private-file"), 0),
                exporting = false, backupFailed = false, backup = BackupReport(2, 23),
            ),
        )
        assertFalse(prompt.contextJson.contains(fakeKey))
        assertFalse(prompt.contextJson.contains(arkKey))
        assertFalse(prompt.contextJson.contains("synthetic-private-file"))
        assertFalse(prompt.contextJson.contains("synthetic-private-url"))
        assertTrue(prompt.contextJson.contains("[密钥已隐藏]"))
        val status = JSONObject(prompt.contextJson).getJSONObject("currentSituation")
        assertEquals(23L, status.getJSONObject("localData").getLong("importedMessages"))
        assertEquals(1, status.getJSONObject("lastImport").getInt("failedWorkspaces"))
        assertEquals("已完成", status.getJSONObject("lastBackup").getString("status"))
        assertEquals(403, status.getJSONObject("geminiModelLookup").getInt("httpStatus"))
        val providers = status.getJSONArray("providers")
        assertEquals(ReplyService.entries.size, providers.length())
        val doubao = (0 until providers.length()).map(providers::getJSONObject).single { it.getString("model") == model }
        assertEquals(429, doubao.getInt("httpStatus"))
        assertTrue(prompt.systemInstruction.contains("没有删除会话"))
    }
}
