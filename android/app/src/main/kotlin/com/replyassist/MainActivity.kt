package com.replyassist

import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Context
import android.os.Build
import android.os.Bundle
import android.os.PersistableBundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Shapes
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.VerticalDivider
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.replyassist.data.ContactSummary
import com.replyassist.generation.ModelSelection
import com.replyassist.generation.ModelUse
import com.replyassist.generation.StewardDataStatus
import com.replyassist.reply.ReplyService
import com.replyassist.reply.readContactProfile

private val appCorner = RoundedCornerShape(18.dp)
private val appShapes = Shapes(
    extraSmall = appCorner,
    small = appCorner,
    medium = appCorner,
    large = appCorner,
    extraLarge = appCorner,
)

class MainActivity : ComponentActivity() {
    private val model: ReplyViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            val dark = isSystemInDarkTheme()
            val colors = when {
                Build.VERSION.SDK_INT >= 31 && dark -> dynamicDarkColorScheme(this)
                Build.VERSION.SDK_INT >= 31 -> dynamicLightColorScheme(this)
                dark -> darkColorScheme()
                else -> lightColorScheme()
            }
            MaterialTheme(colorScheme = colors, shapes = appShapes) { ReplyAssist(model) }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
private fun ReplyAssist(model: ReplyViewModel) {
    val editor = model.editor
    val contacts by model.contacts.collectAsStateWithLifecycle(initialValue = emptyList())
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) model.importFile(uri)
    }
    var dialog by remember(editor?.workspace?.id) { mutableStateOf<ChatDialog?>(null) }
    var showModelSettings by remember { mutableStateOf(false) }
    var showAddContact by remember { mutableStateOf(false) }
    var showSteward by rememberSaveable { mutableStateOf(false) }
    var showPersonalProfile by rememberSaveable { mutableStateOf(false) }
    var showBackgroundProfile by rememberSaveable { mutableStateOf(false) }
    var showTokenUsage by rememberSaveable { mutableStateOf(false) }
    var fixedService by remember { mutableStateOf<ReplyService?>(null) }
    var modelUse by rememberSaveable { mutableStateOf(ModelUse.DRAFT) }
    val openModelSettings: (ModelUse) -> Unit = { use ->
        model.clearModelSettingsError()
        fixedService = null
        modelUse = use
        showModelSettings = true
    }
    val configureService: (ReplyService) -> Unit = {
        model.clearModelSettingsError()
        fixedService = it
        showModelSettings = true
    }
    BackHandler(enabled = editor != null || showSteward) {
        if (showSteward) showSteward = false else model.closeWorkspace()
    }
    Scaffold(
        topBar = {
            if (editor == null && !showSteward) {
                FlowRow(
                    Modifier.fillMaxWidth()
                        .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal))
                        .padding(horizontal = 12.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    TextButton(onClick = { showPersonalProfile = true }, enabled = !model.importState.busy) {
                        Text("我的资料")
                    }
                    TextButton(onClick = { showTokenUsage = true }) { Text("Token 用量") }
                    TextButton(onClick = { showSteward = true }, enabled = !model.workspaceLoading) { Text("管家") }
                }
            } else {
                TopAppBar(
                    title = {
                        val title = if (showSteward) "应用管家" else editor?.workspace?.contactName.orEmpty()
                        Text(title, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    },
                    navigationIcon = {
                        TextButton(onClick = {
                            if (showSteward) showSteward = false else model.closeWorkspace()
                        }) { Text("返回") }
                    },
                    actions = {
                        if (!showSteward && editor != null) {
                            WorkspaceQuickActions(editor, model)
                            WorkspaceMenu(editor.busy) { dialog = it }
                        }
                    },
                )
            }
        },
    ) { insets ->
        val content = Modifier.fillMaxSize().padding(insets).imePadding()
        if (showSteward) {
            StewardScreen(
                model,
                data = StewardDataStatus(contacts.size, contacts.sumOf { it.messageCount }, contacts.count { it.hasDraft }),
                openModelSettings = { openModelSettings(ModelUse.DRAFT) },
                configure = configureService,
                importBackup = { picker.launch(arrayOf("*/*")) },
                modifier = content,
            )
        } else if (editor == null) {
            ContactsScreen(
                contacts = contacts,
                importState = model.importState,
                workspaceLoading = model.workspaceLoading,
                listError = model.listError,
                onImport = { picker.launch(arrayOf("*/*")) },
                onAddContact = { showAddContact = true },
                onGenerateProfile = { showBackgroundProfile = true },
                modelFor = model::modelFor,
                onModelSettings = openModelSettings,
                onDismissResult = model::dismissImportResult,
                onContact = model::openWorkspace,
                onTogglePin = model::toggleContactPin,
                modifier = content,
            )
        } else {
            WorkspaceChat(editor, model, openModelSettings, content)
            dialog?.let {
                if (it == ChatDialog.PROFILE) {
                    ProfileVersionsDialog("专属档案", model, editor.workspace.id, close = { dialog = null }) { back ->
                        ProfileEditor(
                            "专属档案 · 资料1",
                            readContactProfile(editor.workspace.profile).fields() + ("goal" to editor.goal),
                            editor.busy,
                            primaryFields = listOf("relationship", "goal"),
                            error = editor.feedback?.takeIf { it == "无法保存专属档案，请重试。" },
                            close = back,
                            save = { fields -> model.saveContactProfile(fields, back) },
                        )
                    }
                } else WorkspaceDialog(it, editor, model) { dialog = null }
            }
        }
    }
    if (showBackgroundProfile && editor == null && !showSteward) GenerateBackgroundDialog(model, contacts, configureService) {
        showBackgroundProfile = false
    }
    if (showModelSettings) ModelSettingsDialog(model, modelUse, fixedService) { showModelSettings = false }
    if (showTokenUsage) TokenUsageDialog(model) { showTokenUsage = false }
    if (showPersonalProfile) ProfileVersionsDialog("我的资料", model, null, close = { showPersonalProfile = false }) { back ->
        ProfileEditor(
            "我的资料 · 资料1", model.personalProfile.fields(), model.savingPersonalProfile,
            canSave = model.personalProfileReady,
            error = model.personalProfileError,
            close = back,
            save = { model.savePersonalProfile(it, back) },
        )
    }
    if (model.profilePreview.isNotEmpty()) ProfileImportPreview(model.profilePreview, model::decideProfileImport)
    if (showAddContact) AddContactDialog(
        add = {
            showAddContact = false
            model.addContact(it)
        },
        close = { showAddContact = false },
    )
}

