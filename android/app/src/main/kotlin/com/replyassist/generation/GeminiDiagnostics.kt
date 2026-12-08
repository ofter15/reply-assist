package com.replyassist.generation

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import java.io.IOException
import java.io.InterruptedIOException
import java.net.UnknownHostException
import java.util.Locale
import java.util.concurrent.TimeUnit
import javax.net.ssl.SSLException
import okhttp3.Call
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONException
import org.json.JSONObject

internal enum class GeminiCheck {
    NO_NETWORK, DNS, TLS, TIMEOUT, CONNECT, MISSING_KEY, KEY_ACCESS, REGION_OR_BILLING, QUOTA,
    SERVICE, RESPONSE, MODEL_UNAVAILABLE, READY,
}

internal data class PhoneNetwork(val connected: Boolean, val summary: String)

internal data class GeminiDiagnosis(
    val check: GeminiCheck,
    val network: PhoneNetwork,
    val model: String,
    val httpStatus: Int? = null,
    val availableModels: List<String> = emptyList(),
) {
    val description: String get() = when (check) {
        GeminiCheck.NO_NETWORK -> "手机当前没有可用网络。"
        GeminiCheck.DNS -> "手机无法解析 Gemini API 域名。检查当前网络或私人 DNS 设置。"
        GeminiCheck.TLS -> "无法建立到 Google 的安全连接。检查手机日期与时间、网络登录页和证书设置。"
        GeminiCheck.TIMEOUT -> "连接 Gemini API 超时。可以切换 Wi-Fi 或移动数据后重试。"
        GeminiCheck.CONNECT -> "手机未能连接到 Gemini API。可以在系统网络设置中检查当前连接。"
        GeminiCheck.MISSING_KEY -> "已收到 Google API 的 HTTPS 响应。填写 Gemini API Key 后可继续校验。"
        GeminiCheck.KEY_ACCESS -> "Google 拒绝了密钥或项目权限。请检查 Key 是否有效、是否允许调用 Gemini API。"
        GeminiCheck.REGION_OR_BILLING -> "Google 返回了地区或结算限制。请核对 Gemini API 支持地区和项目结算状态。"
        GeminiCheck.QUOTA -> "Google 的请求频率、额度或配额受到限制。请检查项目配额。"
        GeminiCheck.SERVICE -> "Google 服务暂时异常，请稍后重试。"
        GeminiCheck.RESPONSE -> "Google 返回了异常响应。可查看 HTTP 状态，再让管家帮你排查。"
        GeminiCheck.MODEL_UNAVAILABLE -> "密钥可以列出模型，当前型号未出现在可生成文本的结果中。"
        GeminiCheck.READY -> "连接和密钥校验通过，当前型号可在 Gemini API 中查询。"
    }
}

internal fun readPhoneNetwork(context: Context): PhoneNetwork {
    val manager = context.getSystemService(ConnectivityManager::class.java)
    val capabilities = manager?.getNetworkCapabilities(manager.activeNetwork)
        ?: return PhoneNetwork(false, "未连接")
    val transport = when {
        capabilities.hasTransport(NetworkCapabilities.TRANSPORT_VPN) -> "VPN"
        capabilities.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> "Wi-Fi"
        capabilities.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> "移动数据"
        capabilities.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) -> "以太网"
        else -> "系统网络"
    }
    val validated = capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
    return PhoneNetwork(true, if (validated) "$transport · 系统已验证联网" else "$transport · 系统尚未验证联网")
}

internal class GeminiDiagnostics(private val client: Call.Factory = diagnosticsClient) {
    fun check(network: PhoneNetwork, model: String, key: String?): GeminiDiagnosis {
        fun result(code: GeminiCheck, status: Int? = null, options: List<String> = emptyList()) =
            GeminiDiagnosis(code, network, model, status, options)
        if (!network.connected) return result(GeminiCheck.NO_NETWORK)
        val apiKey = key?.trim().orEmpty()
        if (apiKey.any { it !in '!'..'~' }) return result(GeminiCheck.KEY_ACCESS)
        return try {
            val options = linkedSetOf<String>()
            var pageToken = ""
            repeat(3) {
                val url = listModels.newBuilder().addQueryParameter("pageSize", "150").apply {
                    if (pageToken.isNotEmpty()) addQueryParameter("pageToken", pageToken)
                }.build()
                val request = Request.Builder().url(url).apply {
                    if (apiKey.isNotEmpty()) header("x-goog-api-key", apiKey)
                }.build()
                client.newCall(request).execute().use { response ->
                    val status = response.code
                    if (apiKey.isEmpty() && (response.isSuccessful || status in setOf(400, 401, 403))) {
                        return result(GeminiCheck.MISSING_KEY, status)
                    }
                    if (!response.isSuccessful) {
                        val error = response.peekBody(8_192).string()
                        return result(classifyGeminiError(status, error), status)
                    }
                    val source = response.body?.source() ?: return result(GeminiCheck.RESPONSE, status)
                    if (source.request(524_289)) return result(GeminiCheck.RESPONSE, status)
                    val content = JSONObject(source.readUtf8())
                    val models = content.optJSONArray("models")
                    for (i in 0 until (models?.length() ?: 0)) {
                        val row = models?.optJSONObject(i) ?: continue
                        val id = row.optString("name").removePrefix("models/")
                        val methods = row.optJSONArray("supportedGenerationMethods") ?: continue
                        if (modelId.matches(id) && (0 until methods.length()).any { methods.optString(it) == "generateContent" }) {
                            options.add(id)
                        }
                    }
                    pageToken = content.optString("nextPageToken")
                }
                if (pageToken.isEmpty()) {
                    val available = options.sorted()
                    return result(
                        if (model.removePrefix("models/") in options) GeminiCheck.READY else GeminiCheck.MODEL_UNAVAILABLE,
                        200, available,
                    )
                }
            }
            val status = if (model.removePrefix("models/") in options) GeminiCheck.READY else GeminiCheck.MODEL_UNAVAILABLE
            result(status, 200, options.sorted())
        } catch (_: UnknownHostException) {
            result(GeminiCheck.DNS)
        } catch (_: SSLException) {
            result(GeminiCheck.TLS)
        } catch (_: InterruptedIOException) {
            result(GeminiCheck.TIMEOUT)
        } catch (_: IOException) {
            result(GeminiCheck.CONNECT)
        } catch (_: JSONException) {
            result(GeminiCheck.RESPONSE)
        }
    }
}

internal fun classifyGeminiError(status: Int, body: String): GeminiCheck {
    val details = body.lowercase(Locale.ROOT)
    return when {
        status == 429 -> GeminiCheck.QUOTA
        status in 500..599 -> GeminiCheck.SERVICE
        status == 402 || "billing" in details ||
            ("location" in details || "country" in details || "region" in details) &&
            ("not supported" in details || "not available" in details) -> GeminiCheck.REGION_OR_BILLING
        status == 401 || status == 403 || "api_key_invalid" in details || "api key not valid" in details -> GeminiCheck.KEY_ACCESS
        else -> GeminiCheck.RESPONSE
    }
}

private val modelId = Regex("gemini-[A-Za-z0-9][A-Za-z0-9.-]{0,115}")
private val listModels = "https://generativelanguage.googleapis.com/v1beta/models".toHttpUrl()
private val diagnosticsClient = OkHttpClient.Builder()
    .followRedirects(false).followSslRedirects(false).retryOnConnectionFailure(false)
    .connectTimeout(7, TimeUnit.SECONDS).callTimeout(12, TimeUnit.SECONDS).build()
