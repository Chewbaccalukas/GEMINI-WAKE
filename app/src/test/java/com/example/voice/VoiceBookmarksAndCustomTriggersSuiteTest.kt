package com.example.voice

import android.app.Application
import android.content.Context
import android.os.Looper
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.assertWidthIsAtLeast
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import com.example.cache.BufferMetrics
import com.example.data.db.AppDatabase
import com.example.data.model.ChatMessage
import com.example.data.model.ChatSession
import com.example.data.repository.VoiceBookmarkSaveResult
import com.example.data.repository.VoiceSettingsRepository
import com.example.ui.MainViewModel
import com.example.ui.cancelPendingDictionaryConfirmation
import com.example.ui.handleStabilizedKeywordBoundaryTranscript
import com.example.ui.openChatAtMessage
import com.example.ui.processSpeechRecognizerResults
import com.example.ui.saveCustomWakeTrigger
import com.example.ui.screens.AddTriggerDialog
import com.example.ui.screens.ChatDetailScreen
import com.example.ui.screens.VoiceBookmarksSettingsScreen
import com.example.ui.theme.AppTheme
import com.example.ui.theme.GeminiWakeTheme
import com.example.util.AppSettingsManager
import com.example.util.KeywordDictionaryLogManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w412dp-h915dp-xxhdpi")
class VoiceBookmarksAndCustomTriggersSuiteTest {

    @get:Rule
    val composeTestRule = createEmptyComposeRule()

