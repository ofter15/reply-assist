package com.replyassist.data

import androidx.room.withTransaction
import com.replyassist.reply.PERSONAL_SCOPE
import com.replyassist.reply.profileJson
import com.replyassist.reply.readContactProfile
import com.replyassist.reply.readPersonalProfile
import java.io.File
import java.io.OutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

internal data class BackupReport(val workspaces: Int, val messages: Long)

internal class WorkspaceBackup(private val database: ReplyDatabase, private val temporaryDirectory: File) {
    private val dao = database.replyDao()

    suspend fun export(openDestination: () -> OutputStream): BackupReport = withContext(Dispatchers.IO) {
        val temporary = File.createTempFile("reply-assist-backup-", ".zip", temporaryDirectory)
        try {
            val report = database.withTransaction {
                ZipOutputStream(temporary.outputStream().buffered()).use { writeArchive(it) }
            }
            verifyLimit(temporary.length() <= ImportPackage.MAX_ARCHIVE_BYTES)
            openDestination().use { destination ->
                temporary.inputStream().use { input ->
                    val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
                    while (true) {
                        currentCoroutineContext().ensureActive()
                        val size = input.read(buffer)
                        if (size == -1) break
                        destination.write(buffer, 0, size)
                    }
                }
            }
            report
        } finally {
            temporary.delete()
        }
    }

    private suspend fun writeArchive(zip: ZipOutputStream): BackupReport {
        val workspaces = dao.backupWorkspaces()
        verifyLimit(workspaces.size < 10_000)
        val personal = profileJson(readPersonalProfile(dao.appProfile(PERSONAL_SCOPE).orEmpty()).fields())
        val manifest = buildJsonObject {
            put("schemaVersion", if (personal != null || workspaces.any { it.profile.isNotBlank() }) 2 else 1)
            put("source", "replyassist-backup")
            personal?.let { put("personalProfile", it) }
            put("workspaces", buildJsonArray {
                workspaces.forEachIndexed { index, workspace ->
                    add(buildJsonObject {
                        put("sourceAccountId", workspace.sourceAccountId)
                        put("sourceConversationId", workspace.sourceConversationId)
                        put("displayName", workspace.displayName)
                        if (workspace.remark.isNotBlank()) put("remark", workspace.remark)
                        put("relationshipGoal", workspace.relationshipGoal)
                        put("draft", workspace.draft)
                        if (workspace.draft.isNotBlank() && workspace.draftContext.isNotBlank()) {
                            put("draftContext", workspace.draftContext)
                        }
                        profileJson(readContactProfile(workspace.profile).fields())?.let { put("profile", it) }
                        put("messagesFile", messagesPath(index))
                    })
                }
            })
        }.toString().encodeToByteArray()
        verifyLimit(manifest.size <= ImportPackage.MAX_MANIFEST_BYTES)
        zip.putNextEntry(ZipEntry("manifest.json"))
        zip.write(manifest)
        zip.closeEntry()

        var expanded = manifest.size.toLong()
        var count = 0L
        for ((index, workspace) in workspaces.withIndex()) {
            zip.putNextEntry(ZipEntry(messagesPath(index)))
            var after = 0L
            var fileBytes = 0L
            while (true) {
                currentCoroutineContext().ensureActive()
                val page = dao.backupPage(workspace.id, after)
                if (page.isEmpty()) break
                for (row in page) {
                    // Preserve original IDs. Null-ID occurrence numbers are reconstructed in row order.
                    val line = buildJsonObject {
                        if (row.messageKey.startsWith("id:")) put("sourceMessageId", row.messageKey.removePrefix("id:"))
                        else put("sourceMessageId", JsonNull)
                        put("senderId", row.senderId)
                        put("timestamp", row.timestamp)
                        put("text", row.text)
                    }.toString().encodeToByteArray()
                    verifyLimit(line.size <= ImportPackage.MAX_LINE_BYTES)
                    fileBytes += line.size + 1
                    expanded += line.size + 1
                    verifyLimit(fileBytes <= ImportPackage.MAX_MESSAGE_FILE_BYTES && expanded <= ImportPackage.MAX_EXPANDED_BYTES)
                    zip.write(line)
                    zip.write('\n'.code)
                    count++
                }
                after = page.last().rowNumber
            }
            zip.closeEntry()
        }
        return BackupReport(workspaces.size, count)
    }

    private fun verifyLimit(inBounds: Boolean) {
        if (!inBounds) throw ImportFormatException("聊天数据超出单个备份包的大小上限。")
    }

    private fun messagesPath(index: Int) = "messages/${index + 1}.jsonl"
}
