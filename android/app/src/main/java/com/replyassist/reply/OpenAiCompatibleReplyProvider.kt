package com.replyassist.reply

import java.io.IOException
import java.io.InterruptedIOException
import java.util.Base64
import java.util.Locale
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlinx.coroutines.suspendCancellableCoroutine
import okhttp3.Call
import okhttp3.Callback
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

class QwenReplySettings(
    val apiKey: String,
    val model: String,
    val baseUrl: String = "https://dashscope.aliyuncs.com/compatible-mode/v1",
    val disableThinking: Boolean = true,
)

class DeepSeekReplySettings(val apiKey: String, val model: String = "deepseek-flash")

internal const val DOUBAO_CHARACTER_MODEL = "doubao-seed-character-260628"

internal class OpenAiCompatibleReplyProvider private constructor(
    private val calls: Call.Factory,
    private val target: () -> Target?,
) : ReplyProvider {
    override suspend fun generate(prompt: ReplyPrompt): ReplyResult {
        val settings = target() ?: return ReplyResult.Failure(ReplyFailureCode.NOT_CONFIGURED)
        val apiKey = settings.apiKey.trim()
        val model = settings.model.trim()
        if (apiKey.isEmpty() || !apiKey.all { it in '!'..'~' } || model.isEmpty()) {
            return ReplyResult.Failure(ReplyFailureCode.NOT_CONFIGURED)
        }

        val messages = JSONArray()
            .put(JSONObject().put("role", "system").put("content", prompt.systemInstruction))
            .put(JSONObject().put("role", "user").put("content", userContent(prompt)))
        val body = JSONObject()
            .put("model", model)
            .put("messages", messages)
            .put("max_tokens", prompt.maxOutputTokens)
            .put("stream", false)
        settings.configureBody(body)
        if (prompt.jsonSchema != null) {
            body.put("response_format", JSONObject().put("type", "json_schema").put(
                "json_schema", JSONObject().put("name", "background_profile").put("strict", true).put("schema", prompt.jsonSchema),
            ))
        } else if (prompt.jsonObject) {
            body.put("response_format", JSONObject().put("type", "json_object"))
        }
        val request = Request.Builder()
            .url(settings.endpoint)
            .header("Authorization", "Bearer $apiKey")
            .header("Accept", "application/json")
            .post(body.toString().toRequestBody(JSON_MEDIA_TYPE))
            .build()
        val largeContext = prompt.jsonObject || prompt.jsonSchema != null || prompt.history?.fullHistory == true ||
            prompt.contextJson.toByteArray(Charsets.UTF_8).size > EXTENDED_CONTEXT_BYTES
        val transport = if (calls === httpClient && largeContext) extendedContextHttpClient else calls
        return execute(request, transport)
    }

    private suspend fun execute(request: Request, transport: Call.Factory): ReplyResult = suspendCancellableCoroutine { continuation ->
        val call = transport.newCall(request)
        continuation.invokeOnCancellation { call.cancel() }
        call.enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) {
                continuation.resume(networkFailure(e))
            }

            override fun onResponse(call: Call, response: Response) {
                val result = try {
                    response.use(::readReply)
                } catch (error: IOException) {
                    networkFailure(error)
                } catch (_: JSONException) {
                    ReplyResult.Failure(ReplyFailureCode.INVALID_RESPONSE)
                }
                continuation.resume(result)
            }
        })
    }

    private class Target(
        val apiKey: String,
        val model: String,
        val endpoint: HttpUrl,
        val configureBody: (JSONObject) -> Unit,
    )

    companion object {
        fun qwen(settings: () -> QwenReplySettings?, calls: Call.Factory = httpClient): ReplyProvider =
            OpenAiCompatibleReplyProvider(calls) {
                settings()?.let { config ->
                    qwenEndpoint(config.baseUrl)?.let { endpoint ->
                        Target(config.apiKey, config.model, endpoint) { body ->
                            if (config.disableThinking) body.put("enable_thinking", false)
                        }
                    }
                }
            }

        fun deepSeek(settings: () -> DeepSeekReplySettings?, calls: Call.Factory = httpClient): ReplyProvider =
            OpenAiCompatibleReplyProvider(calls) {
                settings()?.let { config ->
                    Target(config.apiKey, config.model, DEEPSEEK_ENDPOINT) { body ->
                        body.put("thinking", JSONObject().put("type", "disabled"))
                    }
                }
            }

        fun gemini(apiKey: String, model: String, calls: Call.Factory = httpClient): ReplyProvider =
            OpenAiCompatibleReplyProvider(calls) {
                Target(apiKey, model, GEMINI_ENDPOINT) { body ->
                    body.put("max_completion_tokens", body.remove("max_tokens"))
                }
            }

        fun doubao(apiKey: String, model: String, calls: Call.Factory = httpClient): ReplyProvider =
            OpenAiCompatibleReplyProvider(calls) {
                Target(apiKey, model, DOUBAO_ENDPOINT) { body ->
                    if (model == DOUBAO_CHARACTER_MODEL) {
                        body.put("thinking", JSONObject().put("type", "disabled"))
                    }
                }
            }
    }
}

internal fun userContent(prompt: ReplyPrompt): Any {
    val image = prompt.image ?: return prompt.contextJson
    val url = "data:image/jpeg;base64,${Base64.getEncoder().encodeToString(image.jpeg)}"
    return JSONArray()
        .put(JSONObject().put("type", "text").put("text", prompt.contextJson))
        .put(JSONObject().put("type", "image_url").put("image_url", JSONObject().put("url", url)))
}

