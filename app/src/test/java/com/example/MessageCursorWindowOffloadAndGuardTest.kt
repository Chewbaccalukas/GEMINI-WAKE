package com.example

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.data.db.AppDatabase
import com.example.data.model.ActiveMessageSummary
import com.example.data.model.ChatMessage
import com.example.data.model.ChatSession
import com.example.data.model.MessagePayloadOffloadManager
import com.example.data.repository.ChatRepository
import com.example.data.repository.MessageRepository
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

/**
 * Verifies the fix for production crash `android.database.sqlite.SQLiteBlobTooBigException:
 * Row too big to fit into CursorWindow` inside `MessageDao.observeActiveMessagesSince`:
 *
 * 1. `MessageDao.observeActiveMessagesSince` selects `ActiveMessageSummary` with
 *    `SUBSTR(content, 1, 500) AS contentPreview`, `LENGTH(content) AS contentLength`, and `LIMIT 5000`.
 * 2. Repository writes (`> 250 KB`) offload oversized payloads and inline Base64 data URIs to
 *    `context.filesDir/messages/`, store only a 500-char preview + file reference in SQLite,
 *    transparently hydrate the full payload when opened/loaded on demand (`getMessageByIdSync`,
 *    `getFullMessageById`, `getMessagesForChatSync`), and delete the offloaded `.bin` file on
 *    message or chat deletion.
 * 3. `MessagePayloadOffloadManager.runStartupOversizedRowGuard` recovers pre-existing `> 500 KB`
 *    rows in SQLite via chunked `SUBSTR` extraction to `filesDir/messages/msg_<id>.bin` and
 *    500-char preview replacement in SQLite so users stuck in a CursorWindow startup crash loop
 *    recover immediately on app update without losing their message text.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class MessageCursorWindowOffloadAndGuardTest {

    private lateinit var context: Context
    private lateinit var db: AppDatabase
    private lateinit var messageRepository: MessageRepository
    private lateinit var chatRepository: ChatRepository
    private var testChatId: Long = 1L

    @Before
    fun setUp() = runBlocking {
        context = ApplicationProvider.getApplicationContext()
        MessagePayloadOffloadManager.initialize(context)
        File(context.filesDir, MessagePayloadOffloadManager.MESSAGES_DIR_NAME).deleteRecursively()

        db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        messageRepository = MessageRepository(db.messageDao(), db.chatDao())
        chatRepository = ChatRepository(db.chatDao(), db.messageDao())

        testChatId = db.chatDao().insertChat(
            ChatSession(
                title = "CursorWindow Test Session",
                wakeWord = "Gemi",
                createdAt = 1_700_000_000_000L
            )
        )
    }

    @After
    fun tearDown() {
        if (::db.isInitialized) {
            db.close()
        }
        File(context.filesDir, MessagePayloadOffloadManager.MESSAGES_DIR_NAME).deleteRecursively()
    }

    @Test
    fun observeActiveMessagesSince_returnsLightweight500CharPreviewAndMetadata() = runBlocking {
        val longText = "A".repeat(1_200)
        val msgId = messageRepository.insertMessage(
            ChatMessage(
                chatId = testChatId,
                sender = "user",
                content = longText,
                timestamp = 1_700_000_010_000L,
                triggeredByWakeWord = true
            )
        )
        assertTrue(msgId > 0L)

        val summaries = db.messageDao().observeActiveMessagesSince(0L).first()
        assertEquals(1, summaries.size)

        val summary = summaries.first()
        assertEquals(msgId, summary.id)
        assertEquals(testChatId, summary.chatId)
        assertEquals("user", summary.sender)
        assertEquals(ActiveMessageSummary.PREVIEW_MAX_CHARS, summary.contentPreview.length)
        assertEquals(1_200, summary.contentLength)
        assertTrue(summary.isTruncatedOrOffloaded)
        assertTrue(summary.triggeredByWakeWord)

        // Full message is still retrievable on demand via getMessageByIdSync
        val fullMsg = messageRepository.getFullMessageById(msgId)
        assertNotNull(fullMsg)
        assertEquals(1_200, fullMsg!!.content.length)
        assertEquals(longText, fullMsg.content)
    }

    @Test
    fun repositoryWrite_offloadsPayloadOver250KB_hydratesTransparently_andCleansUpOnDelete() = runBlocking {
        // 320 KB payload (> 250 KB threshold)
        val hugePayload = buildString(330_000) {
            append("START_MARKER_")
            repeat(32_000) {
                append("0123456789")
            }
            append("_END_MARKER")
        }
        assertTrue(hugePayload.toByteArray(Charsets.UTF_8).size > MessagePayloadOffloadManager.WRITE_OFFLOAD_THRESHOLD_BYTES)

        val insertedId = messageRepository.insertMessage(
            ChatMessage(
                chatId = testChatId,
                sender = "gemini",
                content = hugePayload,
                timestamp = 1_700_000_020_000L
            )
        )
        assertTrue(insertedId > 0L)

        // Verify raw SQLite row in chat_messages is small (< 2 KB) and contains the offload marker
        val rawSqliteRow = db.messageDao().getMessageByIdSync(insertedId)
        assertNotNull(rawSqliteRow)
        assertTrue(
            "Expected raw SQLite content length < 1000 chars, but was ${rawSqliteRow!!.content.length}",
            rawSqliteRow.content.length < 1_000
        )
        assertTrue(
            "Expected offload marker in raw SQLite row",
            rawSqliteRow.content.contains("[[GEMI_OFFLOADED_PAYLOAD:")
        )
        val messagesDir = File(context.filesDir, MessagePayloadOffloadManager.MESSAGES_DIR_NAME)
        val binFiles = messagesDir.listFiles { file -> file.name.endsWith(".bin") }.orEmpty()
        assertEquals("Expected 1 offloaded .bin file on disk", 1, binFiles.size)
        val offloadedFile = binFiles.first()
        assertTrue("Expected offloaded .bin file to exist on disk", offloadedFile.exists())

        // Verify observeActiveMessagesSince returns bounded <= 500-char preview
        val summaries = messageRepository.observeActiveMessagesSince(0L).first()
        val summary = summaries.first { it.id == insertedId }
        assertTrue(summary.contentPreview.length <= ActiveMessageSummary.PREVIEW_MAX_CHARS)
        assertTrue(summary.contentPreview.startsWith("START_MARKER_"))

        // Verify transparent hydration when message is opened via getMessageByIdSync / getMessagesForChatSync
        val hydratedById = messageRepository.getMessageByIdSync(insertedId)
        assertNotNull(hydratedById)
        assertEquals(hugePayload.length, hydratedById!!.content.length)
        assertEquals(hugePayload, hydratedById.content)

        val hydratedChatList = messageRepository.getMessagesForChatSync(testChatId)
        assertEquals(1, hydratedChatList.size)
        assertEquals(hugePayload, hydratedChatList.first().content)

        // Verify deleting the message removes the offloaded .bin file from filesDir
        messageRepository.deleteMessage(insertedId)
        assertFalse("Expected offloaded .bin file to be deleted after deleteMessage", offloadedFile.exists())
    }

    @Test
    fun startupOversizedRowGuard_recoversExistingRowsOver500KB_andPreservesFullTextInFilesDir() = runBlocking {
        // Simulate a legacy pre-v73 row > 500 KB (e.g. 750 KB) inserted directly via raw Room @Insert
        // (bypassing the repository / insertMessageSafely write interceptor)
        val legacyHugeContent = buildString(760_000) {
            append("LEGACY_HEADER_")
            repeat(75_000) {
                append("ABCDEFGHIJ")
            }
            append("_LEGACY_FOOTER")
        }
        val legacyId = db.messageDao().insertMessage(
            ChatMessage(
                chatId = testChatId,
                sender = "gemini",
                content = legacyHugeContent,
                timestamp = 1_700_000_030_000L,
                updatedAt = 1_700_000_030_000L
            )
        )
        assertTrue(legacyId > 0L)

        // Before startup guard runs, findOversizedMessageRows detects the > 500 KB row
        val detectedBefore = db.messageDao().findOversizedMessageRows(
            MessagePayloadOffloadManager.STARTUP_GUARD_THRESHOLD_BYTES
        )
        assertEquals(1, detectedBefore.size)
        assertEquals(legacyId, detectedBefore.first().id)

        // Run startup guard (forceRun = true)
        val recoveredCount = MessagePayloadOffloadManager.runStartupOversizedRowGuard(
            context = context,
            messageDao = db.messageDao(),
            chatDao = db.chatDao(),
            thresholdBytes = MessagePayloadOffloadManager.STARTUP_GUARD_THRESHOLD_BYTES,
            forceRun = true
        )
        assertTrue("Expected startup guard to recover at least 1 row", recoveredCount >= 1)

        // After startup guard, no oversized rows remain in SQLite
        val detectedAfter = db.messageDao().findOversizedMessageRows(
            MessagePayloadOffloadManager.STARTUP_GUARD_THRESHOLD_BYTES
        )
        assertTrue("Expected 0 oversized rows after startup guard", detectedAfter.isEmpty())

        // Raw SQLite row is now < 1 KB with a 500-char preview + offload marker
        val rawRecovered = db.messageDao().getMessageByIdSync(legacyId)
        assertNotNull(rawRecovered)
        assertTrue(rawRecovered!!.content.length < 1_000)
        assertTrue(rawRecovered.content.startsWith("LEGACY_HEADER_"))

        // observeActiveMessagesSince succeeds cleanly without CursorWindow overflow
        val summaries = db.messageDao().observeActiveMessagesSince(0L).first()
        val recoveredSummary = summaries.first { it.id == legacyId }
        assertTrue(recoveredSummary.contentPreview.length <= ActiveMessageSummary.PREVIEW_MAX_CHARS)

        // Opening the message transparently hydrates the entire 750 KB legacy payload from filesDir
        val hydratedLegacy = messageRepository.getMessageByIdSync(legacyId)
        assertNotNull(hydratedLegacy)
        assertEquals(legacyHugeContent.length, hydratedLegacy!!.content.length)
        assertEquals(legacyHugeContent, hydratedLegacy.content)
    }
}