@Composable
private fun AddContactDialog(add: (String) -> Unit, close: () -> Unit) {
    var name by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = close,
        title = { Text("新增联系人") },
        text = {
            OutlinedTextField(
                value = name,
                onValueChange = { name = it },
                label = { Text("联系人姓名") },
                singleLine = true,
            )
        },
        confirmButton = {
            TextButton(enabled = name.isNotBlank() && name.trim().length <= 80, onClick = { add(name) }) { Text("新增") }
        },
        dismissButton = { TextButton(onClick = close) { Text("取消") } },
    )
}
@Composable
private fun ContactsScreen(
    contacts: List<ContactSummary>,
    importState: ImportState,
    workspaceLoading: Boolean,
    listError: String?,
    onImport: () -> Unit,
    onAddContact: () -> Unit,
    onGenerateProfile: () -> Unit,
    modelFor: (ModelUse) -> ModelSelection,
    onModelSettings: (ModelUse) -> Unit,
    onDismissResult: () -> Unit,
    onContact: (String) -> Unit,
    onTogglePin: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    var search by rememberSaveable { mutableStateOf("") }
    val matching = contacts.filter {
        it.contactName.contains(search, ignoreCase = true) || it.displayName.contains(search, ignoreCase = true) ||
            it.sourceAccountId.contains(search, ignoreCase = true) ||
            it.sourceConversationId.contains(search, ignoreCase = true)
    }
    LazyColumn(
        modifier,
        contentPadding = PaddingValues(start = 20.dp, end = 20.dp, bottom = 24.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                for (use in ModelUse.entries) {
                    Card(onClick = { onModelSettings(use) }, modifier = Modifier.weight(1f)) {
                        Column(Modifier.padding(horizontal = 12.dp, vertical = 10.dp)) {
                            Text(use.label, style = MaterialTheme.typography.titleSmall)
                            Text(
                                modelFor(use).model,
                                style = MaterialTheme.typography.bodySmall,
                                maxLines = 1, overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }
            }
        }
        item {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                ContactActions(importState.busy, workspaceLoading, onImport, onAddContact, onGenerateProfile)
                if (importState.busy || workspaceLoading) LinearProgressIndicator(Modifier.fillMaxWidth())
            }
        }
        importState.report?.takeUnless { importState.dismissed }?.let { report ->
            item {
                ImportResultCard("导入结果", onDismissResult) {
                    Text("成功处理 ${report.importedWorkspaces} 个工作区，其中 ${report.newWorkspaces} 个为新增")
                    Text("新增 ${report.newMessages} 条消息 · 跳过 ${report.duplicateMessages} 条重复消息")
                    if (report.expiredManualMessages > 0) Text("已作废 ${report.expiredManualMessages} 条手动补录")
                    if (report.failedWorkspaces != 0 || report.malformedRows != 0L) {
                        Text("${report.failedWorkspaces} 个工作区失败 · 跳过 ${report.malformedRows} 行无效消息")
                    }
                    report.issues.forEach { Text(it, style = MaterialTheme.typography.bodySmall) }
                    if (report.omittedIssues > 0) Text("另有 ${report.omittedIssues} 项未展开。")
                }
            }
        }
        importState.error?.takeUnless { importState.dismissed }?.let { error ->
            item { ImportResultCard("导入失败", onDismissResult) { Text(error) } }
        }
        listError?.let { error ->
            item { Text(error, color = MaterialTheme.colorScheme.error) }
        }
        if (contacts.isNotEmpty()) {
            item {
                OutlinedTextField(
                    value = search,
                    onValueChange = { search = it },
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text("搜索联系人") },
                    singleLine = true,
                )
            }
        }
        if (contacts.isEmpty()) {
            item { Text("可以直接新增联系人，也可以导入微信聊天记录。", style = MaterialTheme.typography.bodyLarge) }
        } else if (matching.isEmpty()) {
            item { Text("没有匹配的联系人。", style = MaterialTheme.typography.bodyLarge) }
        }
        items(matching, key = ContactSummary::id) { contact ->
            ContactCard(contact, !workspaceLoading && !importState.busy,
                open = { onContact(contact.id) }, togglePin = { onTogglePin(contact.id) })
        }
    }
}

