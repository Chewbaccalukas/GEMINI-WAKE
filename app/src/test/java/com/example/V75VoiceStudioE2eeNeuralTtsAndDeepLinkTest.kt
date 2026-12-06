package com.example

import android.app.KeyguardManager
import android.app.NotificationManager
import android.content.ComponentName
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Looper
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.core.app.ApplicationProvider
import com.example.data.model.ChatSession
import com.example.e2ee.DecryptedChatTurnPayload
import com.example.e2ee.E2eeChunkSqliteOpenHelper
import com.example.e2ee.E2eeCryptoProtocol
import com.example.e2ee.EncryptedChatSyncManager
import com.example.e2ee.GzipDecompressionLimitExceededException
import com.example.navigation.GemiDeepLinkRouter
import com.example.navigation.GemiDeepLinkTarget
import com.example.ui.components.AiPersonaAndExternalAppWakeCard
import com.example.ui.components.E2eeCompressedSyncCard
import com.example.ui.components.VoiceStudioThreeWordRoutesCard
import com.example.ui.theme.GeminiWakeTheme
import com.example.voice.CommonAppIntentPreset
import com.example.voice.ExternalAppTargetMode
import com.example.voice.GeminiCloudNeuralVoiceBackend
import com.example.voice.LocalOfflineAndroidTtsBackend
import com.example.voice.NeuralAudioConversionResult
import com.example.voice.NeuralAudioSource
import com.example.voice.NeuralVoiceBounds
import com.example.voice.NeuralVoiceBackendKind
import com.example.voice.NeuralVoiceConversionProfile
import com.example.voice.NeuralVoiceSwitchMode
import com.example.voice.NeuralVoiceTimbrePreset
import com.example.voice.SafeTriggerIntentDispatcher
import com.example.voice.ScalableNeuralVoiceConversionCard
import com.example.voice.ThreeWordGestureValidator
import com.example.voice.ThreeWordValidationError
import com.example.voice.TriggerDispatchOutcome
import com.example.voice.UnifiedNeuralVoiceConversionEngine
import com.example.voice.VoiceStudioRouteEngine
import com.example.voice.VoiceStudioTargetType
import com.example.voice.VoiceStudioThreeWordRoute
import com.example.voice.WakeToExternalAppRule
import com.example.voice.WakeWordManager
import com.example.voice.WakeWordVoiceService
import kotlinx.coroutines.Dispatchers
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
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w412dp-h915dp-xxhdpi")
class V75VoiceStudioE2eeNeuralTtsAndDeepLinkTest {

    @get:Rule
    val composeTestRule = createEmptyComposeRule()

