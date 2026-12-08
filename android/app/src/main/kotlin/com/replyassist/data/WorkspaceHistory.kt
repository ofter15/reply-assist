package com.replyassist.data

import com.replyassist.reply.ADVICE_HISTORY_LIMIT
import com.replyassist.reply.ADVICE_HISTORY_MIN
import com.replyassist.reply.DRAFT_HISTORY_LIMIT
import com.replyassist.reply.ReplyMessage
import com.replyassist.reply.ReplyMessageRole
import com.replyassist.reply.SentReplyExample
import com.replyassist.reply.topicTerms
import org.json.JSONObject
import java.util.UUID

internal data class WorkspaceHistory(
    val total: Long,
    val messages: List<ReplyMessage>,
    val examples: List<SentReplyExample>,
)

internal suspend fun ReplyDao.addIncomingText(workspace: WorkspaceEntity, texts: List<String>): Set<String> {
    if (texts.isEmpty()) return emptySet()
    val sender = workspace.sourceConversationId.takeUnless { it == workspace.sourceAccountId } ?: "replyassist:other"
    return addManualMessages(workspace, sender, texts)
}

internal suspend fun ReplyDao.addSentText(workspace: WorkspaceEntity, text: String): String =
    addManualMessages(workspace, workspace.sourceAccountId, listOf(text)).single()

private suspend fun ReplyDao.addManualMessages(workspace: WorkspaceEntity, sender: String, texts: List<String>): Set<String> {
    val timestamp = System.currentTimeMillis() / 1000L
    val rows = texts.map { MessageEntity(workspace.id, "id:$MANUAL_MESSAGE_ID_PREFIX${UUID.randomUUID()}", sender, timestamp, it) }
    insertMessages(rows)
    return rows.map { it.messageKey }.toSet()
}

internal suspend fun ReplyDao.findHistory(
    workspace: WorkspaceEntity, query: String, forDraft: Boolean = false, excludeKeys: Set<String> = emptySet(),
    collectExamples: Boolean = forDraft,
): WorkspaceHistory {
    val selector = HistorySelector(workspace, query, forDraft, collectExamples)
    val total = forEachHistoryRow(workspace.id, clip = true) {
        if (it.messageKey !in excludeKeys) selector.observe(it)
    }
    return selector.result(total)
}

internal class FullHistoryTooLargeException : Exception()

internal suspend fun ReplyDao.readFullHistory(workspace: WorkspaceEntity, recentLimit: Int? = null): WorkspaceHistory {
    val newestFirst = mutableListOf<ReplyMessage>()
    var historyBytes = 0
    val count = forEachHistoryRow(workspace.id, clip = false, limit = recentLimit ?: Int.MAX_VALUE) { row ->
        // Account for JSON string escaping and the sender, timestamp and object delimiters.
        historyBytes += JSONObject.quote(row.text).toByteArray(Charsets.UTF_8).size + 80
        if (historyBytes > MAX_FULL_HISTORY_BYTES) throw FullHistoryTooLargeException()
        newestFirst.add(workspace.replyMessage(row))
    }
    return WorkspaceHistory(if (recentLimit == null) count else messageCount(workspace.id), newestFirst.asReversed(), emptyList())
}

private suspend fun ReplyDao.forEachHistoryRow(
    workspaceId: String, clip: Boolean, limit: Int = Int.MAX_VALUE, observe: (HistoryRow) -> Unit,
): Long {
    var beforeTime = Long.MAX_VALUE
    var beforeRow = Long.MAX_VALUE
    var total = 0L
    while (total < limit) {
        val pageSize = minOf(if (clip) 128 else 32, (limit - total).toInt())
        val page = historyPage(workspaceId, beforeTime, beforeRow, clip, pageSize)
        if (page.isEmpty()) break
        page.forEach(observe)
        total += page.size
        beforeTime = page.last().timestamp
        beforeRow = page.last().rowNumber
    }
    return total
}