@Composable
private fun ContactActions(
    importing: Boolean,
    loading: Boolean,
    importChat: () -> Unit,
    addContact: () -> Unit,
    generateProfile: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val actions = listOf(
        Triple(if (importing) "正在导入…" else "导入聊天记录", !importing, importChat),
        Triple("新增联系人", !importing && !loading, addContact),
        Triple("生成资料", !importing && !loading, generateProfile),
    )
    Surface(shape = MaterialTheme.shapes.medium, border = BorderStroke(1.dp, colors.outlineVariant), color = colors.surfaceContainer) {
        Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min), verticalAlignment = Alignment.CenterVertically) {
            actions.forEachIndexed { index, (label, enabled, click) ->
                if (index > 0) VerticalDivider(Modifier.fillMaxHeight(), color = colors.outlineVariant)
                val highlighted = index == 0 && enabled
                Box(
                    Modifier.weight(1f).fillMaxHeight().heightIn(min = 48.dp)
                        .background(if (highlighted) colors.primaryContainer else colors.surfaceContainer)
                        .clickable(enabled = enabled, role = Role.Button, onClick = click)
                        .padding(horizontal = 6.dp, vertical = 8.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    val labelColor = when {
                        highlighted -> colors.onPrimaryContainer
                        enabled -> colors.onSurface
                        else -> colors.onSurfaceVariant
                    }
                    Text(label, color = labelColor, textAlign = TextAlign.Center, style = MaterialTheme.typography.labelLarge)
                }
            }
        }
    }
}

@Composable
private fun ContactCard(contact: ContactSummary, enabled: Boolean, open: () -> Unit, togglePin: () -> Unit) {
    val pinned = contact.pinnedAt > 0
    val action = if (pinned) "取消置顶" else "置顶联系人"
    var menuOpen by remember { mutableStateOf(false) }
    val colors = MaterialTheme.colorScheme
    Box(Modifier.fillMaxWidth()) {
        Card(border = if (pinned) BorderStroke(1.dp, colors.outlineVariant) else null,
            modifier = Modifier.fillMaxWidth()) {
            Text(
                contact.contactName,
                modifier = Modifier.fillMaxWidth()
                    .combinedClickable(enabled = enabled, role = Role.Button, onLongClickLabel = action,
                        onLongClick = { menuOpen = true }, onClick = open)
                    .semantics { if (pinned) stateDescription = "已置顶" }
                    .padding(horizontal = 16.dp, vertical = 16.dp),
                style = MaterialTheme.typography.titleMedium,
            )
        }
        DropdownMenu(expanded = menuOpen && enabled, onDismissRequest = { menuOpen = false }) {
            DropdownMenuItem(text = { Text(action) }, onClick = {
                menuOpen = false
                togglePin()
            })
        }
    }
}

@Composable
private fun ImportResultCard(title: String, onDismiss: () -> Unit, content: @Composable () -> Unit) {
    Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.secondaryContainer)) {
        Column(
            Modifier.fillMaxWidth().padding(16.dp).semantics { liveRegion = LiveRegionMode.Polite },
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Text(title, style = MaterialTheme.typography.titleMedium)
            content()
            TextButton(onClick = onDismiss, modifier = Modifier.align(Alignment.End)) { Text("收起") }
        }
    }
}

internal fun copyDraft(context: Context, draft: String) {
    val clipboard = context.getSystemService(ClipboardManager::class.java) ?: return
    val clip = ClipData.newPlainText("回复草稿", draft)
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        clip.description.extras = PersistableBundle().apply {
            putBoolean(ClipDescription.EXTRA_IS_SENSITIVE, true)
        }
    }
    clipboard.setPrimaryClip(clip)
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
        Toast.makeText(context, "草稿已复制", Toast.LENGTH_SHORT).show()
    }
}
