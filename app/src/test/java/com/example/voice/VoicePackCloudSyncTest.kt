package com.example.voice

import android.content.Context
import android.os.Looper
import android.speech.tts.Voice
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.test.core.app.ApplicationProvider
import com.example.BuildConfig
import com.example.data.db.AppDatabase
import com.example.util.AppSettingsManager
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class VoicePackCloudSyncTest {

    private lateinit var context: Context

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        AppSettingsManager.ensureInitialized(context)
        AppSettingsManager.setDownloadedTtsVoicePacks(context, emptySet())
        AppSettingsManager.setSelectedTtsVoiceName(context, "en-us-x-iom-local")
        NeuralVoicePackManager.resetForTesting()
        VoicePackCloudSyncManager.resetForTesting(context)
    }

    @After
    fun tearDown() {
        VoicePackCloudSyncManager.resetForTesting(context)
        NeuralVoicePackManager.resetForTesting()
        File(context.filesDir, "tts_voice_packs").deleteRecursively()
        Shadows.shadowOf(Looper.getMainLooper()).idle()
    }

    private fun seedLocalInstalledVoice(voiceId: String, localeTag: String = "en-US") {
        TextToSpeechManager.updateSharedCatalogForTesting(
            TtsEngineCatalogState(
                activeEnginePackage = TextToSpeechManager.GOOGLE_TTS_PACKAGE,
                activeEngineLabel = "Google Speech Services",
                isInitialized = true,
                isVoiceDataMissing = false,
                voices = listOf(
                    TtsVoiceOptionUi(
                        name = voiceId,
                        displayLabel = "$voiceId • Neural HQ",
                        localeTag = localeTag,
                        quality = Voice.QUALITY_VERY_HIGH,
                        latency = Voice.LATENCY_LOW,
                        isNetworkRequired = false,
                        isInstalled = true,
                        isNeuralOrHighQuality = true
                    )
                ),
                selectedVoiceName = AppSettingsManager.getSelectedTtsVoiceName(context)
            )
        )
    }

    @Test
    fun version58Invariants_andRoomSchema29_areLocked() {
        assertEquals("com.aistudio.geminiwake.vztrkq", BuildConfig.APPLICATION_ID)
        assertEquals(59, BuildConfig.VERSION_CODE)
        assertEquals("58.1", BuildConfig.VERSION_NAME)

        val memDb = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .setJournalMode(RoomDatabase.JournalMode.TRUNCATE)
            .build()
        try {
            assertEquals("Room schema must remain strictly v29", 29, memDb.openHelper.writableDatabase.version)
        } finally {
            memDb.close()
        }
    }

    @Test
    fun resolveDeviceLabel_identifiesNote205G_andLenovoIdeaTabGen2() {
        assertEquals(
            "Galaxy Note 20 5G",
            VoicePackCloudSyncManager.resolveDeviceLabel(manufacturer = "samsung", model = "SM-N981U")
        )
        assertEquals(
            "Lenovo IdeaTab Gen 2",
            VoicePackCloudSyncManager.resolveDeviceLabel(manufacturer = "LENOVO", model = "Lenovo TB336FU")
        )
        assertEquals(
            "Lenovo IdeaTab Gen 2",
            VoicePackCloudSyncManager.resolveDeviceLabel(manufacturer = "Lenovo", model = "IdeaTab Gen 2 Bailey")
        )
        assertEquals(
            "users/uid_note20/voice_packs/sync_state",
            VoicePackCloudSyncManager.buildSyncDocumentPath("uid_note20")
        )
    }

    @Test
    fun pushLocalState_persistsSharedPreferencesJsonWhenSignedOutOrOffline() {
        AppSettingsManager.setDownloadedTtsVoicePacks(context, setOf("en-gb-x-gbd-local"))
        AppSettingsManager.setSelectedTtsVoiceName(context, "en-gb-x-gbd-local")

        val pushed = VoicePackCloudSyncManager.pushLocalState(context, nowMs = 1_700_000_001_000L)
        assertEquals(listOf("en-gb-x-gbd-local"), pushed.downloadedPackIds)
        assertEquals("en-gb-x-gbd-local", pushed.activeVoicePersona)
        assertEquals("en-GB", pushed.regionalLanguageTag)
        assertEquals(1_700_000_001_000L, pushed.updatedAtMs)

        val reloaded = VoicePackCloudSyncManager.loadLocalMetadata(context)
        assertEquals(pushed.downloadedPackIds, reloaded.downloadedPackIds)
        assertEquals(pushed.activeVoicePersona, reloaded.activeVoicePersona)
        assertEquals(pushed.updatedAtMs, reloaded.updatedAtMs)
    }

    @Test
    fun applyRemoteSnapshot_resolvesLastWriteWins_autoSwitchesOrSurfacesSyncAvailable_andClearsOnDownload() = runBlocking {
        // Seed local state at newer timestamp 2000ms
        AppSettingsManager.setSelectedTtsVoiceName(context, "en-us-x-iom-local")
        VoicePackCloudSyncManager.pushLocalState(context, nowMs = 2_000L)

        // 1. Stale remote snapshot (1500ms < 2000ms) must NOT override active persona
        seedLocalInstalledVoice("en-gb-x-gba-local", "en-GB")
        val staleResult = VoicePackCloudSyncManager.applyRemoteSnapshot(
            context = context,
            remote = VoicePackSyncMetadata(
                userId = "user_alpha",
                downloadedPackIds = listOf("en-gb-x-gba-local"),
                activeVoicePersona = "en-gb-x-gba-local",
                regionalLanguageTag = "en-GB",
                originatingDeviceLabel = "Galaxy Note 20 5G",
                updatedAtMs = 1_500L
            )
        )
        assertFalse(staleResult.autoSwitchedToRemotePersona)
        assertEquals("en-us-x-iom-local", AppSettingsManager.getSelectedTtsVoiceName(context))

        // 2. Newer remote snapshot (5000ms > 2000ms) with locally installed voice auto-switches active persona
        val newerLocalMatchResult = VoicePackCloudSyncManager.applyRemoteSnapshot(
            context = context,
            remote = VoicePackSyncMetadata(
                userId = "user_alpha",
                downloadedPackIds = listOf("en-gb-x-gba-local"),
                activeVoicePersona = "en-gb-x-gba-local",
                regionalLanguageTag = "en-GB",
                originatingDeviceLabel = "Galaxy Note 20 5G",
                updatedAtMs = 5_000L
            )
        )
        assertTrue(newerLocalMatchResult.autoSwitchedToRemotePersona)
        assertEquals("en-gb-x-gba-local", AppSettingsManager.getSelectedTtsVoiceName(context))

        // 3. Newer remote snapshot referencing pack NOT downloaded locally surfaces Sync Available badge
        val missingPackId = "es-us-x-sfb-local"
        val syncAvailableState = VoicePackCloudSyncManager.applyRemoteSnapshot(
            context = context,
            remote = VoicePackSyncMetadata(
                userId = "user_alpha",
                downloadedPackIds = listOf(missingPackId),
                activeVoicePersona = missingPackId,
                regionalLanguageTag = "es-US",
                originatingDeviceLabel = "Lenovo IdeaTab Gen 2",
                updatedAtMs = 8_000L
            )
        )
        assertTrue(syncAvailableState.hasSyncAvailable)
        assertTrue(missingPackId in syncAvailableState.syncAvailablePackIds)
        assertEquals("Lenovo IdeaTab Gen 2", syncAvailableState.originatingDeviceLabel)

        // 4. Pulling missing pack locally downloads it and clears Sync Available immediately
        val pulledCount = VoicePackCloudSyncManager.pullMissingSyncedPacks(context)
        assertEquals(1, pulledCount)
        assertTrue(missingPackId in AppSettingsManager.getDownloadedTtsVoicePacks(context))

        val postPullState = VoicePackCloudSyncManager.applyRemoteSnapshot(
            context = context,
            remote = VoicePackSyncMetadata(
                userId = "user_alpha",
                downloadedPackIds = listOf(missingPackId),
                activeVoicePersona = missingPackId,
                regionalLanguageTag = "es-US",
                originatingDeviceLabel = "Lenovo IdeaTab Gen 2",
                updatedAtMs = 9_000L
            )
        )
        assertFalse(postPullState.hasSyncAvailable)
        assertTrue(postPullState.syncAvailablePackIds.isEmpty())
    }

    @Test
    fun onAuthStateChanged_andStopListening_manageLifecycleCleanly() {
        // Signed out initially
        VoicePackCloudSyncManager.onAuthStateChanged(context, null)
        assertFalse(VoicePackCloudSyncManager.syncUiState.value.isSignedIn)
        assertFalse(VoicePackCloudSyncManager.syncUiState.value.isListening)
        assertNull(VoicePackCloudSyncManager.syncUiState.value.syncProfileId)

        // Sign in (note: in JVM Robolectric without live Play Services FirebaseApp, handles gracefully)
        VoicePackCloudSyncManager.onAuthStateChanged(context, "google_uid_note20")
        assertTrue(VoicePackCloudSyncManager.syncUiState.value.isSignedIn)
        assertEquals("google_uid_note20", VoicePackCloudSyncManager.syncUiState.value.syncProfileId)

        // Sign out tears down listener & resets auth state
        VoicePackCloudSyncManager.onAuthStateChanged(context, null)
        assertFalse(VoicePackCloudSyncManager.syncUiState.value.isSignedIn)
        assertFalse(VoicePackCloudSyncManager.syncUiState.value.isListening)
        assertNull(VoicePackCloudSyncManager.syncUiState.value.syncProfileId)
    }
}
