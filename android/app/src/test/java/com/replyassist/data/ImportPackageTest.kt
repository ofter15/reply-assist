package com.replyassist.data

import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertThrows
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ImportPackageTest {
    @get:Rule
    val scratch = TemporaryFolder()

    @Test
    fun readsV1AndReportsInvalidRowsByLineNumber() = runBlocking {
        val archiveFile = archive(
            entries = mapOf(
                "manifest.json" to manifest(),
                "messages/0001.jsonl" to """
                    {"sourceMessageId":"m1","senderId":"sample-owner","timestamp":1700000000,"text":"虚构消息"}
                    {"sourceMessageId":null,"senderId":"sample-contact","timestamp":1700000001,"text":"测试🙂\n换行"}
                    {"sourceMessageId":16,"senderId":"sample-contact","timestamp":1700000002,"text":"无效"}
                    {"sourceMessageId":null,"senderId":"sample-contact","timestamp":1700000003.0,"text":"无效"}
                    {"sourceMessageId":null,"senderId":"sample-contact","timestamp":"1700000004","text":"无效"}
                    {"senderId":"sample-contact","timestamp":1700000005,"text":"缺少 ID"}
                    malformed
                """.trimIndent(),
            ),
        )
        ImportPackage(archiveFile).use { archive ->
            val workspace = archive.readManifest().workspaces.single()
            val messages = mutableListOf<ImportedMessage>()
            val invalid = mutableListOf<Int>()
            archive.readMessages(workspace, { messages += it }, { invalid += it })
            assertEquals("sample-owner", workspace.sourceAccountId)
            assertEquals(listOf("m1", null), messages.map { it.sourceMessageId })
            assertEquals("测试🙂\n换行", messages.last().text)
            assertEquals(listOf(3, 4, 5, 6, 7), invalid)
        }
    }

    @Test
    fun rejectsUnknownSchemaAndNonRelativeEntryPaths() {
        val unknown = archive(mapOf("manifest.json" to manifest(schema = 3)))
        val traversal = archive(mapOf("manifest.json" to manifest(path = "../0001.jsonl")))
        ImportPackage(unknown).use { archive ->
            assertThrows(ImportFormatException::class.java) { archive.readManifest() }
        }
        ImportPackage(traversal).use { archive ->
            assertThrows(ImportFormatException::class.java) { archive.readManifest() }
        }
    }

    @Test
    fun workspaceIdentityUsesBothIdentifiersAndIgnoresDisplayName() {
        val original = ImportWorkspace("ab", "c", "联系人甲", "messages/1.jsonl")
        val renamed = original.copy(displayName = "联系人乙", messagesFile = "messages/2.jsonl")
        assertEquals(original.id, renamed.id)
        assertNotEquals(original.id, original.copy(sourceAccountId = "other").id)
        assertNotEquals(original.id, original.copy(sourceConversationId = "d").id)
        assertNotEquals(original.id, original.copy(sourceAccountId = "a", sourceConversationId = "bc").id)
    }

    @Test
    fun nullIdsPreserveIdenticalRowsAndRepeatDeterministically() {
        val message = ImportedMessage(null, "sender", 1700000000, "合成消息")
        val firstImport = MessageKeys()
        val secondImport = MessageKeys()
        val first = firstImport.forMessage(message)
        val second = firstImport.forMessage(message)
        assertNotEquals(first, second)
        assertEquals(first, secondImport.forMessage(message))
        assertEquals(second, secondImport.forMessage(message))
        assertEquals("id:real1", firstImport.forMessage(message.copy(sourceMessageId = "real1")))
    }

    private fun archive(entries: Map<String, String>): File {
        val file = scratch.newFile()
        ZipOutputStream(file.outputStream()).use { zip ->
            for ((path, data) in entries) {
                zip.putNextEntry(ZipEntry(path))
                zip.write(data.toByteArray(Charsets.UTF_8))
                zip.closeEntry()
            }
        }
        return file
    }

    private fun manifest(schema: Int = 1, path: String = "messages/0001.jsonl") = """
        {"schemaVersion":$schema,"workspaces":[
            {"sourceAccountId":"sample-owner","sourceConversationId":"sample-contact",
             "displayName":"虚构联系人","messagesFile":"$path"}
        ]}
    """.trimIndent()
}
