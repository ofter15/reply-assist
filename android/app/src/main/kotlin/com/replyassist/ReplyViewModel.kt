package com.replyassist

import android.app.Application
import android.graphics.Bitmap
import android.net.Uri
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import androidx.room.Room
import androidx.room.withTransaction
import com.replyassist.data.HistoryRow
import com.replyassist.data.addIncomingText
import com.replyassist.data.addSentText
import com.replyassist.data.draftContextMigration
import com.replyassist.data.contactRemarkMigration
import com.replyassist.data.contactPinMigration
import com.replyassist.data.SavedAdvice
import com.replyassist.data.adviceHistoryMigration
import com.replyassist.data.TokenUsageRecord
import com.replyassist.data.tokenUsageMigration
import com.replyassist.data.messageDeletionMigration
import com.replyassist.data.BackupReport
import com.replyassist.data.ImportFormatException
import com.replyassist.data.ImportReport
import com.replyassist.data.FullHistoryTooLargeException
import com.replyassist.data.MANUAL_ACCOUNT
import com.replyassist.data.ProfileChange
import com.replyassist.data.ProfileImportCancelled
import com.replyassist.data.ProfileVersion
import com.replyassist.data.profileVersionsMigration
import com.replyassist.data.WorkspaceBackup
import com.replyassist.data.WorkspaceHistory
import com.replyassist.data.ReplyDatabase
import com.replyassist.data.WorkspaceEntity
import com.replyassist.data.WorkspaceImporter
import com.replyassist.data.findHistory
import com.replyassist.data.readFullHistory
import com.replyassist.data.profileMigration
import com.replyassist.data.AppProfile
import com.replyassist.data.stableKey
import com.replyassist.generation.ChatImage
import com.replyassist.generation.GeminiDiagnosis
import com.replyassist.generation.GeminiDiagnostics
import com.replyassist.generation.ModelSelection
import com.replyassist.generation.ModelSettings
import com.replyassist.generation.ModelUse
import com.replyassist.generation.QWEN_FLASH_CHARACTER
import com.replyassist.generation.QWEN_PLUS_CHARACTER
import com.replyassist.generation.ModelTestResult
import com.replyassist.generation.ProviderKeyStore
import com.replyassist.generation.StewardDataStatus
import com.replyassist.generation.StewardSnapshot
import com.replyassist.generation.StewardTurn
import com.replyassist.generation.displayName
import com.replyassist.generation.loadChatImage
import com.replyassist.generation.readPhoneNetwork
import com.replyassist.generation.redactCredentials
import com.replyassist.generation.stewardPrompt
import com.replyassist.generation.isUsageQuestion
import com.replyassist.generation.usageFacts
import com.replyassist.generation.usagePeriod
import com.replyassist.generation.DEFAULT_QWEN_URL
import com.replyassist.generation.backgroundModels
import com.replyassist.generation.backgroundProfilePrompt
import com.replyassist.generation.parseBackgroundProfile
import com.replyassist.generation.profileSources
import com.replyassist.reply.AdviceConversation
import com.replyassist.reply.AdviceExchange
import com.replyassist.reply.PERSONAL_SCOPE
import com.replyassist.reply.DeepSeekReplySettings
import com.replyassist.reply.DraftRevision
import com.replyassist.reply.HistoryReference
import com.replyassist.reply.OpenAiCompatibleReplyProvider
import com.replyassist.reply.ReplyDataOrigin
import com.replyassist.reply.ReplyFailureCode
import com.replyassist.reply.ReplyGenerator
import com.replyassist.reply.ReplyMessage
import com.replyassist.reply.ReplyMessageRole
import com.replyassist.reply.ReplyRequest
import com.replyassist.reply.ReplyResult
import com.replyassist.reply.ReplyService
import com.replyassist.reply.QwenReplySettings
import com.replyassist.reply.encodeProfile
import com.replyassist.reply.readContactProfile
import com.replyassist.reply.readPersonalProfile
import java.io.IOException
import java.time.LocalDate
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.withContext

internal class ReplyViewModel(application: Application) : AndroidViewModel(application) {
    private val database = Room.databaseBuilder(application, ReplyDatabase::class.java, "reply-assist.db")
        .addMigrations(profileMigration, messageDeletionMigration, draftContextMigration, contactRemarkMigration,
            tokenUsageMigration, profileVersionsMigration, contactPinMigration, adviceHistoryMigration).build()
    private val dao = database.replyDao()
    private val importer = WorkspaceImporter(database, application.cacheDir)
    private val backup = WorkspaceBackup(database, application.cacheDir)
    private val keys = ProviderKeyStore(application)
    private val settings = ModelSettings(application)
    init {
        viewModelScope.launch {
            dao.observeNextAdviceExpiry().collectLatest { expiresAt ->
                if (expiresAt != null) {
                    delay((expiresAt - System.currentTimeMillis()).coerceAtLeast(0))
                    dao.deleteExpiredAdvice(System.currentTimeMillis())
                }
            }
        }
    }
    private val fullHistoryWorkspaces = mutableSetOf<String>()
    private val manualHistoryWorkspaces = mutableMapOf<String, Int>()
    private var editorOperation: Job? = null
    private var modelSettingsRevision = 0L
    private var importDecision: CompletableDeferred<Boolean>? = null
    var profilePreview by mutableStateOf<List<ProfileChange>>(emptyList())
        private set
    var personalProfile by mutableStateOf(readPersonalProfile(""))
        private set
    var personalProfileReady by mutableStateOf(false)
        private set
    var savingPersonalProfile by mutableStateOf(false)
        private set
    var personalProfileError by mutableStateOf<String?>(null)
        private set

    init {
        viewModelScope.launch {
            try {
                personalProfile = readPersonalProfile(dao.appProfile(PERSONAL_SCOPE).orEmpty())
                personalProfileReady = true
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                personalProfileError = "无法读取我的资料。"
            }
        }
    }

