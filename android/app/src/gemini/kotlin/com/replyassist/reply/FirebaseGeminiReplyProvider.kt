package com.replyassist.reply

import com.google.firebase.Firebase
import com.google.firebase.ai.FirebaseAI
import com.google.firebase.ai.ai
import com.google.firebase.ai.type.APINotConfiguredException
import com.google.firebase.ai.type.ContentBlockedException
import com.google.firebase.ai.type.FirebaseAIException
import com.google.firebase.ai.type.FinishReason
import com.google.firebase.ai.type.GenerativeBackend
import com.google.firebase.ai.type.InvalidAPIKeyException
import com.google.firebase.ai.type.PermissionMissingException
import com.google.firebase.ai.type.PromptBlockedException
import com.google.firebase.ai.type.QuotaExceededException
import com.google.firebase.ai.type.RequestTimeoutException
import com.google.firebase.ai.type.ResponseStoppedException
import com.google.firebase.ai.type.SerializationException
import com.google.firebase.ai.type.ServerException
import com.google.firebase.ai.type.ServiceDisabledException
import com.google.firebase.ai.type.UnsupportedUserLocationException
import com.google.firebase.ai.type.content
import com.google.firebase.ai.type.generationConfig
import java.io.IOException
import kotlinx.coroutines.withTimeoutOrNull

fun createCloudReplyGenerator(
    geminiModel: () -> String? = { null },
    qwenSettings: () -> QwenReplySettings? = { null },
    deepSeekSettings: () -> DeepSeekReplySettings? = { null },
    useLimitedUseAppCheckTokens: Boolean = false,
): ReplyGenerator = ReplyGenerator(
    mapOf(
        ReplyService.GEMINI to FirebaseGeminiReplyProvider(geminiModel) {
            Firebase.ai(
                backend = GenerativeBackend.googleAI(),
                useLimitedUseAppCheckTokens = useLimitedUseAppCheckTokens,
            )
        },
        ReplyService.QWEN to OpenAiCompatibleReplyProvider.qwen(qwenSettings),
        ReplyService.DEEPSEEK to OpenAiCompatibleReplyProvider.deepSeek(deepSeekSettings),
    ),
)

internal class FirebaseGeminiReplyProvider(
    private val modelName: () -> String?,
    private val firebase: () -> FirebaseAI,
) : ReplyProvider {
    override suspend fun generate(prompt: ReplyPrompt): ReplyResult {
        val name = modelName()?.trim()?.takeIf { it.isNotEmpty() }
            ?: return ReplyResult.Failure(ReplyFailureCode.NOT_CONFIGURED)
        val ai = try {
            firebase()
        } catch (_: IllegalStateException) {
            return ReplyResult.Failure(ReplyFailureCode.NOT_CONFIGURED)
        }

        return try {
            val model = ai.generativeModel(
                modelName = name,
                generationConfig = generationConfig { maxOutputTokens = prompt.maxOutputTokens },
                systemInstruction = content { text(prompt.systemInstruction) },
            )
            val response = withTimeoutOrNull(35_000) {
                model.generateContent(content(role = "user") { text(prompt.contextJson) })
            } ?: return ReplyResult.Failure(ReplyFailureCode.TIMEOUT)

            val failure = finishFailure(response.candidates.firstOrNull()?.finishReason)
            if (failure != null) ReplyResult.Failure(failure) else draftFrom(response.text)
        } catch (error: FirebaseAIException) {
            firebaseFailure(error)
        } catch (error: IOException) {
            networkFailure(error)
        } catch (_: IllegalArgumentException) {
            ReplyResult.Failure(ReplyFailureCode.NOT_CONFIGURED)
        }
    }
}

private fun finishFailure(reason: FinishReason?): ReplyFailureCode? = when (reason) {
    null, FinishReason.STOP -> null
    FinishReason.MAX_TOKENS -> ReplyFailureCode.INCOMPLETE_DRAFT
    FinishReason.SAFETY, FinishReason.RECITATION, FinishReason.BLOCKLIST,
    FinishReason.PROHIBITED_CONTENT, FinishReason.SPII -> ReplyFailureCode.CONTENT_BLOCKED
    else -> ReplyFailureCode.INVALID_RESPONSE
}

private fun firebaseFailure(error: FirebaseAIException): ReplyResult.Failure {
    val code = when (error) {
        is APINotConfiguredException, is ServiceDisabledException -> ReplyFailureCode.NOT_CONFIGURED
        is InvalidAPIKeyException -> ReplyFailureCode.AUTHENTICATION
        is PermissionMissingException, is UnsupportedUserLocationException -> ReplyFailureCode.PERMISSION_DENIED
        is QuotaExceededException -> ReplyFailureCode.RATE_LIMITED
        is RequestTimeoutException -> ReplyFailureCode.TIMEOUT
        is PromptBlockedException, is ContentBlockedException -> ReplyFailureCode.CONTENT_BLOCKED
        is ResponseStoppedException -> finishFailure(error.response.candidates.firstOrNull()?.finishReason)
            ?: ReplyFailureCode.INVALID_RESPONSE
        is SerializationException -> ReplyFailureCode.INVALID_RESPONSE
        is ServerException -> ReplyFailureCode.REQUEST_REJECTED
        else -> {
            val io = generateSequence<Throwable>(error) { it.cause }.take(8).filterIsInstance<IOException>().firstOrNull()
            if (io != null) return networkFailure(io)
            ReplyFailureCode.UNEXPECTED
        }
    }
    return ReplyResult.Failure(code)
}
