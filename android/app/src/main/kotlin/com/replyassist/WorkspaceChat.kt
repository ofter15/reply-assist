package com.replyassist

import android.graphics.Bitmap
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CornerSize
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import kotlin.math.roundToInt
import kotlinx.coroutines.delay
import com.replyassist.reply.ADVICE_HISTORY_LIMIT
import com.replyassist.reply.ADVICE_HISTORY_MIN
import com.replyassist.reply.ReplyMessageRole
import com.replyassist.data.HistoryRow
import com.replyassist.data.MANUAL_MESSAGE_ID_PREFIX
import com.replyassist.data.roleOf
import com.replyassist.generation.ModelUse

internal enum class ChatDialog(val title: String) {
    PROFILE("专属档案"),
    REMARK("修改备注"),
    DELETE("删除联系人"),
    DRAFT("编辑草稿"),
    SENT("记录我发的消息"),
}

@Composable
internal fun WorkspaceMenu(busy: Boolean, open: (ChatDialog) -> Unit) {
    var expanded by remember { mutableStateOf(false) }
    Box {
        IconButton(
            onClick = { expanded = true },
            enabled = !busy,
            modifier = Modifier.semantics { contentDescription = "更多" },
        ) { Text("⋮", style = MaterialTheme.typography.titleLarge) }
        DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            listOf(ChatDialog.PROFILE, ChatDialog.REMARK, ChatDialog.SENT, ChatDialog.DELETE).forEach { item ->
                DropdownMenuItem(
                    text = { Text(item.title) },
                    onClick = {
                        expanded = false
                        open(item)
                    },
                )
            }
        }
    }
}

@Composable
internal fun WorkspaceQuickActions(state: EditorState, model: ReplyViewModel) {
    val focus = LocalFocusManager.current
    var historyOpen by remember(state.workspace.id) { mutableStateOf(false) }
    var manualHistoryOpen by remember(state.workspace.id) { mutableStateOf(false) }
    var directionOpen by remember(state.workspace.id) { mutableStateOf(false) }
    if (state.importedCount > 0) {
        val maximum = state.importedCount.coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
        val manualCount = state.manualAdviceCount?.coerceAtMost(maximum)
        Box {
            val current = when {
                manualCount != null -> "近 $manualCount 条"
                state.adviceFullHistory -> "全部历史"
                else -> "相关片段"
            }
            TextButton(
                onClick = { focus.clearFocus(); historyOpen = true },
                enabled = !state.busy,
                contentPadding = PaddingValues(horizontal = 6.dp),
                modifier = Modifier.semantics { contentDescription = "问 AI 的历史范围，当前$current" },
            ) { Text(if (state.adviceFullHistory || manualCount != null) current else "历史", style = MaterialTheme.typography.labelMedium, maxLines = 1) }
            DropdownMenu(expanded = historyOpen, onDismissRequest = { historyOpen = false }) {
                state.reference?.let { reference ->
                    val scope = if (reference.fullHistory) "本次读取全部" else "本次参考"
                    Text(
                        "$scope ${reference.count} 条 · 你 ${reference.self} / 对方 ${reference.other}",
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                        style = MaterialTheme.typography.labelSmall,
                    )
                }
                DropdownMenuItem(
                    text = {
                        Column {
                            Text("相关片段")
                            Text(
                                if (state.importedCount < ADVICE_HISTORY_MIN) "带上全部 ${state.importedCount} 条历史消息"
                                else "按问题选取 $ADVICE_HISTORY_MIN–$ADVICE_HISTORY_LIMIT 条",
                                style = MaterialTheme.typography.bodySmall,
                            )
                        }
                    },
                    trailingIcon = { if (!state.adviceFullHistory && manualCount == null) Text("✓") },
                    onClick = { model.changeAdviceHistory(false); historyOpen = false },
                )
                DropdownMenuItem(
                    text = { Text("手动选择") },
                    trailingIcon = { if (manualCount != null) Text("✓") },
                    onClick = { historyOpen = false; manualHistoryOpen = true },
                )
                DropdownMenuItem(
                    text = {
                        Column {
                            Text("全部历史")
                            Text(
                                "问 AI 时发送全部 ${state.importedCount} 条历史文本",
                                style = MaterialTheme.typography.bodySmall,
                            )
                        }
                    },
                    trailingIcon = { if (state.adviceFullHistory) Text("✓") },
                    onClick = { model.changeAdviceHistory(true); historyOpen = false },
                )
            }
        }
        if (manualHistoryOpen) RecentHistoryDialog(
            maximum, manualCount ?: minOf(maximum, ADVICE_HISTORY_MIN),
            close = { manualHistoryOpen = false },
            select = { model.selectRecentAdviceCount(it); manualHistoryOpen = false },
        )
    }
    val approach = state.direction.approach
    TextButton(
        onClick = { focus.clearFocus(); directionOpen = true },
        enabled = !state.busy,
        contentPadding = PaddingValues(horizontal = 6.dp),
        modifier = Modifier.semantics {
            val extra = if (state.direction.note.isBlank()) "" else "，有补充要求"
            contentDescription = "这次怎么回，当前${approach.label}$extra"
        },
    ) { Text(if (approach == ReplyApproach.NATURAL) "回法" else approach.label, style = MaterialTheme.typography.labelMedium, maxLines = 1) }
    if (directionOpen) ReplyDirectionDialog(
        state.direction,
        state.useReplyExamples,
        close = { directionOpen = false },
        save = { direction, useExamples ->
            model.changeReplyOptions(direction, useExamples)
            directionOpen = false
        },
    )
}

