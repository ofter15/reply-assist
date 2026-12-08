package com.replyassist.data

import androidx.room.Room
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import java.util.UUID
import org.junit.Assert.assertEquals
import org.junit.Test

class AdviceHistoryTest {
    @Test
    fun adviceIsSeparateFromMessagesScopedAndExpiresAtTheCutoff() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val databaseName = "advice-retention-test-${UUID.randomUUID()}.db"
        var database = Room.databaseBuilder(context, ReplyDatabase::class.java, databaseName).build()
        try {
            var dao = database.replyDao()
            dao.insertWorkspace(WorkspaceEntity("a", "me", "a", "A"))
            dao.insertWorkspace(WorkspaceEntity("b", "me", "b", "B"))
            dao.saveAdvice(SavedAdvice("a", "旧问题", "旧建议", 100))
            dao.saveAdvice(SavedAdvice("a", "最新问题", "最新建议", 101))
            dao.saveAdvice(SavedAdvice("b", "另一工作区", "另一建议", 102))
            database.close()
            database = Room.databaseBuilder(context, ReplyDatabase::class.java, databaseName).build()
            dao = database.replyDao()
            assertEquals(100L, dao.observeNextAdviceExpiry().first())
            assertEquals(listOf("最新建议"), dao.recentAdvice("a", 100).map { it.answer })
            assertEquals(emptyList<HistoryRow>(), dao.historyPage("a", Long.MAX_VALUE, Long.MAX_VALUE, false, 10))
            dao.deleteExpiredAdvice(100)
            assertEquals(101L, dao.observeNextAdviceExpiry().first())
            dao.deleteWorkspace("a")
            assertEquals(102L, dao.observeNextAdviceExpiry().first())
        } finally {
            database.close()
            context.deleteDatabase(databaseName)
        }
    }
}
