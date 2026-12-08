package com.replyassist.generation

import com.replyassist.incomingMessages
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test

class LocalDraftGeneratorTest {
    @Test
    fun splitsPastedLinesInOrderAndGeneratesPlaceholder() = runBlocking {
        val pasted = " 虚构来信一 \r\n\r\n 虚构来信二 \n"
        val incoming = incomingMessages(pasted)
        assertEquals(listOf("虚构来信一", "虚构来信二"), incoming)
        val request = DraftRequest(
            workspaceId = "fictional-workspace",
            conversationId = "fictional-contact",
            relationshipGoal = "保持联系",
            temporaryIntent = "晚些回复",
            recentHistory = emptyList(),
            incomingMessages = incoming,
        )
        assertEquals("这几条我都看到了，我整理一下再回复你。", LocalDraftGenerator.generate(request))
        assertEquals(
            "我看到了，让我想一下再回复你。",
            LocalDraftGenerator.generate(request.copy(incomingMessages = listOf("这是测试问题吗？"))),
        )
    }
}
