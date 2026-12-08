package com.replyassist

import com.replyassist.data.WorkspaceEntity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ReplyDirectionTest {
    private val workspace = WorkspaceEntity("contact", "account", "peer", "虚构联系人")

    @Test
    fun replyDirectionSticksToLastMessageUntilNewInputArrives() {
        val direction = ReplyDirection(ReplyApproach.INVITE, "先接她刚才的话")
        val original = ReplyInput(listOf("周末什么时候有空"), null)
        val sent = EditorState(workspace, direction = direction, lastReplyInput = original)

        assertEquals(original, sent.replyInput)
        assertEquals(direction, sent.direction)
        val pastedAgain = sent.withIncoming("  周末什么时候有空  ")
        assertEquals(original, pastedAgain.replyInput)
        assertEquals(direction, pastedAgain.direction)

        val newMessage = sent.withIncoming("我这两天有点忙")
        assertEquals(ReplyInput(listOf("我这两天有点忙"), null), newMessage.replyInput)
        assertEquals(ReplyDirection(), newMessage.direction)
        assertNull(newMessage.lastReplyInput)
    }

    @Test
    fun directionCanBeSelectedBeforeTypingTheFirstMessage() {
        val direction = ReplyDirection(ReplyApproach.COMFORT)
        val state = EditorState(workspace, direction = direction).withIncoming("今天好累")
        assertEquals(direction, state.direction)
        assertEquals("先回应对方的感受，语气自然，少说教。", state.direction.prompt)
        assertEquals("", ReplyDirection().prompt)
    }
}
