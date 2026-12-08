package com.replyassist

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import com.replyassist.generation.GeminiCheck
import com.replyassist.generation.ModelUse
import com.replyassist.generation.StewardDataStatus
import com.replyassist.generation.displayName
import com.replyassist.generation.presets
import com.replyassist.reply.ReplyService
import java.time.LocalDate

@Composable
internal fun StewardScreen(
    model: ReplyViewModel,
    data: StewardDataStatus,
    openModelSettings: () -> Unit,
    configure: (ReplyService) -> Unit,
    importBackup: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val focus = LocalFocusManager.current
    val timeline = rememberLazyListState()
    var question by rememberSaveable { mutableStateOf("") }
    val backupPicker = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/zip")) {
        if (it != null) model.exportBackup(it)
    }
    LifecycleResumeEffect(Unit) {
        model.refreshStewardNetwork()
        onPauseOrDispose { }
    }
    LaunchedEffect(model.stewardTurns.lastOrNull()) {
        if (model.stewardTurns.isNotEmpty()) timeline.scrollToItem(model.stewardTurns.size + 2)
    }
    Column(modifier) {
        LazyColumn(
            modifier = Modifier.weight(1f).fillMaxWidth(),
            state = timeline,
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            item {
                Card(Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                        Text("应用状态", style = MaterialTheme.typography.titleMedium)
                        Text("${data.contacts} 个联系人 · ${data.messages} 条历史消息 · ${data.drafts} 个草稿")
                        Text("版本 ${model.appVersion} · ${model.stewardNetwork.summary}", style = MaterialTheme.typography.bodySmall)
                        TextButton(onClick = { openNetworkSettings(context) }) { Text("系统网络设置") }
                    }
                }
            }
            item { StewardModels(model, openModelSettings, configure) }
            item {
                Card(Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                        Text("文件管理", style = MaterialTheme.typography.titleMedium)
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            val busy = model.importState.busy || model.exportingBackup
                            FilledTonalButton(enabled = !busy, onClick = importBackup, shape = MaterialTheme.shapes.medium) {
                                Text("导入 ZIP")
                            }
                            TextButton(
                                enabled = !busy,
                                onClick = { backupPicker.launch("ReplyAssist-${LocalDate.now()}.wxreply.zip") },
                            ) { Text("导出备份") }
                        }
                        if (model.importState.busy || model.exportingBackup) LinearProgressIndicator(Modifier.fillMaxWidth())
                        model.backupFeedback?.let { Text(it) }
                        model.importState.error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                        model.importState.report?.let { report ->
                            Text("导入 ${report.importedWorkspaces} 个工作区 · 新增 ${report.newMessages} 条 · 重复 ${report.duplicateMessages} 条")
                            if (report.expiredManualMessages > 0) Text("已作废 ${report.expiredManualMessages} 条手动补录")
                            if (report.failedWorkspaces > 0 || report.malformedRows > 0) {
                                Text("${report.failedWorkspaces} 个工作区失败 · ${report.malformedRows} 行未导入")
                                report.issues.take(3).forEach { Text(it, style = MaterialTheme.typography.bodySmall) }
                            }
                        }
                    }
                }
            }
            items(model.stewardTurns) { turn ->
                SelectionContainer {
                    Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
                        Text(turn.question, color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.titleSmall)
                        Text(turn.answer, style = MaterialTheme.typography.bodyMedium)
                    }
                }
            }
        }
        HorizontalDivider()
        Column(Modifier.fillMaxWidth().padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            if (model.modelKeys[ReplyService.DEEPSEEK] != true) {
                TextButton(onClick = { configure(ReplyService.DEEPSEEK) }) { Text("配置 DeepSeek") }
            }
            if (model.stewardPending) LinearProgressIndicator(Modifier.fillMaxWidth())
            model.stewardFeedback?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
            Row(verticalAlignment = Alignment.Bottom, horizontalArrangement = Arrangement.spacedBy(7.dp)) {
                OutlinedTextField(
                    value = question,
                    onValueChange = { question = it },
                    enabled = !model.stewardPending,
                    modifier = Modifier.weight(1f),
                    placeholder = { Text("问管家，例如导入失败怎么处理") },
                    maxLines = 3,
                )
                Button(
                    shape = MaterialTheme.shapes.medium,
                    enabled = question.isNotBlank() && !model.stewardPending,
                    onClick = {
                        focus.clearFocus()
                        if (model.modelKeys[ReplyService.DEEPSEEK] == true) {
                            model.askSteward(question, data)
                            question = ""
                        } else {
                            configure(ReplyService.DEEPSEEK)
                        }
                    },
                ) { Text("问管家") }
            }
        }
    }
}

