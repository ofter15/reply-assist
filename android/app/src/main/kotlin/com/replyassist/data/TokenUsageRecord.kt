package com.replyassist.data

import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

@Entity(tableName = "token_usage", indices = [Index("day")])
internal data class TokenUsageRecord(
    val day: String,
    val purpose: String,
    val provider: String,
    val model: String,
    val inputTokens: Long,
    val outputTokens: Long,
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
)

internal data class TokenUsageSummary(
    val purpose: String,
    val provider: String,
    val model: String,
    val inputTokens: Long,
    val outputTokens: Long,
    val requests: Long,
)

internal data class DailyTokenUsage(val day: String, val inputTokens: Long, val outputTokens: Long)