    val contacts = dao.observeContacts()

    fun toggleContactPin(workspaceId: String) {
        if (importState.busy || workspaceLoading) return
        viewModelScope.launch {
            try {
                dao.toggleContactPin(workspaceId, System.currentTimeMillis())
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                listError = "无法更新联系人置顶状态，请重试。"
            }
        }
    }
    val appVersion = application.packageManager.getPackageInfo(application.packageName, 0).versionName.orEmpty()
    var importState by mutableStateOf(ImportState())
        private set
    var editor by mutableStateOf<EditorState?>(null)
        private set
    var workspaceLoading by mutableStateOf(false)
        private set
    var listError by mutableStateOf<String?>(null)
        private set
    private var activeModels by mutableStateOf(ModelUse.entries.associateWith(settings::active))
    var modelKeys by mutableStateOf(ReplyService.entries.associateWith(keys::hasKey))
        private set
    private var configuredModels by mutableStateOf(ReplyService.entries.associateWith(settings::forService))
    var modelSettingsBusy by mutableStateOf(false)
        private set
    var modelSettingsError by mutableStateOf<String?>(null)
        private set
    var geminiDiagnosis by mutableStateOf<GeminiDiagnosis?>(null)
        private set
    var diagnosingGemini by mutableStateOf(false)
        private set
    var exportingBackup by mutableStateOf(false)
        private set
    var backupFeedback by mutableStateOf<String?>(null)
        private set
    private var backupReport: BackupReport? = null
    var testingProvider by mutableStateOf<ReplyService?>(null)
        private set
    private var modelTests by mutableStateOf<Map<ReplyService, ModelTestResult>>(emptyMap())
    var stewardNetwork by mutableStateOf(readPhoneNetwork(application))
        private set
    var stewardTurns by mutableStateOf<List<StewardTurn>>(emptyList())
        private set
    var stewardPending by mutableStateOf(false)
        private set
    var stewardFeedback by mutableStateOf<String?>(null)
        private set

    fun importFile(uri: Uri) {
        if (importState.busy) return
        importState = ImportState(busy = true)
        viewModelScope.launch {
            try {
                val report = importer.import(confirmProfiles = { changes ->
                    withContext(Dispatchers.Main) {
                        val decision = CompletableDeferred<Boolean>()
                        importDecision = decision
                        profilePreview = changes
                        try {
                            decision.await()
                        } finally {
                            profilePreview = emptyList()
                            importDecision = null
                        }
                    }
                }) {
                    getApplication<Application>().contentResolver.openInputStream(uri)
                        ?: throw IOException()
                }
                personalProfile = readPersonalProfile(dao.appProfile(PERSONAL_SCOPE).orEmpty())
                personalProfileReady = true
                importState = ImportState(report = report)
            } catch (_: ProfileImportCancelled) {
                importState = ImportState()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: ImportFormatException) {
                importState = ImportState(error = error.message)
            } catch (_: Exception) {
                importState = ImportState(error = "导入中断。请确认文件可读、本机空间充足后重试。")
            }
        }
    }

    fun decideProfileImport(confirmed: Boolean) {
        importDecision?.complete(confirmed)
    }

    fun savePersonalProfile(fields: Map<String, String>, onSaved: () -> Unit) {
        if (!personalProfileReady || savingPersonalProfile || importState.busy) return
        savingPersonalProfile = true
        personalProfileError = null
        viewModelScope.launch {
            try {
                val profile = encodeProfile(fields)
                dao.saveAppProfile(AppProfile(PERSONAL_SCOPE, profile))
                personalProfile = readPersonalProfile(profile)
                onSaved()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                personalProfileError = "无法保存我的资料，请重试。"
            } finally {
                savingPersonalProfile = false
            }
        }
    }

    fun saveContactProfile(fields: Map<String, String>, onSaved: () -> Unit) =
        performEditorAction("无法保存专属档案，请重试。") { state ->
            val profile = encodeProfile(fields - "goal")
            val goal = fields.getValue("goal").trim()
            dao.saveWorkspaceProfile(state.workspace.id, profile, goal)
            onSaved()
            state.copy(workspace = state.workspace.copy(profile = profile, relationshipGoal = goal), feedback = "专属档案已保存")
        }

    fun profileVersions(workspaceId: String?) = dao.observeProfileVersions(workspaceId)

    suspend fun selectProfileVersion(workspaceId: String?, id: Long) = dao.selectProfileVersion(workspaceId, id)

    suspend fun updateProfileVersion(workspaceId: String?, id: Long, fields: Map<String, String>) {
        val keys = if (workspaceId == null) readPersonalProfile("").fields().keys else readContactProfile("").fields().keys
        check(dao.updateProfileVersion(workspaceId, id, encodeProfile(fields.filterKeys(keys::contains))) == 1)
    }

    suspend fun deleteProfileVersion(workspaceId: String?, id: Long) = dao.deleteProfileVersion(workspaceId, id)

    var generatingBackground by mutableStateOf(false)
        private set
    var backgroundFeedback by mutableStateOf<String?>(null)
        private set

    fun clearBackgroundFeedback() {
        if (!generatingBackground) backgroundFeedback = null
    }

