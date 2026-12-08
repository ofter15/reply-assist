package com.replyassist.generation

import com.replyassist.data.BackupReport
import com.replyassist.data.ImportReport
import com.replyassist.reply.ReplyFailureCode
import com.replyassist.reply.ReplyPrompt
import com.replyassist.reply.ReplyService
import org.json.JSONArray
import org.json.JSONObject

internal data class StewardTurn(val question: String, val answer: String)

internal data class StewardDataStatus(val contacts: Int, val messages: Long, val drafts: Int)

internal data class ModelTestResult(val model: String, val failure: ReplyFailureCode? = null, val httpStatus: Int? = null)

internal data class StewardSnapshot(
    val version: String,
    val network: PhoneNetwork,
    val data: StewardDataStatus,
    val activeModels: Map<ModelUse, ModelSelection>,
    val models: Map<ReplyService, ModelSelection>,
    val configuredKeys: Map<ReplyService, Boolean>,
    val tests: Map<ReplyService, ModelTestResult>,
    val gemini: GeminiDiagnosis?,
    val importing: Boolean,
    val importFailed: Boolean,
    val imported: ImportReport?,
    val exporting: Boolean,
    val backupFailed: Boolean,
    val backup: BackupReport?,
    val usage: JSONObject? = null,
)

internal fun stewardPrompt(
    question: String,
    previous: List<StewardTurn>,
    snapshot: StewardSnapshot,
): ReplyPrompt {
    val recent = JSONArray()
    for (turn in previous.takeLast(3)) {
        recent.put(JSONObject().put("question", redactCredentials(turn.question).take(250))
            .put("answer", redactCredentials(turn.answer).take(600)))
    }
    val request = JSONObject()
        .put("currentSituation", situation(snapshot))
        .put("question", redactCredentials(question).take(2000))
        .put("previous", recent)
        .put("officialApiPlatforms", officialPlatforms())
    snapshot.usage?.let { request.put("localTokenUsage", it) }
    return ReplyPrompt(instruction, request.toString(), 900)
}

private fun situation(snapshot: StewardSnapshot): JSONObject {
    val providers = JSONArray()
    for ((service, selection) in snapshot.models) {
        val result = snapshot.tests[service]
        val entry = JSONObject()
            .put("provider", service.displayName)
            .put("model", redactCredentials(selection.model))
            .put("keySaved", snapshot.configuredKeys[service] == true)
            .put("generationTest", when {
                result == null -> "未测试"
                result.failure != null -> result.failure.name
                else -> "通过"
            })
        result?.httpStatus?.let { entry.put("httpStatus", it) }
        providers.put(entry)
    }
    val data = JSONObject()
        .put("contacts", snapshot.data.contacts)
        .put("importedMessages", snapshot.data.messages)
        .put("contactsWithDrafts", snapshot.data.drafts)
    val latestImport = snapshot.imported
    val imports = JSONObject().put("status", when {
        snapshot.importing -> "进行中"
        snapshot.importFailed -> "失败"
        latestImport == null -> "本次启动后尚未导入"
        latestImport.failedWorkspaces > 0 || latestImport.malformedRows > 0 -> "有条目未导入"
        else -> "已完成"
    })
    latestImport?.let {
        imports.put("workspaces", it.importedWorkspaces).put("newMessages", it.newMessages)
            .put("duplicates", it.duplicateMessages).put("failedWorkspaces", it.failedWorkspaces)
            .put("malformedRows", it.malformedRows)
    }
    val backup = JSONObject().put("status", when {
        snapshot.exporting -> "进行中"
        snapshot.backupFailed -> "失败"
        snapshot.backup == null -> "本次启动后尚未导出"
        else -> "已完成"
    })
    snapshot.backup?.let { backup.put("contacts", it.workspaces).put("messages", it.messages) }
    val active = JSONObject()
    for ((use, selection) in snapshot.activeModels) {
        active.put(use.label, JSONObject()
            .put("provider", selection.service.displayName)
            .put("model", redactCredentials(selection.model)))
    }
    val situation = JSONObject().put("appVersion", snapshot.version).put("network", snapshot.network.summary)
        .put("activeModels", active).put("providers", providers)
        .put("localData", data).put("lastImport", imports).put("lastBackup", backup)
    snapshot.gemini?.let {
        val lookup = JSONObject().put("result", it.description)
        it.httpStatus?.let { status -> lookup.put("httpStatus", status) }
        situation.put("geminiModelLookup", lookup)
    }
    return situation
}

