package com.replyassist.data

import androidx.room.Dao
import androidx.room.ColumnInfo
import androidx.room.Database
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import kotlinx.coroutines.flow.Flow

@Entity(tableName = "workspaces")
internal data class WorkspaceEntity(
    @PrimaryKey val id: String,
    val sourceAccountId: String,
    val sourceConversationId: String,
    val displayName: String,
    val relationshipGoal: String = "",
    val draft: String = "",
    @ColumnInfo(defaultValue = "''") val profile: String = "",
    @ColumnInfo(defaultValue = "''") val draftContext: String = "",
    @ColumnInfo(defaultValue = "''") val remark: String = "",
    @ColumnInfo(defaultValue = "0") val pinnedAt: Long = 0,
) {
    val contactName: String get() = remark.ifBlank { displayName }
}

@Entity(tableName = "app_profiles")
internal data class AppProfile(@PrimaryKey val scope: String, val profile: String)

@Entity(
    tableName = "advice_history",
    foreignKeys = [ForeignKey(
        entity = WorkspaceEntity::class, parentColumns = ["id"], childColumns = ["workspaceId"],
        onDelete = ForeignKey.CASCADE,
    )],
    indices = [Index(value = ["workspaceId", "expiresAt"]), Index("expiresAt")],
)
internal data class SavedAdvice(
    val workspaceId: String,
    val question: String,
    val answer: String,
    val expiresAt: Long,
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
)

@Entity(
    tableName = "profile_versions",
    foreignKeys = [ForeignKey(
        entity = WorkspaceEntity::class, parentColumns = ["id"], childColumns = ["workspaceId"],
        onDelete = ForeignKey.CASCADE,
    )],
    indices = [Index("workspaceId")],
)
internal data class ProfileVersion(
    val workspaceId: String?,
    val number: Int,
    val profile: String,
    val model: String,
    val evidence: String,
    val active: Boolean = false,
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
)

