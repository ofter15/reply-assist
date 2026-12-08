package com.replyassist.data

import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.replyassist.DraftTarget
import com.replyassist.ReplyApproach
import com.replyassist.ReplyDirection
import com.replyassist.ReplyInput
import com.replyassist.restoreDraftTarget
import com.replyassist.reply.ADVICE_HISTORY_LIMIT
import com.replyassist.reply.ADVICE_HISTORY_MIN
import com.replyassist.reply.AdviceConversation
import com.replyassist.reply.AdviceExchange
import com.replyassist.reply.ContactProfile
import com.replyassist.reply.DraftRevision
import com.replyassist.reply.PersonalProfile
import com.replyassist.reply.ReplyMessage
import com.replyassist.reply.ReplyMessageRole
import com.replyassist.reply.ReplyRequest
import com.replyassist.reply.buildAdvicePrompt
import com.replyassist.reply.buildReplyPrompt
import com.replyassist.reply.PERSONAL_SCOPE
import com.replyassist.reply.readContactProfile
import com.replyassist.reply.readPersonalProfile
import java.io.ByteArrayOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class WorkspaceImporterTest {
    @Test
    fun tokenUsageGroupsOnlyTheRequestedDatesByPurposeAndModel() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val db = Room.inMemoryDatabaseBuilder(context, ReplyDatabase::class.java).build()
        try {
            val dao = db.replyDao()
            dao.recordTokenUsage(TokenUsageRecord("2026-12-07", "AI 建议", "千问", "qwen", 100, 20))
            dao.recordTokenUsage(TokenUsageRecord("2026-12-08", "AI 建议", "千问", "qwen", 50, 10))
            dao.recordTokenUsage(TokenUsageRecord("2026-12-08", "回复草稿", "千问", "qwen", 30, 5))
            val today = dao.tokenUsageSummary("2026-12-08", "2026-12-08")
            assertEquals(listOf(50L, 30L), today.map { it.inputTokens })
            val month = dao.tokenUsageSummary("2026-12-01", "2026-12-08")
            assertEquals(TokenUsageSummary("AI 建议", "千问", "qwen", 150, 30, 2), month.first())
        } finally {
            db.close()
        }
    }

    @Test
    fun phoneBackupRoundTripsMessagesAndRestoresSettingsOnlyForNewWorkspaces() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val source = Room.inMemoryDatabaseBuilder(context, ReplyDatabase::class.java).build()
        val destination = Room.inMemoryDatabaseBuilder(context, ReplyDatabase::class.java).build()
        try {
            val id = stableKey("fixture-account", "fixture-contact")
            val sample = fixture("虚构联系人", extraMessage = false, missingWorkspace = false)
            WorkspaceImporter(source, context.cacheDir).import { sample.inputStream() }
            source.replyDao().saveGoal(id, "轻松一点")
            source.replyDao().saveDraft(id, "带回来的草稿")
            source.replyDao().saveRemark(id, "旧备注")
            val output = ByteArrayOutputStream()
            assertEquals(BackupReport(1, 3), WorkspaceBackup(source, context.cacheDir).export { output })

            val bytes = output.toByteArray()
            val importer = WorkspaceImporter(destination, context.cacheDir)
            assertEquals(3L, importer.import { bytes.inputStream() }.newMessages)
            val dao = destination.replyDao()
            assertEquals("轻松一点", dao.workspace(id)?.relationshipGoal)
            assertEquals("带回来的草稿", dao.workspace(id)?.draft)
            assertEquals("旧备注", dao.workspace(id)?.contactName)
            assertEquals("旧备注", dao.observeContacts().first().single().contactName)
            dao.saveGoal(id, "更新后的目标")
            dao.saveDraft(id, "更新后的草稿")
            dao.saveRemark(id, "新备注")
            val duplicate = importer.import { bytes.inputStream() }
            assertEquals(0L, duplicate.newMessages)
            assertEquals(3L, duplicate.duplicateMessages)
            assertEquals("更新后的目标", dao.workspace(id)?.relationshipGoal)
            assertEquals("更新后的草稿", dao.workspace(id)?.draft)
            assertEquals("新备注", dao.workspace(id)?.contactName)
            importer.import { fixture("改名后的联系人", extraMessage = false, missingWorkspace = false).inputStream() }
            assertEquals("新备注", dao.workspace(id)?.contactName)
            dao.saveRemark(id, "")
            assertEquals("改名后的联系人", dao.workspace(id)?.contactName)
        } finally {
            source.close()
            destination.close()
        }
    }

    @Test
    fun fullAdviceIncludesAllImportedRowsInOrderAndPreservesLongMessages() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val database = Room.inMemoryDatabaseBuilder(context, ReplyDatabase::class.java).build()
        try {
            val dao = database.replyDao()
            val workspace = WorkspaceEntity("full-test", "self", "other", "虚构联系人")
            val longMessage = "旧消息\"".repeat(500) + "🙂末尾校验"
            dao.insertWorkspace(workspace)
            dao.insertWorkspace(WorkspaceEntity("separate", "self", "elsewhere", "另一个虚构联系人"))
            dao.insertMessages(listOf(
                MessageEntity(workspace.id, "old", "other", 1L, longMessage),
                MessageEntity("separate", "excluded", "elsewhere", 1L, "仅在另一个工作区"),
            ) + (2L..2136L).map { time ->
                val sender = if (time % 2 == 0L) "self" else "other"
                MessageEntity(workspace.id, "row-$time", sender, time, "测试消息 $time")
            })
            val history = dao.readFullHistory(workspace)
            val advice = AdviceConversation("分析全部聊天历史", emptyList(), fullHistory = true)
            val request = ReplyRequest(
                workspace.id, "other", history.messages,
                advice = advice, importedMessageCount = history.total,
            )
            val prompt = checkNotNull(buildAdvicePrompt(request, advice))
            val payload = JSONObject(prompt.contextJson)
            val conversation = payload.getJSONArray("recentConversation")
            assertEquals(2_136, conversation.length())
            assertEquals(longMessage, conversation.getJSONObject(0).getString("text"))
            assertEquals(2_136L, conversation.getJSONObject(2_135).getLong("importedAt"))
            val coverage = payload.getJSONObject("historyCoverage")
            assertTrue(coverage.getBoolean("fullHistory"))
            assertEquals(2_136, coverage.getInt("included"))
            assertEquals(1_068, coverage.getInt("self"))
            assertEquals(1_068, coverage.getInt("other"))
            assertTrue(!prompt.contextJson.contains("仅在另一个工作区"))
        } finally {
            database.close()
        }
    }

    @Test
    fun olderTopicAndBothSendersAreRetrievedWhenTheLatestPageIsOneSided() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val database = Room.inMemoryDatabaseBuilder(context, ReplyDatabase::class.java).build()
        try {
            val dao = database.replyDao()
            val workspace = WorkspaceEntity("test-a", "self", "other", "虚构联系人")
            dao.insertWorkspace(workspace)
            dao.insertWorkspace(WorkspaceEntity("test-b", "self", "elsewhere", "其他虚构联系人"))
            dao.insertMessages(listOf(
                MessageEntity("test-a", "older-topic", "other", 1L, "上次提到去看天文展"),
                MessageEntity("test-a", "older-reply", "self", 2L, "可以，周六见"),
                MessageEntity("test-a", "latest-incoming", "other", 3L, "回头聊"),
                MessageEntity("test-b", "other-workspace", "elsewhere", 4L, "另一个联系人的天文展"),
            ) + (5L..224L).map { MessageEntity("test-a", "recent-$it", "self", it, "我这边的最新消息") })
            val history = dao.findHistory(workspace, "之前提到的天文展怎么样？")
            assertEquals(223L, history.total)
            assertTrue(history.messages.any { it.text == "上次提到去看天文展" })
            assertTrue(history.messages.any { it.text == "回头聊" })
            assertTrue(history.messages.none { "另一个联系人" in it.text })
            assertTrue(history.messages.any { it.text == "可以，周六见" })
            val advice = AdviceConversation("之前提到的天文展怎么样？", emptyList())
            val request = ReplyRequest("test-a", "other", history.messages, advice = advice, importedMessageCount = history.total)
            val prompt = checkNotNull(buildAdvicePrompt(request, advice))
            val reference = checkNotNull(prompt.history)
            assertEquals(223L, reference.total)
            assertEquals(ADVICE_HISTORY_MIN, reference.count)
            assertTrue(reference.self > 0 && reference.other > 0)
        } finally {
            database.close()
        }
    }

    @Test
    fun adviceIncludesRecentConversationAndSeparateOlderMatchesWithinBudget() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val database = Room.inMemoryDatabaseBuilder(context, ReplyDatabase::class.java).build()
        try {
            val dao = database.replyDao()
            val workspace = WorkspaceEntity("advice", "self", "other", "虚构联系人")
            dao.insertWorkspace(workspace)
            val anchors = setOf(15, 35, 55, 75, 95, 115, 135)
            val longText = "近况🙂以及引号\"".repeat(160)
            val rows = (1..220).map { index ->
                val topic = if (index in anchors) "露营地点" else "聊了几句"
                MessageEntity(workspace.id, "row-$index", if (index % 2 == 0) "self" else "other",
                    index * 60L, "$longText $topic $index")
            }
            dao.insertMessages(rows.take(21))
            assertEquals(21, dao.findHistory(workspace, "冰岛").messages.size)
            dao.insertMessages(rows.drop(21))
            val noMatch = dao.findHistory(workspace, "冰岛")
            assertEquals((171..220).map { it * 60L }, noMatch.messages.map { it.timestamp })
            val history = dao.findHistory(workspace, "露营地点是怎么讨论的")
            assertEquals(ADVICE_HISTORY_LIMIT, history.messages.size)
            val times = history.messages.mapNotNull { it.timestamp }
            assertEquals((191..220).map { it * 60L }, times.takeLast(30))
            assertTrue(anchors.all { anchor -> (anchor - 2..anchor + 3).all { it * 60L in times } })

            val advice = AdviceConversation("露营地点是怎么讨论的？", List(4) { AdviceExchange(longText, longText) })
            val request = ReplyRequest(workspace.id, workspace.sourceConversationId, history.messages,
                advice = advice, importedMessageCount = history.total, longTermDirection = longText,
                personalProfile = PersonalProfile(longText, longText),
                contactProfile = ContactProfile(relationship = longText, style = longText, strategy = longText))
            val prompt = checkNotNull(buildAdvicePrompt(request, advice))
            val contextJson = JSONObject(prompt.contextJson)
            assertEquals(ADVICE_HISTORY_LIMIT, checkNotNull(prompt.history).count)
            assertEquals(ADVICE_HISTORY_LIMIT, contextJson.getJSONArray("recentConversation").length())
            assertTrue("露营地点" in prompt.contextJson)
            assertTrue((prompt.systemInstruction + prompt.contextJson).toByteArray().size <= 40_000)
        } finally {
            database.close()
        }
    }

    @Test
    fun draftKeepsRecentTurnsAndOlderTopicNeighborsAcrossHistoryPages() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val database = Room.inMemoryDatabaseBuilder(context, ReplyDatabase::class.java).build()
        try {
            val dao = database.replyDao()
            val contact = WorkspaceEntity("draft-test", "self", "other", "虚构联系人")
            val elsewhere = contact.copy(id = "separate", sourceConversationId = "someone-else")
            dao.insertWorkspace(contact)
            dao.insertWorkspace(elsewhere)
            val rows = (1..220).map { index ->
                val sender = if (index % 2 == 0 || index == 95) "self" else "other"
                val text = when (index) {
                    92 -> "你周六有空不"
                    93 -> "周六可以去看天文展"
                    94 -> "行啊"
                    95 -> "那八点见"
                    else -> "随便聊几句 $index"
                }
                MessageEntity(contact.id, "row-$index", sender, index * 60L, text)
            }
            dao.insertMessages(rows + MessageEntity(elsewhere.id, "private", "someone-else", 93 * 60L, "另一个联系人的天文展"))
            val history = dao.findHistory(contact, "你还想去看天文展吗？", forDraft = true)
            assertEquals(220L, history.total)
            assertEquals(60, history.messages.size)
            assertTrue(history.messages.takeLast(36).map { it.timestamp } == (185..220).map { it * 60L })
            assertTrue(listOf("你周六有空不", "周六可以去看天文展", "行啊", "那八点见").all { text ->
                history.messages.any { it.text == text }
            })
            val incoming = ReplyMessage(contact.id, contact.sourceConversationId, ReplyMessageRole.OTHER, "你还想去看天文展吗？")
            val request = ReplyRequest(
                workspaceId = contact.id,
                conversationId = contact.sourceConversationId,
                recentMessages = history.messages.map { message ->
                    ReplyMessage(message.workspaceId, message.conversationId, message.role, "长消息🙂".repeat(240) + message.text, message.timestamp)
                } + incoming,
                sentExamples = history.examples,
                importedMessageCount = history.total,
            )
            val prompt = checkNotNull(buildReplyPrompt(request))
            val contextJson = JSONObject(prompt.contextJson)
            val conversation = contextJson.getJSONArray("recentConversation")
            assertEquals(60, checkNotNull(prompt.history).count)
            assertEquals(incoming.text, conversation.getJSONObject(conversation.length() - 1).getString("text"))
            assertTrue(conversation.getJSONObject(conversation.length() - 1).getBoolean("replyTarget"))
            val examples = contextJson.getJSONArray("sentExamples")
            assertEquals(8, examples.length())
            assertTrue((0 until examples.length()).any { index ->
                "行啊\n那八点见" in examples.getJSONObject(index).getString("sentReply")
            })
            assertTrue("周六有空不" in prompt.contextJson)
            assertTrue("另一个联系人" !in prompt.contextJson)
            assertTrue((prompt.contextJson + prompt.systemInstruction).toByteArray().size <= 36_000)
        } finally {
            database.close()
        }
    }

    @Test
    fun manuallyCreatedContactCanBeDeletedWithItsLocalData() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val database = Room.inMemoryDatabaseBuilder(context, ReplyDatabase::class.java).build()
        try {
            val dao = database.replyDao()
            val contact = WorkspaceEntity("manual", MANUAL_ACCOUNT, "local-id", "刚认识的虚构朋友")
            dao.insertWorkspace(contact)
            assertEquals(0L, dao.messageCount(contact.id))
            dao.saveGoal(contact.id, "自然熟一点")
            dao.insertMessages(listOf(MessageEntity(contact.id, "fixture", "local-id", 1L, "测试消息")))
            assertEquals(1, dao.deleteWorkspace(contact.id))
            assertNull(dao.workspace(contact.id))
            assertEquals(0L, dao.messageCount(contact.id))
        } finally {
            database.close()
        }
    }

    @Test
    fun importedProfilesSurviveBackupAndSupplyDifferentContextToNewContacts() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val database = Room.inMemoryDatabaseBuilder(context, ReplyDatabase::class.java).build()
        val restored = Room.inMemoryDatabaseBuilder(context, ReplyDatabase::class.java).build()
        try {
            val dao = database.replyDao()
            val id = stableKey("profile-test", "known")
            dao.insertWorkspace(WorkspaceEntity(id, "profile-test", "known", "有历史的朋友", relationshipGoal = "保持联系",
                profile = """{"style":"手机确认的称呼"}"""))
            val pack = ByteArrayOutputStream().also { output ->
                ZipOutputStream(output).use { zip ->
                    zip.putNextEntry(ZipEntry("manifest.json"))
                    zip.write("""{"schemaVersion":2,"personalProfile":{"style":"用自然短句","facts":"可以聊观鸟"},"workspaces":[
                        {"sourceAccountId":"profile-test","sourceConversationId":"known","displayName":"有历史的朋友",
                        "messagesFile":"messages/one.jsonl","relationshipGoal":"包内目标",
                        "profile":{"style":"电脑整理的称呼","memories":"上次一起看了天文展\n旧的篮球赛","strategy":"接话再考虑邀约"}}]}
                    """.trimIndent().toByteArray())
                    zip.putNextEntry(ZipEntry("messages/one.jsonl"))
                    zip.write("""{"sourceMessageId":"real","senderId":"known","timestamp":1700000000,"text":"上次一起去看天文展"}""".toByteArray())
                }
            }.toByteArray()
            val importer = WorkspaceImporter(database, context.cacheDir)
            try {
                importer.import(confirmProfiles = { false }) { pack.inputStream() }
                error("取消后不能继续导入")
            } catch (_: ProfileImportCancelled) {
                assertNull(dao.appProfile(PERSONAL_SCOPE))
                assertEquals(0L, dao.messageCount(id))
            }
            val report = importer.import(confirmProfiles = { changes ->
                assertTrue(changes.any { it.current == "手机确认的称呼" && it.incoming == "电脑整理的称呼" })
                true
            }) { pack.inputStream() }
            assertEquals(1L, report.newMessages)
            val workspace = checkNotNull(dao.workspace(id))
            val contact = readContactProfile(workspace.profile)
            val personal = readPersonalProfile(dao.appProfile(PERSONAL_SCOPE).orEmpty())
            assertEquals("手机确认的称呼", contact.style)
            assertEquals("保持联系", workspace.relationshipGoal)
            val known = checkNotNull(buildReplyPrompt(ReplyRequest(
                id, "known", listOf(ReplyMessage(id, "known", ReplyMessageRole.OTHER, "天文展又开了吗")),
                personalProfile = personal, contactProfile = contact,
            )))
            assertTrue("上次一起看了天文展" in known.contextJson)
            assertTrue("旧的篮球赛" !in known.contextJson)
            val newContact = checkNotNull(buildReplyPrompt(ReplyRequest(
                "new", "new", listOf(ReplyMessage("new", "new", ReplyMessageRole.OTHER, "最近有什么爱好")),
                longTermDirection = "继续了解", personalProfile = personal,
            )))
            assertTrue("用自然短句" in newContact.contextJson)
            assertTrue("继续了解" in newContact.contextJson)
            assertTrue(!JSONObject(newContact.contextJson).has("contactProfile"))
            val backup = ByteArrayOutputStream()
            WorkspaceBackup(database, context.cacheDir).export { backup }
            WorkspaceImporter(restored, context.cacheDir).import { backup.toByteArray().inputStream() }
            assertEquals(contact, readContactProfile(checkNotNull(restored.replyDao().workspace(id)).profile))
            assertEquals(personal, readPersonalProfile(restored.replyDao().appProfile(PERSONAL_SCOPE).orEmpty()))
        } finally {
            database.close()
            restored.close()
        }
    }
    @Test
    fun repeatImportPreservesGoalAndDraftAndReportsMissingWorkspace() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val database = Room.inMemoryDatabaseBuilder(context, ReplyDatabase::class.java).build()
        try {
            val importer = WorkspaceImporter(database, context.cacheDir)
            val dao = database.replyDao()
            val id = stableKey("fixture-account", "fixture-contact")
            val initial = fixture("虚构联系人", extraMessage = false, missingWorkspace = false)
            val first = importer.import { initial.inputStream() }
            assertEquals(1, first.newWorkspaces)
            assertEquals(3L, first.newMessages)
            assertEquals(1L, first.malformedRows)
            dao.saveGoal(id, "保持联系")
            dao.saveDraft(id, "这是草稿")

            val renamed = fixture("虚构联系人改名", extraMessage = true, missingWorkspace = true)
            val second = importer.import { renamed.inputStream() }
            assertEquals(0, second.newWorkspaces)
            assertEquals(1L, second.newMessages)
            assertEquals(3L, second.duplicateMessages)
            assertEquals(1, second.failedWorkspaces)
            assertEquals(1L, second.malformedRows)
            assertEquals("虚构联系人改名", dao.workspace(id)?.displayName)
            assertEquals("保持联系", dao.workspace(id)?.relationshipGoal)
            assertEquals("这是草稿", dao.workspace(id)?.draft)
            assertEquals(4L, dao.observeContacts().first().single().messageCount)
            assertNull(dao.workspace(stableKey("fixture-account", "missing-contact")))

            val again = importer.import { renamed.inputStream() }
            assertEquals(0L, again.newMessages)
            assertEquals(4L, again.duplicateMessages)
        } finally {
            database.close()
        }
    }

    @Test
    fun manualIncomingSurvivesBackupAndExpiresOnlyOnReimportOfItsContact() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val source = Room.inMemoryDatabaseBuilder(context, ReplyDatabase::class.java).build()
        val restored = Room.inMemoryDatabaseBuilder(context, ReplyDatabase::class.java).build()
        try {
            val dao = source.replyDao()
            val importer = WorkspaceImporter(source, context.cacheDir)
            val original = fixture("虚构联系人", extraMessage = false, missingWorkspace = false)
            importer.import { original.inputStream() }
            val workspace = checkNotNull(dao.workspace(stableKey("fixture-account", "fixture-contact")))
            val extraContact = WorkspaceEntity("manual-other", MANUAL_ACCOUNT, "manual-test-peer", "另一位联系人")
            dao.insertWorkspace(extraContact)
            val added = dao.addIncomingText(workspace, listOf("手动补录的第一句", "手动补录的第二句"))
            dao.addIncomingText(extraContact, listOf("其他联系人的补录"))
            assertEquals(5L, dao.messageCount(workspace.id))
            val history = dao.readFullHistory(workspace)
            assertEquals(listOf("手动补录的第一句", "手动补录的第二句"), history.messages.takeLast(2).map { it.text })
            assertTrue(history.messages.takeLast(2).all { it.role == ReplyMessageRole.OTHER })
            assertEquals(3, dao.findHistory(workspace, "回复", forDraft = true, excludeKeys = added).messages.size)

            assertEquals(1, dao.deleteMessage(workspace.id, added.first()))
            assertEquals(1, dao.deleteMessage(workspace.id, "id:m1"))
            assertEquals(3L, dao.messageCount(workspace.id))
            assertTrue(dao.readFullHistory(workspace).messages.none { it.text in listOf("虚构记录", "手动补录的第一句") })
            val backup = ByteArrayOutputStream()
            WorkspaceBackup(source, context.cacheDir).export { backup }
            val restore = WorkspaceImporter(restored, context.cacheDir)
            restore.import { backup.toByteArray().inputStream() }
            val restoredDao = restored.replyDao()
            assertEquals(3L, restoredDao.messageCount(workspace.id))
            assertTrue(restoredDao.readFullHistory(workspace).messages.any { it.text == "手动补录的第二句" })
            assertEquals(0, restore.import { backup.toByteArray().inputStream() }.expiredManualMessages)
            assertEquals(3L, restoredDao.messageCount(workspace.id))

            val imported = importer.import { original.inputStream() }
            assertEquals(1, imported.expiredManualMessages)
            assertEquals(setOf(workspace.id), imported.expiredManualWorkspaceIds)
            assertEquals(2L, dao.messageCount(workspace.id))
            assertEquals(1L, dao.messageCount(extraContact.id))
            assertEquals(listOf("相同的两条", "相同的两条"), dao.readFullHistory(workspace).messages.map { it.text })
        } finally {
            source.close()
            restored.close()
        }
    }

    @Test
    fun confirmedOutgoingCanBeCorrectedAndDraftRevisionReloadsItsExactSource() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val source = Room.inMemoryDatabaseBuilder(context, ReplyDatabase::class.java).build()
        val restored = Room.inMemoryDatabaseBuilder(context, ReplyDatabase::class.java).build()
        try {
            val dao = source.replyDao()
            val workspace = WorkspaceEntity(stableKey(MANUAL_ACCOUNT, "peer"), MANUAL_ACCOUNT, "peer", "虚构联系人")
            dao.insertWorkspace(workspace)
            val original = listOf("原消息", "周末走不走")
            val keys = dao.addIncomingText(workspace, original)
            val draft = "旧的 AI 草稿"
            val target = DraftTarget(ReplyInput(original, null), keys, ReplyDirection(ReplyApproach.INVITE))
            dao.saveDraftWithContext(workspace.id, draft, target.storedContext())
            dao.addIncomingText(workspace, listOf("另一条较新的消息"))
            assertEquals(target, dao.restoreDraftTarget(checkNotNull(dao.workspace(workspace.id))))
            val revision = DraftRevision(draft, "短一点，先别约")
            val request = ReplyRequest(workspace.id, workspace.sourceConversationId, listOf(
                ReplyMessage(workspace.id, workspace.sourceConversationId, ReplyMessageRole.OTHER, original.last()),
            ), intent = target.direction.prompt, revision = revision)
            val prompt = checkNotNull(buildReplyPrompt(request))
            val json = JSONObject(prompt.contextJson)
            assertEquals("周末走不走", json.getJSONArray("recentConversation").getJSONObject(0).getString("text"))
            assertEquals(revision.instruction, json.getJSONObject("revision").getString("instruction"))
            assertEquals(draft, json.getJSONObject("revision").getString("previousDraft"))

            val sent = dao.addSentText(workspace, "实际发出的文字")
            assertEquals(1, dao.editManualSentMessage(workspace.id, sent, workspace.sourceAccountId, "修正后\n实际发出的文字"))
            assertEquals(0, dao.editManualSentMessage(workspace.id, keys.first(), workspace.sourceAccountId, "不应修改对方"))
            val history = dao.readFullHistory(workspace)
            assertEquals(4L, history.total)
            assertEquals("修正后\n实际发出的文字", history.messages.last().text)
            assertEquals(ReplyMessageRole.SELF, history.messages.last().role)
            assertTrue(history.messages.none { it.text == draft })

            val backup = ByteArrayOutputStream()
            WorkspaceBackup(source, context.cacheDir).export { backup }
            WorkspaceImporter(restored, context.cacheDir).import { backup.toByteArray().inputStream() }
            val restoreDao = restored.replyDao()
            assertEquals(target, restoreDao.restoreDraftTarget(checkNotNull(restoreDao.workspace(workspace.id))))
            assertEquals(1, restoreDao.deleteMessage(workspace.id, keys.first()))
            assertNull(restoreDao.restoreDraftTarget(checkNotNull(restoreDao.workspace(workspace.id))))
        } finally {
            source.close()
            restored.close()
        }
    }

    private fun fixture(displayName: String, extraMessage: Boolean, missingWorkspace: Boolean): ByteArray {
        val output = ByteArrayOutputStream()
        val missing = if (missingWorkspace) """
            ,{"sourceAccountId":"fixture-account","sourceConversationId":"missing-contact",
              "displayName":"虚构联系人二","messagesFile":"messages/missing.jsonl"}
        """.trimIndent() else ""
        ZipOutputStream(output).use { zip ->
            zip.putNextEntry(ZipEntry("manifest.json"))
            zip.write(
                """
                {"schemaVersion":1,"workspaces":[
                    {"sourceAccountId":"fixture-account","sourceConversationId":"fixture-contact",
                     "displayName":"$displayName","messagesFile":"messages/0001.jsonl"}$missing
                ]}
                """.trimIndent().toByteArray(Charsets.UTF_8),
            )
            zip.closeEntry()
            zip.putNextEntry(ZipEntry("messages/0001.jsonl"))
            val withId = """{"sourceMessageId":"m1","senderId":"fixture-account","timestamp":1700000000,"text":"虚构记录"}"""
            val noId = """{"sourceMessageId":null,"senderId":"fixture-contact","timestamp":1700000001,"text":"相同的两条"}"""
            val extra = """{"sourceMessageId":"m2","senderId":"fixture-contact","timestamp":1700000002,"text":"新消息"}"""
            val rows = mutableListOf(withId, noId, noId, "invalid")
            if (extraMessage) rows += extra
            zip.write(rows.joinToString("\n").toByteArray(Charsets.UTF_8))
            zip.closeEntry()
        }
        return output.toByteArray()
    }
}