    fun generateBackground(selection: ModelSelection, workspaceId: String?) {
        if (generatingBackground || importState.busy || selection !in backgroundModels) return
        generatingBackground = true
        backgroundFeedback = null
        viewModelScope.launch {
            try {
                val key = withContext(Dispatchers.IO) { keys.read(selection.service) }
                if (key.isNullOrBlank()) {
                    backgroundFeedback = "请先配置 ${selection.service.displayName} 的 API Key。"
                    return@launch
                }
                val ids = if (workspaceId == null) {
                    dao.observeContacts().first().filter { it.messageCount > 0 }
                        .sortedByDescending { it.messageCount }.map { it.id }
                } else listOf(workspaceId)
                val sources = withContext(Dispatchers.Default) { dao.profileSources(ids) }
                if (sources.none { it.self }) {
                    backgroundFeedback = "历史里暂无可用于建档的本人文字消息。"
                    return@launch
                }
                val provider = when (selection.service) {
                    ReplyService.QWEN -> OpenAiCompatibleReplyProvider.qwen({
                        QwenReplySettings(key, selection.model, configuredModel(ReplyService.QWEN).qwenBaseUrl)
                    })
                    ReplyService.DEEPSEEK -> OpenAiCompatibleReplyProvider.deepSeek({ DeepSeekReplySettings(key, selection.model) })
                    ReplyService.GEMINI -> OpenAiCompatibleReplyProvider.gemini(key, selection.model)
                    ReplyService.DOUBAO -> error("Unsupported background model")
                }
                val prompt = withContext(Dispatchers.Default) {
                    backgroundProfilePrompt(workspaceId == null, sources, strictSchema = selection.service == ReplyService.QWEN)
                }
                val result = provider.generate(prompt)
                recordUsage(selection.service, selection.model, "背景资料", result)
                if (result is ReplyResult.Failure) {
                    backgroundFeedback = result.message(selection, "没有返回完整资料，可重试。")
                    return@launch
                }
                val draft = withContext(Dispatchers.Default) {
                    parseBackgroundProfile((result as ReplyResult.Draft).text, workspaceId == null, sources)
                }
                if (draft == null) {
                    backgroundFeedback = "模型没有返回可核对的资料，请重试或换个模型。"
                    return@launch
                }
                val number = database.withTransaction {
                    val next = dao.nextProfileVersion(workspaceId)
                    dao.addProfileVersion(ProfileVersion(
                        workspaceId, next, encodeProfile(draft.fields), selection.model, draft.evidence,
                    ))
                    next
                }
                val destination = if (workspaceId == null) "我的资料" else "该联系人的专属档案"
                backgroundFeedback = "已生成资料$number（参考 ${sources.size} 条），可到「$destination」查看或启用。"
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                backgroundFeedback = "暂时无法生成背景资料，请重试。"
            } finally {
                generatingBackground = false
            }
        }
    }

    private suspend fun activePersonalProfile() =
        dao.activeProfileVersion(null)?.let(::readPersonalProfile) ?: personalProfile

    private suspend fun activeContactProfile(workspace: WorkspaceEntity) =
        readContactProfile(dao.activeProfileVersion(workspace.id) ?: workspace.profile)

    fun dismissImportResult() {
        if (!importState.busy) importState = importState.copy(dismissed = true)
    }

    fun exportBackup(uri: Uri) {
        if (exportingBackup) return
        exportingBackup = true
        backupFeedback = null
        backupReport = null
        viewModelScope.launch {
            try {
                val report = backup.export {
                    getApplication<Application>().contentResolver.openOutputStream(uri, "w")
                        ?: throw IOException("The destination cannot be written")
                }
                backupReport = report
                backupFeedback = "备份已保存 · ${report.workspaces} 个联系人 · ${report.messages} 条消息"
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: ImportFormatException) {
                backupFeedback = error.message
            } catch (_: Exception) {
                backupFeedback = "备份保存失败，请检查目标位置和剩余空间。"
            } finally {
                exportingBackup = false
            }
        }
    }

    fun refreshStewardNetwork() {
        stewardNetwork = readPhoneNetwork(getApplication<Application>())
    }