@Composable
private fun RecentHistoryDialog(maximum: Int, initial: Int, close: () -> Unit, select: (Int) -> Unit) {
    var text by remember(initial, maximum) { mutableStateOf(initial.toString()) }
    val count = text.toIntOrNull()?.takeIf { it in 1..maximum }
    AlertDialog(
        onDismissRequest = close,
        title = { Text("选择最近消息条数") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (maximum > 1) Slider(
                    value = (count ?: initial).toFloat(),
                    onValueChange = { text = it.roundToInt().coerceIn(1, maximum).toString() },
                    valueRange = 1f..maximum.toFloat(),
                    modifier = Modifier.semantics { contentDescription = "最近消息条数" },
                )
                OutlinedTextField(
                    value = text,
                    onValueChange = { if (it.length <= 10 && it.all { digit -> digit in '0'..'9' }) text = it },
                    label = { Text("最近消息条数") },
                    supportingText = { Text("可选 1–$maximum 条。仅用于「问 AI」。") },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    isError = text.isNotEmpty() && count == null,
                    singleLine = true,
                )
            }
        },
        confirmButton = { TextButton(onClick = { count?.let(select) }, enabled = count != null) { Text("确定") } },
        dismissButton = { TextButton(onClick = close) { Text("取消") } },
    )
}

