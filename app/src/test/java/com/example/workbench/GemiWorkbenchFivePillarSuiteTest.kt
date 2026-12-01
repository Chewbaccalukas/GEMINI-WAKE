package com.example.workbench

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import androidx.test.core.app.ApplicationProvider
import com.example.briefing.BriefingHttpTransport
import com.example.briefing.HttpResponsePayload
import com.example.briefing.HybridSemanticRagEngine
import com.example.briefing.OkHttpBriefingTransport
import com.example.briefing.RagDocumentInput
import com.example.briefing.RagSourceKind
import com.example.briefing.WorkspaceBriefingService
import com.example.continuity.E2eeClipboardDoc
import com.example.continuity.HandoffSessionDoc
import com.example.continuity.VoxBridgeContinuityCrypto
import com.example.data.model.ChatSession
import com.example.live.GeminiLiveMultimodalEngine
import com.example.live.LiveStudioUiState
import com.example.nexus.data.WorkspaceFileEntity
import com.example.profile.MicHardwareMutex
import com.example.security.VaultSessionManager
import com.example.stylus.InkPoint
import com.example.stylus.InkStroke
import com.example.stylus.StylusAndCommandPaletteEngine
import com.example.ui.auth.GoogleAuthManager
import com.example.widget.QuickVoiceWidgetProvider
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class GemiWorkbenchFivePillarSuiteTest {

    private val context: Context
        get() = ApplicationProvider.getApplicationContext()

    @After
    fun tearDown() {
        GeminiLiveMultimodalEngine.stopLiveSession(context)
        MicHardwareMutex.releaseSafely()
        WorkspaceBriefingService.transport = OkHttpBriefingTransport()
    }

    @Test
    fun pillar1_voxBridgeE2eeContinuityAndClipboardRoundTripAndSchemaParity() {
        VaultSessionManager.markUnlockedAll()
        val uid = "user_note20_ideatab_70"
        VoxBridgeContinuityCrypto.configureSharedPassphraseKey(
            context = context,
            userId = uid,
            passphrase = "workbench-shared-vault-key"
        )
        val secretDraft = "Refactor SM-N981U S-Pen Ink-to-Prompt latency & sync to IdeaTab Gen 2"
        val envelope = VoxBridgeContinuityCrypto.encryptUtf8(context, uid, secretDraft)
        assertTrue(envelope.cipherB64.isNotBlank())
        assertTrue(envelope.ivB64.isNotBlank())

        val decrypted = VoxBridgeContinuityCrypto.decryptUtf8(
            context = context,
            userId = uid,
            ivB64 = envelope.ivB64,
            cipherB64 = envelope.cipherB64
        )
        assertEquals(secretDraft, decrypted)

        val handoff = HandoffSessionDoc(
            userId = uid,
            hardwareKey = "SAMSUNG_SM_N981U",
            deviceLabel = "Galaxy Note 20 5G",
            activeChatId = 42L,
            activeChatTitle = "Hardware Architecture",
            activeAcousticSlot = "AUTO_QUIET",
            encryptedDraftB64 = envelope.cipherB64,
            draftIvB64 = envelope.ivB64,
            capturedAtMs = 1760000000000L
        )
        val handoffWriteKeys = handoff.toCreateOrReplaceMap().keys
        assertEquals(HandoffSessionDoc.FIRESTORE_KEYS, handoffWriteKeys)

        val clip = E2eeClipboardDoc(
            userId = uid,
            clipId = "clip_test_01",
            sourceHardwareKey = "LENOVO_TB336FU",
            clipKind = "CODE_SNIPPET",
            previewLabel = "Kotlin Compose Canvas snippet",
            ivB64 = envelope.ivB64,
            cipherB64 = envelope.cipherB64,
            createdAtMs = 1760000000500L
        )
        val clipWriteKeys = clip.toCreateMap().keys
        assertEquals(E2eeClipboardDoc.FIRESTORE_KEYS, clipWriteKeys)
    }

    @Test
    fun pillar2_geminiLiveMultimodalMutexLifecycleFrameDownscalingAndBargeIn() {
        val rawLargeFrame = Bitmap.createBitmap(2400, 1800, Bitmap.Config.ARGB_8888)
        val scaled = GeminiLiveMultimodalEngine.downscaleFrameSafely(rawLargeFrame, maxEdgePx = 1024)
        assertEquals(1024, scaled.width)
        assertEquals(768, scaled.height)

        val acquired = GeminiLiveMultimodalEngine.startLiveSession(context)
        assertTrue("GeminiLiveMultimodalEngine must acquire MicHardwareMutex on open", acquired)
        assertTrue(GeminiLiveMultimodalEngine.isSessionActive.value)
        assertTrue(GeminiLiveMultimodalEngine.uiState.value is LiveStudioUiState.Listening)

        // Verify a competing caller cannot steal the microphone while Live Vision is active
        assertFalse(MicHardwareMutex.tryAcquire())

        GeminiLiveMultimodalEngine.triggerBargeIn()
        assertTrue(GeminiLiveMultimodalEngine.uiState.value is LiveStudioUiState.Listening)

        GeminiLiveMultimodalEngine.stopLiveSession(context)
        assertFalse(GeminiLiveMultimodalEngine.isSessionActive.value)
        assertTrue(MicHardwareMutex.tryAcquire())
        MicHardwareMutex.releaseSafely()
    }

    @Test
    fun pillar3_stylusInkCompositorDualPaneToggleAndCommandPaletteRanking() {
        val strokes = listOf(
            InkStroke(
                points = listOf(
                    InkPoint(20f, 20f, 0.9f),
                    InkPoint(120f, 80f, 1.1f),
                    InkPoint(220f, 180f, 1.0f)
                ),
                colorArgb = Color.CYAN,
                strokeWidthPx = 10f
            )
        )
        val composited = StylusAndCommandPaletteEngine.compositeInkStrokesOntoBitmap(
            strokes = strokes,
            canvasWidthPx = 400,
            canvasHeightPx = 300
        )
        assertEquals(400, composited.width)
        assertEquals(300, composited.height)

        StylusAndCommandPaletteEngine.setIdeaTabDualPaneEnabled(context, true)
        assertTrue(StylusAndCommandPaletteEngine.isIdeaTabDualPaneEnabled.value)
        StylusAndCommandPaletteEngine.toggleIdeaTabDualPane(context)
        assertFalse(StylusAndCommandPaletteEngine.isIdeaTabDualPaneEnabled.value)

        val entries = StylusAndCommandPaletteEngine.buildAndFilterCommandPalette(
            query = "briefing calendar",
            chats = listOf(ChatSession(id = 7L, title = "Sprint Notes", wakeWord = "Hey Sprint")),
            nexusFiles = listOf(
                WorkspaceFileEntity(
                    id = "nf_1",
                    name = "architecture.md",
                    format = "md",
                    mimeType = "text/markdown",
                    content = "# Spec",
                    createdAt = 1L,
                    updatedAt = 2L
                )
            ),
            macroTitlesAndIds = listOf("macro_morning_workbench" to "Morning Workbench"),
            isDualPaneActive = false
        )
        assertTrue(entries.isNotEmpty())
        assertEquals("tool_briefing", entries.first().id)
    }

    @Test
    fun pillar4_calendarGmailOAuthScopesRestParsingDraftCreationAndHybridRagSearch() = runBlocking {
        assertEquals(4, GoogleAuthManager.BRIEFING_SCOPES.size)
        assertTrue(GoogleAuthManager.BRIEFING_SCOPES.contains("https://www.googleapis.com/auth/calendar.readonly"))
        assertTrue(GoogleAuthManager.BRIEFING_SCOPES.contains("https://www.googleapis.com/auth/calendar.events"))
        assertTrue(GoogleAuthManager.BRIEFING_SCOPES.contains("https://www.googleapis.com/auth/gmail.readonly"))
        assertTrue(GoogleAuthManager.BRIEFING_SCOPES.contains("https://www.googleapis.com/auth/gmail.compose"))

        var capturedDraftJson: String? = null
        WorkspaceBriefingService.transport = BriefingHttpTransport { method, url, _, jsonBody ->
            when {
                url.contains("/calendar/v3/calendars/primary/events") && method == "GET" -> HttpResponsePayload(
                    200,
                    """{"items":[{"id":"ev1","summary":"IdeaTab Hardware Review","start":{"dateTime":"2026-12-01T10:00:00Z"},"end":{"dateTime":"2026-12-01T10:30:00Z"}}]}"""
                )
                url.contains("/gmail/v1/users/me/messages?") -> HttpResponsePayload(
                    200,
                    """{"messages":[{"id":"m101","threadId":"t101"}]}"""
                )
                url.contains("/gmail/v1/users/me/messages/m101") -> HttpResponsePayload(
                    200,
                    """{"id":"m101","threadId":"t101","snippet":"Please confirm S-Pen latency numbers","payload":{"headers":[{"name":"From","value":"Alex <alex@example.com>"},{"name":"Subject","value":"S-Pen Latency Check"}]}}"""
                )
                url.contains("/gmail/v1/users/me/drafts") && method == "POST" -> {
                    capturedDraftJson = jsonBody
                    HttpResponsePayload(200, """{"id":"draft_999"}""")
                }
                else -> HttpResponsePayload(404, "{}")
            }
        }

        val agenda = WorkspaceBriefingService.fetchUpcomingCalendarEvents("tok_test").getOrThrow()
        assertEquals(1, agenda.size)
        assertEquals("IdeaTab Hardware Review", agenda.first().summary)

        val unread = WorkspaceBriefingService.fetchPriorityUnreadEmails("tok_test").getOrThrow()
        assertEquals(1, unread.size)
        assertEquals("S-Pen Latency Check", unread.first().subject)

        val draftId = WorkspaceBriefingService.createGmailReplyDraft(
            accessToken = "tok_test",
            toAddressOrHeader = unread.first().fromHeader,
            subject = unread.first().subject,
            bodyText = "Confirmed <12ms ink compositing on SM-N981U.",
            threadId = unread.first().threadId
        ).getOrThrow()
        assertEquals("draft_999", draftId)
        assertNotNull(capturedDraftJson)

        val corpus = listOf(
            RagDocumentInput(
                docKey = "chat:11",
                sourceKind = RagSourceKind.CHAT_TURN,
                title = "Battery Charging Flush Architecture",
                bodyText = "WorkManager requiresCharging and unmetered Wi-Fi constraints flush Room cache to Firestore.",
                chatId = 11L
            ),
            RagDocumentInput(
                docKey = "nexus:n2",
                sourceKind = RagSourceKind.NEXUS_NOTE,
                title = "Grocery List",
                bodyText = "Oat milk, espresso beans, avocados",
                nexusFileId = "n2"
            )
        )
        val hits = HybridSemanticRagEngine.rankDocuments("WorkManager charging Wi-Fi Firestore", corpus)
        assertTrue(hits.isNotEmpty())
        assertEquals("chat:11", hits.first().docKey)
    }

    @Test
    fun pillar5_voiceMacroPersistenceConflictSmartMergeAndQuickVoiceWidgetIntents() = runBlocking {
        val loadedMacros = VoiceMacroEngine.loadMacros(context)
        assertTrue(loadedMacros.size >= 2)
        val custom = VoiceMacroDefinition(
            id = "macro_custom_lab",
            title = "Lab Sync Sweep",
            triggerPhrase = "Run Lab Sweep",
            steps = listOf(MacroStepType.SUMMARIZE_PRIORITY_CHATS, MacroStepType.ARM_CHARGING_FLUSH)
        )
        VoiceMacroEngine.upsertMacro(context, custom)
        assertTrue(VoiceMacroEngine.loadMacros(context).any { it.id == "macro_custom_lab" })

        val conflict = StagedSyncConflict(
            conflictId = "conflict_spec_01",
            entityKind = ConflictEntityKind.NEXUS_FILE,
            targetId = "nf_spec_01",
            title = "architecture_spec.md",
            localDeviceLabel = "Note 20 5G",
            remoteDeviceLabel = "IdeaTab Gen 2",
            localText = "Local S-Pen section v1",
            remoteText = "Cloud Dual-Pane section v2"
        )
        SyncConflictResolverEngine.stageConflict(context, conflict)
        assertTrue(SyncConflictResolverEngine.loadConflicts(context).any { it.conflictId == "conflict_spec_01" })

        val merged = SyncConflictResolverEngine.generateAiSmartMerge(
            context = context,
            conflictId = "conflict_spec_01",
            mergerOverride = { c -> "${c.localText}\n${c.remoteText}" }
        ).getOrThrow()
        assertTrue(merged.contains("Local S-Pen section v1") && merged.contains("Cloud Dual-Pane section v2"))

        val remoteViews = QuickVoiceWidgetProvider.buildRemoteViews(context)
        assertNotNull(remoteViews)
        val liveIntent = QuickVoiceWidgetProvider.buildLaunchIntent(
            context,
            QuickVoiceWidgetProvider.MODE_LIVE_VISION
        )
        assertEquals(
            QuickVoiceWidgetProvider.MODE_LIVE_VISION,
            liveIntent.getStringExtra(QuickVoiceWidgetProvider.EXTRA_QUICK_WIDGET_MODE)
        )
    }
}
