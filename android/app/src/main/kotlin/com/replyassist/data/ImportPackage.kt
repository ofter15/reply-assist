package com.replyassist.data

import com.replyassist.reply.PROFILE_FIELD_LIMIT
import com.replyassist.reply.encodeProfile
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FilterInputStream
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.security.MessageDigest
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.longOrNull

internal data class ImportWorkspace(
    val sourceAccountId: String,
    val sourceConversationId: String,
    val displayName: String,
    val messagesFile: String,
    val relationshipGoal: String = "",
    val draft: String = "",
    val profile: String = "",
    val draftContext: String = "",
    val remark: String = "",
) {
    val id = stableKey(sourceAccountId, sourceConversationId)
}

internal data class ImportManifest(val workspaces: List<ImportWorkspace>, val personalProfile: String, val isBackup: Boolean)

internal data class ImportedMessage(
    val sourceMessageId: String?,
    val senderId: String,
    val timestamp: Long,
    val text: String,
)

internal class ImportFormatException(message: String) : Exception(message)

internal class ImportPackage(file: File) : AutoCloseable {
    private val zip = ZipFile(file)
    private val entries: Map<String, ZipEntry>

    init {
        try {
            val files = mutableMapOf<String, ZipEntry>()
            var expandedSize = 0L
            val allEntries = zip.entries()
            var entryCount = 0
            while (allEntries.hasMoreElements()) {
                val entry = allEntries.nextElement()
                if (++entryCount > 10_000) throw ImportFormatException("ZIP 条目过多。")
                if (entry.isDirectory) continue
                if (entry.size < 0 || entry.size > MAX_MESSAGE_FILE_BYTES) {
                    throw ImportFormatException("ZIP 内有文件超出大小限制。")
                }
                expandedSize += entry.size
                if (expandedSize > MAX_EXPANDED_BYTES) {
                    throw ImportFormatException("ZIP 解压后超出大小限制。")
                }
                if (files.put(entry.name, entry) != null) {
                    throw ImportFormatException("ZIP 内有同名文件。")
                }
            }
            entries = files
        } catch (error: Exception) {
            zip.close()
            throw error
        }
    }

    fun readManifest(): ImportManifest {
        val entry = entries["manifest.json"]
            ?: throw ImportFormatException("缺少 manifest.json。")
        val manifest = try {
            readEntry(entry, MAX_MANIFEST_BYTES) { input ->
                parseObject(decodeUtf8(input.readBytes()).removePrefix("\uFEFF"))
            }
        } catch (_: SerializationException) {
            throw ImportFormatException("manifest.json 格式无效。")
        } catch (_: IllegalArgumentException) {
            throw ImportFormatException("manifest.json 必须是 JSON 对象。")
        } catch (_: CharacterCodingException) {
            throw ImportFormatException("manifest.json 需要使用 UTF-8。")
        }
        val version = manifest.integer("schemaVersion")
        if (version != 1L && version != 2L) {
            throw ImportFormatException("请选择 schemaVersion 为 1 或 2 的导入包。")
        }
        val workspaces = manifest["workspaces"] as? JsonArray
            ?: throw ImportFormatException("manifest.json 缺少 workspaces 数组。")
        val isBackup = manifest.string("source") == "replyassist-backup"
        val seen = mutableSetOf<String>()
        val parsed = workspaces.mapIndexed { index, item ->
            val row = item as? JsonObject
                ?: throw ImportFormatException("第 ${index + 1} 个工作区无效。")
            val account = row.string("sourceAccountId")?.takeIf { it.isNotBlank() }
            val conversation = row.string("sourceConversationId")?.takeIf { it.isNotBlank() }
            val displayName = row.string("displayName")
            val fileName = row.string("messagesFile")?.takeIf(::isSafeRelativePath)
            if (account == null || conversation == null || displayName == null || fileName == null) {
                throw ImportFormatException("第 ${index + 1} 个工作区缺少有效的标识、名称或消息路径。")
            }
            ImportWorkspace(
                account, conversation, displayName, fileName,
                relationshipGoal = row.string("relationshipGoal").orEmpty(),
                draft = row.string("draft").orEmpty(),
                profile = if (version == 2L) row.profile("profile", "relationship", "memories", "style", "examples", "strategy") else "",
                draftContext = if (isBackup) row.string("draftContext").orEmpty() else "",
                remark = if (isBackup) row.string("remark").orEmpty().trim().take(80) else "",
            ).also {
                if (!seen.add(it.id)) throw ImportFormatException("导入包中有重复的工作区。")
            }
        }
        val personal = if (version == 2L) manifest.profile("personalProfile", "facts", "style") else ""
        return ImportManifest(parsed, personal, isBackup)
    }

    suspend fun readMessages(
        workspace: ImportWorkspace,
        onMessage: suspend (ImportedMessage) -> Unit,
        onInvalidLine: (Int) -> Unit,
    ) {
        val entry = entries[workspace.messagesFile]
            ?: throw ImportFormatException("缺少工作区消息文件。")
        readEntry(entry, MAX_MESSAGE_FILE_BYTES) { input ->
            val context = currentCoroutineContext()
            val line = ByteArrayOutputStream()
            var lineNumber = 1
            var tooLong = false

            suspend fun finishLine() {
                context.ensureActive()
                val message = if (tooLong) null else parseMessage(line.toByteArray(), lineNumber == 1)
                if (message == null) onInvalidLine(lineNumber) else onMessage(message)
                line.reset()
                tooLong = false
                lineNumber++
            }

            while (true) {
                when (val byte = input.read()) {
                    -1 -> break
                    '\n'.code -> finishLine()
                    else -> when {
                        line.size() < MAX_LINE_BYTES -> line.write(byte)
                        else -> tooLong = true
                    }
                }
            }
            if (line.size() > 0 || tooLong) finishLine()
        }
    }