@Composable
internal fun WorkspaceChat(
    state: EditorState,
    model: ReplyViewModel,
    openModelSettings: (ModelUse) -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val focus = LocalFocusManager.current
    val chat = rememberLazyListState()
    var editDraft by remember { mutableStateOf(false) }
    var reviseDraft by remember(state.workspace.id) { mutableStateOf(false) }
    var editSent by remember(state.workspace.id) { mutableStateOf<HistoryRow?>(null) }
    var deleteMessage by remember(state.workspace.id) { mutableStateOf<HistoryRow?>(null) }
    var now by remember(state.workspace.id, state.turns) { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(state.workspace.id, state.turns) {
        val expirations = state.turns.filterIsInstance<ChatTurn.Advice>().map { it.expiresAt }.distinct().sorted()
        for (expiresAt in expirations) {
            delay((expiresAt - System.currentTimeMillis()).coerceAtLeast(0))
            now = System.currentTimeMillis()
        }
    }
    val newestFirst = state.turns.asReversed().filter { it !is ChatTurn.Advice || it.expiresAt > now }
    val latestReplyIndex = newestFirst.indexOfFirst { it is ChatTurn.Reply }
    val groupedKeys = state.turns.flatMap {
        when (it) {
            is ChatTurn.Reply -> it.messageKeys
            is ChatTurn.Sent -> setOf(it.messageKey)
            is ChatTurn.Advice -> emptySet()
        }
    }.toSet()
    val storedByKey = state.history.associateBy { it.messageKey }
    val historyBubble: @Composable (HistoryRow) -> Unit = { message ->
        val fromSelf = state.workspace.roleOf(message) == ReplyMessageRole.SELF
        ChatBubble(
            message.text,
            outgoing = fromSelf,
            onClick = if (!state.busy && fromSelf && message.messageKey.startsWith("id:$MANUAL_MESSAGE_ID_PREFIX")) {
                { editSent = message }
            } else null,
            onClickLabel = "编辑已发消息",
            onDelete = if (state.busy) null else { { deleteMessage = message } },
        )
    }
    val draftActions: @Composable () -> Unit = {
        Row {
            TextButton(
                onClick = { focus.clearFocus(); editDraft = true }, enabled = !state.busy,
                contentPadding = PaddingValues(horizontal = 6.dp),
            ) { Text("记为已发") }
            TextButton(
                onClick = { focus.clearFocus(); reviseDraft = true }, enabled = !state.busy,
                contentPadding = PaddingValues(horizontal = 6.dp),
            ) { Text("重新生成") }
            TextButton(onClick = { copyDraft(context, state.draft) }, contentPadding = PaddingValues(horizontal = 6.dp)) { Text("复制") }
        }
    }
    val photoPicker = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { image ->
        if (image != null) model.attachImage(image)
    }
    LaunchedEffect(state.draft, state.turns.lastOrNull(), state.history.lastOrNull()?.messageKey) {
        if (chat.layoutInfo.totalItemsCount > 0) chat.scrollToItem(0)
    }

    Column(modifier) {
        LazyColumn(
            modifier = Modifier.weight(1f).fillMaxWidth(),
            state = chat,
            reverseLayout = true,
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp, Alignment.Bottom),
        ) {
            itemsIndexed(newestFirst) { index, turn ->
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    when (turn) {
                        is ChatTurn.Advice -> {
                            ChatBubble(turn.exchange.question, true, label = "我问 AI", advice = true)
                            ChatBubble(turn.exchange.answer, false, label = "AI 建议", advice = true)
                        }
                        is ChatTurn.Sent -> storedByKey[turn.messageKey]?.let { historyBubble(it) }
                        is ChatTurn.Reply -> {
                            turn.messageKeys.mapNotNull(storedByKey::get).forEach { historyBubble(it) }
                            turn.image?.let { ChatBubble("", false, it) }
                            if (turn.draft.isNotBlank()) {
                                ChatBubble(
                                    text = turn.draft,
                                    outgoing = true,
                                    label = "回复草稿",
                                    onClick = if (!state.busy && index == latestReplyIndex) ({ editDraft = true }) else null,
                                    onClickLabel = "编辑草稿",
                                    actions = if (index == latestReplyIndex) draftActions else null,
                                )
                            }
                        }
                    }
                }
            }
            if (state.draft.isNotBlank() && latestReplyIndex == -1) {
                item {
                    ChatBubble(
                        state.draft, true, label = "回复草稿",
                        onClick = if (state.busy) null else ({ editDraft = true }),
                        onClickLabel = "编辑草稿", actions = draftActions,
                    )
                }
            }
            items(state.history.asReversed().filter { it.messageKey !in groupedKeys }, key = { it.messageKey }) { message ->
                historyBubble(message)
            }
            if (state.history.size < state.importedCount) {
                item {
                    TextButton(onClick = model::loadOlderMessages, enabled = !state.busy) { Text("加载更早消息") }
                }
            }
        }

        HorizontalDivider()
        Column(
            Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            state.attachment?.let { attachment ->
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Image(
                        attachment.preview.asImageBitmap(),
                        contentDescription = "所选图片预览",
                        modifier = Modifier.heightIn(max = 68.dp),
                        contentScale = ContentScale.Fit,
                    )
                    TextButton(onClick = model::removeImage, enabled = !state.busy) { Text("移除图片") }
                }
            }
            if (state.busy) LinearProgressIndicator(Modifier.fillMaxWidth())
            state.feedback?.let { feedback ->
                Text(feedback, Modifier.semantics { liveRegion = LiveRegionMode.Polite }, style = MaterialTheme.typography.bodySmall)
            }
            Row(verticalAlignment = Alignment.Bottom, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                OutlinedTextField(
                    value = state.question,
                    onValueChange = model::changeQuestion,
                    modifier = Modifier.weight(1f).semantics { contentDescription = "AI 提问" },
                    enabled = !state.busy,
                    placeholder = { Text("问 AI，比如怎么主动开启话题") },
                    maxLines = 3,
                )
                FilledTonalButton(
                    shape = MaterialTheme.shapes.medium,
                    onClick = {
                        focus.clearFocus()
                        if (model.modelKeys[model.modelFor(ModelUse.ADVICE).service] == true) {
                            model.askAdvice()
                        } else openModelSettings(ModelUse.ADVICE)
                    },
                    enabled = !state.busy && state.question.isNotBlank(),
                    contentPadding = PaddingValues(horizontal = 12.dp),
                ) { Text("问 AI") }
            }
            Row(verticalAlignment = Alignment.Bottom, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                TextButton(
                    onClick = { photoPicker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) },
                    enabled = !state.busy,
                    contentPadding = PaddingValues(horizontal = 8.dp),
                ) { Text("图片") }
                OutlinedTextField(
                    value = state.incoming,
                    onValueChange = model::changeIncoming,
                    modifier = Modifier.weight(1f).semantics { contentDescription = "对方消息" },
                    enabled = !state.busy,
                    placeholder = { Text("粘贴对方消息") },
                    trailingIcon = if (state.incoming.isNotBlank()) ({
                        TextButton(
                            onClick = { focus.clearFocus(); model.saveIncoming() },
                            enabled = !state.busy, contentPadding = PaddingValues(horizontal = 4.dp),
                        ) { Text("存入", style = MaterialTheme.typography.labelMedium) }
                    }) else null,
                    maxLines = 4,
                )
                Button(
                    shape = MaterialTheme.shapes.medium,
                    onClick = {
                        focus.clearFocus()
                        if (model.modelKeys[model.modelFor(ModelUse.DRAFT).service] == true) {
                            if (state.lastReplyGenerated) reviseDraft = true else model.generateDraft()
                        } else {
                            if (state.incoming.isNotBlank()) model.saveIncoming()
                            openModelSettings(ModelUse.DRAFT)
                        }
                    },
                    enabled = !state.busy && state.replyInput != null,
                    contentPadding = PaddingValues(horizontal = 12.dp),
                ) { Text(if (state.lastReplyGenerated) "重新生成" else "生成") }
            }
        }
    }
    if (editDraft) WorkspaceDialog(ChatDialog.DRAFT, state, model) { editDraft = false }
    editSent?.let { message ->
        OutgoingMessageDialog(
            "编辑已发消息", message.text, state.busy, "保存",
            close = { editSent = null },
            confirm = { value -> model.editSentMessage(message.messageKey, value) { editSent = null } },
        )
    }
    if (reviseDraft) DraftRevisionDialog(
        canRegenerate = state.draftTarget != null,
        close = { reviseDraft = false },
        regenerate = { note ->
            reviseDraft = false
            if (model.modelKeys[model.modelFor(ModelUse.DRAFT).service] == true) {
                model.regenerateDraft(note)
            } else openModelSettings(ModelUse.DRAFT)
        },
    )
    deleteMessage?.let { message ->
        AlertDialog(
            onDismissRequest = { deleteMessage = null },
            title = { Text("删除这条消息？") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(message.text, maxLines = 3, overflow = TextOverflow.Ellipsis)
                    Text("删除后，这条消息将从本机历史和 AI 参考资料中移除。")
                }
            },
            confirmButton = {
                TextButton(
                    enabled = !state.busy,
                    onClick = { model.deleteHistoryMessage(message.messageKey); deleteMessage = null },
                ) { Text("删除", color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = { TextButton(onClick = { deleteMessage = null }) { Text("取消") } },
        )
    }
}

@Composable
private fun DraftRevisionDialog(canRegenerate: Boolean, close: () -> Unit, regenerate: (String) -> Unit) {
    var note by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = close,
        title = { Text("重新生成") },
        text = {
            if (canRegenerate) {
                OutlinedTextField(
                    value = note,
                    onValueChange = { if (it.length <= 200) note = it },
                    label = { Text("补充要求（可选）") },
                    placeholder = { Text("比如短一点，先别约见面") },
                    modifier = Modifier.fillMaxWidth(),
                    minLines = 2, maxLines = 3,
                )
            } else {
                Text("这条草稿的原消息不可用。可以重新粘贴对方消息或选取原图，再点生成。")
            }
        },
        confirmButton = {
            if (canRegenerate) TextButton(onClick = { regenerate(note) }) { Text("重新生成") }
        },
        dismissButton = { TextButton(onClick = close) { Text(if (canRegenerate) "取消" else "关闭") } },
    )
}