    fun testModel(service: ReplyService) {
        if (testingProvider != null || modelSettingsBusy || modelKeys[service] != true) return
        val selection = configuredModel(service)
        val revision = modelSettingsRevision
        testingProvider = service
        modelTests = modelTests - service
        refreshStewardNetwork()
        viewModelScope.launch {
            try {
                val testId = "provider-test"
                val request = ReplyRequest(
                    workspaceId = testId,
                    conversationId = testId,
                    recentMessages = listOf(ReplyMessage(testId, testId, ReplyMessageRole.OTHER, "你好，今天有空吗？")),
                    intent = "这是连接测试，仅生成一句简短回复。",
                    origin = ReplyDataOrigin.SYNTHETIC,
                )
                val result = generateWithModel(selection, request)
                if (revision == modelSettingsRevision) {
                    val failure = result as? ReplyResult.Failure
                    modelTests = modelTests + (service to ModelTestResult(selection.model, failure?.code, failure?.httpStatus))
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                if (revision == modelSettingsRevision) {
                    modelTests = modelTests + (service to ModelTestResult(selection.model, ReplyFailureCode.UNEXPECTED))
                }
            } finally {
                testingProvider = null
            }
        }
    }

    fun modelTestDescription(service: ReplyService): String? {
        val test = modelTests[service] ?: return null
        val failure = test.failure ?: return "测试通过 · ${test.model} 已返回回复"
        val message = if (test.httpStatus == 404) "找不到该型号或服务地址，请检查型号配置。"
            else ReplyResult.Failure(failure).message(configuredModel(service), "测试未返回完整回复，请重试。")
        return "测试失败 · $message" + (test.httpStatus?.let { " · HTTP $it" }.orEmpty())
    }

    fun diagnoseGemini() {
        if (diagnosingGemini || modelSettingsBusy) return
        diagnosingGemini = true
        geminiDiagnosis = null
        stewardFeedback = null
        val model = configuredModel(ReplyService.GEMINI).model
        val revision = modelSettingsRevision
        viewModelScope.launch {
            try {
                val result = withContext(Dispatchers.IO) {
                    val key = keys.read(ReplyService.GEMINI)
                    GeminiDiagnostics().check(readPhoneNetwork(getApplication<Application>()), model, key)
                }
                if (revision == modelSettingsRevision) geminiDiagnosis = result
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                stewardFeedback = "无法读取 Gemini 配置。请在「配置 Gemini」中检查或重新保存密钥。"
            } finally {
                diagnosingGemini = false
            }
        }
    }

    fun useDetectedGeminiModel(model: String) {
        if (model !in geminiDiagnosis?.availableModels.orEmpty() || modelKeys[ReplyService.GEMINI] != true) return
        saveModelSettings(settings.forService(ReplyService.GEMINI).copy(model = model), "", ModelUse.DRAFT) {
            stewardFeedback = "已将回复草稿模型切换为 $model"
        }
    }

    fun askSteward(question: String, data: StewardDataStatus) {
        val safeQuestion = redactCredentials(question.trim()).take(2000)
        if (safeQuestion.isBlank() || stewardPending) return
        stewardPending = true
        stewardFeedback = null
        viewModelScope.launch {
            try {
                val key = withContext(Dispatchers.IO) { keys.read(ReplyService.DEEPSEEK) }
                if (key.isNullOrBlank()) {
                    stewardFeedback = "请先在「配置 DeepSeek」保存管家使用的密钥。"
                    return@launch
                }
                refreshStewardNetwork()
                val previousQuestion = stewardTurns.lastOrNull()?.question.orEmpty()
                val followsUsage = isUsageQuestion(previousQuestion) && safeQuestion.length <= 90 &&
                    Regex("呢|昨天|本月|上个月|最近|累计|20\\d{2}-").containsMatchIn(safeQuestion)
                val usage = if (isUsageQuestion(safeQuestion) || followsUsage) {
                    val today = LocalDate.now()
                    val (start, end) = usagePeriod(safeQuestion, today)
                    val rows = tokenUsage(start, end)
                    val standardQwen = configuredModel(ReplyService.QWEN).qwenBaseUrl.trimEnd('/') == DEFAULT_QWEN_URL
                    usageFacts(start, end, rows, standardQwen)
                } else null
                val snapshot = StewardSnapshot(
                    version = appVersion, network = stewardNetwork, data = data, activeModels = activeModels,
                    models = configuredModels, configuredKeys = modelKeys, tests = modelTests, gemini = geminiDiagnosis,
                    importing = importState.busy, importFailed = importState.error != null, imported = importState.report,
                    exporting = exportingBackup, backupFailed = backupFeedback != null && backupReport == null, backup = backupReport,
                    usage = usage,
                )
                val prompt = stewardPrompt(safeQuestion, stewardTurns, snapshot)
                val provider = OpenAiCompatibleReplyProvider.deepSeek({ DeepSeekReplySettings(key) })
                val result = provider.generate(prompt)
                recordUsage(ReplyService.DEEPSEEK, DeepSeekReplySettings(key).model, "管家", result)
                when (result) {
                    is ReplyResult.Draft -> {
                        stewardTurns = (stewardTurns + StewardTurn(safeQuestion, redactCredentials(result.text))).takeLast(8)
                    }
                    is ReplyResult.Failure -> stewardFeedback = result.message(configuredModel(ReplyService.DEEPSEEK))
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                stewardFeedback = "暂时无法连接管家，仍可查看状态、测试模型或管理文件。"
            } finally {
                stewardPending = false
            }
        }
    }

    fun openWorkspace(workspaceId: String) {
        if (importState.busy) return
        editorOperation?.cancel()
        listError = null
        workspaceLoading = true
        editorOperation = viewModelScope.launch {
            try {
                val workspace = dao.workspace(workspaceId)
                if (workspace == null) {
                    listError = "找不到该工作区。"
                } else {
                    val history = dao.historyPage(workspaceId, Long.MAX_VALUE, Long.MAX_VALUE, false, CHAT_HISTORY_PAGE_SIZE).asReversed()
                    editor = EditorState(
                        workspace, history = history,
                        draftTarget = dao.restoreDraftTarget(workspace),
                        importedCount = dao.messageCount(workspaceId),
                        turns = dao.recentAdvice(workspaceId, System.currentTimeMillis()).map {
                            ChatTurn.Advice(AdviceExchange(it.question, it.answer), it.expiresAt)
                        },
                        adviceFullHistory = workspaceId in fullHistoryWorkspaces,
                        manualAdviceCount = manualHistoryWorkspaces[workspaceId],
                    )
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                listError = "无法读取工作区，请重试。"
            } finally {
                workspaceLoading = false
            }
        }
    }

    fun addContact(displayName: String) {
        val name = displayName.trim()
        if (name.isEmpty() || workspaceLoading || importState.busy) return
        workspaceLoading = true
        listError = null
        editorOperation = viewModelScope.launch {
            try {
                val conversation = UUID.randomUUID().toString()
                val workspace = WorkspaceEntity(stableKey(MANUAL_ACCOUNT, conversation), MANUAL_ACCOUNT, conversation, name)
                check(dao.insertWorkspace(workspace) != -1L)
                editor = EditorState(workspace)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                listError = "无法新增联系人，请重试。"
            } finally {
                workspaceLoading = false
            }
        }
    }

    fun deleteContact() = performEditorAction("无法删除联系人，请重试。") { state ->
        dao.deleteWorkspace(state.workspace.id)
        fullHistoryWorkspaces.remove(state.workspace.id)
        manualHistoryWorkspaces.remove(state.workspace.id)
        null
    }

    fun closeWorkspace() {
        editorOperation?.cancel()
        editor = null
        workspaceLoading = false
    }

    fun changeReplyOptions(direction: ReplyDirection, useReplyExamples: Boolean) = updateEditor {
        it.copy(direction = direction, useReplyExamples = useReplyExamples, feedback = null)
    }
    fun changeIncoming(text: String) = updateEditor { it.withIncoming(text) }
    fun changeQuestion(text: String) = updateEditor { it.copy(question = text, feedback = null) }

    fun saveContactRemark(remark: String, onSaved: () -> Unit) =
        performEditorAction("无法保存联系人备注，请重试。") { state ->
            val value = remark.trim().take(80)
            dao.saveRemark(state.workspace.id, value)
            onSaved()
            state.copy(workspace = state.workspace.copy(remark = value))
        }

    fun loadOlderMessages() = performEditorAction("无法加载更早的消息，请重试。") { state ->
        val oldest = state.history.firstOrNull() ?: return@performEditorAction state
        val older = dao.historyPage(state.workspace.id, oldest.timestamp, oldest.rowNumber, false, CHAT_HISTORY_PAGE_SIZE)
        state.copy(history = older.asReversed() + state.history)
    }

    fun deleteHistoryMessage(key: String) = performEditorAction("无法删除这条消息，请重试。") { state ->
        database.withTransaction {
            dao.deleteMessage(state.workspace.id, key)
            val invalidateRetry = key in state.lastReplyMessageKeys
            val invalidateDraft = state.draftTarget?.keys?.contains(key) == true
            if (invalidateDraft) dao.saveDraftWithContext(state.workspace.id, state.draft, "")
            refreshHistory(
                state.copy(
                    lastReplyInput = if (invalidateRetry) null else state.lastReplyInput,
                    lastReplyMessageKeys = if (invalidateRetry) emptySet() else state.lastReplyMessageKeys,
                    lastReplyGenerated = !invalidateRetry && state.lastReplyGenerated,
                    incoming = if (invalidateRetry) "" else state.incoming,
                    attachment = if (invalidateRetry) null else state.attachment,
                    direction = if (invalidateRetry) ReplyDirection() else state.direction,
                    draftTarget = if (invalidateDraft) null else state.draftTarget,
                    reference = null,
                    feedback = "已删除这条历史消息",
                ),
            )
        }
    }

    fun saveIncoming() = performEditorAction("无法保存消息，请重试。") { state ->
        if (state.incoming.isBlank()) return@performEditorAction state
        val input = state.replyInput ?: return@performEditorAction state
        persistIncoming(state, input).copy(feedback = "已存入聊天历史")
    }

    private suspend fun persistIncoming(state: EditorState, input: ReplyInput): EditorState {
        if (input == state.lastReplyInput) return state.copy(incoming = "", attachment = null)
        return database.withTransaction {
            val keys = dao.addIncomingText(state.workspace, input.messages)
            refreshHistory(state.copy(
                incoming = "", attachment = null, lastReplyInput = input,
                lastReplyMessageKeys = keys, lastReplyGenerated = false, reference = null,
            ), state.history.size + keys.size)
        }
    }

    private suspend fun refreshHistory(state: EditorState, count: Int = state.history.size): EditorState {
        val id = state.workspace.id
        val rows = dao.historyPage(id, Long.MAX_VALUE, Long.MAX_VALUE, false, count.coerceAtLeast(CHAT_HISTORY_PAGE_SIZE))
        return state.copy(history = rows.asReversed(), importedCount = dao.messageCount(id))
    }

    fun changeAdviceHistory(fullHistory: Boolean) = updateEditor { state ->
        if (fullHistory) fullHistoryWorkspaces.add(state.workspace.id)
        else fullHistoryWorkspaces.remove(state.workspace.id)
        manualHistoryWorkspaces.remove(state.workspace.id)
        state.copy(adviceFullHistory = fullHistory, manualAdviceCount = null, feedback = null)
    }

    fun selectRecentAdviceCount(count: Int) = updateEditor { state ->
        fullHistoryWorkspaces.remove(state.workspace.id)
        manualHistoryWorkspaces[state.workspace.id] = count
        state.copy(adviceFullHistory = false, manualAdviceCount = count, feedback = null)
    }

    fun saveDraft(draft: String) = performEditorAction("无法保存草稿，请重试。") { state ->
        if (draft.isBlank()) dao.saveDraftWithContext(state.workspace.id, "", "") else dao.saveDraft(state.workspace.id, draft)
        val latest = state.turns.indexOfLast { it is ChatTurn.Reply }
        val turns = state.turns.mapIndexed { index, turn ->
            if (index == latest && turn is ChatTurn.Reply) turn.copy(draft = draft) else turn
        }
        state.copy(
            draft = draft, turns = turns, feedback = "草稿已保存",
            draftTarget = state.draftTarget.takeUnless { draft.isBlank() },
            lastReplyGenerated = state.lastReplyGenerated && draft.isNotBlank(),
        )
    }

    fun saveSentMessage(text: String, fromDraft: Boolean, onSaved: () -> Unit) =
        performEditorAction("无法保存已发消息，请重试。") { state ->
            if (text.isBlank()) return@performEditorAction state
            val updated = database.withTransaction {
                val key = dao.addSentText(state.workspace, text)
                val latestReply = state.turns.indexOfLast { it is ChatTurn.Reply }
                val turns = state.turns.mapIndexed { index, turn ->
                    if (fromDraft && index == latestReply && turn is ChatTurn.Reply) turn.copy(draft = "") else turn
                }
                if (fromDraft) dao.saveDraftWithContext(state.workspace.id, "", "")
                val clearRetry = fromDraft && state.draftTarget?.input == state.lastReplyInput
                refreshHistory(state.copy(
                    draft = if (fromDraft) "" else state.draft,
                    draftTarget = if (fromDraft) null else state.draftTarget,
                    lastReplyInput = if (clearRetry) null else state.lastReplyInput,
                    lastReplyMessageKeys = if (clearRetry) emptySet() else state.lastReplyMessageKeys,
                    lastReplyGenerated = !clearRetry && state.lastReplyGenerated,
                    incoming = if (clearRetry) "" else state.incoming,
                    attachment = if (clearRetry) null else state.attachment,
                    turns = (turns + ChatTurn.Sent(key)).keepRecentTurns(),
                    reference = null, feedback = "实际发出的消息已存入历史",
                ), state.history.size + 1)
            }
            onSaved()
            updated
        }

    fun editSentMessage(key: String, text: String, onSaved: () -> Unit) =
        performEditorAction("无法修改已发消息，请重试。") { state ->
            if (text.isBlank()) return@performEditorAction state
            val updated = database.withTransaction {
                check(dao.editManualSentMessage(state.workspace.id, key, state.workspace.sourceAccountId, text) == 1)
                refreshHistory(state.copy(reference = null, feedback = "已发消息已更新"))
            }
            onSaved()
            updated
        }

    fun configuredModel(service: ReplyService): ModelSelection = configuredModels.getValue(service)

    fun modelFor(use: ModelUse): ModelSelection = activeModels.getValue(use)

    fun clearModelSettingsError() { modelSettingsError = null }

    fun saveModelSettings(selection: ModelSelection, key: String, use: ModelUse?, onSaved: () -> Unit) =
        editModelSettings(selection.service, "无法保存模型设置，请重试。") {
            withContext(Dispatchers.IO) {
                if (key.isNotBlank()) keys.save(selection.service, key.trim())
                settings.save(selection, use)
            }
            activeModels = ModelUse.entries.associateWith(settings::active)
            configuredModels = configuredModels + (selection.service to settings.forService(selection.service))
            onSaved()
        }

    fun removeProviderKey(service: ReplyService) = editModelSettings(service, "无法删除密钥，请重试。") {
        withContext(Dispatchers.IO) { keys.clear(service) }
    }

    private fun editModelSettings(service: ReplyService, error: String, action: suspend () -> Unit) {
        if (modelSettingsBusy) return
        modelSettingsRevision++
        modelTests = modelTests - service
        if (service == ReplyService.GEMINI) geminiDiagnosis = null
        modelSettingsBusy = true
        modelSettingsError = null
        viewModelScope.launch {
            try {
                action()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                modelSettingsError = error
            } finally {
                modelKeys = ReplyService.entries.associateWith(keys::hasKey)
                modelSettingsBusy = false
            }
        }
    }

    fun attachImage(uri: Uri) = performEditorAction("无法打开这张图片，请重新选择。") { state ->
        val attachment = withContext(Dispatchers.IO) {
            loadChatImage(getApplication<Application>().contentResolver, uri)
        }
        state.withAttachment(attachment)
    }

    fun removeImage() = updateEditor { it.copy(attachment = null, feedback = null) }

    fun askAdvice() = performEditorAction("暂时无法获取 AI 建议，请重试。") { state ->
        val question = state.question.trim()
        if (question.isBlank()) return@performEditorAction state
        val workspace = state.workspace
        val model = modelFor(ModelUse.ADVICE)
        var useFullHistory = state.adviceFullHistory
        val manualCount = state.manualAdviceCount
        suspend fun relatedHistory() = withContext(Dispatchers.Default) { dao.findHistory(workspace, question) }
        var history = try {
            withContext(Dispatchers.Default) {
                if (useFullHistory || manualCount != null) dao.readFullHistory(workspace, manualCount)
                else dao.findHistory(workspace, question)
            }
        } catch (_: FullHistoryTooLargeException) {
            if (manualCount != null) return@performEditorAction state.copy(
                reference = null, feedback = "所选消息太长，请在「历史 → 手动选择」里调小条数。",
            )
            useFullHistory = false
            relatedHistory()
        }
        suspend fun ask(history: WorkspaceHistory, fullHistory: Boolean): ReplyResult {
            val advice = AdviceConversation(
                question = question,
                previous = dao.recentAdvice(workspace.id, System.currentTimeMillis()).map {
                    AdviceExchange(it.question, it.answer)
                },
                fullHistory = fullHistory,
                recentOnly = manualCount != null,
            )
            return generateWithModel(model, ReplyRequest(
                workspaceId = workspace.id,
                conversationId = workspace.sourceConversationId,
                recentMessages = history.messages,
                longTermDirection = state.goal,
                origin = ReplyDataOrigin.USER_APPROVED,
                advice = advice,
                importedMessageCount = history.total,
                personalProfile = activePersonalProfile(),
                contactProfile = activeContactProfile(workspace),
            ))
        }
        var result = ask(history, useFullHistory)
        if (useFullHistory && result is ReplyResult.Failure && result.code == ReplyFailureCode.CONTEXT_TOO_LARGE) {
            useFullHistory = false
            history = relatedHistory()
            result = ask(history, fullHistory = false)
        }
        val fellBack = state.adviceFullHistory && !useFullHistory
        if (fellBack) fullHistoryWorkspaces.remove(workspace.id)
        val updated = state.copy(adviceFullHistory = useFullHistory)
        when (result) {
            is ReplyResult.Failure -> {
                val error = if (manualCount != null && result.code == ReplyFailureCode.CONTEXT_TOO_LARGE) {
                    "所选消息超过当前型号的输入上限，请在「历史 → 手动选择」里调小条数。"
                } else result.message(model, "未返回完整建议，请重试。")
                updated.copy(reference = null, feedback = if (fellBack) "全部历史超出上限，已切到相关片段。$error" else error)
            }
            is ReplyResult.Draft -> {
                val expiresAt = System.currentTimeMillis() + ADVICE_RETENTION_MS
                dao.saveAdvice(SavedAdvice(workspace.id, question, result.text, expiresAt))
                val turn = ChatTurn.Advice(AdviceExchange(question, result.text), expiresAt)
                updated.copy(
                    question = "", turns = (state.turns + turn).keepRecentTurns(),
                    importedCount = history.total, reference = result.history,
                    feedback = if (fellBack) "全部历史超出单次上限，已用 ${result.history?.count ?: history.messages.size} 条相关历史回答。" else null,
                )
            }
        }
    }

    fun generateDraft() = performEditorAction("无法生成草稿，请重试。") { state ->
        val input = state.replyInput ?: return@performEditorAction state
        val prepared = persistIncoming(state, input)
        // Retain the saved message and retry target even if the model request fails.
        editor = prepared.copy(busy = true)
        generateFor(prepared, DraftTarget(input, prepared.lastReplyMessageKeys, state.direction), replace = prepared.lastReplyGenerated)
    }

    fun regenerateDraft(instruction: String) = performEditorAction("无法重新生成，请重试。") { state ->
        val target = state.draftTarget ?: return@performEditorAction state
        val revision = DraftRevision(state.draft, instruction.trim().ifBlank { "换一种自然的说法" })
        generateFor(state, target, replace = true, revision = revision)
    }

    private suspend fun generateFor(
        state: EditorState,
        draftTarget: DraftTarget,
        replace: Boolean,
        revision: DraftRevision? = null,
    ): EditorState {
        val (incoming, attachment) = draftTarget.input
        val workspace = state.workspace
        fun incomingMessage(text: String): ReplyMessage =
            ReplyMessage(workspace.id, workspace.sourceConversationId, ReplyMessageRole.OTHER, text)
        val target = incoming.ifEmpty { listOf("请根据当前附图拟一条回复。") }
        val intent = draftTarget.direction.prompt
        val history = withContext(Dispatchers.Default) {
            dao.findHistory(
                workspace, listOf(draftTarget.direction.note, revision?.instruction.orEmpty(), target.takeLast(4).joinToString("\n")).joinToString("\n"),
                forDraft = true, excludeKeys = draftTarget.keys,
                collectExamples = state.useReplyExamples,
            )
        }
        val latestReply = if (replace) state.turns.indexOfLast { it is ChatTurn.Reply } else -1
        val request = ReplyRequest(
            workspaceId = workspace.id,
            conversationId = workspace.sourceConversationId,
            recentMessages = history.messages + target.takeLast(6).map(::incomingMessage),
            sentExamples = history.examples,
            longTermDirection = state.goal,
            intent = intent,
            origin = ReplyDataOrigin.USER_APPROVED,
            image = attachment?.requestImage,
            importedMessageCount = history.total,
            personalProfile = activePersonalProfile(),
            contactProfile = activeContactProfile(workspace),
            revision = revision,
            useReplyExamples = state.useReplyExamples,
        )
        val model = modelFor(ModelUse.DRAFT)
        val result = generateWithModel(model, request)
        if (result is ReplyResult.Failure) return state.copy(feedback = result.message(model))
        result as ReplyResult.Draft
        val draft = result.text
        dao.saveDraftWithContext(workspace.id, draft, draftTarget.storedContext())
        val turn = ChatTurn.Reply(draftTarget.keys, attachment?.preview, draft)
        val turns = if (latestReply < 0) (state.turns + turn).keepRecentTurns()
            else state.turns.toMutableList().apply { this[latestReply] = turn }
        return state.copy(
            draft = draft,
            draftTarget = draftTarget,
            turns = turns,
            lastReplyGenerated = draftTarget.input == state.lastReplyInput && draftTarget.keys == state.lastReplyMessageKeys,
            importedCount = history.total,
            reference = result.history,
        )
    }

    private suspend fun generateWithModel(model: ModelSelection, request: ReplyRequest): ReplyResult {
        val apiKey = withContext(Dispatchers.IO) { keys.read(model.service) }
            ?: return ReplyResult.Failure(ReplyFailureCode.NOT_CONFIGURED)
        val provider = when (model.service) {
            ReplyService.DEEPSEEK -> {
                if (request.image != null && model.model.startsWith("deepseek-v4-pro")) {
                    return ReplyResult.Failure(ReplyFailureCode.UNSUPPORTED_IMAGE)
                }
                OpenAiCompatibleReplyProvider.deepSeek({ DeepSeekReplySettings(apiKey, model.model) })
            }
            ReplyService.QWEN -> {
                if (request.image != null && model.model in setOf(QWEN_FLASH_CHARACTER, QWEN_PLUS_CHARACTER, "qwen-flash-character")) {
                    return ReplyResult.Failure(ReplyFailureCode.UNSUPPORTED_IMAGE)
                }
                OpenAiCompatibleReplyProvider.qwen({ QwenReplySettings(apiKey, model.model, model.qwenBaseUrl) })
            }
            ReplyService.GEMINI -> OpenAiCompatibleReplyProvider.gemini(apiKey, model.model)
            ReplyService.DOUBAO -> OpenAiCompatibleReplyProvider.doubao(apiKey, model.model)
        }
        return withContext(Dispatchers.Default) {
            val result = ReplyGenerator(mapOf(model.service to provider)).generate(model.service, request)
            val purpose = when {
                request.origin == ReplyDataOrigin.SYNTHETIC -> "连接测试"
                request.advice != null -> ModelUse.ADVICE.label
                else -> ModelUse.DRAFT.label
            }
            recordUsage(model.service, model.model, purpose, result)
            result
        }
    }

    suspend fun tokenUsage(start: LocalDate, end: LocalDate) = dao.tokenUsageSummary(start.toString(), end.toString())

    suspend fun monthlyTokenUsage(today: LocalDate) = database.withTransaction {
        val start = today.withDayOfMonth(1)
        tokenUsage(start, today) to dao.dailyTokenUsage(start.toString(), today.toString())
    }

    private suspend fun recordUsage(service: ReplyService, model: String, purpose: String, result: ReplyResult) {
        val usage = result.usage ?: return
        try {
            dao.recordTokenUsage(TokenUsageRecord(
                LocalDate.now().toString(), purpose, service.displayName, model, usage.input, usage.output,
            ))
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            // A local statistics write must not discard the reply.
        }
    }

    private fun updateEditor(transform: (EditorState) -> EditorState) {
        val state = editor ?: return
        if (!state.busy) editor = transform(state)
    }

    private fun performEditorAction(errorMessage: String, action: suspend (EditorState) -> EditorState?) {
        val state = editor ?: return
        if (state.busy) return
        editor = state.copy(busy = true, feedback = null)
        editorOperation = viewModelScope.launch {
            editor = try {
                action(state)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                (editor ?: state).copy(busy = false, feedback = errorMessage)
            }
        }
    }

    override fun onCleared() {
        database.close()
    }
}

internal data class ImportState(
    val busy: Boolean = false,
    val report: ImportReport? = null,
    val error: String? = null,
    val dismissed: Boolean = false,
)

internal data class EditorState(
    val workspace: WorkspaceEntity,
    val direction: ReplyDirection = ReplyDirection(),
    val useReplyExamples: Boolean = true,
    val lastReplyInput: ReplyInput? = null,
    val lastReplyMessageKeys: Set<String> = emptySet(),
    val lastReplyGenerated: Boolean = false,
    val question: String = "",
    val adviceFullHistory: Boolean = false,
    val manualAdviceCount: Int? = null,
    val incoming: String = "",
    val draft: String = workspace.draft,
    val draftTarget: DraftTarget? = null,
    val history: List<HistoryRow> = emptyList(),
    val importedCount: Long = 0,
    val reference: HistoryReference? = null,
    val attachment: ChatImage? = null,
    val turns: List<ChatTurn> = emptyList(),
    val busy: Boolean = false,
    val feedback: String? = null,
) {
    val goal: String get() = workspace.relationshipGoal

    val replyInput: ReplyInput?
        get() {
            val messages = incomingMessages(incoming)
            return if (messages.isEmpty() && attachment == null) lastReplyInput else ReplyInput(messages, attachment)
        }

    fun withIncoming(text: String): EditorState {
        val messages = incomingMessages(text)
        val changedTarget = lastReplyInput != null && messages.isNotEmpty() &&
            (messages != lastReplyInput.messages || lastReplyInput.attachment != attachment)
        return copy(
            incoming = text, feedback = null,
            direction = if (changedTarget) ReplyDirection() else direction,
            lastReplyInput = lastReplyInput.takeUnless { changedTarget },
            lastReplyMessageKeys = if (changedTarget) emptySet() else lastReplyMessageKeys,
            lastReplyGenerated = !changedTarget && lastReplyGenerated,
        )
    }

    fun withAttachment(image: ChatImage): EditorState = copy(
        attachment = image,
        direction = if (lastReplyInput != null) ReplyDirection() else direction,
        lastReplyInput = null,
        lastReplyMessageKeys = emptySet(),
        lastReplyGenerated = false,
    )
}

internal data class ReplyInput(val messages: List<String>, val attachment: ChatImage?)

internal enum class ReplyApproach(val label: String, val instruction: String = "") {
    NATURAL("自然接话"),
    PROACTIVE("主动一点", "自然地把话题往前接一步，适合时提出一个轻松的追问。"),
    COMFORT("安慰一下", "先回应对方的感受，语气自然，少说教。"),
    INVITE("试探邀约", "有合适契机时提出一个轻量、容易拒绝的邀约。"),
    CLOSE("礼貌收尾", "简短接住对方的话并自然收尾，不主动开启新话题。"),
}

internal data class ReplyDirection(val approach: ReplyApproach = ReplyApproach.NATURAL, val note: String = "") {
    val prompt: String
        get() = when {
            note.isBlank() -> approach.instruction
            approach == ReplyApproach.NATURAL -> note.trim()
            else -> "${approach.instruction}\n如有冲突，优先遵循这条补充要求。\n${note.trim()}"
        }
}

internal sealed interface ChatTurn {
    data class Reply(val messageKeys: Set<String>, val image: Bitmap?, val draft: String) : ChatTurn
    data class Sent(val messageKey: String) : ChatTurn
    data class Advice(val exchange: AdviceExchange, val expiresAt: Long) : ChatTurn
}

private const val ADVICE_RETENTION_MS = 24 * 60 * 60 * 1_000L

private fun List<ChatTurn>.keepRecentTurns(): List<ChatTurn> {
    var otherTurns = 0
    val now = System.currentTimeMillis()
    return asReversed().filter { turn ->
        if (turn is ChatTurn.Advice) turn.expiresAt > now else ++otherTurns <= 12
    }.asReversed()
}

private const val CHAT_HISTORY_PAGE_SIZE = 40

internal fun incomingMessages(text: String): List<String> =
    text.lineSequence().map(String::trim).filter(String::isNotEmpty).toList()

private fun ReplyResult.Failure.message(model: ModelSelection, default: String = "未返回完整草稿，请重试。"): String = when (code) {
    ReplyFailureCode.NOT_CONFIGURED -> "请在模型设置里检查厂商、型号和 API Key。"
    ReplyFailureCode.AUTHENTICATION, ReplyFailureCode.PERMISSION_DENIED -> "${model.service.displayName} 拒绝了授权，请检查 API Key。"
    ReplyFailureCode.BILLING -> "${model.service.displayName} 账户余额不足。"
    ReplyFailureCode.RATE_LIMITED -> "请求过于频繁，稍后再试。"
    ReplyFailureCode.NETWORK, ReplyFailureCode.TIMEOUT -> "暂时无法连接 ${model.service.displayName}，请检查网络后重试。"
    ReplyFailureCode.SERVICE_UNAVAILABLE -> "${model.service.displayName} 暂时不可用，稍后再试。"
    ReplyFailureCode.CONTEXT_TOO_LARGE -> "${model.service.displayName} 的输入超出型号长度上限。请缩短输入或选择支持更长上下文的型号。"
    ReplyFailureCode.CONTENT_BLOCKED -> "${model.service.displayName} 的内容审核未通过。"
    ReplyFailureCode.REQUEST_REJECTED -> "${model.service.displayName} 拒绝了请求，请检查型号、文字或图片。" +
        (httpStatus?.let { "（HTTP $it）" } ?: "")
    ReplyFailureCode.UNSUPPORTED_IMAGE -> "这个型号只处理文字。请选择支持图片的型号，或移除附件。"
    else -> model.service.displayName + " " + default
}