private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()
private val DEEPSEEK_ENDPOINT = "https://api.deepseek.com/chat/completions".toHttpUrl()
private val GEMINI_ENDPOINT = "https://generativelanguage.googleapis.com/v1beta/openai/chat/completions".toHttpUrl()
private val DOUBAO_ENDPOINT = "https://ark.cn-beijing.volces.com/api/v3/chat/completions".toHttpUrl()
private val QWEN_WORKSPACE_HOST = Regex("[a-z0-9-]+\\.[a-z0-9-]+\\.maas\\.aliyuncs\\.com")
private val QWEN_LEGACY_HOSTS = setOf("dashscope.aliyuncs.com", "dashscope-intl.aliyuncs.com", "cn-hongkong.dashscope.aliyuncs.com")
private const val QWEN_BASE_PATH = "/compatible-mode/v1"
private const val MAX_RESPONSE_BYTES = 65_536L
private const val EXTENDED_CONTEXT_BYTES = 12_000

private val httpClient by lazy {
    OkHttpClient.Builder()
        .callTimeout(35, TimeUnit.SECONDS)
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .followRedirects(false)
        .followSslRedirects(false)
        .retryOnConnectionFailure(false)
        .build()
}

private val extendedContextHttpClient by lazy {
    httpClient.newBuilder().callTimeout(110, TimeUnit.SECONDS).readTimeout(100, TimeUnit.SECONDS).build()
}

internal fun qwenEndpoint(baseUrl: String): HttpUrl? {
    val url = baseUrl.toHttpUrlOrNull() ?: return null
    if (!url.isHttps || url.port != 443 || url.username.isNotEmpty() || url.password.isNotEmpty() ||
        url.query != null || url.fragment != null || url.encodedPath.trimEnd('/') != QWEN_BASE_PATH ||
        (url.host !in QWEN_LEGACY_HOSTS && !QWEN_WORKSPACE_HOST.matches(url.host))
    ) return null
    return url.newBuilder().encodedPath("$QWEN_BASE_PATH/chat/completions").build()
}

private fun readReply(response: Response): ReplyResult {
    if (!response.isSuccessful) return httpFailure(response)
    val source = response.body?.source() ?: return ReplyResult.Failure(ReplyFailureCode.INVALID_RESPONSE)
    if (source.request(MAX_RESPONSE_BYTES + 1)) return ReplyResult.Failure(ReplyFailureCode.INVALID_RESPONSE)
    val payload = JSONObject(source.readUtf8())
    val counts = payload.optJSONObject("usage")
    val input = counts?.optLong("prompt_tokens", -1) ?: -1L
    val output = counts?.optLong("completion_tokens", -1) ?: -1L
    val usage = if (input >= 0 && output >= 0) TokenUsage(input, output) else null
    val choice = payload.optJSONArray("choices")?.optJSONObject(0)
        ?: return ReplyResult.Failure(ReplyFailureCode.INVALID_RESPONSE, usage = usage)
    return when (choice.opt("finish_reason")) {
        "stop" -> {
            val message = choice.optJSONObject("message")
                ?: return ReplyResult.Failure(ReplyFailureCode.INVALID_RESPONSE, usage = usage)
            val text = message.opt("content")
            when (text) {
                null, JSONObject.NULL -> ReplyResult.Failure(ReplyFailureCode.EMPTY_DRAFT, usage = usage)
                is String -> draftFrom(text, usage = usage)
                else -> ReplyResult.Failure(ReplyFailureCode.INVALID_RESPONSE, usage = usage)
            }
        }
        "length" -> ReplyResult.Failure(ReplyFailureCode.INCOMPLETE_DRAFT, usage = usage)
        "content_filter" -> ReplyResult.Failure(ReplyFailureCode.CONTENT_BLOCKED, usage = usage)
        else -> ReplyResult.Failure(ReplyFailureCode.INVALID_RESPONSE, usage = usage)
    }
}

private fun httpFailure(response: Response): ReplyResult.Failure {
    val status = response.code
    val code = when (status) {
        401 -> ReplyFailureCode.AUTHENTICATION
        402 -> ReplyFailureCode.BILLING
        403 -> ReplyFailureCode.PERMISSION_DENIED
        404 -> ReplyFailureCode.NOT_CONFIGURED
        408, 504 -> ReplyFailureCode.TIMEOUT
        413 -> ReplyFailureCode.CONTEXT_TOO_LARGE
        429 -> ReplyFailureCode.RATE_LIMITED
        in 500..599 -> ReplyFailureCode.SERVICE_UNAVAILABLE
        400, 422 -> classifyRequestError(response.peekBody(8_192).string())
        else -> ReplyFailureCode.REQUEST_REJECTED
    }
    return ReplyResult.Failure(code, status)
}

private fun classifyRequestError(body: String): ReplyFailureCode {
    val json = try {
        JSONObject(body)
    } catch (_: JSONException) {
        return ReplyFailureCode.REQUEST_REJECTED
    }
    val error = json.optJSONObject("error") ?: json
    val code = error.optString("code").lowercase(Locale.ROOT)
    if (code in setOf("datainspectionfailed", "data_inspection_failed", "content_filter", "content_policy_violation")) {
        return ReplyFailureCode.CONTENT_BLOCKED
    }
    val message = error.optString("message").lowercase(Locale.ROOT)
    return if (code == "context_length_exceeded" ||
        "range of input length should be" in message ||
        "must be smaller than max_model_seq_len" in message ||
        "maximum context length" in message ||
        "maximum number of tokens" in message && "exceed" in message
    ) ReplyFailureCode.CONTEXT_TOO_LARGE else ReplyFailureCode.REQUEST_REJECTED
}

internal fun networkFailure(error: IOException): ReplyResult.Failure = ReplyResult.Failure(
    if (error is InterruptedIOException) ReplyFailureCode.TIMEOUT else ReplyFailureCode.NETWORK,
)