@Composable
private fun ReplyDirectionDialog(
    initial: ReplyDirection,
    initialUseExamples: Boolean,
    close: () -> Unit,
    save: (ReplyDirection, Boolean) -> Unit,
) {
    var direction by remember(initial) { mutableStateOf(initial) }
    var useExamples by remember(initialUseExamples) { mutableStateOf(initialUseExamples) }
    AlertDialog(
        onDismissRequest = close,
        title = { Text("这次怎么回") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                SettingsDropdown(
                    direction.approach.label, ReplyApproach.entries, ReplyApproach::label, true,
                ) { direction = direction.copy(approach = it) }
                OutlinedTextField(
                    value = direction.note,
                    onValueChange = { if (it.length <= 220) direction = direction.copy(note = it) },
                    label = { Text("补充要求（可选）") },
                    placeholder = { Text("比如先接话，别急着约") },
                    modifier = Modifier.fillMaxWidth(),
                    minLines = 2,
                    maxLines = 3,
                )
                Row(
                    Modifier.fillMaxWidth().toggleable(
                        value = useExamples, role = Role.Switch, onValueChange = { useExamples = it },
                    ).padding(vertical = 4.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text("参考真实回复示例", Modifier.weight(1f).padding(end = 8.dp))
                    Switch(checked = useExamples, onCheckedChange = null)
                }
            }
        },
        confirmButton = { TextButton(onClick = { save(direction, useExamples) }) { Text("确定") } },
        dismissButton = { TextButton(onClick = close) { Text("取消") } },
    )
}

