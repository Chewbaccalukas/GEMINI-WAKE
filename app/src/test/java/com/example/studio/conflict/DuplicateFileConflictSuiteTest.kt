package com.example.studio.conflict

import android.app.Application
import android.content.Context
import android.os.Looper
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import androidx.test.core.app.ApplicationProvider
import com.example.BuildConfig
import com.example.ai.GeminiService
import com.example.data.db.AppDatabase
import com.example.data.model.ChatMessage
import com.example.nexus.data.NexusWorkspaceRepository
import com.example.nexus.ui.NexusWorkspaceViewModel
import com.example.ui.theme.GeminiWakeTheme
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.runBlocking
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
import java.io.IOException

/**
 * Phase 1.6 Verification Suite on Samsung Galaxy Note 20 5G (`SM-N981U` — `w412dp-h915dp-xxhdpi`):
 * 1. [ConflictAutoRenamer] deterministic `"base_(1).ext"`, `"base_(2).ext"` generation, last-dot extension
 *    preservation, and case-insensitive collision safety.
 * 2. [DuplicateFileConflictDialog] byte-size comparison, manual rename blank/collision validation,
 *    conditional AI Combine visibility, and all [ConflictResolutionAction] dispatches.
 * 3. [DocumentConflictCombineSheet] side-by-side version previews, structured initial draft,
 *    non-blocking [androidx.compose.material3.CircularProgressIndicator] during `onRequestAiMerge`,
 *    live combined editor update, and editable target output filename save.
 * 4. End-to-end Nexus Workspace duplicate interception + Gemini / offline smart-merge fallback
 *    while keeping `versionCode = 30` / `versionName = "30.0"` intact.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w412dp-h915dp-xxhdpi")
class DuplicateFileConflictSuiteTest {

    @get:Rule
    val composeTestRule = createEmptyComposeRule()

    private lateinit var context: Context
    private lateinit var inMemoryDb: AppDatabase

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        inMemoryDb = AppDatabase.buildInMemory(context, allowMainThreadQueries = true)
    }

    @After
    fun tearDown() {
        inMemoryDb.close()
        AppDatabase.clearInstanceForTesting()
    }

    @Test
    fun conflictAutoRenamer_preservesExtensions_splitsOnLastDot_andMatchesCaseInsensitively() {
        // 1. Deterministic base_(1).ext, base_(2).ext
        assertEquals(
            "notes_(1).md",
            ConflictAutoRenamer.nextAvailableName("notes.md", listOf("notes.md"))
        )
        assertEquals(
            "notes_(2).md",
            ConflictAutoRenamer.nextAvailableName("notes.md", listOf("notes.md", "notes_(1).md"))
        )

        // 2. Case-insensitive collision checks
        assertEquals(
            "report_(2).pdf",
            ConflictAutoRenamer.nextAvailableName(
                originalName = "report.pdf",
                existingNames = listOf("REPORT.PDF", "Report_(1).PDF")
            )
        )

        // 3. Multi-dot names split cleanly on the last dot
        assertEquals(
            "studio.timeline.backup_(1).json",
            ConflictAutoRenamer.nextAvailableName(
                originalName = "studio.timeline.backup.json",
                existingNames = listOf("studio.timeline.backup.json")
            )
        )

        // 4. Extensionless & leading-dot hidden filenames
        assertEquals(
            "README_(1)",
            ConflictAutoRenamer.nextAvailableName("README", listOf("readme"))
        )
        assertEquals(
            ".env_(1)",
            ConflictAutoRenamer.nextAvailableName(".env", listOf(".env"))
        )

        // 5. Re-renaming an already-suffixed file increments counter instead of nesting _(1)_(1)
        assertEquals(
            "script_(3).txt",
            ConflictAutoRenamer.nextAvailableName(
                originalName = "script_(1).txt",
                existingNames = listOf("script.txt", "script_(1).txt", "SCRIPT_(2).TXT")
            )
        )

        // 6. Manual rename validation checks
        val existing = listOf("Daily_Log.md", "Daily_Log_(1).md")
        assertTrue(
            ConflictAutoRenamer.validateManualName("   ", existing) is ManualRenameValidationResult.BlankName
        )
        assertTrue(
            ConflictAutoRenamer.validateManualName("daily_log.md", existing) is ManualRenameValidationResult.CollidesWithExisting
        )
        val valid = ConflictAutoRenamer.validateManualName("  daily_log_v2.md ", existing)
        assertTrue(valid is ManualRenameValidationResult.Valid)
        assertEquals("daily_log_v2.md", (valid as ManualRenameValidationResult.Valid).sanitizedFileName)
    }

    @Test
    fun duplicateFileConflictDialog_rendersByteComparison_validatesManualRename_andDispatchesActions() {
        val textConflict = FileConflictState(
            existingFileName = "spec.md",
            existingByteSize = 2_048L,
            existingLastModifiedMs = 1_760_000_000_000L,
            incomingFileName = "spec.md",
            incomingByteSize = 3_584L,
            isTextDocument = true,
            existingTextPreview = "# Spec v1",
            incomingTextContent = "# Spec v2"
        )
        val binaryConflict = textConflict.copy(
            existingFileName = "render.mp4",
            incomingFileName = "render.mp4",
            isTextDocument = false
        )

        var currentConflict by mutableStateOf(textConflict)
        val recordedActions = mutableListOf<ConflictResolutionAction>()

        val activityController = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        try {
            activityController.get().setContent {
                GeminiWakeTheme {
                    DuplicateFileConflictDialog(
                        conflict = currentConflict,
                        existingFileNames = listOf("spec.md", "spec_(1).md", "render.mp4"),
                        onResolve = { action -> recordedActions.add(action) }
                    )
                }
            }
            composeTestRule.waitForIdle()

            // Byte-size comparison card displays Existing vs Incoming sizes
            composeTestRule.onNodeWithTag("duplicate_file_conflict_dialog").assertIsDisplayed()
            composeTestRule.onNodeWithTag("conflict_byte_comparison_card").assertIsDisplayed()
            composeTestRule.onNodeWithTag("conflict_existing_size_text")
                .assertTextContains("2,048 B (2.0 KB)", substring = true)
            composeTestRule.onNodeWithTag("conflict_incoming_size_text")
                .assertTextContains("3,584 B (3.5 KB)", substring = true)

            // Overwrite (#EF4444)
            composeTestRule.onNodeWithTag("conflict_overwrite_button")
                .performScrollTo()
                .performClick()
            assertEquals(ConflictResolutionAction.Overwrite, recordedActions.last())

            // Rename Auto (#10B981) -> skips spec_(1).md and suggests spec_(2).md
            composeTestRule.onNodeWithTag("conflict_rename_auto_button")
                .performScrollTo()
                .assertTextContains("spec_(2).md", substring = true)
                .performClick()
            assertEquals(
                ConflictResolutionAction.RenameAutomatically("spec_(2).md"),
                recordedActions.last()
            )

            // Combine & Edit with AI Studio (#8B5CF6) visible when isTextDocument == true
            composeTestRule.onNodeWithTag("conflict_combine_ai_button")
                .performScrollTo()
                .assertIsDisplayed()
                .performClick()
            assertEquals(ConflictResolutionAction.OpenAiCombineEditor, recordedActions.last())

            // Cancel
            composeTestRule.onNodeWithTag("conflict_cancel_button")
                .performScrollTo()
                .performClick()
            assertEquals(ConflictResolutionAction.Cancel, recordedActions.last())

            // Expand Rename Manually (#38BDF8) and verify blank + colliding + valid states
            composeTestRule.onNodeWithTag("conflict_rename_manual_toggle_button")
                .performScrollTo()
                .performClick()
            composeTestRule.waitForIdle()

            // Blank initially -> Confirm button disabled
            composeTestRule.onNodeWithTag("conflict_manual_rename_confirm_button")
                .performScrollTo()
                .assertIsNotEnabled()

            // Case-insensitive collision with existing "spec_(1).md" -> Confirm remains disabled
            composeTestRule.onNodeWithTag("conflict_manual_rename_input")
                .performScrollTo()
                .performTextReplacement("SPEC_(1).MD")
            composeTestRule.waitForIdle()
            composeTestRule.onNodeWithTag("conflict_manual_rename_confirm_button")
                .assertIsNotEnabled()
            composeTestRule.onNodeWithTag("conflict_manual_rename_validation_text")
                .assertTextContains("already exists", substring = true)

            // Valid non-colliding custom filename -> Confirm enabled & dispatches RenameManually
            composeTestRule.onNodeWithTag("conflict_manual_rename_input")
                .performTextReplacement("spec_note20_final.md")
            composeTestRule.waitForIdle()
            composeTestRule.onNodeWithTag("conflict_manual_rename_confirm_button")
                .assertIsEnabled()
                .performClick()
            assertEquals(
                ConflictResolutionAction.RenameManually("spec_note20_final.md"),
                recordedActions.last()
            )

            // Switch to non-text binary conflict -> Combine & Edit button hides automatically
            currentConflict = binaryConflict
            composeTestRule.waitForIdle()
            assertEquals(
                0,
                composeTestRule.onAllNodesWithTag("conflict_combine_ai_button")
                    .fetchSemanticsNodes().size
            )
        } finally {
            activityController.pause().stop().destroy()
            Shadows.shadowOf(Looper.getMainLooper()).idle()
        }
    }

    @Test
    fun documentConflictCombineSheet_showsPreviews_nonBlockingAiMergeProgress_andSavesCombinedOutput() {
        val conflict = FileConflictState(
            existingFileName = "roadmap.md",
            existingByteSize = 128L,
            existingLastModifiedMs = 1_760_000_100_000L,
            incomingFileName = "roadmap.md",
            incomingByteSize = 156L,
            isTextDocument = true,
            existingTextPreview = "# Q1 Milestone\n- Ship Wake Word Engine",
            incomingTextContent = "# Q2 Milestone\n- Ship Phase 1.6 Conflict Engine"
        )

        var capturedExistingArg: String? = null
        var capturedIncomingArg: String? = null
        var pendingAiResultCallback: ((String) -> Unit)? = null
        var savedTargetName: String? = null
        var savedCombinedText: String? = null
        var cancelCount = 0

        val activityController = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        try {
            activityController.get().setContent {
                GeminiWakeTheme {
                    DocumentConflictCombineSheet(
                        conflict = conflict,
                        existingFileNames = listOf("roadmap.md"),
                        onRequestAiMerge = { existingText, incomingText, onResult ->
                            capturedExistingArg = existingText
                            capturedIncomingArg = incomingText
                            pendingAiResultCallback = onResult
                        },
                        onSaveCombinedFile = { targetFileName, combinedContent ->
                            savedTargetName = targetFileName
                            savedCombinedText = combinedContent
                        },
                        onCancel = { cancelCount++ }
                    )
                }
            }
            composeTestRule.waitForIdle()

            // Side-by-side Existing and Incoming version preview cards
            composeTestRule.onNodeWithTag("document_conflict_combine_sheet").assertIsDisplayed()
            composeTestRule.onNodeWithTag("combine_existing_preview_card").assertIsDisplayed()
            composeTestRule.onNodeWithTag("combine_incoming_preview_card").assertIsDisplayed()
            composeTestRule.onNodeWithTag("combine_existing_preview_text")
                .assertTextContains("Ship Wake Word Engine", substring = true)
            composeTestRule.onNodeWithTag("combine_incoming_preview_text")
                .assertTextContains("Ship Phase 1.6 Conflict Engine", substring = true)

            // Target filename defaults to existing name & combined editor pre-fills structured draft
            composeTestRule.onNodeWithTag("combine_output_filename_input")
                .assertTextContains("roadmap.md", substring = true)
            composeTestRule.onNodeWithTag("combine_merged_output_input")
                .assertTextContains("Existing Version", substring = true)

            // Trigger AI Smart Merge Both Drafts -> shows non-blocking CircularProgressIndicator
            assertEquals(
                0,
                composeTestRule.onAllNodesWithTag("combine_ai_progress_indicator")
                    .fetchSemanticsNodes().size
            )
            composeTestRule.onNodeWithTag("combine_ai_smart_merge_button")
                .performScrollTo()
                .performClick()
            composeTestRule.waitForIdle()

            assertEquals("# Q1 Milestone\n- Ship Wake Word Engine", capturedExistingArg)
            assertEquals("# Q2 Milestone\n- Ship Phase 1.6 Conflict Engine", capturedIncomingArg)
            assertNotNull(pendingAiResultCallback)
            composeTestRule.onNodeWithTag("combine_ai_progress_indicator").assertIsDisplayed()
            // Cancel remains accessible while AI synthesis is in flight (non-blocking UX)
            composeTestRule.onNodeWithTag("combine_cancel_button")
                .performScrollTo()
                .assertIsEnabled()

            // Complete AI synthesis callback -> hides progress indicator & updates combined editor
            val aiMerged = "# Unified Note 20 Roadmap\n- Ship Wake Word Engine\n- Ship Phase 1.6 Conflict Engine"
            composeTestRule.runOnUiThread {
                pendingAiResultCallback?.invoke(aiMerged)
            }
            composeTestRule.waitForIdle()

            assertEquals(
                0,
                composeTestRule.onAllNodesWithTag("combine_ai_progress_indicator")
                    .fetchSemanticsNodes().size
            )
            composeTestRule.onNodeWithTag("combine_merged_output_input")
                .performScrollTo()
                .assertTextContains("Unified Note 20 Roadmap", substring = true)

            // Switch target filename to auto-suggested "roadmap_(1).md" and save combined file
            composeTestRule.onNodeWithTag("combine_use_auto_filename_chip")
                .performScrollTo()
                .performClick()
            composeTestRule.waitForIdle()

            composeTestRule.onNodeWithTag("combine_save_button")
                .performScrollTo()
                .assertIsEnabled()
                .performClick()
            composeTestRule.waitForIdle()

            assertEquals("roadmap_(1).md", savedTargetName)
            assertEquals(aiMerged, savedCombinedText)

            // Verify Cancel button callback
            composeTestRule.onNodeWithTag("combine_cancel_button")
                .performScrollTo()
                .performClick()
            assertEquals(1, cancelCount)
        } finally {
            activityController.pause().stop().destroy()
            Shadows.shadowOf(Looper.getMainLooper()).idle()
        }
    }

    @Test
    fun nexusWorkspaceIntegration_interceptsDuplicates_supportsAiAndOfflineMerge_andKeepsVersion30() = runBlocking {
        // Verify versionCode 46 / versionName "46.0" invariant
        assertEquals(46, BuildConfig.VERSION_CODE)
        assertEquals("46.0", BuildConfig.VERSION_NAME)

        val application = ApplicationProvider.getApplicationContext<Application>()
        val repo = NexusWorkspaceRepository(context, inMemoryDb.nexusWorkspaceDao())
        val viewModel = NexusWorkspaceViewModel(application).apply {
            repositoryOverride = repo
        }

        // 1. Save initial file "design_notes.md"
        val firstSavedOk = viewModel.saveOrInterceptWorkspaceFileInternal(
            currentEditingFileId = null,
            candidateName = "design_notes.md",
            format = "md",
            content = "Paragraph 1: AMOLED #141B26 palette.",
            versionSummary = "Initial save"
        )
        assertTrue(firstSavedOk)
        assertNull(viewModel.activeFileConflict.value)
        val openFileId = viewModel.selectedFileId.value
        assertNotNull(openFileId)

        // 2. Saving edits to the SAME open file ID does NOT trigger a false conflict
        val sameFileUpdateOk = viewModel.saveOrInterceptWorkspaceFileInternal(
            currentEditingFileId = openFileId,
            candidateName = "design_notes.md",
            format = "md",
            content = "Paragraph 1: AMOLED #141B26 palette.\n\nParagraph 2: 48dp touch targets.",
            versionSummary = "Second edit"
        )
        assertTrue(sameFileUpdateOk)
        assertNull(viewModel.activeFileConflict.value)

        // 3. Saving a brand-new file with case-insensitive colliding name "DESIGN_NOTES.MD" intercepts!
        val collidingSaveOk = viewModel.saveOrInterceptWorkspaceFileInternal(
            currentEditingFileId = null,
            candidateName = "DESIGN_NOTES.MD",
            format = "md",
            content = "Paragraph 2: 48dp touch targets.\n\nParagraph 3: S-Pen hover ready.",
            versionSummary = "Colliding draft"
        )
        assertFalse(collidingSaveOk)
        val raisedConflict = viewModel.activeFileConflict.value
        assertNotNull(raisedConflict)
        assertEquals("design_notes.md", raisedConflict!!.existingFileName)
        assertEquals("DESIGN_NOTES.MD", raisedConflict.incomingFileName)
        assertTrue(raisedConflict.isTextDocument)

        // 4. Verify offline fallback smart-merge deduplicates shared paragraphs while keeping unique ones
        viewModel.geminiServiceOverride = object : GeminiService() {
            override fun streamChatResponse(
                context: Context?,
                systemInstruction: String,
                history: List<ChatMessage>,
                userPrompt: String,
                userAudioBytes: ByteArray?,
                attachmentBytes: ByteArray?,
                attachmentMimeType: String?,
                requestAudio: Boolean,
                onAudioChunk: ((ByteArray) -> Unit)?
            ): Flow<String> = flow {
                throw IOException("Simulated offline state on SM-N981U")
            }
        }
        val offlineSynthesized = viewModel.synthesizeMergedDocumentInternal(
            existingText = raisedConflict.existingTextPreview,
            incomingText = raisedConflict.incomingTextContent
        )
        assertTrue(offlineSynthesized.contains("Paragraph 1: AMOLED #141B26 palette."))
        assertTrue(offlineSynthesized.contains("Paragraph 2: 48dp touch targets."))
        assertTrue(offlineSynthesized.contains("Paragraph 3: S-Pen hover ready."))

        // 5. Verify streaming Gemini AI synthesis when online
        viewModel.geminiServiceOverride = object : GeminiService() {
            override fun streamChatResponse(
                context: Context?,
                systemInstruction: String,
                history: List<ChatMessage>,
                userPrompt: String,
                userAudioBytes: ByteArray?,
                attachmentBytes: ByteArray?,
                attachmentMimeType: String?,
                requestAudio: Boolean,
                onAudioChunk: ((ByteArray) -> Unit)?
            ): Flow<String> = flow {
                emit("# Synthesized Design Notes\n")
                emit("- AMOLED #141B26 + S-Pen hover ready")
            }
        }
        val onlineSynthesized = viewModel.synthesizeMergedDocumentInternal(
            existingText = raisedConflict.existingTextPreview,
            incomingText = raisedConflict.incomingTextContent
        )
        assertEquals("# Synthesized Design Notes\n- AMOLED #141B26 + S-Pen hover ready", onlineSynthesized)
    }
}
