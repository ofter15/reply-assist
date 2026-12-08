package com.replyassist

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.AlertDialog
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
import androidx.compose.ui.unit.dp
import com.replyassist.data.ProfileChange
import com.replyassist.reply.PROFILE_FIELD_LIMIT
import com.replyassist.reply.profileLabels

@Composable
internal fun ProfileEditor(
    title: String,
    fields: Map<String, String>,
    busy: Boolean,
    canSave: Boolean = true,
    primaryFields: List<String> = fields.keys.toList(),
    error: String? = null,
    evidence: String = "",
    close: () -> Unit,
    save: (Map<String, String>) -> Unit,
) {
    var values by remember(fields) { mutableStateOf(fields) }
    var expanded by remember { mutableStateOf(false) }
    var evidenceOpen by remember { mutableStateOf(false) }
    AlertDialog(
        onDismissRequest = { if (!busy) close() },
        title = { Text(title) },
        text = {
            LazyColumn(Modifier.heightIn(max = 440.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                if ("facts" in fields) {
                    item { Text("没有聊天历史时，AI 也会参考这里的说话习惯。个人信息只填你愿意在聊天中提到的内容。") }
                }
                val additional = fields.keys.filterNot(primaryFields::contains)
                val visible = if (expanded) primaryFields + additional else primaryFields
                items(visible, key = { it }) { field ->
                    OutlinedTextField(
                        value = values.getValue(field),
                        onValueChange = { if (it.length <= PROFILE_FIELD_LIMIT) values = values + (field to it) },
                        modifier = Modifier.fillMaxWidth(),
                        label = { Text(profileLabels.getValue(field)) },
                        supportingText = when (field) {
                            "goal" -> ({ Text("例如慢慢熟悉、有机会约见、保持联系或礼貌保持距离。") })
                            "memories" -> ({ Text("每行记录一件事，生成时按当前话题选取。") })
                            else -> null
                        },
                        minLines = 2,
                        maxLines = 4,
                        enabled = !busy,
                    )
                }
                if (additional.isNotEmpty()) {
                    item {
                        TextButton(onClick = { expanded = !expanded }) {
                            Text(if (expanded) "收起详细资料" else "展开详细资料")
                        }
                    }
                }
                if (evidence.isNotBlank()) {
                    item {
                        TextButton(onClick = { evidenceOpen = !evidenceOpen }) {
                            Text(if (evidenceOpen) "收起生成依据" else "查看生成依据")
                        }
                        if (evidenceOpen) SelectionContainer {
                            Text(evidence, style = MaterialTheme.typography.bodySmall)
                        }
                    }
                }
                error?.let { item { Text(it, color = MaterialTheme.colorScheme.error) } }
            }
        },
        confirmButton = { TextButton(enabled = !busy && canSave, onClick = { save(values) }) { Text("保存") } },
        dismissButton = { TextButton(enabled = !busy, onClick = close) { Text("取消") } },
    )
}

@Composable
internal fun ProfileImportPreview(changes: List<ProfileChange>, decide: (Boolean) -> Unit) {
    AlertDialog(
        onDismissRequest = { decide(false) },
        title = { Text("核对导入档案") },
        text = {
            LazyColumn(Modifier.heightIn(max = 420.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                item { Text("导入会补充空白字段。手机上已有的档案内容和关系目标优先保留。") }
                items(changes) { change ->
                    Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                        Text("${change.target} · ${profileLabels.getValue(change.field)}", style = MaterialTheme.typography.titleSmall)
                        if (change.current.isNotBlank()) Text("保留本机 · ${change.current.preview()}")
                        Text("包内内容 · ${change.incoming.preview()}")
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = { decide(true) }) { Text("确认导入") } },
        dismissButton = { TextButton(onClick = { decide(false) }) { Text("取消") } },
    )
}

private fun String.preview(): String = if (length > 240) take(240) + "…" else this