@Composable
private fun StewardModels(model: ReplyViewModel, openSettings: () -> Unit, configure: (ReplyService) -> Unit) {
    var service by rememberSaveable { mutableStateOf(model.modelFor(ModelUse.DRAFT).service) }
    val configured = model.modelKeys[service] == true
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
            Text("模型与连接", style = MaterialTheme.typography.titleMedium)
            ModelUse.entries.forEach { use ->
                val selection = model.modelFor(use)
                Text("${use.label} · ${selection.service.displayName} · ${selection.model}")
            }
            SettingsDropdown("检测厂商 · ${service.displayName}", ReplyService.entries, ReplyService::displayName, true) {
                service = it
            }
            val keyStatus = if (configured) "密钥已保存" else "未配置密钥"
            Text("${model.configuredModel(service).model} · $keyStatus", style = MaterialTheme.typography.bodySmall)
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                FilledTonalButton(
                    shape = MaterialTheme.shapes.medium,
                    onClick = { model.testModel(service) },
                    enabled = configured && model.testingProvider == null && !model.modelSettingsBusy,
                ) { Text("测试生成") }
                TextButton(onClick = { configure(service) }, enabled = !model.modelSettingsBusy) { Text("配置厂商") }
                TextButton(onClick = openSettings) { Text("模型设置") }
            }
            if (model.testingProvider == service) LinearProgressIndicator(Modifier.fillMaxWidth())
            model.modelTestDescription(service)?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
            if (service == ReplyService.GEMINI) GeminiModelLookup(model)
            model.modelSettingsError?.let { Text(it, color = MaterialTheme.colorScheme.error) }
        }
    }
}

@Composable
private fun GeminiModelLookup(model: ReplyViewModel) {
    TextButton(onClick = model::diagnoseGemini, enabled = !model.diagnosingGemini && !model.modelSettingsBusy) {
        Text("查询 Gemini 型号")
    }
    if (model.diagnosingGemini) LinearProgressIndicator(Modifier.fillMaxWidth())
    val diagnosis = model.geminiDiagnosis ?: return
    Text(diagnosis.description)
    val suffix = diagnosis.httpStatus?.let { " · HTTP $it" }.orEmpty()
    Text(diagnosis.network.summary + suffix, style = MaterialTheme.typography.bodySmall)
    if (diagnosis.check == GeminiCheck.READY || diagnosis.check == GeminiCheck.MODEL_UNAVAILABLE) {
        val choices = (ReplyService.GEMINI.presets + diagnosis.availableModels.filter {
            "image" !in it && "tts" !in it && "live" !in it
        }).distinct().filter { it in diagnosis.availableModels }.take(3)
        choices.forEach { id ->
            TextButton(enabled = !model.modelSettingsBusy, onClick = { model.useDetectedGeminiModel(id) }) {
                Text("切换到 $id")
            }
        }
    }
}

private fun openNetworkSettings(context: Context) {
    val action = if (Build.VERSION.SDK_INT >= 29) Settings.Panel.ACTION_INTERNET_CONNECTIVITY else Settings.ACTION_WIRELESS_SETTINGS
    try {
        context.startActivity(Intent(action))
    } catch (_: ActivityNotFoundException) {
        context.startActivity(Intent(Settings.ACTION_SETTINGS))
    }
}