    private lateinit var context: Context

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        WakeWordVoiceService.isMainActivityInForeground = false
        VoiceStudioRouteEngine.resetCooldownAndStateForTest()
        VoiceStudioRouteEngine.elapsedClockMs = { android.os.SystemClock.elapsedRealtime() }
        EncryptedChatSyncManager.clearInMemoryKeysForTest()
    }

    @After
    fun tearDown() {
        WakeWordVoiceService.isMainActivityInForeground = false
        VoiceStudioRouteEngine.resetCooldownAndStateForTest()
        VoiceStudioRouteEngine.elapsedClockMs = { android.os.SystemClock.elapsedRealtime() }
        EncryptedChatSyncManager.clearInMemoryKeysForTest()
        Shadows.shadowOf(Looper.getMainLooper()).idle()
    }

    @Test
    fun tier1Locks_version75AndAcousticEchoFloorPreserved() {
        assertEquals(78, BuildConfig.VERSION_CODE)
        assertEquals("78.0", BuildConfig.VERSION_NAME)
        assertEquals(300L, WakeWordManager.POST_TTS_SETTLE_BUFFER_MS)
        assertEquals("com.aistudio.geminiwake.vztrkq", BuildConfig.APPLICATION_ID)
        assertEquals("e2ee_message_cache.db", E2eeChunkSqliteOpenHelper.DATABASE_NAME)
        assertEquals(1, E2eeChunkSqliteOpenHelper.DATABASE_VERSION)
    }

    @Test
    fun e2eeSqliteCompression2MbCapAndKeystoreReunlockRecovery() = runBlocking {
        val dbName = "test_e2ee_${System.nanoTime()}.db"
        val helper = EncryptedChatSyncManager.getHelper(context, dbName)
        try {
            val uid = "uid_note20_ideatab"
            val passphrase = "WorkbenchSyncPass#75"

            val envelopeResult = EncryptedChatSyncManager.unlockOrInitializeWithPassphrase(
                context = context,
                userId = uid,
                passphrase = passphrase,
                pushVaultToFirestore = false,
                helperOverride = helper
            )
            assertTrue("Expected passphrase unlock to succeed", envelopeResult.isSuccess)
            val envelope = envelopeResult.getOrThrow()
            assertTrue(EncryptedChatSyncManager.telemetry.value.isUnlocked)

            // Verify cross-device PBKDF2 KEK wrapping & unwrapping
            val rawDek = E2eeCryptoProtocol.generateRandomDek()
            val kek = E2eeCryptoProtocol.deriveKekFromPassphrase(passphrase, envelope.kdfSalt, envelope.kdfIterations)
            val (cloudIv, cloudWrapped) = E2eeCryptoProtocol.wrapDekWithKek(rawDek, kek)
            val unwrappedCrossDevice = E2eeCryptoProtocol.unwrapDekWithKek(cloudWrapped, cloudIv, kek)
            assertEquals(
                E2eeCryptoProtocol.fingerprintDekHex(rawDek),
                E2eeCryptoProtocol.fingerprintDekHex(unwrappedCrossDevice)
            )

            // Stage & encrypt compressed turns into isolated SQLite e2ee_message_chunks + pending queue
            val sampleTurns = listOf(
                DecryptedChatTurnPayload(101L, "user", "Summarize workbench Bluetooth delta tests.", 1_700_000_001_000L, isPinned = true),
                DecryptedChatTurnPayload(102L, "assistant", "Bluetooth SCO/A2DP uses +85ms latency compensation.", 1_700_000_002_000L, isPinned = false)
            )
            val staged = EncryptedChatSyncManager.stageAndSyncEncryptedTurns(
                context = context,
                userId = uid,
                chatId = 99L,
                chatTitle = "Workbench Diagnostics",
                turns = sampleTurns,
                pushToCloud = false,
                helperOverride = helper
            )
            assertTrue(staged.isSuccess)
            assertEquals(1, staged.getOrThrow().size)
            assertEquals(1, helper.countPendingMutations())

            val decryptedResult = EncryptedChatSyncManager.decryptCachedTurnsForChat(
                context = context,
                userId = uid,
                chatId = 99L,
                helperOverride = helper
            )
            assertTrue(decryptedResult.isSuccess)
            val decryptedTurns = decryptedResult.getOrThrow()
            assertEquals(2, decryptedTurns.size)
            assertEquals(101L, decryptedTurns[0].turnId)
            assertTrue(decryptedTurns[0].isPinned)
            assertEquals("Bluetooth SCO/A2DP uses +85ms latency compensation.", decryptedTurns[1].content)

            // Guardrail: 2 MB GZIP streaming decompression limit throws clean exception
            val oversizedPlaintext = "GemiChunkPayload".repeat(150_000) // ~2.4 MB
            val oversizedCompressed = E2eeCryptoProtocol.compressGzipUtf8(oversizedPlaintext)
            var threwLimit = false
            try {
                E2eeCryptoProtocol.decompressGzipBoundedUtf8(oversizedCompressed)
            } catch (_: GzipDecompressionLimitExceededException) {
                threwLimit = true
            }
            assertTrue("Expected 2 MB GZIP limit exception on oversized payload", threwLimit)

            // Guardrail: Corrupted AndroidKeyStore wrap triggers KeystoreReunlockRequired, clears ONLY wrapped bytes, preserves chunks
            EncryptedChatSyncManager.clearInMemoryKeysForTest()
            helper.writableDatabase.update(
                "e2ee_key_envelopes",
                ContentValues().apply {
                    put("keystore_wrapped_dek", byteArrayOf(1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11, 12, 13, 14, 15, 16, 17, 18))
                    put("keystore_iv", ByteArray(12) { 7 })
                },
                "user_id = ?",
                arrayOf(uid)
            )
            val autoUnlocked = EncryptedChatSyncManager.tryAutoUnlockFromLocalKeystore(
                context = context,
                userId = uid,
                helperOverride = helper
            )
            assertFalse("Corrupted KeyStore wrap must not unlock", autoUnlocked)
            assertTrue(EncryptedChatSyncManager.telemetry.value.requiresPassphraseReunlock)
            // Chunk rows preserved!
            assertEquals(1, helper.getChunksForChannel(uid, EncryptedChatSyncManager.channelIdForChat(99L)).size)
        } finally {
            helper.close()
            context.deleteDatabase(dbName)
        }
    }

    @Test
    fun neuralVoiceConversion_clampsPitchAndRateAndAutoFallbacksCloudToOffline() = runBlocking {
        // Strict 0.50f..2.00f clamping even with out-of-range inputs or NaN
        assertEquals(0.50f, NeuralVoiceBounds.clampPitch(0.10f), 0.001f)
        assertEquals(2.00f, NeuralVoiceBounds.clampPitch(3.80f), 0.001f)
        assertEquals(1.00f, NeuralVoiceBounds.clampPitch(Float.NaN), 0.001f)
        assertEquals(0.50f, NeuralVoiceBounds.clampSpeechRate(-2.0f), 0.001f)
        assertEquals(2.00f, NeuralVoiceBounds.clampSpeechRate(4.5f), 0.001f)

        val dummyWav = File(context.cacheDir, "v75_dummy_orion.wav").apply { writeBytes(byteArrayOf(1, 2, 3, 4)) }
        val dummyResult = NeuralAudioConversionResult(
            wavFile = dummyWav,
            contentUri = Uri.fromFile(dummyWav),
            uriString = Uri.fromFile(dummyWav).toString(),
            voiceProfile = "Charon",
            source = NeuralAudioSource.GEMINI_CLOUD_ORION,
            sampleRateHz = 24000,
            byteLength = 4L
        )

        val extremeProfile = NeuralVoiceConversionProfile(
            switchMode = NeuralVoiceSwitchMode.AUTO_FALLBACK_CLOUD_TO_OFFLINE,
            timbrePreset = NeuralVoiceTimbrePreset.CRISP_ANALYST,
            orionVoicePersona = "Charon",
            basePitch = 3.0f, // clamps to 2.00f -> * 1.06f -> clamps to 2.00f
            baseSpeechRate = 0.2f // clamps to 0.50f -> * 1.08f -> 0.54f
        )

        // 1. Failing Gemini Cloud backend auto-falls back to Local Offline Android TTS
        val failingCloud = GeminiCloudNeuralVoiceBackend { _, _, _ -> null }
        val offlineMock = LocalOfflineAndroidTtsBackend { _, _, _ -> true }
        val fallbackOutcome = UnifiedNeuralVoiceConversionEngine.synthesizeWithProfile(
            context = context,
            text = "Verify voice fallback on Lenovo IdeaTab",
            profileOverride = extremeProfile,
            cloudBackend = failingCloud,
            offlineBackend = offlineMock,
            ioDispatcher = Dispatchers.Unconfined
        )
        assertTrue(fallbackOutcome.fallbackTriggered)
        assertEquals(NeuralVoiceBackendKind.OFFLINE_ANDROID_TTS, fallbackOutcome.backendUsed)
        assertTrue(fallbackOutcome.appliedPitch in 0.50f..2.00f)
        assertTrue(fallbackOutcome.appliedSpeechRate in 0.50f..2.00f)
        assertEquals(2.00f, fallbackOutcome.appliedPitch, 0.001f)

        // 2. Healthy Gemini Cloud backend succeeds directly without fallback
        val healthyCloud = GeminiCloudNeuralVoiceBackend { _, _, _ -> dummyResult }
        val cloudOutcome = UnifiedNeuralVoiceConversionEngine.synthesizeWithProfile(
            context = context,
            text = "Verify Gemini Cloud Orion voice",
            profileOverride = extremeProfile,
            cloudBackend = healthyCloud,
            offlineBackend = offlineMock,
            ioDispatcher = Dispatchers.Unconfined
        )
        assertFalse(cloudOutcome.fallbackTriggered)
        assertEquals(NeuralVoiceBackendKind.GEMINI_CLOUD, cloudOutcome.backendUsed)
        assertEquals(2.00f, cloudOutcome.appliedPitch, 0.001f)
    }

    @Test
    fun threeWordGestures_uniquenessConfidenceFloorCooldownAndWakeToApp() {
        var fakeClockMs = 5_000L
        VoiceStudioRouteEngine.elapsedClockMs = { fakeClockMs }

        // Reject invalid word counts & built-in command & wake collision
        val twoWords = ThreeWordGestureValidator.validate("open notes")
        assertFalse(twoWords.isValid)
        assertEquals(ThreeWordValidationError.NOT_THREE_WORDS, twoWords.error)

        val builtinCmd = ThreeWordGestureValidator.validate("Open Voice Studio!")
        assertFalse(builtinCmd.isValid)
        assertEquals(ThreeWordValidationError.RESERVED_SYSTEM_COMMAND, builtinCmd.error)

        val wakeCollide = ThreeWordGestureValidator.validate(
            rawPhrase = "hey code sprint",
            activeWakeWords = listOf("Hey Code Sprint")
        )
        assertFalse(wakeCollide.isValid)
        assertEquals(ThreeWordValidationError.COLLIDES_WITH_WAKE_WORD, wakeCollide.error)

        // Reject non-HTTPS weblink
        val badLink = VoiceStudioRouteEngine.upsertThreeWordRoute(
            context = context,
            candidate = VoiceStudioThreeWordRoute(
                rawPhrase = "open unsafe link",
                normalizedThreeWordPhrase = "open unsafe link",
                label = "Unsafe",
                targetType = VoiceStudioTargetType.HTTPS_WEBLINK,
                httpsWeblink = "http://insecure.example.com"
            )
        )
        assertTrue(badLink.isFailure)

        // Save valid 3-word route to pinned chat turn
        val saved = VoiceStudioRouteEngine.upsertThreeWordRoute(
            context = context,
            candidate = VoiceStudioThreeWordRoute(
                rawPhrase = "Open Deploy Notes",
                normalizedThreeWordPhrase = "open deploy notes",
                label = "Deploy Pinned Turn",
                targetType = VoiceStudioTargetType.PINNED_CHAT_TURN,
                targetChatId = 42L,
                targetTurnId = 9L
            )
        )
        assertTrue(saved.isSuccess)

        // Enforce normalized duplicate rejection
        val duplicate = VoiceStudioRouteEngine.upsertThreeWordRoute(
            context = context,
            candidate = VoiceStudioThreeWordRoute(
                rawPhrase = "open, DEPLOY! notes",
                normalizedThreeWordPhrase = "open deploy notes",
                label = "Duplicate",
                targetType = VoiceStudioTargetType.SAVED_CHAT_THREAD,
                targetChatId = 1L
            )
        )
        assertTrue(duplicate.isFailure)

        // Confidence floor 0.70f without wake prefix vs bypass with wake prefix
        assertNull(VoiceStudioRouteEngine.matchThreeWordRoute("open deploy notes", confidenceScore = 0.62f))
        val wakeBypass = VoiceStudioRouteEngine.matchThreeWordRoute(
            rawTranscript = "hey gemini open deploy notes",
            confidenceScore = 0.62f
        )
        assertNotNull(wakeBypass)
        assertTrue(wakeBypass!!.hadWakePrefix)

        // 1,500ms cooldown blocks immediate duplicate ASR finals until >= 1,500ms elapses
        fakeClockMs += 600L
        assertNull(VoiceStudioRouteEngine.matchThreeWordRoute("open deploy notes", confidenceScore = 0.94f))
        fakeClockMs += 1_000L // total +1,600ms
        val afterCooldown = VoiceStudioRouteEngine.matchThreeWordRoute("open deploy notes", confidenceScore = 0.94f)
        assertNotNull(afterCooldown)
        assertEquals(42L, afterCooldown!!.route.targetChatId)
        assertEquals(9L, afterCooldown.route.targetTurnId)

        // Wake-to-External-App rule
        val appRule = VoiceStudioRouteEngine.upsertExternalAppRule(
            context = context,
            rule = WakeToExternalAppRule(
                wakePhrase = "hey launch browser",
                displayLabel = "Web Browser",
                appTargetMode = ExternalAppTargetMode.COMMON_INTENT,
                commonIntent = CommonAppIntentPreset.BROWSER
            )
        )
        assertTrue(appRule.isSuccess)
        assertEquals("Web Browser", VoiceStudioRouteEngine.matchExternalAppWakePhrase("Hey launch browser")?.displayLabel)
    }

    @Test
    fun deepLinks_sanitizeInputsAndLockedScreenBalNotificationFallback() {
        // Chat + Pinned Turn + autoDictate
        val chatTarget = GemiDeepLinkRouter.parseAndSanitize(
            Uri.parse("gemiwake://chat/42?turnId=9&gesture=deploy_notes&autoDictate=true")
        ) as GemiDeepLinkTarget.OpenChat
        assertEquals(42L, chatTarget.chatId)
        assertEquals(9L, chatTarget.turnId)
        assertEquals("deploy_notes", chatTarget.gestureId)
        assertTrue(chatTarget.autoDictate)

        // Persona key sanitization
        val personaTarget = GemiDeepLinkRouter.parseAndSanitize(
            Uri.parse("gemiwake://persona/Code%20Architect!")
        ) as GemiDeepLinkTarget.OpenPersona
        assertEquals("code_architect", personaTarget.personaKey)

        // Trigger replay
        val replayTarget = GemiDeepLinkRouter.parseAndSanitize(
            Uri.parse("gemiwake://trigger?phrase=Open%20Deploy%20Notes!")
        ) as GemiDeepLinkTarget.ReplayVoiceTrigger
        assertEquals("open deploy notes", replayTarget.normalizedPhrase)

        // Invalid / mesh isolation
        assertTrue(GemiDeepLinkRouter.parseAndSanitize(Uri.parse("gemiwake://chat/-5")) is GemiDeepLinkTarget.Invalid)
        assertNull(GemiDeepLinkRouter.parseAndSanitize(Uri.parse("gemiwake://mesh?command=ping")))
        assertNull(GemiDeepLinkRouter.normalizeHttpsWeblinkOrNull("http://not-https.org"))
        assertEquals("https://developer.android.com", GemiDeepLinkRouter.normalizeHttpsWeblinkOrNull("https://developer.android.com"))

        // Locked keyguard Android 14+ BAL notification fallback
        WakeWordVoiceService.isMainActivityInForeground = false
        assertFalse(WakeWordVoiceService.canAttemptBackgroundActivityLaunch())
        val km = context.getSystemService(Context.KEYGUARD_SERVICE) as KeyguardManager
        Shadows.shadowOf(km).setKeyguardLocked(true)
        try {
            assertFalse(SafeTriggerIntentDispatcher.isDirectActivityLaunchEligible(context))

            val targetIntent = GemiDeepLinkRouter.buildDeepLinkRoutingIntent(
                context = context,
                deepLinkUri = "gemiwake://chat/42?turnId=9"
            )
            assertTrue(SafeTriggerIntentDispatcher.isIntentResolvable(context, targetIntent))

            val outcome = SafeTriggerIntentDispatcher.launchExternalIntentSafely(
                context = context,
                intent = targetIntent,
                displayTitle = "Open Deep-Link Chat",
                displayBody = "Triggered on locked screen",
                allowNotificationFallback = true
            )
            assertTrue("Expected notification fallback when keyguard is locked", outcome is TriggerDispatchOutcome.PostedNotificationFallback)
            val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            assertTrue(Shadows.shadowOf(nm).allNotifications.isNotEmpty())
        } finally {
            Shadows.shadowOf(km).setKeyguardLocked(false)
        }
    }

    @Test
    fun composeUpgradeCards_renderCleanlyAndRespondAt412dpPortrait() {
        val sampleChat = ChatSession(id = 7L, title = "Architecture Notes", wakeWord = "hey arch")
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        try {
            controller.get().setContent {
                GeminiWakeTheme {
                    Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                        VoiceStudioThreeWordRoutesCard(
                            chats = listOf(sampleChat),
                            onTestRouteAction = {},
                            onTestDeepLinkUri = {}
                        )
                        AiPersonaAndExternalAppWakeCard(
                            onLaunchPersonaChat = {}
                        )
                        ScalableNeuralVoiceConversionCard(
                            samplePhrase = "Test neural voice output",
                            onAuditionConversion = {}
                        )
                        E2eeCompressedSyncCard(
                            activeChatId = 7L,
                            activeChatTitle = "Architecture Notes"
                        )
                    }
                }
            }
            composeTestRule.waitForIdle()

            composeTestRule.onNodeWithTag("voice_studio_three_word_routes_card")
                .performScrollTo()
                .assertIsDisplayed()
            composeTestRule.onNodeWithTag("ai_persona_and_app_wake_card")
                .performScrollTo()
                .assertIsDisplayed()
            composeTestRule.onNodeWithTag("scalable_neural_voice_conversion_card")
                .performScrollTo()
                .assertIsDisplayed()
            composeTestRule.onNodeWithTag("neural_switch_mode_offline_android_only")
                .performScrollTo()
                .performClick()
            composeTestRule.waitForIdle()
            assertEquals(
                NeuralVoiceSwitchMode.OFFLINE_ANDROID_ONLY,
                UnifiedNeuralVoiceConversionEngine.profile.value.switchMode
            )
            composeTestRule.onNodeWithTag("e2ee_compressed_sync_card")
                .performScrollTo()
                .assertIsDisplayed()
        } finally {
            controller.pause().stop().destroy()
            Shadows.shadowOf(Looper.getMainLooper()).idle()
        }
    }
}
