package com.replyassist.reply

import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class DeepSeekPhotoRequestTest {
    @Test
    fun selectedImageIsEncodedAsDeepSeekUserContent() = runBlocking {
        val image = ReplyImage(byteArrayOf(1, 2, 3))
        val reply = ReplyGenerator(mapOf(ReplyService.DEEPSEEK to ReplyProvider { prompt ->
            val parts = userContent(prompt) as JSONArray
            assertEquals("text", parts.getJSONObject(0).getString("type"))
            assertTrue(parts.getJSONObject(0).getString("text").contains("replyTarget"))
            val part = parts.getJSONObject(1)
            assertEquals("image_url", part.getString("type"))
            assertEquals("data:image/jpeg;base64,AQID", part.getJSONObject("image_url").getString("url"))
            ReplyResult.Draft("测试草稿")
        })).generate(
            ReplyService.DEEPSEEK,
            ReplyRequest(
                workspaceId = "demo",
                conversationId = "contact",
                recentMessages = listOf(ReplyMessage("demo", "contact", ReplyMessageRole.OTHER, "请看截图。")),
                origin = ReplyDataOrigin.USER_APPROVED,
                image = image,
            ),
        )
        assertEquals("测试草稿", (reply as ReplyResult.Draft).text)
    }
}
