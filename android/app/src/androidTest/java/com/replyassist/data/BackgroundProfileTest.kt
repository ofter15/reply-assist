package com.replyassist.data

import androidx.room.Room
import androidx.test.platform.app.InstrumentationRegistry
import com.replyassist.generation.backgroundProfilePrompt
import com.replyassist.generation.parseBackgroundProfile
import com.replyassist.generation.profileSources
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.flow.first
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BackgroundProfileTest {
    @Test
    fun contactPinMovesTheContactAboveUnpinnedAndCanBeReversed() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val db = Room.inMemoryDatabaseBuilder(context, ReplyDatabase::class.java).build()
        try {
            val dao = db.replyDao()
            dao.insertWorkspace(WorkspaceEntity("a", "me", "a", "A"))
            dao.insertWorkspace(WorkspaceEntity("b", "me", "b", "B"))
            assertEquals(listOf("a", "b"), dao.observeContacts().first().map { it.id })
            dao.toggleContactPin("b", 123)
            assertEquals(listOf("b", "a"), dao.observeContacts().first().map { it.id })
            assertEquals(123L, dao.workspace("b")?.pinnedAt)
            dao.toggleContactPin("b", 124)
            assertEquals(listOf("a", "b"), dao.observeContacts().first().map { it.id })
        } finally {
            db.close()
        }
    }

    @Test
    fun profileVersionsActivateIndependentlyAndDeletingActiveFallsBackToOriginal() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val db = Room.inMemoryDatabaseBuilder(context, ReplyDatabase::class.java).build()
        try {
            val dao = db.replyDao()
            dao.insertWorkspace(WorkspaceEntity("w", "me", "other", "测试联系人", "原目标", profile = "原档案"))
            dao.saveAppProfile(AppProfile("personal", "原个人资料"))
            dao.addProfileVersion(ProfileVersion("w", 2, "联系人新版", "qwen4-max", "", id = 12))
            dao.addProfileVersion(ProfileVersion(null, 2, "个人新版", "deepseek-v4-pro", "", id = 13))
            assertNull(dao.activeProfileVersion("w"))
            assertEquals(3, dao.nextProfileVersion("w"))
            dao.selectProfileVersion(null, 13)
            dao.selectProfileVersion("w", 12)
            assertEquals("联系人新版", dao.activeProfileVersion("w"))
            assertEquals("个人新版", dao.activeProfileVersion(null))
            dao.deleteProfileVersion("w", 12)
            assertNull(dao.activeProfileVersion("w"))
            assertEquals("原档案", dao.workspace("w")?.profile)
            assertEquals("原目标", dao.workspace("w")?.relationshipGoal)
            assertEquals("原个人资料", dao.appProfile("personal"))
            assertEquals("个人新版", dao.activeProfileVersion(null))
            dao.selectProfileVersion(null, 0)
            assertNull(dao.activeProfileVersion(null))
        } finally {
            db.close()
        }
    }

    @Test
    fun samplesStayWithinSelectedContactAndOnlyAcceptPersonalFactsWithOwnEvidence() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val db = Room.inMemoryDatabaseBuilder(context, ReplyDatabase::class.java).build()
        try {
            val dao = db.replyDao()
            dao.insertWorkspace(WorkspaceEntity("a", "me", "a", "甲"))
            dao.insertWorkspace(WorkspaceEntity("b", "me", "b", "乙"))
            dao.insertMessages(listOf(
                MessageEntity("a", "1", "a", 1, "对方的资料"),
                MessageEntity("a", "2", "me", 2, "我去过西安"),
                MessageEntity("a", "3", "me", 3, "已删除", deleted = true),
                MessageEntity("b", "1", "me", 4, "另一个会话的内容"),
            ))
            val sources = dao.profileSources(listOf("a"))
            val prompt = backgroundProfilePrompt(personal = true, sources)
            assertTrue(prompt.jsonObject)
            assertEquals(2, JSONObject(prompt.contextJson).getJSONArray("messages").length())
            assertFalse(prompt.contextJson.contains("另一个会话"))
            assertFalse(prompt.contextJson.contains("已删除"))
            val schema = checkNotNull(backgroundProfilePrompt(personal = false, sources, strictSchema = true).jsonSchema)
            assertEquals(5, schema.getJSONArray("required").length())
            assertTrue(schema.getJSONObject("properties").has("examples"))
            assertFalse(schema.getJSONObject("properties").has("goal"))
            assertNull(parseBackgroundProfile("""{"facts":{"text":"其他人的资料","sources":["m1","fake"]}}""", true, sources))
            val valid = parseBackgroundProfile(
                """{"facts":{"text":"去过西安","sources":["m2"]},"goal":{"text":"邀约","sources":["m2"]}}""",
                true, sources,
            )
            assertEquals(mapOf("facts" to "去过西安"), valid?.fields)
            assertTrue(valid?.evidence?.contains("我去过西安") == true)
        } finally {
            db.close()
        }
    }
}
