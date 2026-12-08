package com.replyassist.reply

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

enum class ReplyService { GEMINI, QWEN, DEEPSEEK, DOUBAO }

enum class ReplyDataOrigin { LOCAL_IMPORT, SYNTHETIC, USER_APPROVED }

enum class ReplyMessageRole(internal val wireName: String) { OTHER("other"), SELF("self") }

class ReplyMessage(
    val workspaceId: String,
    val conversationId: String,
    val role: ReplyMessageRole,
    val text: String,
    val timestamp: Long? = null,
)

/** Construct from confirmed outgoing history paired with its original incoming message. */
class SentReplyExample(
    val workspaceId: String,
    val incoming: String,
    val sentReply: String,
)

/** Both lists are ordered oldest to newest. Intent and direction belong to this workspace. */
class ReplyRequest(
    val workspaceId: String,
    val conversationId: String,
    val recentMessages: List<ReplyMessage>,
    val sentExamples: List<SentReplyExample> = emptyList(),
    val longTermDirection: String = "",
    val intent: String = "",
    val origin: ReplyDataOrigin = ReplyDataOrigin.LOCAL_IMPORT,
    val image: ReplyImage? = null,
    val advice: AdviceConversation? = null,
    val importedMessageCount: Long = 0,
    val personalProfile: PersonalProfile = PersonalProfile(),
    val contactProfile: ContactProfile = ContactProfile(),
    val revision: DraftRevision? = null,
    val currentTime: java.time.ZonedDateTime = java.time.ZonedDateTime.now(),
    val useReplyExamples: Boolean = true,
)

data class DraftRevision(val previousDraft: String, val instruction: String)

data class AdviceExchange(val question: String, val answer: String)

class AdviceConversation(
    val question: String,
    val previous: List<AdviceExchange>,
    val fullHistory: Boolean = false,
    val recentOnly: Boolean = false,
)

class ReplyImage(val jpeg: ByteArray)

class ReplyPrompt internal constructor(
    val systemInstruction: String,
    val contextJson: String,
    val maxOutputTokens: Int,
    val image: ReplyImage? = null,
    val history: HistoryReference? = null,
    val jsonObject: Boolean = false,
    val jsonSchema: org.json.JSONObject? = null,
)

data class HistoryReference(val total: Long, val self: Int, val other: Int, val fullHistory: Boolean = false) {
    val count: Int get() = self + other
}

enum class ReplyFailureCode(val retryable: Boolean = false) {
    LOCAL_DATA_ONLY,
    INVALID_CONTEXT,
    MISSING_INCOMING_MESSAGE,
    NOT_CONFIGURED,
    AUTHENTICATION,
    PERMISSION_DENIED,
    BILLING,
    RATE_LIMITED(true),
    TIMEOUT(true),
    NETWORK(true),
    SERVICE_UNAVAILABLE(true),
    CONTEXT_TOO_LARGE,
    REQUEST_REJECTED,
    UNSUPPORTED_IMAGE,
    CONTENT_BLOCKED,
    INCOMPLETE_DRAFT,
    EMPTY_DRAFT,
    INVALID_RESPONSE,
    UNEXPECTED,
}

data class TokenUsage(val input: Long, val output: Long)

sealed interface ReplyResult {
    val usage: TokenUsage?

    class Draft(val text: String, val history: HistoryReference? = null, override val usage: TokenUsage? = null) : ReplyResult

    class Failure(
        val code: ReplyFailureCode,
        val httpStatus: Int? = null,
        override val usage: TokenUsage? = null,
    ) : ReplyResult
}

fun interface ReplyProvider {
    suspend fun generate(prompt: ReplyPrompt): ReplyResult
}

class ReplyGenerator(providers: Map<ReplyService, ReplyProvider>) {
    private val providers = providers.toMap()

    suspend fun generate(service: ReplyService, request: ReplyRequest): ReplyResult {
        currentCoroutineContext().ensureActive()
        if (request.origin == ReplyDataOrigin.LOCAL_IMPORT) {
            return ReplyResult.Failure(ReplyFailureCode.LOCAL_DATA_ONLY)
        }
        if (request.workspaceId.isBlank() || request.conversationId.isBlank()) {
            return ReplyResult.Failure(ReplyFailureCode.INVALID_CONTEXT)
        }
        val provider = providers[service]
            ?: return ReplyResult.Failure(ReplyFailureCode.NOT_CONFIGURED)
        val prompt = if (request.advice == null) buildReplyPrompt(request) else buildAdvicePrompt(request, request.advice)
        if (prompt == null) return ReplyResult.Failure(ReplyFailureCode.MISSING_INCOMING_MESSAGE)

        return try {
            val result = provider.generate(prompt)
            currentCoroutineContext().ensureActive()
            if (result is ReplyResult.Draft) draftFrom(result.text, prompt.history, result.usage) else result
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            currentCoroutineContext().ensureActive()
            ReplyResult.Failure(ReplyFailureCode.UNEXPECTED)
        }
    }
}

internal fun draftFrom(text: String?, history: HistoryReference? = null, usage: TokenUsage? = null): ReplyResult {
    val draft = text.orEmpty().trim()
    return if (draft.isEmpty()) ReplyResult.Failure(ReplyFailureCode.EMPTY_DRAFT, usage = usage)
    else ReplyResult.Draft(draft, history, usage)
}