    private lateinit var context: Context
    private val tempDirs = mutableListOf<File>()

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        VoiceSettingsRepository.clearSingletonForTesting()
        AppSettingsManager.ensureInitialized(context)
        KeywordDictionaryLogManager.ensureInitialized(context)
        KeywordDictionaryLogManager.clearLogs(context)
        AppSettingsManager.clearPinnedMessages(context)
    }

    @After
    fun tearDown() {
        composeTestRule.mainClock.autoAdvance = true
        AudioStateMediator.setNonAuditoryNavigationGateActive(false)
        AudioStateMediator.setIsolatedModalActive("dictionary_confirmation", false)
        AudioStateMediator.updateVoiceActivityState(VoiceActivityState.IDLE, "voice_bookmark_test_teardown")
        KeywordDictionaryLogManager.clearLogs(context)
        AppSettingsManager.clearPinnedMessages(context)
        VoiceSettingsRepository.clearSingletonForTesting()
        tempDirs.forEach { it.deleteRecursively() }
        tempDirs.clear()
    }

    private fun newTempStoreFile(name: String = VoiceSettingsRepository.DATASTORE_FILE_NAME): File {
        val dir = kotlin.io.path.createTempDirectory("voice_bookmarks_test_").toFile()
        tempDirs.add(dir)
        return File(dir, name)
    }

    @Test
    fun jsonCodecOmitsTransientIsOrphaned_andRoundTripsPersistentFields() {
        val sample = listOf(
            CustomWakeTriggerEntity(
                id = "trig-1",
                normalizedPhrase = "Deploy Checklist!!",
                targetConversationId = "12",
                targetTurnId = "405",
                label = "Release Plan • Checklist",
                isEnabled = true,
                isOrphaned = true
            )
        )

        val encoded = CustomWakeTriggerJsonCodec.encode(sample)
        assertFalse(
            "Transient isOrphaned must NEVER be persisted into voice_wake_triggers.json",
            encoded.contains("isOrphaned")
        )
        assertTrue(encoded.contains("deploy checklist"))

        val decoded = CustomWakeTriggerJsonCodec.decode(encoded)
        assertEquals(1, decoded.size)
        assertEquals("trig-1", decoded[0].id)
        assertEquals("deploy checklist", decoded[0].normalizedPhrase)
        assertEquals("12", decoded[0].targetConversationId)
        assertEquals("405", decoded[0].targetTurnId)
        assertEquals("Release Plan • Checklist", decoded[0].label)
        assertTrue(decoded[0].isEnabled)
        assertFalse(decoded[0].isOrphaned)
    }

    @Test
    fun validatorEnforcesSanitizationReservedTokensSyllablesAndCollisions() {
        // 1. Sanitization (.trim().lowercase().replace(Regex("[^a-z0-9\\s]"), ""))
        assertEquals("deploy sprint review", TriggerPhraseValidator.sanitizePhrase("  Deploy, Sprint Review!!  "))
        assertEquals("deploy sprintreview", TriggerPhraseValidator.sanitizePhrase("  Deploy, Sprint-Review!!  "))

        // 2. Reserved words blocked
        for (reserved in TriggerPhraseValidator.RESERVED_TOKENS) {
            val res = TriggerPhraseValidator.validate(reserved)
            assertFalse("Reserved token '$reserved' must be rejected", res.isValid)
            assertEquals(TriggerPhraseValidationError.RESERVED_KEYWORD, res.errorType)
        }
        val embeddedReserved = TriggerPhraseValidator.validate("please cancel now")
        assertFalse(embeddedReserved.isValid)
        assertEquals(TriggerPhraseValidationError.RESERVED_KEYWORD, embeddedReserved.errorType)

        // 3. Single syllable blocked, >=2 syllables accepted
        for (singleSyllable in listOf("go", "hi", "ping", "chat", "notes")) {
            val res = TriggerPhraseValidator.validate(singleSyllable)
            assertFalse("Single-syllable '$singleSyllable' must be rejected", res.isValid)
            assertEquals(TriggerPhraseValidationError.SINGLE_SYLLABLE, res.errorType)
        }
        assertTrue(TriggerPhraseValidator.countVowelClusters("open notes") >= 2)
        assertTrue(TriggerPhraseValidator.validate("open notes").isValid)

        // 4. Duplicate custom trigger, wake word collision, and Keyword Dictionary collision
        val existing = listOf(
            CustomWakeTriggerEntity(
                id = "existing-1",
                normalizedPhrase = "release checklist",
                targetConversationId = "1",
                targetTurnId = "10",
                label = "Release"
            )
        )
        val duplicateRes = TriggerPhraseValidator.validate(
            rawPhrase = "Release Checklist!",
            existingTriggers = existing
        )
        assertFalse(duplicateRes.isValid)
        assertEquals(TriggerPhraseValidationError.DUPLICATE_TRIGGER, duplicateRes.errorType)

        // Editing same trigger ID is allowed to keep its phrase
        val selfEditRes = TriggerPhraseValidator.validate(
            rawPhrase = "Release Checklist!",
            existingTriggers = existing,
            editingTriggerId = "existing-1"
        )
        assertTrue(selfEditRes.isValid)

        val wakeCollision = TriggerPhraseValidator.validate(
            rawPhrase = "Hey Gemini",
            activeWakeWords = listOf("Hey Gemini")
        )
        assertFalse(wakeCollision.isValid)
        assertEquals(TriggerPhraseValidationError.COLLIDES_WITH_WAKE_WORD, wakeCollision.errorType)

        val dictCollision = TriggerPhraseValidator.validate(
            rawPhrase = "budget sheet",
            activeKeywordRules = listOf(
                KeywordDictionaryRule(
                    id = "kw-1",
                    keyword = "budget tracker",
                    aliases = listOf("budget sheet"),
                    targetType = KeywordTargetType.CHAT_ID,
                    targetChatId = 3L
                )
            )
        )
        assertFalse(dictCollision.isValid)
        assertEquals(TriggerPhraseValidationError.COLLIDES_WITH_KEYWORD_RULE, dictCollision.errorType)
    }

    @Test
    fun repositoryCrudPinnedTurnFilteringAndDynamicOrphanReconciliation() {
        runBlocking {
            val storeFile = newTempStoreFile()
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
            val repo = VoiceSettingsRepository.createForTesting(storeFile, scope)
            try {
                val chat1 = ChatSession(id = 10L, title = "Sprint Alpha", wakeWord = "Hey Gemini")
                val msgPinned = ChatMessage(id = 101L, chatId = 10L, sender = "gemini", content = "Release Freeze Checklist", timestamp = 1000L)
                val msgUnpinned = ChatMessage(id = 102L, chatId = 10L, sender = "user", content = "Casual remark", timestamp = 2000L)

                repo.updatePinnedTurnsSnapshot(
                    pinnedMessageIds = setOf(101L),
                    chats = listOf(chat1),
                    messagesByChat = mapOf(10L to listOf(msgPinned, msgUnpinned))
                )

                // Only individually pinned turn appears in picker
                assertEquals(1, repo.pinnedTurnOptions.value.size)
                assertEquals("101", repo.pinnedTurnOptions.value.first().turnId)

                val saved = repo.upsertTrigger(
                    rawPhrase = "Sprint Freeze!",
                    targetConversationId = "10",
                    targetTurnId = "101",
                    label = "Alpha Freeze",
                    isEnabled = true
                )
                assertTrue(saved is VoiceBookmarkSaveResult.Success)
                val created = (saved as VoiceBookmarkSaveResult.Success).trigger
                assertEquals("sprint freeze", created.normalizedPhrase)
                assertFalse(created.isOrphaned)

                // Verify DataStore file exists and omits transient isOrphaned
                val diskJson = storeFile.readText(Charsets.UTF_8)
                assertTrue(diskJson.contains("sprint freeze"))
                assertFalse(diskJson.contains("isOrphaned"))

                // Projected into KeywordDictionaryRule
                assertEquals(1, repo.toKeywordDictionaryRules().size)
                assertEquals(101L, repo.toKeywordDictionaryRules().first().targetTurnId)

                // Toggle off excludes from runtime keyword rules
                assertTrue(repo.setTriggerEnabled(created.id, false))
                assertTrue(repo.toKeywordDictionaryRules().isEmpty())
                assertTrue(repo.setTriggerEnabled(created.id, true))
                assertEquals(1, repo.toKeywordDictionaryRules().size)

                // Unpin turn -> marks dynamic isOrphaned = true without changing persisted JSON
                repo.updatePinnedTurnsSnapshot(
                    pinnedMessageIds = emptySet(),
                    chats = listOf(chat1),
                    messagesByChat = mapOf(10L to listOf(msgPinned, msgUnpinned))
                )
                assertTrue(repo.triggers.value.first().isOrphaned)
                assertTrue(repo.toKeywordDictionaryRules().isEmpty())
                assertFalse(storeFile.readText(Charsets.UTF_8).contains("isOrphaned"))

                // Delete & restore
                val deleted = repo.deleteTrigger(created.id)
                assertNotNull(deleted)
                assertTrue(repo.triggers.value.isEmpty())
                repo.restoreTrigger(deleted!!)
                assertEquals(1, repo.triggers.value.size)
            } finally {
                scope.cancel()
            }
        }
    }

    @Test
    fun addTriggerDialogRuns2000msSpeechSilenceTimeoutFallbackAndValidatesInputs() {
        var savedPhrase = ""
        var savedConv = ""
        var savedTurn = ""
        val pinnedOptions = listOf(
            PinnedTurnOption(
                conversationId = "42",
                conversationTitle = "Architecture Sync",
                turnId = "9001",
                turnIndexInChat = 4,
                sender = "gemini",
                snippet = "Database lock checklist verified",
                timestampMs = 5000L
            )
        )

        var isSpeechActive by mutableStateOf(false)
        var liveTranscript by mutableStateOf("")
        var stopFlushedCount = 0

        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        try {
            controller.get().setContent {
                GeminiWakeTheme(appTheme = AppTheme.DARK) {
                    AddTriggerDialog(
                        existingTrigger = null,
                        pinnedTurnOptions = pinnedOptions,
                        onValidatePhrase = { phrase, editId ->
                            TriggerPhraseValidator.validate(rawPhrase = phrase, editingTriggerId = editId)
                        },
                        onSave = { rawPhrase, convId, turnId, _ ->
                            savedPhrase = rawPhrase
                            savedConv = convId
                            savedTurn = turnId
                            VoiceBookmarkSaveResult.Success(
                                CustomWakeTriggerEntity(
                                    normalizedPhrase = TriggerPhraseValidator.sanitizePhrase(rawPhrase),
                                    targetConversationId = convId,
                                    targetTurnId = turnId,
                                    label = "Arch"
                                )
                            )
                        },
                        onDismiss = {},
                        isVoiceToTextActive = isSpeechActive,
                        voiceToTextLiveTranscript = liveTranscript,
                        onStartVoiceCapture = { _ ->
                            isSpeechActive = true
                            true
                        },
                        onStopVoiceCapture = { flush ->
                            if (flush) stopFlushedCount++
                            isSpeechActive = false
                        },
                        hasRecordAudioPermission = true,
                        speechSilenceTimeoutMs = 2000L
                    )
                }
            }
            composeTestRule.waitForIdle()
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            composeTestRule.mainClock.autoAdvance = false

            // 1. Validate reserved keyword rejection
            composeTestRule.mainClock.autoAdvance = true
            composeTestRule.onNodeWithTag("add_trigger_phrase_input").performTextInput("cancel")
            composeTestRule.waitForIdle()
            composeTestRule.onNodeWithTag("add_trigger_validation_error").assertIsDisplayed()
            composeTestRule.onNodeWithTag("add_trigger_save_button").assertIsNotEnabled()

            // 2. Validate single syllable rejection
            composeTestRule.onNodeWithTag("add_trigger_phrase_input").performTextClearance()
            composeTestRule.onNodeWithTag("add_trigger_phrase_input").performTextInput("ping")
            composeTestRule.waitForIdle()
            composeTestRule.onNodeWithTag("add_trigger_validation_error").assertIsDisplayed()
            composeTestRule.onNodeWithTag("add_trigger_save_button").assertIsNotEnabled()

            // 3. Test 2000ms microphone silence timeout fallback (no FINAL_PACKET delivered)
            composeTestRule.onNodeWithTag("add_trigger_phrase_input").performTextClearance()
            composeTestRule.waitForIdle()
            composeTestRule.onNodeWithTag("add_trigger_mic_button").performClick()
            composeTestRule.mainClock.autoAdvance = false
            composeTestRule.mainClock.advanceTimeBy(200L)

            liveTranscript = "Deploy Status Notes"
            composeTestRule.mainClock.advanceTimeBy(1500L)
            // Not timed out yet at 1.5s
            assertEquals(0, stopFlushedCount)

            // Advance past 2000ms silence fallback -> commits stabilized partial phrase automatically
            composeTestRule.mainClock.advanceTimeBy(600L)
            composeTestRule.mainClock.autoAdvance = true
            composeTestRule.waitForIdle()
            assertEquals(1, stopFlushedCount)

            composeTestRule.mainClock.autoAdvance = true
            composeTestRule.onNodeWithTag("add_trigger_phrase_input").assertTextContains("Deploy Status Notes")
            composeTestRule.onNodeWithTag("add_trigger_save_button").assertIsEnabled()
            composeTestRule.onNodeWithTag("add_trigger_save_button").performClick()
            composeTestRule.waitForIdle()

            assertEquals("Deploy Status Notes", savedPhrase)
            assertEquals("42", savedConv)
            assertEquals("9001", savedTurn)
        } finally {
            composeTestRule.mainClock.autoAdvance = true
            controller.pause().stop().destroy()
            Shadows.shadowOf(Looper.getMainLooper()).idle()
        }
    }

    @Test
    @Config(sdk = [34], qualifiers = "w800dp-h1280dp-xhdpi")
    fun voiceBookmarksScreenRendersOrphanBadgeTouchTargetsAndUndoOnLenovoTablet() {
        val storeFile = newTempStoreFile()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val repo = VoiceSettingsRepository.createForTesting(storeFile, scope)
        runBlocking {
            repo.upsertTrigger(
                id = "b1",
                rawPhrase = "sprint notes",
                targetConversationId = "1",
                targetTurnId = "10",
                label = "Sprint Pin",
                isEnabled = true
            )
            repo.upsertTrigger(
                id = "b2",
                rawPhrase = "broken bookmark",
                targetConversationId = "1",
                targetTurnId = "999",
                label = "Orphaned Pin",
                isEnabled = true
            )
            repo.refreshOrphanedStatus(
                pinnedMessageIds = setOf(10L),
                existingMessageIdsByChat = mapOf(1L to setOf(10L))
            )
        }

        val options = listOf(
            PinnedTurnOption(
                conversationId = "1",
                conversationTitle = "Engineering",
                turnId = "10",
                turnIndexInChat = 1,
                sender = "gemini",
                snippet = "Sprint action items",
                timestampMs = 1000L
            )
        )

        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        try {
            controller.get().setContent {
                val liveTriggers by repo.triggers.collectAsState()
                GeminiWakeTheme(appTheme = AppTheme.LIGHT) {
                    VoiceBookmarksSettingsScreen(
                        triggers = liveTriggers,
                        pinnedTurnOptions = options,
                        onValidatePhrase = { p, e -> repo.validatePhrase(p, e) },
                        onSaveTrigger = { id, p, c, t, l, en ->
                            repo.upsertTrigger(id, p, c, t, l, en)
                        },
                        onToggleTriggerEnabled = { id, en ->
                            runBlocking { repo.setTriggerEnabled(id, en) }
                        },
                        onDeleteTrigger = { id, onDeleted ->
                            val removed = runBlocking { repo.deleteTrigger(id) }
                            onDeleted(removed)
                        },
                        onRestoreTrigger = { entity ->
                            runBlocking { repo.restoreTrigger(entity) }
                        },
                        onBack = {}
                    )
                }
            }
            composeTestRule.waitForIdle()

            // Verify cards & accessible touch targets >= 48dp
            composeTestRule.onNodeWithTag("voice_bookmark_card_b1").assertIsDisplayed()
            composeTestRule.onNodeWithTag("voice_bookmark_toggle_b1").assertHeightIsAtLeast(48.dp)
            composeTestRule.onNodeWithTag("voice_bookmark_delete_b1").assertWidthIsAtLeast(48.dp)
            composeTestRule.onNodeWithTag("voice_bookmark_delete_b1").assertHeightIsAtLeast(48.dp)

            // Orphaned bookmark displays warning badge & Rebind CTA
            composeTestRule.onNodeWithTag("voice_bookmark_orphaned_badge_b2").assertIsDisplayed()
            composeTestRule.onNodeWithTag("voice_bookmark_rebind_b2").assertIsDisplayed()

            // Delete b1 -> shows Undo Snackbar -> tapping Undo restores b1 cleanly
            composeTestRule.onNodeWithTag("voice_bookmark_delete_b1").performClick()
            composeTestRule.waitForIdle()
            assertEquals(1, repo.triggers.value.size)

            composeTestRule.onNodeWithText("Undo").assertIsDisplayed().performClick()
            composeTestRule.waitForIdle()
            assertEquals(2, repo.triggers.value.size)
        } finally {
            scope.cancel()
            controller.pause().stop().destroy()
            Shadows.shadowOf(Looper.getMainLooper()).idle()
        }
    }

    @Test
    fun mainViewModelBookmarkPipelineRestoresDictationBufferOnCancel_andHydratesDeepTurnOnConfirm() {
        val app = context.applicationContext as Application
        val db = AppDatabase.getDatabase(context)
        var chatId = 0L
        var targetTurnId = 0L

        runBlocking {
            chatId = db.chatDao().insertChat(ChatSession(title = "Release Notes Thread", wakeWord = "Hey Gemini"))
            for (i in 1..40) {
                val msgId = db.messageDao().insertMessage(
                    ChatMessage(
                        chatId = chatId,
                        sender = if (i % 2 == 0) "gemini" else "user",
                        content = "Turn #$i deployment note",
                        timestamp = 10_000L + i * 100L
                    )
                )
                if (i == 5) targetTurnId = msgId
            }
            AppSettingsManager.setMessagePinned(context, targetTurnId, true)
        }

        val vm = MainViewModel(app)
        try {
            runBlocking {
                val saveRes = vm.saveCustomWakeTrigger(
                    rawPhrase = "deploy checklist",
                    targetConversationId = chatId.toString(),
                    targetTurnId = targetTurnId.toString(),
                    label = "Release #5",
                    isEnabled = true
                )
                assertTrue(saveRes is VoiceBookmarkSaveResult.Success)
                vm.voiceSettingsRepository.refreshOrphanedStatus(
                    pinnedMessageIds = setOf(targetTurnId),
                    existingMessageIdsByChat = mapOf(chatId to setOf(targetTurnId))
                )
            }
            Shadows.shadowOf(Looper.getMainLooper()).idle()

            // Mid-sentence dictation mentioning "deploy checklist" at token index >= 3 must be ignored
            val midSentence = vm.handleStabilizedKeywordBoundaryTranscript(
                candidates = listOf("Yesterday evening I carefully reviewed our entire deploy checklist before sleep"),
                isDictationSegment = true,
                stabilizationSource = TranscriptStabilizationSource.FINAL_PACKET
            )
            assertFalse("Mid-sentence dictation must NOT trigger bookmark", midSentence)
            assertNull(vm.pendingDictionaryConfirmation.value)

            // Prepare composer prompt + selection TextRange + dictation segments before trigger
            vm.syncActivePromptInputState("Draft reminder for ", selectionStart = 6, selectionEnd = 14)
            vm._isInChatDictationActive.value = true
            vm.speechRecognitionCoordinator.setInChatDictationMode(true, forceClearWakeLatch = true)
            vm.speechRecognitionCoordinator.restoreAccumulatedDictationSegments(listOf("Draft reminder for"))
            vm._currentDraftText.value = "Draft reminder for "
            vm._dictationPreviewText.value = "Draft reminder for"

            // Trigger custom bookmark via 250ms boundary stabilizer
            val armed = vm.handleStabilizedKeywordBoundaryTranscript(
                candidates = listOf("deploy checklist"),
                isDictationSegment = true,
                stabilizationSource = TranscriptStabilizationSource.SILENCE_BOUNDARY_250MS
            )
            assertTrue(armed)
            val gate = vm.pendingDictionaryConfirmation.value
            assertNotNull(gate)
            assertEquals(targetTurnId, gate?.targetTurnId)
            assertEquals("Draft reminder for ", gate?.activePromptTextSnapshot)
            assertEquals(6, gate?.selectionRangeSnapshotStart)
            assertEquals(14, gate?.selectionRangeSnapshotEnd)

            // Abort via capsule tap -> restoreDictationBuffer() preserves exact prompt, selection, & dictation segments
            vm.cancelPendingDictionaryConfirmation(reason = "capsule_tap_cancel")
            Shadows.shadowOf(Looper.getMainLooper()).idle()

            assertNull(vm.pendingDictionaryConfirmation.value)
            val restored = vm.restoredPromptBufferEvent.value
            assertNotNull(restored)
            assertEquals("Draft reminder for ", restored?.text)
            assertEquals(6, restored?.selectionStart)
            assertEquals(14, restored?.selectionEnd)
            assertEquals("Draft reminder for ", vm.currentDraftText.value)
            assertEquals(
                listOf("Draft reminder for"),
                vm.speechRecognitionCoordinator.getAccumulatedDictationSegments()
            )
            vm.consumeRestoredPromptBufferEvent()
            assertNull(vm.restoredPromptBufferEvent.value)

            // Now jump cleanly to the older turn (#5 of 40) via openChatAtMessage -> hydrates older messages & highlights turn
            vm.openChatAtMessage(chatId = chatId, messageId = targetTurnId)
            val deadlineMs = System.currentTimeMillis() + 5000L
            while (System.currentTimeMillis() < deadlineMs) {
                Shadows.shadowOf(Looper.getMainLooper()).idle()
                if (vm.highlightedSearchMessageId.value == targetTurnId &&
                    vm.hotMessages.value.any { it.id == targetTurnId }
                ) {
                    break
                }
                Thread.sleep(25L)
            }
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            assertEquals(targetTurnId, vm.highlightedSearchMessageId.value)
            assertTrue(vm.hotMessages.value.any { it.id == targetTurnId })
        } finally {
            vm.cancelPendingDictionaryConfirmation(reason = "test_cleanup")
            runBlocking {
                db.messageDao().deleteMessagesForChat(chatId)
                db.chatDao().deleteChatById(chatId)
            }
            Shadows.shadowOf(Looper.getMainLooper()).idle()
        }
    }

    @Test
    fun roomDatabaseRemainsLockedAtVersion29_andDataStoreFilePersistsDurableFieldsOnly() {
        val db = AppDatabase.buildInMemory(context)
        try {
            assertEquals(29, db.openHelper.readableDatabase.version)
            val tables = mutableListOf<String>()
            db.openHelper.readableDatabase.query(
                "SELECT name FROM sqlite_master WHERE type='table' AND name NOT LIKE 'sqlite_%' AND name NOT LIKE 'room_%' AND name NOT LIKE 'android_%'"
            ).use { cursor ->
                while (cursor.moveToNext()) {
                    tables.add(cursor.getString(0))
                }
            }
            assertEquals(20, tables.size)
            assertFalse("voice_wake_triggers must NOT be a Room table", tables.contains("voice_wake_triggers"))
        } finally {
            db.close()
        }

        val storeFile = newTempStoreFile()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val repo = VoiceSettingsRepository.createForTesting(storeFile, scope)
        try {
            runBlocking {
                val res = repo.upsertTrigger(
                    id = "durable-1",
                    rawPhrase = "Schema Audit!",
                    targetConversationId = "7",
                    targetTurnId = "77",
                    label = "Audit Pin",
                    isEnabled = true
                )
                assertTrue(res is VoiceBookmarkSaveResult.Success)
                repo.refreshOrphanedStatus(pinnedMessageIds = emptySet())
                assertTrue(repo.triggers.value.first().isOrphaned)

                val diskText = storeFile.readText(Charsets.UTF_8)
                assertFalse("isOrphaned must NEVER be serialized to disk", diskText.contains("isOrphaned"))
                assertTrue(diskText.contains("\"id\""))
                assertTrue(diskText.contains("\"normalizedPhrase\""))
                assertTrue(diskText.contains("\"targetConversationId\""))
                assertTrue(diskText.contains("\"targetTurnId\""))
                assertTrue(diskText.contains("\"label\""))
                assertTrue(diskText.contains("\"isEnabled\""))
            }
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun backgroundOrphanSyncReconcilesRoomDeletionsUnpinsAndRepinsReactively() {
        val db = AppDatabase.buildInMemory(context)
        val storeFile = newTempStoreFile()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val repo = VoiceSettingsRepository.createForTesting(storeFile, scope)
        try {
            val chatId = runBlocking {
                db.chatDao().insertChat(ChatSession(title = "Orphan Sync Thread", wakeWord = "Hey Gemini"))
            }
            val turn1 = runBlocking {
                db.messageDao().insertMessage(
                    ChatMessage(chatId = chatId, sender = "gemini", content = "Pinned Spec Turn", timestamp = 1000L)
                )
            }
            val turn2 = runBlocking {
                db.messageDao().insertMessage(
                    ChatMessage(chatId = chatId, sender = "user", content = "Rebindable Turn", timestamp = 2000L)
                )
            }

            val pinnedFlow = MutableStateFlow(setOf(turn1, turn2))
            val msgSignalFlow = MutableStateFlow(1)
            repo.startBackgroundOrphanSync(
                pinnedIdsFlow = pinnedFlow,
                chatsFlow = db.chatDao().getAllChats(),
                messagesChangeSignalFlow = msgSignalFlow,
                loadMessagesForChat = { id -> db.messageDao().getMessagesForChatSync(id) },
                resolveChatIdForMessage = { msgId -> db.messageDao().getMessageByIdSync(msgId)?.chatId }
            )

            runBlocking {
                val saveRes = repo.upsertTrigger(
                    id = "sync-trig-1",
                    rawPhrase = "sync checkpoint",
                    targetConversationId = chatId.toString(),
                    targetTurnId = turn1.toString(),
                    label = "Spec Pin"
                )
                assertTrue(saveRes is VoiceBookmarkSaveResult.Success)
                repo.refreshOrphanSyncNow()
                assertFalse(repo.triggers.value.first().isOrphaned)

                // 1. Unpin turn1 -> isOrphaned reactively turns true without corrupting disk JSON
                pinnedFlow.value = setOf(turn2)
                withTimeout(3000L) {
                    repo.triggers.first { it.firstOrNull()?.isOrphaned == true }
                }
                assertFalse(storeFile.readText(Charsets.UTF_8).contains("isOrphaned"))

                // 2. Re-pin turn1 -> orphan badge clears immediately
                pinnedFlow.value = setOf(turn1, turn2)
                withTimeout(3000L) {
                    repo.triggers.first { it.firstOrNull()?.isOrphaned == false }
                }

                // 3. Soft-delete turn1 in Room -> marks orphaned even while turn1 is still in pinnedFlow
                db.messageDao().markMessageSoftDeleted(turn1)
                msgSignalFlow.value = 2
                withTimeout(3000L) {
                    repo.triggers.first { it.firstOrNull()?.isOrphaned == true }
                }

                // 4. Rebind trigger to active pinned turn2 -> clears orphan badge immediately
                val rebindRes = repo.upsertTrigger(
                    id = "sync-trig-1",
                    rawPhrase = "sync checkpoint",
                    targetConversationId = chatId.toString(),
                    targetTurnId = turn2.toString(),
                    label = "Rebound Turn"
                )
                assertTrue(rebindRes is VoiceBookmarkSaveResult.Success)
                assertFalse((rebindRes as VoiceBookmarkSaveResult.Success).trigger.isOrphaned)
            }
        } finally {
            scope.cancel()
            db.close()
        }
    }

    @Test
    fun addTriggerDialogSilenceTimeoutIgnoresTrailingBreathJitterAndCommitsPartial() {
        val pinnedOptions = listOf(
            PinnedTurnOption(
                conversationId = "42",
                conversationTitle = "Ambient Noise Test",
                turnId = "9001",
                turnIndexInChat = 2,
                sender = "gemini",
                snippet = "Pinned note",
                timestampMs = 5000L
            )
        )
        var isSpeechActive by mutableStateOf(false)
        var liveTranscript by mutableStateOf("")
        var stopFlushedCount = 0

        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        try {
            controller.get().setContent {
                GeminiWakeTheme(appTheme = AppTheme.DARK) {
                    AddTriggerDialog(
                        existingTrigger = null,
                        pinnedTurnOptions = pinnedOptions,
                        onValidatePhrase = { p, e -> TriggerPhraseValidator.validate(rawPhrase = p, editingTriggerId = e) },
                        onSave = { rawPhrase, convId, turnId, _ ->
                            VoiceBookmarkSaveResult.Success(
                                CustomWakeTriggerEntity(
                                    normalizedPhrase = TriggerPhraseValidator.sanitizePhrase(rawPhrase),
                                    targetConversationId = convId,
                                    targetTurnId = turnId,
                                    label = "Ambient"
                                )
                            )
                        },
                        onDismiss = {},
                        isVoiceToTextActive = isSpeechActive,
                        voiceToTextLiveTranscript = liveTranscript,
                        onStartVoiceCapture = {
                            isSpeechActive = true
                            true
                        },
                        onStopVoiceCapture = { flush ->
                            if (flush) stopFlushedCount++
                            isSpeechActive = false
                        },
                        hasRecordAudioPermission = true,
                        speechSilenceTimeoutMs = 2000L
                    )
                }
            }
            composeTestRule.waitForIdle()
            Shadows.shadowOf(Looper.getMainLooper()).idle()

            // Start mic capture & emit partial transcript followed by trailing-breath whitespace jitter (no FINAL_PACKET)
            composeTestRule.onNodeWithTag("add_trigger_mic_button").performClick()
            composeTestRule.mainClock.autoAdvance = false
            composeTestRule.mainClock.advanceTimeBy(100L)

            liveTranscript = "alpha checklist"
            composeTestRule.mainClock.advanceTimeBy(1200L)
            assertEquals(0, stopFlushedCount)

            // Trailing breath / whitespace jitter must NOT reset the 2000ms timer!
            liveTranscript = "alpha checklist   "
            composeTestRule.mainClock.advanceTimeBy(900L)
            composeTestRule.mainClock.autoAdvance = true
            composeTestRule.waitForIdle()

            // Total 2100ms since "alpha checklist" stabilized -> cleanly committed
            assertEquals(1, stopFlushedCount)
            assertFalse(isSpeechActive)
            composeTestRule.onNodeWithTag("add_trigger_phrase_input").assertTextContains("alpha checklist")
            composeTestRule.onNodeWithTag("add_trigger_save_button").assertIsEnabled()
        } finally {
            composeTestRule.mainClock.autoAdvance = true
            controller.pause().stop().destroy()
            Shadows.shadowOf(Looper.getMainLooper()).idle()
        }
    }

    @Test
    fun nonAuditoryNavigationGateVoiceCancelAndConfirmWith120TurnPaginationJump() {
        val app = context.applicationContext as Application
        val db = AppDatabase.getDatabase(context)
        var chatId = 0L
        var targetTurnId = 0L
        val seededMessages = mutableListOf<ChatMessage>()

        runBlocking {
            chatId = db.chatDao().insertChat(ChatSession(title = "120 Turn Audit", wakeWord = "Hey Gemini"))
            for (i in 1..120) {
                val msg = ChatMessage(
                    chatId = chatId,
                    sender = if (i % 2 == 0) "gemini" else "user",
                    content = "Historical turn #$i payload",
                    timestamp = 20_000L + i * 100L
                )
                val msgId = db.messageDao().insertMessage(msg)
                seededMessages.add(msg.copy(id = msgId))
                if (i == 5) targetTurnId = msgId
            }
            AppSettingsManager.setMessagePinned(context, targetTurnId, true)
        }

        val vm = MainViewModel(app)
        try {
            runBlocking {
                val saveRes = vm.saveCustomWakeTrigger(
                    rawPhrase = "alpha archive",
                    targetConversationId = chatId.toString(),
                    targetTurnId = targetTurnId.toString(),
                    label = "Turn #5 Archive",
                    isEnabled = true
                )
                assertTrue(saveRes is VoiceBookmarkSaveResult.Success)
                vm.voiceSettingsRepository.refreshOrphanSyncNow()
                vm.voiceSettingsRepository.refreshOrphanedStatus(
                    pinnedMessageIds = setOf(targetTurnId),
                    existingMessageIdsByChat = mapOf(chatId to seededMessages.map { it.id }.toSet())
                )
            }
            Shadows.shadowOf(Looper.getMainLooper()).idle()

            // Stage non-terminal TextRange prompt + dictation segment
            vm.syncActivePromptInputState("Draft review before release", selectionStart = 6, selectionEnd = 12)
            vm._isInChatDictationActive.value = true
            vm.speechRecognitionCoordinator.setInChatDictationMode(true, forceClearWakeLatch = true)
            vm.speechRecognitionCoordinator.restoreAccumulatedDictationSegments(listOf("Draft review before release"))
            vm._currentDraftText.value = "Draft review before release"
            vm._dictationPreviewText.value = "Draft review before release"

            // Trigger bookmark -> locks NonAuditoryNavigationGate
            assertTrue(
                vm.handleStabilizedKeywordBoundaryTranscript(
                    candidates = listOf("alpha archive"),
                    isDictationSegment = true,
                    stabilizationSource = TranscriptStabilizationSource.SILENCE_BOUNDARY_250MS
                )
            )
            assertTrue(AudioStateMediator.isNonAuditoryNavigationGateLocked())
            assertNotNull(vm.pendingDictionaryConfirmation.value)

            // Say "cancel" -> restores prompt, TextRange(6, 12), and segments cleanly with zero trigger leakage
            assertTrue(vm.processSpeechRecognizerResults(listOf("cancel"), isFinal = true))
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            assertFalse(AudioStateMediator.isNonAuditoryNavigationGateLocked())
            assertNull(vm.pendingDictionaryConfirmation.value)
            val restored = vm.restoredPromptBufferEvent.value
            assertNotNull(restored)
            assertEquals("Draft review before release", restored?.text)
            assertEquals(6, restored?.selectionStart)
            assertEquals(12, restored?.selectionEnd)
            assertEquals(
                listOf("Draft review before release"),
                vm.speechRecognitionCoordinator.getAccumulatedDictationSegments()
            )
            vm.consumeRestoredPromptBufferEvent()

            // Re-arm and say "confirm" -> hydrates all 115+ older turns from Room & targets Turn #5
            assertTrue(
                vm.handleStabilizedKeywordBoundaryTranscript(
                    candidates = listOf("alpha archive"),
                    isDictationSegment = false,
                    stabilizationSource = TranscriptStabilizationSource.FINAL_PACKET
                )
            )
            assertTrue(AudioStateMediator.isNonAuditoryNavigationGateLocked())
            assertTrue(vm.processSpeechRecognizerResults(listOf("confirm"), isFinal = true))

            val deadlineMs = System.currentTimeMillis() + 5000L
            while (System.currentTimeMillis() < deadlineMs) {
                Shadows.shadowOf(Looper.getMainLooper()).idle()
                if (vm.highlightedSearchMessageId.value == targetTurnId &&
                    vm.hotMessages.value.size >= 115 &&
                    vm.hotMessages.value.any { it.id == targetTurnId }
                ) {
                    break
                }
                Thread.sleep(25L)
            }
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            assertFalse(AudioStateMediator.isNonAuditoryNavigationGateLocked())
            assertEquals(targetTurnId, vm.highlightedSearchMessageId.value)
            assertTrue("Expected 100+ hydrated turns, got ${vm.hotMessages.value.size}", vm.hotMessages.value.size >= 115)
            assertTrue(vm.hotMessages.value.any { it.id == targetTurnId })

            // Verify ChatDetailScreen LazyListState bounded jump scroll + 1.4s pulse highlight without IndexOutOfBoundsException
            var highlightedState by mutableStateOf<Long?>(targetTurnId)
            var consumedCount = 0
            val chatSession = ChatSession(id = chatId, title = "120 Turn Audit", wakeWord = "Hey Gemini")
            composeTestRule.mainClock.autoAdvance = false
            val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup()
            try {
                controller.get().setContent {
                    GeminiWakeTheme(appTheme = AppTheme.DARK) {
                        ChatDetailScreen(
                            chat = chatSession,
                            messages = seededMessages,
                            streamingText = null,
                            isGenerating = false,
                            errorMessage = null,
                            triggerBanner = null,
                            isAutoSpeakEnabled = false,
                            isSpeaking = false,
                            bufferMetrics = BufferMetrics(),
                            hasMoreOlderMessages = true,
                            isLoadingOlder = false,
                            highlightedMessageId = highlightedState,
                            onConsumeHighlightedMessage = {
                                consumedCount++
                                highlightedState = null
                            },
                            onBack = {},
                            onSendMessage = {},
                            onToggleAutoSpeak = {},
                            onSpeakText = {},
                            onStopSpeaking = {},
                            onClearHistory = {},
                            onEditChat = {},
                            onLoadOlderMessages = {},
                            onOpenBufferBridgeDialog = {},
                            onDismissTriggerBanner = {}
                        )
                    }
                }
                composeTestRule.mainClock.advanceTimeBy(500L)
                composeTestRule.waitForIdle()
                Shadows.shadowOf(Looper.getMainLooper()).idle()
                // Target turn #5 must be scrolled into view and NOT snapped back to bottom (turn #120)
                composeTestRule.onNodeWithTag("user_message_bubble_$targetTurnId").assertIsDisplayed()
                assertEquals(0, consumedCount)

                // Advance past 1400ms focus pulse -> consumes highlightedMessageId cleanly
                composeTestRule.mainClock.advanceTimeBy(1800L)
                composeTestRule.waitForIdle()
                Shadows.shadowOf(Looper.getMainLooper()).idle()
                assertEquals(1, consumedCount)
            } finally {
                composeTestRule.mainClock.autoAdvance = true
                controller.pause().stop().destroy()
                Shadows.shadowOf(Looper.getMainLooper()).idle()
            }
        } finally {
            vm.cancelPendingDictionaryConfirmation(reason = "test_cleanup")
            runBlocking {
                db.messageDao().deleteMessagesForChat(chatId)
                db.chatDao().deleteChatById(chatId)
            }
            Shadows.shadowOf(Looper.getMainLooper()).idle()
        }
    }
}
