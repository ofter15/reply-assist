package com.replyassist.reply

import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AdviceRequestTest {
    @Test
    fun adviceIncludesMoreThanFourRecentExchangesAndDraftOmitsThem() {
        val exchanges = (1..6).map { AdviceExchange("问题$it", "建议$it") }
        val advice = AdviceConversation("再具体一点", exchanges)
        val request = ReplyRequest("w", "c", listOf(ReplyMessage("w", "c", ReplyMessageRole.OTHER, "明天见")), advice = advice)
        val advicePayload = JSONObject(checkNotNull(buildAdvicePrompt(request, advice)).contextJson)
        val previous = advicePayload.getJSONArray("previousAdvice")
        assertEquals(6, previous.length())
        assertEquals("建议1", previous.getJSONObject(0).getString("answer"))
        val draft = checkNotNull(buildReplyPrompt(request)).contextJson
        assertFalse(JSONObject(draft).has("previousAdvice"))
        assertFalse(draft.contains("建议1"))
    }

    @Test
    fun turningOffStyleExamplesKeepsConversationAndStyleNotes() {
        fun context(useExamples: Boolean): JSONObject {
            val request = ReplyRequest(
                "w", "c",
                listOf(
                    ReplyMessage("w", "c", ReplyMessageRole.SELF, "上次发过的话", 1L),
                    ReplyMessage("w", "c", ReplyMessageRole.OTHER, "明天见"),
                ),
                sentExamples = listOf(SentReplyExample("w", "哪天有空", "这周都行")),
                personalProfile = PersonalProfile(style = "习惯用短句"),
                contactProfile = ContactProfile(style = "称呼用名字", examples = "档案例句"),
                useReplyExamples = useExamples,
            )
            return JSONObject(checkNotNull(buildReplyPrompt(request)).contextJson)
        }

        val enabled = context(true)
        val disabled = context(false)
        assertEquals(1, enabled.getJSONArray("sentExamples").length())
        assertEquals("档案例句", enabled.getJSONObject("contactProfile").getString("savedStyleExamples"))
        assertFalse(disabled.has("sentExamples"))
        assertFalse(disabled.getJSONObject("contactProfile").has("savedStyleExamples"))
        assertEquals("称呼用名字", disabled.getJSONObject("contactProfile").getString("style"))
        assertEquals("习惯用短句", disabled.getJSONObject("personalProfile").getString("style"))
        assertEquals(enabled.getJSONArray("recentConversation").toString(), disabled.getJSONArray("recentConversation").toString())
    }

    @Test
    fun bothPromptTypesIncludePhoneTimestampAndZone() {
        val time = java.time.ZonedDateTime.parse("2026-12-08T20:15:00+08:00[Asia/Shanghai]")
        val advice = AdviceConversation("现在怎么回？", emptyList())
        val request = ReplyRequest("w", "c", listOf(ReplyMessage("w", "c", ReplyMessageRole.OTHER, "明天见")), currentTime = time)
        val prompts = listOf(checkNotNull(buildReplyPrompt(request)), checkNotNull(buildAdvicePrompt(request, advice)))
        for (prompt in prompts) {
            val context = JSONObject(prompt.contextJson).getJSONObject("currentTime")
            assertEquals("Asia/Shanghai", context.getString("timeZone"))
            assertEquals(time.toEpochSecond(), context.getLong("unixSeconds"))
        }
    }

    @Test
    fun manualRangeSendsEverySelectedMessageInOrder() {
        val advice = AdviceConversation("怎么回复？", emptyList(), recentOnly = true)
        val history = (1L..100L).map { ReplyMessage("w", "c", ReplyMessageRole.OTHER, "测试 $it", it) }
        val request = ReplyRequest("w", "c", history, advice = advice, importedMessageCount = 500)
        val prompt = checkNotNull(buildAdvicePrompt(request, advice))
        val payload = JSONObject(prompt.contextJson)
        val conversation = payload.getJSONArray("recentConversation")
        assertEquals(100, conversation.length())
        assertEquals("测试 1", conversation.getJSONObject(0).getString("text"))
        assertEquals("测试 100", conversation.getJSONObject(99).getString("text"))
        assertEquals("recent", payload.getString("historyMode"))
        assertEquals(500L, prompt.history?.total)
    }

    @Test
    fun qwenDistinguishesContextSizeFromOtherRejectedRequests() = runBlocking {
        val errors = mapOf(
            """{"error":{"code":"invalid_parameter_error","message":"Range of input length should be [1, 32768]"}}""" to
                ReplyFailureCode.CONTEXT_TOO_LARGE,
            """{"error":{"code":"DataInspectionFailed","message":"Input failed content inspection"}}""" to
                ReplyFailureCode.CONTENT_BLOCKED,
            """{"error":{"code":"invalid_parameter_error","message":"Unsupported request parameter"}}""" to
                ReplyFailureCode.REQUEST_REJECTED,
        )
        for ((body, expected) in errors) {
            val client = OkHttpClient.Builder().addInterceptor { chain ->
                Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1)
                    .code(400).message("Bad Request").body(body.toResponseBody()).build()
            }.build()
            val provider = OpenAiCompatibleReplyProvider.qwen({ QwenReplySettings("sk-test", "qwen-plus-character") }, client)
            val result = provider.generate(ReplyPrompt("test", "{}", 64)) as ReplyResult.Failure
            assertEquals(expected, result.code)
            assertEquals(400, result.httpStatus)
        }
    }

    @Test
    fun adviceUsesTheQuestionAndPreviousAdviceWithoutRequiringAnIncomingMessage() = runBlocking {
        val provider = ReplyProvider { prompt ->
            val context = JSONObject(prompt.contextJson)
            assertEquals("怎么更随意一些？", context.getString("question"))
            assertEquals("轻松保持联系", context.getString("longTermDirection"))
            val conversation = context.getJSONArray("recentConversation")
            assertEquals(1, conversation.length())
            assertEquals("上次我们聊到咖啡。", conversation.getJSONObject(0).getString("text"))
            val previous = context.getJSONArray("previousAdvice").getJSONObject(0)
            assertEquals("可以怎么开场？", previous.getString("question"))
            assertEquals("可以从咖啡续起。", previous.getString("answer"))
            assertNull(prompt.image)
            ReplyResult.Draft("可以问：最近有没有喝到好喝的咖啡？", usage = TokenUsage(100, 20))
        }
        val request = ReplyRequest(
            workspaceId = "test",
            conversationId = "contact",
            recentMessages = listOf(
                ReplyMessage("test", "contact", ReplyMessageRole.SELF, "上次我们聊到咖啡。"),
                ReplyMessage("other", "contact", ReplyMessageRole.OTHER, "来自另一个工作区"),
            ),
            longTermDirection = "轻松保持联系",
            origin = ReplyDataOrigin.SYNTHETIC,
            advice = AdviceConversation("怎么更随意一些？", listOf(AdviceExchange("可以怎么开场？", "可以从咖啡续起。"))),
        )
        val result = ReplyGenerator(mapOf(ReplyService.DEEPSEEK to provider)).generate(ReplyService.DEEPSEEK, request)
        assertEquals("可以问：最近有没有喝到好喝的咖啡？", (result as ReplyResult.Draft).text)
        assertEquals(TokenUsage(100, 20), result.usage)
    }
}