@Composable
private fun ChatBubble(
    text: String,
    outgoing: Boolean,
    image: Bitmap? = null,
    label: String? = null,
    advice: Boolean = false,
    onClick: (() -> Unit)? = null,
    onClickLabel: String? = null,
    onDelete: (() -> Unit)? = null,
    actions: (@Composable () -> Unit)? = null,
) {
    val colors = MaterialTheme.colorScheme
    val bubbleShape = MaterialTheme.shapes.medium
    val narrowCorner = CornerSize(4.dp)
    val revealWidth = 72.dp
    val revealPixels = with(LocalDensity.current) { revealWidth.toPx() }
    var swipePixels by remember(text, onDelete != null) { mutableFloatStateOf(0f) }
    val drag = rememberDraggableState { delta ->
        swipePixels = (swipePixels - delta).coerceIn(0f, revealPixels)
    }
    val visibleWidth = with(LocalDensity.current) { swipePixels.toDp() }
    val swipeModifier = if (onDelete == null) Modifier else Modifier
        .draggable(drag, Orientation.Horizontal, onDragStopped = {
            swipePixels = if (swipePixels >= revealPixels * 0.35f) revealPixels else 0f
        })
        .semantics {
            customActions = listOf(CustomAccessibilityAction("显示删除") {
                swipePixels = revealPixels
                true
            })
        }
    Box(Modifier.fillMaxWidth().then(swipeModifier), contentAlignment = Alignment.CenterEnd) {
        if (onDelete != null && swipePixels == revealPixels) {
            Button(
                onClick = {
                    swipePixels = 0f
                    onDelete()
                },
                modifier = Modifier.width(revealWidth),
                shape = MaterialTheme.shapes.medium,
                colors = ButtonDefaults.buttonColors(
                    containerColor = colors.errorContainer, contentColor = colors.onErrorContainer,
                ),
                contentPadding = PaddingValues(horizontal = 8.dp),
            ) { Text("删除") }
        }
        Row(
            Modifier.fillMaxWidth().padding(end = visibleWidth),
            horizontalArrangement = if (outgoing) Arrangement.End else Arrangement.Start,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Surface(
                modifier = Modifier
                    .widthIn(max = 320.dp)
                    .then(if (onClick == null) Modifier else Modifier.clickable(onClickLabel = onClickLabel, onClick = onClick)),
                color = when {
                    advice -> colors.tertiaryContainer
                    outgoing -> colors.primaryContainer
                    else -> colors.surfaceVariant
                },
                contentColor = when {
                    advice -> colors.onTertiaryContainer
                    outgoing -> colors.onPrimaryContainer
                    else -> colors.onSurfaceVariant
                },
                shape = if (outgoing) bubbleShape.copy(bottomEnd = narrowCorner)
                    else bubbleShape.copy(bottomStart = narrowCorner),
            ) {
                Column(Modifier.padding(horizontal = 13.dp, vertical = 9.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                    label?.let { Text(it, style = MaterialTheme.typography.labelSmall) }
                    image?.let {
                        Image(
                            it.asImageBitmap(),
                            contentDescription = "已附加的图片",
                            modifier = Modifier.heightIn(max = 200.dp),
                            contentScale = ContentScale.Fit,
                        )
                    }
                    if (text.isNotBlank()) SelectionContainer {
                        Text(text, style = MaterialTheme.typography.bodyLarge)
                    }
                    actions?.invoke()
                }
            }
        }
    }
}

@Composable
internal fun WorkspaceDialog(kind: ChatDialog, state: EditorState, model: ReplyViewModel, close: () -> Unit) {
    if (kind == ChatDialog.DELETE) {
        AlertDialog(
            onDismissRequest = close,
            title = { Text("删除联系人") },
            text = { Text("将从本机删除「${state.workspace.contactName}」的工作区、已导入历史、关系目标和草稿。") },
            confirmButton = {
                TextButton(onClick = {
                    model.deleteContact()
                    close()
                }) { Text("删除", color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = { TextButton(onClick = close) { Text("取消") } },
        )
        return
    }
    when (kind) {
        ChatDialog.REMARK -> ContactRemarkDialog(
            state.workspace.remark, state.workspace.displayName, state.busy, close,
            save = { model.saveContactRemark(it, close) },
        )
        ChatDialog.DRAFT -> OutgoingMessageDialog(
            "编辑回复", state.draft, state.busy, "记为已发",
            close = close,
            confirm = { model.saveSentMessage(it, fromDraft = true, onSaved = close) },
            saveDraft = { model.saveDraft(it); close() },
        )
        ChatDialog.SENT -> OutgoingMessageDialog(
            kind.title, "", state.busy, "记为已发",
            close = close,
            confirm = { model.saveSentMessage(it, fromDraft = false, onSaved = close) },
        )
        ChatDialog.DELETE, ChatDialog.PROFILE -> error("Unsupported workspace dialog")
    }
}

@Composable
private fun ContactRemarkDialog(initial: String, original: String, busy: Boolean, close: () -> Unit, save: (String) -> Unit) {
    var value by remember(initial) { mutableStateOf(initial) }
    AlertDialog(
        onDismissRequest = { if (!busy) close() },
        title = { Text("修改备注") },
        text = {
            OutlinedTextField(
                value = value,
                onValueChange = { if (it.length <= 80) value = it },
                label = { Text("联系人备注") },
                placeholder = { Text(original, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                supportingText = { Text("留空时显示原来的联系人名称。") },
                modifier = Modifier.fillMaxWidth(),
                singleLine = true,
                enabled = !busy,
            )
        },
        confirmButton = { TextButton(onClick = { save(value) }, enabled = !busy) { Text("保存") } },
        dismissButton = { TextButton(onClick = close, enabled = !busy) { Text("取消") } },
    )
}

@Composable
private fun OutgoingMessageDialog(
    title: String,
    initialValue: String,
    busy: Boolean,
    confirmLabel: String,
    close: () -> Unit,
    confirm: (String) -> Unit,
    saveDraft: ((String) -> Unit)? = null,
) {
    var value by remember { mutableStateOf(initialValue) }
    AlertDialog(
        onDismissRequest = { if (!busy) close() },
        title = { Text(title) },
        text = {
            OutlinedTextField(
                value = value,
                onValueChange = { value = it },
                label = { Text("你实际发出的文字") },
                modifier = Modifier.fillMaxWidth(),
                minLines = 3,
                maxLines = 7,
                enabled = !busy,
            )
        },
        confirmButton = {
            TextButton(
                enabled = !busy && value.isNotBlank(),
                onClick = { confirm(value) },
            ) { Text(confirmLabel) }
        },
        dismissButton = {
            Row {
                TextButton(enabled = !busy, onClick = close) { Text("取消") }
                if (saveDraft != null) TextButton(enabled = !busy, onClick = { saveDraft(value) }) { Text("保存草稿") }
            }
        },
    )
}
