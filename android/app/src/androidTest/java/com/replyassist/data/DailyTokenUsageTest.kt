package com.replyassist.data

import androidx.room.Room
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test

class DailyTokenUsageTest {
    @Test
    fun groupsCallsByDateAndKeepsInputAndOutputSeparate() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val database = Room.inMemoryDatabaseBuilder(context, ReplyDatabase::class.java).build()
        try {
            val dao = database.replyDao()
            dao.recordTokenUsage(TokenUsageRecord("2026-11-30", "管家", "DeepSeek", "deepseek-flash", 5_000, 10))
            dao.recordTokenUsage(TokenUsageRecord("2026-12-01", "回复草稿", "千问", "qwen4-max", 900, 20))
            dao.recordTokenUsage(TokenUsageRecord("2026-12-01", "AI 建议", "DeepSeek", "deepseek-flash", 100, 40))
            dao.recordTokenUsage(TokenUsageRecord("2026-12-03", "管家", "DeepSeek", "deepseek-flash", 200, 10))
            dao.recordTokenUsage(TokenUsageRecord("2026-12-04", "管家", "DeepSeek", "deepseek-flash", 300, 10))

            assertEquals(
                listOf(DailyTokenUsage("2026-12-01", 1_000, 60), DailyTokenUsage("2026-12-03", 200, 10)),
                dao.dailyTokenUsage("2026-12-01", "2026-12-03"),
            )
        } finally {
            database.close()
        }
    }
}