    private inline fun <T> readEntry(entry: ZipEntry, limit: Long, read: (InputStream) -> T): T {
        if (entry.size > limit) throw ImportFormatException("ZIP 内文件超出大小限制。")
        val bounded = BoundedInputStream(zip.getInputStream(entry), entry.size)
        return bounded.buffered().use { input ->
            read(input).also {
                if (bounded.count != entry.size || bounded.crc.value != entry.crc) {
                    throw ImportFormatException("ZIP 内文件校验失败。")
                }
            }
        }
    }

    override fun close() = zip.close()

    companion object {
        const val MAX_ARCHIVE_BYTES = 256L * 1024 * 1024
        const val MAX_EXPANDED_BYTES = 1024L * 1024 * 1024
        const val MAX_MESSAGE_FILE_BYTES = 256L * 1024 * 1024
        const val MAX_MANIFEST_BYTES = 2L * 1024 * 1024
        const val MAX_LINE_BYTES = 1024 * 1024
    }
}

private fun JsonObject.profile(key: String, vararg fields: String): String {
    val value = this[key] ?: return ""
    val obj = value as? JsonObject ?: throw ImportFormatException("档案字段格式无效。")
    return encodeProfile(fields.mapNotNull { field ->
        if (field !in obj) return@mapNotNull null
        val text = obj.string(field)?.takeIf { it.length <= PROFILE_FIELD_LIMIT }
            ?: throw ImportFormatException("档案字段须为不超过 ${PROFILE_FIELD_LIMIT} 字的文本。")
        field to text
    }.toMap())
}

private class BoundedInputStream(input: InputStream, private val limit: Long) : FilterInputStream(input) {
    val crc = CRC32()
    var count = 0L
        private set

    override fun read(): Int {
        val byte = super.read()
        if (byte >= 0) {
            checkSize(1)
            crc.update(byte)
        }
        return byte
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        val read = super.read(buffer, offset, length)
        if (read > 0) {
            checkSize(read)
            crc.update(buffer, offset, read)
        }
        return read
    }

    private fun checkSize(length: Int) {
        count += length
        if (count > limit) throw ImportFormatException("ZIP 内文件大小与目录记录不符。")
    }
}

private fun parseMessage(bytes: ByteArray, firstLine: Boolean): ImportedMessage? {
    val row = try {
        val text = decodeUtf8(bytes)
        parseObject(if (firstLine) text.removePrefix("\uFEFF") else text)
    } catch (_: IllegalArgumentException) {
        return null
    } catch (_: CharacterCodingException) {
        return null
    }
    val originalId = when (row["sourceMessageId"]) {
        JsonNull -> null
        else -> row.string("sourceMessageId") ?: return null
    }
    val senderId = row.string("senderId")?.takeIf { it.isNotBlank() } ?: return null
    val timestamp = row.integer("timestamp") ?: return null
    val text = row.string("text") ?: return null
    return ImportedMessage(originalId, senderId, timestamp, text)
}

private fun parseObject(source: String): JsonObject =
    Json.parseToJsonElement(source) as? JsonObject ?: throw IllegalArgumentException()

private fun JsonObject.string(key: String): String? =
    (this[key] as? JsonPrimitive)?.takeIf { it.isString }?.content

private val jsonInteger = Regex("-?(0|[1-9][0-9]*)")

private fun JsonObject.integer(key: String): Long? =
    (this[key] as? JsonPrimitive)?.takeIf { !it.isString && jsonInteger.matches(it.content) }?.longOrNull

private fun decodeUtf8(bytes: ByteArray): String =
    Charsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString()

private fun isSafeRelativePath(path: String): Boolean =
    path != "manifest.json" && '\\' !in path && ':' !in path && '\u0000' !in path &&
        path.split('/').all { it.isNotEmpty() && it != "." && it != ".." }

internal fun stableKey(vararg fields: String): String {
    val digest = MessageDigest.getInstance("SHA-256")
    val size = ByteBuffer.allocate(Int.SIZE_BYTES)
    for (field in fields) {
        val bytes = field.toByteArray(Charsets.UTF_8)
        digest.update(size.putInt(0, bytes.size).array())
        digest.update(bytes)
    }
    val hex = "0123456789abcdef"
    return buildString(64) {
        for (byte in digest.digest()) {
            val value = byte.toInt() and 0xff
            append(hex[value ushr 4])
            append(hex[value and 0x0f])
        }
    }
}

internal class MessageKeys {
    private val occurrences = mutableMapOf<String, Int>()

    fun forMessage(message: ImportedMessage): String {
        message.sourceMessageId?.let { return "id:$it" }
        val fingerprint = stableKey(message.senderId, message.timestamp.toString(), message.text)
        // An ordinal preserves identical null-ID messages within one export.
        val occurrence = occurrences.merge(fingerprint, 1, Int::plus)
        return "content:$fingerprint:$occurrence"
    }
}
