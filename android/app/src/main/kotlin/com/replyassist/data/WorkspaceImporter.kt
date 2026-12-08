package com.replyassist.data

import androidx.room.withTransaction
import com.replyassist.reply.PERSONAL_SCOPE
import com.replyassist.reply.encodeProfile
import com.replyassist.reply.readContactProfile
import com.replyassist.reply.readPersonalProfile
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.util.zip.ZipException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

internal data class ImportReport(
    val importedWorkspaces: Int,
    val failedWorkspaces: Int,
    val newWorkspaces: Int,
    val newMessages: Long,
    val duplicateMessages: Long,
    val malformedRows: Long,
    val issues: List<String>,
    val omittedIssues: Long,
    val expiredManualMessages: Int = 0,
    val expiredManualWorkspaceIds: Set<String> = emptySet(),
)

internal data class ProfileChange(val target: String, val field: String, val current: String, val incoming: String)

internal class ProfileImportCancelled : Exception()

internal class WorkspaceImporter(
    private val database: ReplyDatabase,
    private val temporaryDirectory: File,
) {
    private val dao = database.replyDao()

    suspend fun import(
        confirmProfiles: suspend (List<ProfileChange>) -> Boolean = { true },
        openStream: () -> InputStream,
    ): ImportReport = withContext(Dispatchers.IO) {
        val cachedPackage = File.createTempFile("wxreply-", ".zip", temporaryDirectory)
        try {
            openStream().use { input ->
                cachedPackage.outputStream().use { output ->
                    val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
                    var total = 0L
                    while (true) {
                        currentCoroutineContext().ensureActive()
                        val bytes = input.read(buffer)
                        if (bytes == -1) break
                        total += bytes
                        if (total > ImportPackage.MAX_ARCHIVE_BYTES) {
                            throw ImportFormatException("导入包超出 256 MiB 大小限制。")
                        }
                        output.write(buffer, 0, bytes)
                    }
                }
            }
            try {
                ImportPackage(cachedPackage).use { archive ->
                    val manifest = archive.readManifest()
                    val changes = profileChanges(manifest)
                    if (changes.isNotEmpty() && !confirmProfiles(changes)) throw ProfileImportCancelled()
                    importWorkspaces(archive, manifest)
                }
            } catch (_: ZipException) {
                throw ImportFormatException("无法打开 ZIP。请重新导出 .wxreply.zip 文件。")
            }
        } finally {
            cachedPackage.delete()
        }
    }

    private suspend fun profileChanges(manifest: ImportManifest): List<ProfileChange> = buildList {
        if (manifest.personalProfile.isNotBlank()) {
            val local = readPersonalProfile(dao.appProfile(PERSONAL_SCOPE).orEmpty()).fields()
            val incoming = readPersonalProfile(manifest.personalProfile).fields()
            addAll(profileChanges("我的资料", local, incoming))
        }
        for (workspace in manifest.workspaces) {
            if (workspace.profile.isBlank()) continue
            val local = readContactProfile(dao.workspace(workspace.id)?.profile.orEmpty()).fields()
            val incoming = readContactProfile(workspace.profile).fields()
            addAll(profileChanges(workspace.displayName.ifBlank { workspace.sourceConversationId }, local, incoming))
        }
    }

    private suspend fun importWorkspaces(archive: ImportPackage, manifest: ImportManifest): ImportReport {
        var imported = 0
        var failed = 0
        var newWorkspaces = 0
        var newMessages = 0L
        var duplicates = 0L
        var malformedRows = 0L
        var expiredManualMessages = 0
        val expiredManualWorkspaceIds = mutableSetOf<String>()
        val issues = mutableListOf<String>()
        var omitted = 0L

        fun reportIssue(issue: String) {
            if (issues.size < MAX_REPORTED_ISSUES) issues.add(issue) else omitted++
        }

        if (manifest.personalProfile.isNotBlank()) {
            database.withTransaction {
                val local = readPersonalProfile(dao.appProfile(PERSONAL_SCOPE).orEmpty()).fields()
                val incoming = readPersonalProfile(manifest.personalProfile).fields()
                dao.saveAppProfile(AppProfile(PERSONAL_SCOPE, mergeProfiles(local, incoming)))
            }
        }
        manifest.workspaces.forEachIndexed { index, workspace ->
            val label = "工作区 ${index + 1}"
            var malformedInWorkspace = 0L
            val invalidLines = mutableListOf<Int>()
            try {
                val result = importWorkspace(archive, workspace, manifest.isBackup) { line ->
                    malformedInWorkspace++
                    if (invalidLines.size < MAX_REPORTED_ISSUES) invalidLines += line
                }
                imported++
                if (result.created) newWorkspaces++
                newMessages += result.newMessages
                duplicates += result.duplicates
                expiredManualMessages += result.expiredManualMessages
                if (result.expiredManualMessages > 0) expiredManualWorkspaceIds += workspace.id
                malformedRows += malformedInWorkspace
                for (line in invalidLines) reportIssue("${label}第 ${line} 行格式无效，已跳过。")
                omitted += malformedInWorkspace - invalidLines.size
            } catch (error: ImportFormatException) {
                failed++
                reportIssue("${label}导入失败。 ${error.message.orEmpty()}")
            } catch (_: IOException) {
                failed++
                reportIssue("${label}导入失败。无法读取消息文件。")
            }
        }
        return ImportReport(
            imported, failed, newWorkspaces, newMessages, duplicates, malformedRows, issues, omitted,
            expiredManualMessages, expiredManualWorkspaceIds,
        )
    }

    private suspend fun importWorkspace(
        archive: ImportPackage,
        workspace: ImportWorkspace,
        isBackup: Boolean,
        onInvalidLine: (Int) -> Unit,
    ): WorkspaceImportResult = database.withTransaction {
        val displayName = workspace.displayName.ifBlank { workspace.sourceConversationId }
        val created = dao.insertWorkspace(
            WorkspaceEntity(
                workspace.id, workspace.sourceAccountId, workspace.sourceConversationId, displayName,
                relationshipGoal = workspace.relationshipGoal, draft = workspace.draft, profile = workspace.profile,
                draftContext = workspace.draftContext,
                remark = workspace.remark,
            ),
        ) != -1L
        if (!created) {
            dao.updateDisplayName(workspace.id, displayName)
            if (workspace.profile.isNotBlank()) {
                val local = readContactProfile(dao.workspace(workspace.id)?.profile.orEmpty()).fields()
                val incoming = readContactProfile(workspace.profile).fields()
                dao.saveContactProfile(workspace.id, mergeProfiles(local, incoming))
            }
        }

        val batch = mutableListOf<MessageEntity>()
        val keys = MessageKeys()
        var newMessages = 0L
        var duplicates = 0L

        suspend fun writeBatch() {
            if (batch.isEmpty()) return
            val inserted = dao.insertMessages(batch).count { it != -1L }
            newMessages += inserted
            duplicates += batch.size - inserted
            batch.clear()
        }

        archive.readMessages(workspace, onMessage = { row ->
            batch.add(MessageEntity(workspace.id, keys.forMessage(row), row.senderId, row.timestamp, row.text))
            if (batch.size >= 100) writeBatch()
        }, onInvalidLine = onInvalidLine)
        writeBatch()
        val expired = if (!isBackup && !created && newMessages + duplicates > 0L) dao.expireManualMessages(workspace.id) else 0
        WorkspaceImportResult(created, newMessages, duplicates, expired)
    }

    private data class WorkspaceImportResult(
        val created: Boolean, val newMessages: Long, val duplicates: Long, val expiredManualMessages: Int,
    )

    private companion object {
        const val MAX_REPORTED_ISSUES = 20
    }
}

private fun profileChanges(target: String, local: Map<String, String>, incoming: Map<String, String>): List<ProfileChange> =
    incoming.mapNotNull { (field, value) ->
        val current = local[field].orEmpty()
        if (value.isBlank() || value == current) null else ProfileChange(target, field, current, value)
    }

private fun mergeProfiles(local: Map<String, String>, incoming: Map<String, String>): String =
    encodeProfile(incoming + local.filterValues { it.isNotBlank() })
