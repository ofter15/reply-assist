package com.replyassist

import com.replyassist.data.ReplyDao
import com.replyassist.data.WorkspaceEntity
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

internal data class DraftTarget(val input: ReplyInput, val keys: Set<String>, val direction: ReplyDirection) {
    fun storedContext(): String = JSONObject()
        .put("keys", JSONArray(keys.toList()))
        .put("approach", direction.approach.name)
        .put("note", direction.note)
        .put("needsImage", input.attachment != null)
        .toString()
}

internal suspend fun ReplyDao.restoreDraftTarget(workspace: WorkspaceEntity): DraftTarget? {
    if (workspace.draft.isBlank() || workspace.draftContext.isBlank()) return null
    val context = try {
        JSONObject(workspace.draftContext)
    } catch (_: JSONException) {
        return null
    }
    if (context.optBoolean("needsImage")) return null
    val array = context.optJSONArray("keys") ?: return null
    val keys = (0 until array.length()).map { array.optString(it) }.filter(String::isNotBlank).toSet()
    if (keys.isEmpty()) return null
    val rows = keys.chunked(200).flatMap { messagesByKeys(workspace.id, it) }.associateBy { it.messageKey }
    val texts = keys.map { key ->
        val row = rows[key]?.takeIf { it.senderId != workspace.sourceAccountId } ?: return null
        row.text
    }
    val approach = ReplyApproach.entries.firstOrNull { it.name == context.optString("approach") } ?: ReplyApproach.NATURAL
    return DraftTarget(ReplyInput(texts, null), keys, ReplyDirection(approach, context.optString("note")))
}