internal fun redactCredentials(value: String): String = credentialPattern.replace(value, "[密钥已隐藏]")

private val credentialPattern =
    Regex("""(?i)(?:(?<![A-Za-z0-9_-])(?:sk-|ark-|AIza)[A-Za-z0-9_.-]{12,}|\bBearer\s+[A-Za-z0-9_.-]{12,}|(?:API\s*Key|密钥)\s*[:=：]\s*[A-Za-z0-9_.-]{16,})""")

private val instruction = """
    你是安卓应用「回复助手」的全应用管家，帮助用户了解应用状态、解决问题和找到操作入口。用简明中文，根据问题给出具体步骤。
    问用量或费用时，读取 localTokenUsage。按用户指定的型号和日期汇总输入、输出及次数；没指定日期默认今天。费用字段是 App 已按公开标准单价计算的人民币估算。两端不同则报区间，按未命中缓存估算，未扣除优惠、赠送额度和缓存折扣。没有时段或单次长度明细时，用公开档位区间。只有明确有估价字段的模型才计算金额，部分混合时分开列；本机记录不等于账号账单。缺少所问时间的数据时说明查询覆盖范围，不要拿别的日期顶替。
    用户问 API 官网、控制台或定价时，用 officialApiPlatforms 里对应厂商的完整链接；不要猜网址。价格日期以 pricingCheckedOn 为准。
    currentSituation 是 App 报告的状态，包括版本、网络、各厂商的模型和密钥保存状态、生成测试结果、本机联系人数、消息数、草稿数和本次启动后的导入备份记录。测试未运行就说明尚未验证，密钥已保存也不代表请求能成功。
    管家固定使用 DeepSeek。联系人首页可分别设置「AI 建议」和「回复草稿」的厂商与型号。管家页可以为 DeepSeek、Google Gemini、千问或豆包点击「测试生成」。测试仅发送一条示例消息。Gemini 还可点击「查询 Gemini 型号」，通过官方模型列表检查连接、账号和可用型号。网络问题可用「系统网络设置」。
    联系人首页可新增联系人、编辑「我的资料」。联系人菜单的「专属档案」包含目前的关系、长期方向和可展开的详细资料。聊天页底部「问 AI」用于咨询和开启话题。顶部「历史」可切换问 AI 的范围，全部历史仅在用户选中并提交时交给当前聊天模型。顶部「回法」可调整这次的回复方向，选好后点底部「生成」拟稿，用户在微信手动发送。图片要选择支持图片的型号。
    首页「导入聊天记录」和「新增联系人」右边的「生成资料」可选择模型，用手机历史生成个人基础资料或某个联系人的专属档案。结果是独立版本，由用户在「我的资料」或「专属档案」里查看、启用或删除；原有资料是资料1。你只能指导用户操作这些入口。
    「文件管理」可用安卓系统选择器导入 .wxreply.zip 或导出本机备份。备份包含联系人、已导入文本、关系目标和草稿。恢复时合并消息，新建的工作区恢复目标和草稿。导入异常时参考报告，让用户在本机查看具体错误。
    右侧回复草稿可以点开编辑。用户在微信实际发送后，可以从草稿或联系人菜单的「记录我发的消息」确认保存实际发出的文字。草稿的「重新生成」可以添加一条补充要求。
    你只提供说明和排查步骤。模型配置、网络设置、导入和导出由用户使用对应按钮。你没有删除会话、联系人或聊天记录的权限，也不要提供删除步骤或声称执行过。不要索取 API Key、证书、聊天正文或备份文件。previous 只是先前问答的引用。
""".trimIndent()
