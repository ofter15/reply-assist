package com.replyassist

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import com.replyassist.generation.DEFAULT_QWEN_URL
import com.replyassist.generation.ModelSelection
import com.replyassist.generation.ModelUse
import com.replyassist.generation.displayName
import com.replyassist.generation.presets
import com.replyassist.reply.ReplyService
import com.replyassist.reply.qwenEndpoint

@Composable
internal fun ModelSettingsDialog(model: ReplyViewModel, use: ModelUse, fixedService: ReplyService? = null, close: () -> Unit) {
    val initial = if (fixedService == null) model.modelFor(use) else model.configuredModel(fixedService)
    var service by remember { mutableStateOf(initial.service) }
    var modelId by remember { mutableStateOf(initial.model) }
    var baseUrl by remember { mutableStateOf(initial.qwenBaseUrl) }
    var key by remember { mutableStateOf("") }
    val busy = model.modelSettingsBusy
    val url = baseUrl.trim().ifEmpty { DEFAULT_QWEN_URL }
    val validUrl = service != ReplyService.QWEN || qwenEndpoint(url) != null
    val validModel = modelId.trim().matches(Regex("[A-Za-z0-9][A-Za-z0-9._:/-]{0,127}"))
    val validKey = key.trim().all { it in '!'..'~' }
    val configured = model.modelKeys[service] == true
    AlertDialog(
        onDismissRequest = { if (!busy) close() },
        title = { Text(fixedService?.let { "配置 ${it.displayName}" } ?: "${use.label}模型") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (fixedService == null) {
                    SettingsDropdown("厂商 · ${service.displayName}", ReplyService.entries, ReplyService::displayName, !busy) {
                        val selection = model.configuredModel(it)
                        service = it
                        modelId = selection.model
                        baseUrl = selection.qwenBaseUrl
                        key = ""
                        model.clearModelSettingsError()
                    }
                }
                OutlinedTextField(
                    value = modelId,
                    onValueChange = { modelId = it },
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text("模型型号") },
                    enabled = !busy,
                    singleLine = true,
                )
                SettingsDropdown("选择预设型号", service.presets, { it }, !busy) { modelId = it }
                if (service == ReplyService.QWEN) {
                    OutlinedTextField(
                        value = baseUrl,
                        onValueChange = { baseUrl = it },
                        modifier = Modifier.fillMaxWidth(),
                        label = { Text("百炼 API 地址") },
                        supportingText = if (!validUrl) ({ Text("请使用百炼官方兼容接口地址。") }) else null,
                        isError = !validUrl,
                        enabled = !busy,
                        singleLine = true,
                    )
                }
                OutlinedTextField(
                    value = key,
                    onValueChange = { key = it },
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text("API Key") },
                    supportingText = if (configured) ({ Text("此厂商的密钥已保存") }) else null,
                    enabled = !busy,
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                    visualTransformation = PasswordVisualTransformation(),
                )
                Text("${service.displayName} 会收到本次输入、所选图片和你为这次请求选定的聊天历史。")
                if (configured) {
                    TextButton(enabled = !busy, onClick = { model.removeProviderKey(service) }) { Text("移除该厂商密钥") }
                }
                model.modelSettingsError?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            }
        },
        confirmButton = {
            TextButton(
                enabled = !busy && validModel && validUrl && validKey,
                onClick = { model.saveModelSettings(ModelSelection(service, modelId.trim(), url), key, use.takeIf { fixedService == null }, close) },
            ) { Text(if (fixedService == null) "保存并使用" else "保存设置") }
        },
        dismissButton = { TextButton(enabled = !busy, onClick = close) { Text("取消") } },
    )
}

@Composable
internal fun <T> SettingsDropdown(title: String, options: List<T>, label: (T) -> String, enabled: Boolean, pick: (T) -> Unit) {
    var expanded by remember { mutableStateOf(false) }
    Box {
        TextButton(enabled = enabled, onClick = { expanded = true }) { Text(title) }
        DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            options.forEach { option ->
                DropdownMenuItem(text = { Text(label(option)) }, onClick = {
                    expanded = false
                    pick(option)
                })
            }
        }
    }
}