@Entity(
    tableName = "messages",
    primaryKeys = ["workspaceId", "messageKey"],
    foreignKeys = [
        ForeignKey(
            entity = WorkspaceEntity::class,
            parentColumns = ["id"],
            childColumns = ["workspaceId"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
    indices = [Index(value = ["workspaceId", "timestamp"])],
)
internal data class MessageEntity(
    val workspaceId: String,
    val messageKey: String,
    val senderId: String,
    val timestamp: Long,
    val text: String,
    @ColumnInfo(defaultValue = "0") val deleted: Boolean = false,
)

internal data class ContactSummary(
    val id: String,
    val sourceAccountId: String,
    val sourceConversationId: String,
    val displayName: String,
    val messageCount: Long,
    val hasDraft: Boolean,
    val remark: String,
    val pinnedAt: Long,
) {
    val contactName: String get() = remark.ifBlank { displayName }
}

internal data class HistoryRow(val rowNumber: Long, val messageKey: String, val senderId: String, val timestamp: Long, val text: String)

internal data class BackupRow(
    val rowNumber: Long, val messageKey: String, val senderId: String, val timestamp: Long, val text: String,
)

internal const val MANUAL_ACCOUNT = "reply-assist:local"
internal const val MANUAL_MESSAGE_ID_PREFIX = "replyassist-manual-"

@Dao
internal interface ReplyDao {
    @Insert
    suspend fun saveAdvice(advice: SavedAdvice)

    @Query("SELECT * FROM advice_history WHERE workspaceId = :workspaceId AND expiresAt > :now ORDER BY id")
    suspend fun recentAdvice(workspaceId: String, now: Long): List<SavedAdvice>

    @Query("SELECT MIN(expiresAt) FROM advice_history")
    fun observeNextAdviceExpiry(): Flow<Long?>

    @Query("DELETE FROM advice_history WHERE expiresAt <= :now")
    suspend fun deleteExpiredAdvice(now: Long)

    @Query(
        """
        SELECT id, sourceAccountId, sourceConversationId, displayName, remark, pinnedAt, draft <> '' AS hasDraft,
            (SELECT COUNT(*) FROM messages WHERE workspaceId = workspaces.id AND deleted = 0) AS messageCount
        FROM workspaces
        ORDER BY pinnedAt DESC, COALESCE(NULLIF(remark, ''), displayName) COLLATE NOCASE, id
        """,
    )
    fun observeContacts(): Flow<List<ContactSummary>>

    @Query("SELECT * FROM workspaces WHERE id = :workspaceId")
    suspend fun workspace(workspaceId: String): WorkspaceEntity?

    @Query("SELECT COUNT(*) FROM messages WHERE workspaceId = :workspaceId AND deleted = 0")
    suspend fun messageCount(workspaceId: String): Long

    @Query("SELECT * FROM workspaces ORDER BY displayName, id")
    suspend fun backupWorkspaces(): List<WorkspaceEntity>

    @Query(
        """
        SELECT rowid AS rowNumber, messageKey, senderId, timestamp, text
        FROM messages WHERE workspaceId = :workspaceId AND deleted = 0 AND rowid > :afterRow
        ORDER BY rowid LIMIT 32
        """,
    )
    suspend fun backupPage(workspaceId: String, afterRow: Long): List<BackupRow>

    @Query(
        """
        SELECT rowid AS rowNumber, messageKey, senderId, timestamp,
            CASE WHEN :clip THEN SUBSTR(text, 1, 1800) ELSE text END AS text
        FROM messages
        WHERE workspaceId = :workspaceId AND deleted = 0
          AND (timestamp < :beforeTime OR (timestamp = :beforeTime AND rowid < :beforeRow))
        ORDER BY timestamp DESC, rowid DESC
        LIMIT :pageSize
        """,
    )
    suspend fun historyPage(
        workspaceId: String, beforeTime: Long, beforeRow: Long, clip: Boolean, pageSize: Int,
    ): List<HistoryRow>

    @Query("SELECT * FROM messages WHERE workspaceId = :workspaceId AND deleted = 0 AND messageKey IN (:keys)")
    suspend fun messagesByKeys(workspaceId: String, keys: List<String>): List<MessageEntity>

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertWorkspace(workspace: WorkspaceEntity): Long

    @Query("DELETE FROM workspaces WHERE id = :workspaceId")
    suspend fun deleteWorkspace(workspaceId: String): Int

    @Query("UPDATE workspaces SET displayName = :displayName WHERE id = :id AND displayName <> :displayName")
    suspend fun updateDisplayName(id: String, displayName: String)

    @Query("UPDATE workspaces SET remark = :remark WHERE id = :id")
    suspend fun saveRemark(id: String, remark: String)

    @Query("UPDATE workspaces SET pinnedAt = CASE WHEN pinnedAt = 0 THEN :now ELSE 0 END WHERE id = :id")
    suspend fun toggleContactPin(id: String, now: Long)

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertMessages(messages: List<MessageEntity>): List<Long>

    @Query("UPDATE messages SET deleted = 1, text = '' WHERE workspaceId = :workspaceId AND messageKey = :key AND deleted = 0")
    suspend fun deleteMessage(workspaceId: String, key: String): Int

    @Query(
        "UPDATE messages SET text = :text WHERE workspaceId = :workspaceId AND messageKey = :key AND senderId = :self " +
            "AND messageKey GLOB 'id:" + MANUAL_MESSAGE_ID_PREFIX + "*' AND deleted = 0",
    )
    suspend fun editManualSentMessage(workspaceId: String, key: String, self: String, text: String): Int

    @Query(
        "UPDATE messages SET deleted = 1, text = '' WHERE workspaceId = :workspaceId " +
            "AND messageKey GLOB 'id:" + MANUAL_MESSAGE_ID_PREFIX + "*' AND deleted = 0",
    )
    suspend fun expireManualMessages(workspaceId: String): Int

    @Query("UPDATE workspaces SET relationshipGoal = :goal WHERE id = :id")
    suspend fun saveGoal(id: String, goal: String)

    @Query("UPDATE workspaces SET draft = :draft WHERE id = :id")
    suspend fun saveDraft(id: String, draft: String)

    @Query("UPDATE workspaces SET draft = :draft, draftContext = :context WHERE id = :id")
    suspend fun saveDraftWithContext(id: String, draft: String, context: String)

    @Query("UPDATE workspaces SET profile = :profile WHERE id = :id")
    suspend fun saveContactProfile(id: String, profile: String)

    @Query("UPDATE workspaces SET profile = :profile, relationshipGoal = :goal WHERE id = :id")
    suspend fun saveWorkspaceProfile(id: String, profile: String, goal: String)

    @Query("SELECT profile FROM app_profiles WHERE scope = :scope")
    suspend fun appProfile(scope: String): String?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun saveAppProfile(profile: AppProfile)

    @Query("SELECT * FROM profile_versions WHERE workspaceId IS :workspaceId ORDER BY number")
    fun observeProfileVersions(workspaceId: String?): Flow<List<ProfileVersion>>

    @Query("SELECT profile FROM profile_versions WHERE workspaceId IS :workspaceId AND active = 1 LIMIT 1")
    suspend fun activeProfileVersion(workspaceId: String?): String?

    @Query("SELECT COALESCE(MAX(number), 1) + 1 FROM profile_versions WHERE workspaceId IS :workspaceId")
    suspend fun nextProfileVersion(workspaceId: String?): Int

    @Insert
    suspend fun addProfileVersion(version: ProfileVersion)

    @Query("UPDATE profile_versions SET active = (id = :selectedId) WHERE workspaceId IS :workspaceId")
    suspend fun selectProfileVersion(workspaceId: String?, selectedId: Long)

    @Query("UPDATE profile_versions SET profile = :profile WHERE workspaceId IS :workspaceId AND id = :id")
    suspend fun updateProfileVersion(workspaceId: String?, id: Long, profile: String): Int

    @Query("DELETE FROM profile_versions WHERE workspaceId IS :workspaceId AND id = :id")
    suspend fun deleteProfileVersion(workspaceId: String?, id: Long): Int

    @Query("""
        SELECT rowid AS rowNumber, messageKey, senderId, timestamp, SUBSTR(text, 1, 320) AS text
        FROM messages WHERE workspaceId = :workspaceId AND deleted = 0 AND TRIM(text) <> ''
        ORDER BY timestamp, rowid LIMIT :count OFFSET :offset
    """)
    suspend fun profileHistoryWindow(workspaceId: String, count: Int, offset: Long): List<HistoryRow>

    @Query("SELECT COUNT(*) FROM messages WHERE workspaceId = :workspaceId AND deleted = 0 AND TRIM(text) <> ''")
    suspend fun profileHistoryCount(workspaceId: String): Long

    @Insert
    suspend fun recordTokenUsage(usage: TokenUsageRecord)

    @Query("""
        SELECT purpose, provider, model, SUM(inputTokens) AS inputTokens, SUM(outputTokens) AS outputTokens,
            COUNT(*) AS requests
        FROM token_usage WHERE day BETWEEN :start AND :end
        GROUP BY purpose, provider, model ORDER BY SUM(inputTokens + outputTokens) DESC, purpose, provider, model
    """)
    suspend fun tokenUsageSummary(start: String, end: String): List<TokenUsageSummary>

    @Query("""
        SELECT day, SUM(inputTokens) AS inputTokens, SUM(outputTokens) AS outputTokens
        FROM token_usage WHERE day BETWEEN :start AND :end
        GROUP BY day ORDER BY day
    """)
    suspend fun dailyTokenUsage(start: String, end: String): List<DailyTokenUsage>
}

internal val profileMigration = object : Migration(1, 2) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("ALTER TABLE workspaces ADD COLUMN profile TEXT NOT NULL DEFAULT ''")
        db.execSQL("CREATE TABLE IF NOT EXISTS app_profiles (scope TEXT NOT NULL PRIMARY KEY, profile TEXT NOT NULL)")
    }
}

internal val messageDeletionMigration = object : Migration(2, 3) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("ALTER TABLE messages ADD COLUMN deleted INTEGER NOT NULL DEFAULT 0")
    }
}

