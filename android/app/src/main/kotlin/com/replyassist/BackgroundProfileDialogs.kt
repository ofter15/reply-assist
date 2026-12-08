package com.replyassist

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedCard
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.replyassist.data.ContactSummary
import com.replyassist.data.ProfileVersion
import com.replyassist.generation.backgroundModels
import com.replyassist.generation.displayName
import com.replyassist.reply.ReplyService
import com.replyassist.reply.readContactProfile
import com.replyassist.reply.readPersonalProfile
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

@Composable
internal fun GenerateBackgroundDialog(
    model: ReplyViewModel,
    contacts: List<ContactSummary>,
    configure: (ReplyService) -> Unit,
    close: () -> Unit,
) {
    var selectedModel by rememberSaveable { mutableStateOf(backgroundModels.first().model) }
    var personal by rememberSaveable { mutableStateOf(true) }
    var selectedContact by rememberSaveable { mutableStateOf<String?>(null) }
    val selection = backgroundModels.first { it.model == selectedModel }
    val available = contacts.filter { it.messageCount > 0 }
    val contact = available.find { it.id == selectedContact }
    val busy = model.generatingBackground
    val hasKey = model.modelKeys[selection.service] == true
    AlertDialog(
        onDismissRequest = { if (!busy) close() },
        title = { Text("生成背景资料") },
        text = {
            LazyColumn(Modifier.heightIn(max = 440.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                item {
                    Column(Modifier.selectableGroup()) {
                        Text("建档模型", style = MaterialTheme.typography.titleSmall)
                        for (candidate in backgroundModels) {
                            val selected = candidate == selection
                            Row(
                                Modifier.fillMaxWidth().selectable(
                                    selected = selected, enabled = !busy, role = Role.RadioButton,
                                    onClick = {
                                        selectedModel = candidate.model
                                        model.clearBackgroundFeedback()
                                    },
                                ).heightIn(min = 48.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                RadioButton(selected, onClick = null, enabled = !busy)
                                Text(candidate.model, Modifier.padding(start = 10.dp))
                            }
                        }
                    }
                }
                item {
                    val scopes = listOf("我的基础资料", "联系人专属档案")
                    SettingsDropdown(scopes[if (personal) 0 else 1], scopes, { it }, !busy) {
                        personal = it == scopes.first()
                        model.clearBackgroundFeedback()
                    }
                }
                if (!personal) item {
                    SettingsDropdown(contact?.contactName ?: "选择有历史记录的联系人", available, { it.contactName },
                        !busy && available.isNotEmpty()) {
                        selectedContact = it.id
                        model.clearBackgroundFeedback()
                    }
                }
                item {
                    Text(
                        if (personal) "从最多 12 位有历史记录的联系人中分时段抽取，最多参考 1200 条文字消息。"
                        else "仅从所选联系人的对话中分时段抽取，最多参考 1200 条文字消息。",
                    )
                    Text("生成时会将抽取的文字发给所选模型。结果另存一套资料，待你确认后启用。")
                }
                if (!hasKey) item {
                    TextButton(enabled = !busy, onClick = { configure(selection.service) }) {
                        Text("配置 ${selection.service.displayName} API Key")
                    }
                }
                if (busy) item { LinearProgressIndicator(Modifier.fillMaxWidth()) }
                model.backgroundFeedback?.let { item { Text(it) } }
            }
        },
        confirmButton = {
            TextButton(
                enabled = !busy && !model.importState.busy && hasKey &&
                    (if (personal) available.isNotEmpty() else contact != null),
                onClick = { model.generateBackground(selection, if (personal) null else contact?.id) },
            ) { Text(if (busy) "生成中…" else "生成") }
        },
        dismissButton = { TextButton(enabled = !busy, onClick = close) { Text("关闭") } },
    )
}

@Composable
internal fun ProfileVersionsDialog(
    title: String,
    model: ReplyViewModel,
    workspaceId: String?,
    close: () -> Unit,
    editOriginal: @Composable (back: () -> Unit) -> Unit,
) {
    val versions by remember(model, workspaceId) { model.profileVersions(workspaceId) }
        .collectAsStateWithLifecycle(initialValue = emptyList())
    val scope = rememberCoroutineScope()
    var editOriginalOpen by rememberSaveable(workspaceId) { mutableStateOf(false) }
    var editing by rememberSaveable(workspaceId) { mutableStateOf<Long?>(null) }
    var deleting by remember(workspaceId) { mutableStateOf<ProfileVersion?>(null) }
    var busy by remember(workspaceId) { mutableStateOf(false) }
    var error by remember(workspaceId) { mutableStateOf<String?>(null) }
    fun change(action: suspend () -> Unit) {
        if (busy) return
        busy = true
        error = null
        scope.launch {
            try {
                action()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                error = "资料变更失败，请重试。"
            } finally {
                busy = false
            }
        }
    }
    if (editOriginalOpen) {
        editOriginal { editOriginalOpen = false }
        return
    }
    versions.firstOrNull { it.id == editing }?.let { version ->
        val fields = remember(version.profile, workspaceId) {
            if (workspaceId == null) readPersonalProfile(version.profile).fields()
            else readContactProfile(version.profile).fields()
        }
        ProfileEditor(
            "$title · 资料${version.number}", fields, busy,
            error = error, evidence = version.evidence,
            close = { editing = null; error = null },
            save = { values -> change {
                model.updateProfileVersion(workspaceId, version.id, values)
                editing = null
            } },
        )
        return
    }
    val originalActive = versions.none(ProfileVersion::active)
    AlertDialog(
        onDismissRequest = { if (!busy && deleting == null) close() },
        title = { Text(title) },
        text = {
            LazyColumn(Modifier.heightIn(max = 420.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                item {
                    ProfileVersionCard(
                        title = "资料1（原有）",
                        active = originalActive,
                        busy = busy,
                        edit = { editOriginalOpen = true },
                        activate = { change { model.selectProfileVersion(workspaceId, 0) } },
                    )
                }
                items(versions, key = ProfileVersion::id) { version ->
                    ProfileVersionCard(
                        title = "资料${version.number}",
                        modelName = version.model,
                        active = version.active,
                        busy = busy,
                        edit = { editing = version.id },
                        activate = { change { model.selectProfileVersion(workspaceId, version.id) } },
                        delete = { deleting = version },
                    )
                }
                error?.let { item { Text(it, color = MaterialTheme.colorScheme.error) } }
            }
        },
        confirmButton = { TextButton(enabled = !busy, onClick = close) { Text("关闭") } },
    )
    deleting?.let { version ->
        AlertDialog(
            onDismissRequest = { if (!busy) deleting = null },
            title = { Text("删除资料${version.number}？") },
            text = { Text(if (version.active) "删除后将恢复使用资料1。" else "仅删除这一套生成的资料。") },
            confirmButton = { TextButton(enabled = !busy, onClick = { change {
                model.deleteProfileVersion(workspaceId, version.id)
                deleting = null
            } }) { Text("删除") } },
            dismissButton = { TextButton(enabled = !busy, onClick = { deleting = null }) { Text("取消") } },
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ProfileVersionCard(
    title: String,
    active: Boolean,
    busy: Boolean,
    edit: () -> Unit,
    activate: () -> Unit,
    modelName: String? = null,
    delete: (() -> Unit)? = null,
) {
    val colors = MaterialTheme.colorScheme
    OutlinedCard(
        modifier = Modifier.fillMaxWidth(),
        border = BorderStroke(1.dp, if (active) colors.primary else colors.outlineVariant),
        colors = CardDefaults.outlinedCardColors(
            containerColor = if (active) colors.surfaceContainerHighest else colors.surfaceContainer,
        ),
    ) {
        Column(Modifier.fillMaxWidth().padding(start = 12.dp, end = 12.dp, top = 12.dp, bottom = 4.dp)) {
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(title, Modifier.weight(1f), style = MaterialTheme.typography.titleSmall)
                if (active) Text("使用中", style = MaterialTheme.typography.labelMedium, color = colors.primary)
            }
            if (modelName != null) {
                Text(modelName, Modifier.padding(top = 4.dp), style = MaterialTheme.typography.bodySmall,
                    color = colors.onSurfaceVariant)
            }
            val buttonPadding = PaddingValues(horizontal = 6.dp)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                TextButton(enabled = !busy, onClick = edit, contentPadding = buttonPadding) { Text("查看和编辑") }
                if (!active) TextButton(enabled = !busy, onClick = activate, contentPadding = buttonPadding) { Text("使用这套") }
                if (delete != null) TextButton(enabled = !busy, onClick = delete, contentPadding = buttonPadding) { Text("删除") }
            }
        }
    }
}
