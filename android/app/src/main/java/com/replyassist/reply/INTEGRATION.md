# Android 回复模块联调

## 调用入口

在 ViewModel 的协程里调用 `ReplyGenerator.generate(service, request)`。把 UI 当前选择映射为 `ReplyService.GEMINI`、`QWEN` 或 `DEEPSEEK`。生成器只调用所选服务，失败时由 UI 决定是否提示用户手动重试。离开当前工作区、切换服务或发起新一轮生成时，取消旧任务，避免上一轮结果覆盖当前草稿。

- `ReplyResult.Draft.text` 可填到编辑框。保留 UI 的编辑与保存流程。
- `ReplyResult.Failure.code` 用于本地化提示，`code.retryable` 用于提示是否重试。千问和 DeepSeek 的非成功 HTTP 响应附带 `httpStatus`。可诊断字段只有服务枚举、错误代码和可选 HTTP 状态。
- 用户取消以协程取消传递。网络超时会返回 `TIMEOUT`。

### 数据来源与上下文

- `ReplyRequest` 默认是 `LOCAL_IMPORT`，生成入口会返回 `LOCAL_DATA_ONLY`。配置界面说明发送范围后，用户主动发起的云端生成请求使用 `USER_APPROVED`。测试中独立编写的虚构对话使用 `SYNTHETIC`。
- 从同一工作区快照取得 `workspaceId`、当前 `conversationId`、长期方向和当轮意图。最近消息和示例均按从旧到新传入。当前 `ReplyDao.recentMessages` 按降序返回，适配时需要反转。按可信的本方账号身份映射 `SELF` 和 `OTHER`，再使用工作区对应的会话标识。
- `SentReplyExample` 由已确认发送的历史回复及它对应的来信构造。`WorkspaceEntity.draft` 是编辑态内容，请保存在草稿流程里。若还无法验证本方身份或示例配对，可留空 `sentExamples`。
- App 在本地按联系人检索全部导入记录，优先保留双方、近期和话题相关片段。回复请求保留至多两组真实回复样例。请求附有导入总条数与实际选入的双方条数。
- 系统指令和序列化后的上下文合计最多 12,000 UTF-8 字节，图片和服务封装另计。方向、意图和每条历史字段均有截取上限。角色保留在上下文 JSON 中，历史正文通过 JSON 字符串传入。请求包含的正文、密钥、请求对象和底层异常均应远离应用日志、崩溃附加信息与网络调试拦截器。

## Android 接线

模块沿用当前工程的 JDK 17、Kotlin 2.2.10、`compileSdk = 36` 和 `minSdk = 26`，使用 Android 的 `org.json`。可在 `app` 级 Gradle 文件显式声明以下依赖，启用联网的构建还需要在清单中声明 `android.permission.INTERNET`。

```kotlin
implementation(platform("com.google.firebase:firebase-bom:35.2.0"))
implementation("com.google.firebase:firebase-ai")
implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.10.2")
implementation("com.squareup.okhttp3:okhttp:4.12.0")
```

- Gemini 走 Firebase AI Logic 的 Gemini Developer API。联调构建使用匹配 Android `applicationId` 的 Firebase 项目配置，通过 `com.google.gms.google-services` 插件接入对应的 `app/google-services.json`，或在应用启动时显式初始化匹配的默认 `FirebaseApp`。在 Firebase 控制台启用对应后端，使用该项目可用的 Gemini 模型 ID。按环境安装 Firebase App Check 提供方，已配置重放保护时传入 `useLimitedUseAppCheckTokens = true`。Gemini API 密钥由 Firebase 项目管理。使用公开发布的 Firebase 依赖，源码调试版 SDK 会启用 HTTP 日志。[Firebase AI Logic Android 接入](https://firebase.google.com/docs/ai-logic/get-started) · [Firebase App Check](https://firebase.google.com/docs/ai-logic/app-check)
- 千问通过 `QwenReplySettings` 接收模型、临时密钥与同区域 HTTPS Base URL。默认北京公共地址，可配置百炼专属工作空间域名。模块附加 `/chat/completions`。`disableThinking` 默认传 `enable_thinking: false`，仅在模型需要省略此厂商字段时设为 `false`。[百炼 OpenAI 兼容接口](https://www.alibabacloud.com/help/en/model-studio/compatibility-of-openai-with-dashscope) · [千问 Chat Completions 参数](https://docs.modelstudio.console.alibabacloud.com/en/model-studio/qwen-api-via-openai-chat-completions)
- DeepSeek 使用官方 `https://api.deepseek.com/chat/completions`，默认 `deepseek-flash`，请求关闭思考模式。千问和 DeepSeek 的密钥通过各自的设置回调于运行时读取。联调使用测试账号的密钥，由 Android 层通过本地受控输入提供。密钥应保留在本地配置或运行时凭据存储中。[DeepSeek 快速开始](https://api-docs.deepseek.com/) · [思考模式参数](https://api-docs.deepseek.com/guides/thinking_mode/)

```kotlin
val cloud = createCloudReplyGenerator(
    geminiModel = { settings.geminiModel() },
    qwenSettings = { settings.qwenReplySettings() },
    deepSeekSettings = { settings.deepSeekReplySettings() },
    useLimitedUseAppCheckTokens = appCheckUsesReplayProtection,
)
```

设置回调由 Android 层实现。未配置的服务可返回 `null`，用户选中后会得到 `NOT_CONFIGURED`。回调应快速返回当前设置快照。

## 复用验证

下面的 `suspend` 检查可以放进 Android instrumentation 测试或调试入口。独立 JVM 测试可用 AOSP `org.json` 实现替代 Android 本地单元测试的桩。

```kotlin
suspend fun verifyReplyRouting() {
    var calls = 0
    val generator = ReplyGenerator(mapOf(ReplyService.GEMINI to ReplyProvider { prompt ->
        calls++
        val recent = org.json.JSONObject(prompt.contextJson).getJSONArray("recentConversation")
        check(recent.length() == 1 && recent.getJSONObject(0).getBoolean("replyTarget"))
        ReplyResult.Draft("周六下午可以。")
    }))
    val messages = listOf(
        ReplyMessage("fixture", "demo", ReplyMessageRole.OTHER, "周六去北岸展馆吗？"),
        ReplyMessage("other-fixture", "demo", ReplyMessageRole.OTHER, "这里只是虚构的其他工作区。"),
    )
    val local = ReplyRequest("fixture", "demo", messages)
    val synthetic = ReplyRequest("fixture", "demo", messages, origin = ReplyDataOrigin.SYNTHETIC)
    check((generator.generate(ReplyService.GEMINI, local) as ReplyResult.Failure).code == ReplyFailureCode.LOCAL_DATA_ONLY)
    check((generator.generate(ReplyService.QWEN, synthetic) as ReplyResult.Failure).code == ReplyFailureCode.NOT_CONFIGURED)
    check(calls == 0)
    check((generator.generate(ReplyService.GEMINI, synthetic) as ReplyResult.Draft).text == "周六下午可以。")
    check(calls == 1)
}
```

Gradle 与 UI 接线后，在安装包上逐一选择服务并传入独立虚构数据，核对可编辑草稿、缺配置提示、取消后界面状态及日志输出。Gemini 验证依赖 Firebase 项目、模型和 App Check 配置，千问与 DeepSeek 验证依赖各自的测试凭据和网络可达性。