internal val draftContextMigration = object : Migration(3, 4) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("ALTER TABLE workspaces ADD COLUMN draftContext TEXT NOT NULL DEFAULT ''")
    }
}

internal val contactRemarkMigration = object : Migration(4, 5) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("ALTER TABLE workspaces ADD COLUMN remark TEXT NOT NULL DEFAULT ''")
    }
}

internal val tokenUsageMigration = object : Migration(5, 6) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("""
            CREATE TABLE IF NOT EXISTS token_usage (
                day TEXT NOT NULL, purpose TEXT NOT NULL, provider TEXT NOT NULL, model TEXT NOT NULL,
                inputTokens INTEGER NOT NULL, outputTokens INTEGER NOT NULL, id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL
            )
        """.trimIndent())
        db.execSQL("CREATE INDEX IF NOT EXISTS index_token_usage_day ON token_usage (day)")
    }
}

internal val profileVersionsMigration = object : Migration(6, 7) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("""
            CREATE TABLE IF NOT EXISTS profile_versions (
                workspaceId TEXT, number INTEGER NOT NULL, profile TEXT NOT NULL, model TEXT NOT NULL, evidence TEXT NOT NULL,
                active INTEGER NOT NULL, id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                FOREIGN KEY(workspaceId) REFERENCES workspaces(id) ON UPDATE NO ACTION ON DELETE CASCADE
            )
        """.trimIndent())
        db.execSQL("CREATE INDEX IF NOT EXISTS index_profile_versions_workspaceId ON profile_versions (workspaceId)")
    }
}

internal val contactPinMigration = object : Migration(7, 8) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("ALTER TABLE workspaces ADD COLUMN pinnedAt INTEGER NOT NULL DEFAULT 0")
    }
}

internal val adviceHistoryMigration = object : Migration(8, 9) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("""
            CREATE TABLE IF NOT EXISTS advice_history (
                workspaceId TEXT NOT NULL, question TEXT NOT NULL, answer TEXT NOT NULL, expiresAt INTEGER NOT NULL,
                id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                FOREIGN KEY(workspaceId) REFERENCES workspaces(id) ON UPDATE NO ACTION ON DELETE CASCADE
            )
        """.trimIndent())
        db.execSQL("CREATE INDEX index_advice_history_workspaceId_expiresAt ON advice_history (workspaceId, expiresAt)")
        db.execSQL("CREATE INDEX index_advice_history_expiresAt ON advice_history (expiresAt)")
    }
}

@Database(
    entities = [WorkspaceEntity::class, MessageEntity::class, AppProfile::class, TokenUsageRecord::class,
        ProfileVersion::class, SavedAdvice::class],
    version = 9,
)
internal abstract class ReplyDatabase : RoomDatabase() {
    abstract fun replyDao(): ReplyDao
}
