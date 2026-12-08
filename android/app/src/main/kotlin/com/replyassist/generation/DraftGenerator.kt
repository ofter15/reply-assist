package com.replyassist.generation

internal enum class MessageRole { SELF, OTHER }

internal data class DraftHistoryMessage(
    val role: MessageRole,
    val text: String,
)

internal data class DraftRequest(
    val workspaceId: String,
    val conversationId: String,
    val relationshipGoal: String,
    val temporaryIntent: String,
    val recentHistory: List<DraftHistoryMessage>,
    val incomingMessages: List<String>,
)

internal fun interface DraftGenerator {
    suspend fun generate(request: DraftRequest): String
}

internal object LocalDraftGenerator : DraftGenerator {
    override suspend fun generate(request: DraftRequest): String {
        val latest = request.incomingMessages.last().trim()
        return when {
            latest.endsWith('？') || latest.endsWith('?') -> "我看到了，让我想一下再回复你。"
            request.incomingMessages.size > 1 -> "这几条我都看到了，我整理一下再回复你。"
            else -> "收到，我看到了。"
        }
    }
}