private class HistorySelector(
    private val workspace: WorkspaceEntity, query: String, private val forDraft: Boolean, private val collectExamples: Boolean,
) {
    private val terms = topicTerms(query.takeLast(1600)).let { if (forDraft) it else it - adviceQuestionTerms }
    private val baseline = if (forDraft) DRAFT_RECENT_MESSAGES else ADVICE_RECENT_MESSAGES
    private val fallback = if (forDraft) DRAFT_HISTORY_LIMIT else ADVICE_HISTORY_MIN
    private val recent = mutableListOf<HistoryRow>()
    private val topicWindow = ArrayDeque<Ranked<HistoryRow>>()
    private val relatedWindows = mutableListOf<Ranked<List<HistoryRow>>>()
    private val examples = mutableListOf<Ranked<HistoryExample>>()
    private val recentExamples = mutableListOf<HistoryExample>()
    private val outgoing = ArrayDeque<HistoryRow>()
    private val latestByRole = mutableMapOf<ReplyMessageRole, HistoryRow>()

    fun observe(row: HistoryRow) {
        if (!forDraft && row.text.isBlank()) return
        val role = role(row)
        latestByRole.putIfAbsent(role, row)
        if (recent.size < fallback) recent.add(row)

        val score = if (terms.isEmpty()) 0 else topicTerms(row.text).count(terms::contains)
        topicWindow.addLast(Ranked(score, row))
        // Wait for the earlier messages around a match while scanning newest to oldest.
        if (topicWindow.size == 6) {
            addRelatedWindow(anchorIndex = 3)
            topicWindow.removeFirst()
        }
        if (collectExamples) collectDraftExample(row, role, score)
    }

    fun result(total: Long): WorkspaceHistory {
        val messages = selectHistory().sortedWith(compareBy(HistoryRow::timestamp, HistoryRow::rowNumber))
            .map(workspace::replyMessage)
        val styleExamples = (recentExamples + examples.map { it.value }).distinctBy { it.source.rowNumber }
            .sortedWith(compareBy({ it.source.timestamp }, { it.source.rowNumber }))
            .map { it.example }
        return WorkspaceHistory(total, messages, styleExamples)
    }

    private fun addRelatedWindow(anchorIndex: Int) {
        val anchor = topicWindow[anchorIndex]
        if (anchor.score == 0 || recent.asSequence().take(baseline).any { it.rowNumber == anchor.value.rowNumber }) return
        val rows = listOf(anchor.value) + topicWindow.map { it.value }.filter {
            it.rowNumber != anchor.value.rowNumber &&
                it.timestamp in (anchor.value.timestamp - TOPIC_WINDOW_SECONDS)..(anchor.value.timestamp + TOPIC_WINDOW_SECONDS)
        }
        relatedWindows.consider(Ranked(anchor.score, rows), if (forDraft) 24 else 48)
    }

    private fun selectHistory(): List<HistoryRow> {
        for (index in 3 until topicWindow.size) addRelatedWindow(index)
        val selected = (latestByRole.values + recent.take(baseline)).associateByTo(linkedMapOf()) { it.rowNumber }
        val windowLimit = if (forDraft) 4 else 7
        var threads = 0
        for ((_, rows) in relatedWindows) {
            if (rows.first().rowNumber in selected) continue
            rows.forEach { selected.putIfAbsent(it.rowNumber, it) }
            if (++threads == windowLimit) break
        }
        for (row in recent) {
            if (selected.size >= fallback) break
            selected.putIfAbsent(row.rowNumber, row)
        }
        return selected.values.take(if (forDraft) DRAFT_HISTORY_LIMIT else ADVICE_HISTORY_LIMIT)
    }

    private fun collectDraftExample(row: HistoryRow, role: ReplyMessageRole, score: Int) {
        if (role == ReplyMessageRole.SELF) {
            outgoing.addFirst(row)
            if (outgoing.size > 3) outgoing.removeLast()
            return
        }
        val reply = outgoing.takeWhile { it.timestamp - row.timestamp <= REPLY_EXAMPLE_SECONDS }
            .joinToString("\n") { it.text.trim() }
        outgoing.clear()
        if (row.text.isBlank() || reply.isBlank()) return
        val sample = HistoryExample(row, SentReplyExample(workspace.id, row.text, reply))
        if (recentExamples.size < 8 && recentExamples.none { it.example.sentReply == reply }) recentExamples.add(sample)
        val duplicate = examples.indexOfFirst { it.value.example.sentReply == reply }
        if (duplicate >= 0) {
            if (examples[duplicate].score >= score) return
            examples.removeAt(duplicate)
        }
        examples.consider(Ranked(score, sample), 16)
    }

    private fun role(row: HistoryRow): ReplyMessageRole =
        workspace.roleOf(row)
}

internal fun WorkspaceEntity.roleOf(row: HistoryRow): ReplyMessageRole =
    if (row.senderId == sourceAccountId) ReplyMessageRole.SELF else ReplyMessageRole.OTHER

private fun WorkspaceEntity.replyMessage(row: HistoryRow): ReplyMessage =
    ReplyMessage(id, sourceConversationId, roleOf(row), row.text, row.timestamp)

private const val MAX_FULL_HISTORY_BYTES = 768 * 1024
private const val DRAFT_RECENT_MESSAGES = 36
private const val ADVICE_RECENT_MESSAGES = 30
private const val TOPIC_WINDOW_SECONDS = 6 * 60 * 60L
private const val REPLY_EXAMPLE_SECONDS = 15 * 60L
private val adviceQuestionTerms = setOf(
    "怎么", "么样", "如何", "什么", "哪些", "能否", "之前", "当时", "一下", "这个", "那个", "我们", "你们", "聊天", "消息", "话题",
)

private data class HistoryExample(val source: HistoryRow, val example: SentReplyExample)
private data class Ranked<T>(val score: Int, val value: T)

private fun <T> MutableList<Ranked<T>>.consider(entry: Ranked<T>, limit: Int) {
    if (size == limit && last().score >= entry.score) return
    val rank = indexOfFirst { it.score < entry.score }
    add(if (rank == -1) size else rank, entry)
    if (size > limit) removeAt(lastIndex)
}
