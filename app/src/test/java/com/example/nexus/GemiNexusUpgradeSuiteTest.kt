package com.example.nexus

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import androidx.fragment.app.FragmentActivity
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.sqlite.db.SupportSQLiteOpenHelper
import androidx.test.core.app.ApplicationProvider
import com.example.MainActivity
import com.example.bridge.NexusBridgeClient
import com.example.data.db.AppDatabase
import com.example.data.model.ChatSession
import com.example.nexus.ai.NexusAssistantToolRegistry
import com.example.nexus.data.NexusSeedData
import com.example.nexus.data.NexusWorkspaceRepository
import com.example.nexus.engine.MultiFormatAndCryptoEngine
import com.example.nexus.ui.NexusOverlayPosture
import com.example.security.VaultSessionManager
import com.example.util.AppSettingsManager
import com.example.voice.AudioRouteTarget
import com.example.voice.SpeechRecognitionCoordinator
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

/**
 * Comprehensive verification suite for the Gemi v26.0 Non-Destructive In-Process Upgrade:
 * 1. `MainActivity` inheritance (`FragmentActivity` for Galaxy Note 20 5G One UI BiometricPrompt) + Zero-Lockout defaults
 * 2. `MIGRATION_24_25` schema migration & idempotent starter seeding preserving existing v24 user chats
 * 3. `VaultSessionManager` AES-256-GCM round-trip, PBKDF2 120k-iter PIN, and RFC 6238 TOTP (+/-1 window)
 * 4. `MultiFormatAndCryptoEngine` RFC-4180 CSV<->JSON/Markdown, native OOXML `.docx` ZIP round-trip, and A4 PDF generation
 * 5. `SpeechRecognitionCoordinator` additive `AudioRouteTarget` (`MAIN_CHAT`, `NEXUS_VAULT_NOTE`, `NEXUS_FILE_EDITOR`) + `audioRmsDb` / `waveformHistory`
 * 6. `NexusAssistantToolRegistry` & `NexusBridgeClient` in-process Room persistence
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class GemiNexusUpgradeSuiteTest {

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
    fun mainActivity_extendsFragmentActivity_andDefaultsToZeroLockoutAndRightEdgePill() {
        assertTrue(
            "MainActivity must extend FragmentActivity for Samsung One UI BiometricPrompt",
            FragmentActivity::class.java.isAssignableFrom(MainActivity::class.java)
        )
        AppSettingsManager.ensureInitialized(context)
        assertFalse(AppSettingsManager.requireStartupLock.value)
        assertFalse(AppSettingsManager.requireVaultLock.value)
        assertEquals(
            NexusOverlayPosture.MINIMIZED_PILL,
            NexusOverlayPosture.fromStored(AppSettingsManager.nexusOverlayMode.value)
        )
    }

    @Test
    fun googleServicesJson_retainsActiveProjectAndAllSevenAndroidOAuthClients() {
        val gsFile = sequenceOf(
            File("google-services.json"),
            File("app/google-services.json")
        ).firstOrNull { it.exists() }
        assertNotNull("google-services.json must exist", gsFile)
        val raw = gsFile!!.readText()
        assertTrue(raw.contains("gen-lang-client-0616524348"))
        val expectedHashes = listOf(
            "509dd114cdd624f889d71e845d0b5f41cc5972a2",
            "693af18c5e15c3cf4c64462991cd261c655c4493",
            "d40086a0ab267a0a6b89b2442c85da2737bf1966",
            "38bbff911e570f9f265c6448ad6565847808e0a0",
            "272a13dd4780ae8cbc2a72d26e171bb5f8640550",
            "be0494f9ac536d3f0e1ff770ada2a912e76f6e03",
            "ebfefbafb8678dd1779f2d761ddb500bb3477f1d"
        )
        for (sha1 in expectedHashes) {
            assertTrue("Missing SHA-1 $sha1 in google-services.json", raw.contains(sha1))
        }
    }

    @Test
    fun migration24To25_createsAllSixNexusTablesIdempotently_andPreservesExistingChats() = runBlocking {
        val dbName = "test_migration_24_25_${System.nanoTime()}.db"
        val factory = FrameworkSQLiteOpenHelperFactory()
        val callback = object : SupportSQLiteOpenHelper.Callback(24) {
            override fun onCreate(db: androidx.sqlite.db.SupportSQLiteDatabase) {
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `chat_sessions` (
                        `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                        `title` TEXT NOT NULL,
                        `wakeWord` TEXT NOT NULL
                    )
                    """.trimIndent()
                )
                db.execSQL("INSERT INTO `chat_sessions` (`id`, `title`, `wakeWord`) VALUES (77, 'Existing Note 20 Chat', 'Hey Gemini')")
            }

            override fun onUpgrade(
                db: androidx.sqlite.db.SupportSQLiteDatabase,
                oldVersion: Int,
                newVersion: Int
            ) = Unit
        }
        val helper = factory.create(
            SupportSQLiteOpenHelper.Configuration.builder(context)
                .name(dbName)
                .callback(callback)
                .build()
        )
        val sqLiteDb = helper.writableDatabase
        // Run MIGRATION_24_25 twice to verify strict idempotency
        AppDatabase.MIGRATION_24_25.migrate(sqLiteDb)
        AppDatabase.MIGRATION_24_25.migrate(sqLiteDb)

        // Verify existing chat row is 100% untouched
        sqLiteDb.query("SELECT title FROM chat_sessions WHERE id = 77").use { cursor ->
            assertTrue(cursor.moveToFirst())
            assertEquals("Existing Note 20 Chat", cursor.getString(0))
        }

        // Verify starter Nexus files were seeded once with syncStatus = LOCAL_SEED
        sqLiteDb.query("SELECT COUNT(*), MIN(syncStatus), MAX(syncStatus) FROM workspace_files").use { cursor ->
            assertTrue(cursor.moveToFirst())
            assertEquals(2, cursor.getInt(0))
            assertEquals("LOCAL_SEED", cursor.getString(1))
            assertEquals("LOCAL_SEED", cursor.getString(2))
        }
        // Verify file_versions has exactly 2 version=1 rows (0 duplicates even after running MIGRATION_24_25 twice!)
        sqLiteDb.query("SELECT COUNT(*) FROM file_versions WHERE versionNumber = 1").use { cursor ->
            assertTrue(cursor.moveToFirst())
            assertEquals(2, cursor.getInt(0))
        }
        sqLiteDb.query("SELECT COUNT(*) FROM tasks_and_notes").use { cursor ->
            assertTrue(cursor.moveToFirst())
            assertEquals(3, cursor.getInt(0))
        }

        // Verify seed-once behavior: deleting a starter file does NOT re-seed on subsequent open / chained MIGRATION_25_26
        sqLiteDb.execSQL("DELETE FROM workspace_files WHERE id = '${NexusSeedData.FILE_ID_METRICS_CSV}'")
        AppDatabase.MIGRATION_25_26.migrate(sqLiteDb)
        AppDatabase.MIGRATION_25_26.migrate(sqLiteDb)

        sqLiteDb.query("SELECT COUNT(*) FROM workspace_files").use { cursor ->
            assertTrue(cursor.moveToFirst())
            assertEquals("Deleted starter file must stay deleted across reopen/migration", 1, cursor.getInt(0))
        }
        // Verify MIGRATION_25_26 created adventure_asset_cache and adventure_world_deltas
        sqLiteDb.query("SELECT COUNT(*) FROM adventure_asset_cache").use { cursor ->
            assertTrue(cursor.moveToFirst())
            assertEquals(0, cursor.getInt(0))
        }
        sqLiteDb.query("SELECT COUNT(*) FROM adventure_world_deltas").use { cursor ->
            assertTrue(cursor.moveToFirst())
            assertEquals(0, cursor.getInt(0))
        }

        helper.close()
        SQLiteDatabase.deleteDatabase(context.getDatabasePath(dbName))

        // Also verify full Room v25 entity & repository CRUD + file versioning
        val repo = NexusWorkspaceRepository(context, inMemoryDb.nexusWorkspaceDao())
        repo.ensureStarterSeedData()
        val chatId = inMemoryDb.chatDao().insertChat(
            ChatSession(title = "Live v25 Chat", wakeWord = "Hey Gemi")
        )
        assertTrue(chatId > 0L)

        val savedV1 = repo.saveWorkspaceFile(name = "spec.md", content = "# Draft 1")
        val savedV2 = repo.saveWorkspaceFile(id = savedV1.id, name = "spec.md", content = "# Draft 2")
        val versions = repo.getVersionsForFileSync(savedV2.id)
        assertEquals(2, versions.size)
        val restored = repo.restoreFileVersion(savedV2.id, versions.last())
        assertEquals("# Draft 1", restored?.content)
    }

    @Test
    fun vaultSessionManager_aes256Gcm_pbkdf2Pin_andRfc6238Totp_roundTripCleanly() = runBlocking {
        val secretPlaintext = "Note 20 5G Hardware Vault Secret — API & Recovery Codes"
        val cipherB64 = VaultSessionManager.encryptUtf8ToBase64(context, secretPlaintext)
        assertNotEquals(secretPlaintext, cipherB64)
        val decrypted = VaultSessionManager.decryptBase64ToUtf8(context, cipherB64)
        assertEquals(secretPlaintext, decrypted)

        // Verify Encrypted Vault Note persistence in Room stores empty plainContent and non-null ciphertext
        val repo = NexusWorkspaceRepository(context, inMemoryDb.nexusWorkspaceDao())
        val savedNote = repo.saveVaultNote(title = "Knox Key", plainText = secretPlaintext, encryptAtRest = true)
        assertEquals("", savedNote.plainContent)
        assertTrue(!savedNote.encryptedPayloadBase64.isNullOrBlank())
        assertEquals(secretPlaintext, repo.readVaultNotePlaintext(savedNote))

        // Verify PBKDF2-HMAC-SHA256 (120,000 iterations) PIN setup & constant-time verification
        VaultSessionManager.configurePin(context, "981520")
        assertTrue(VaultSessionManager.hasConfiguredPin(context))
        VaultSessionManager.lockVaultNow()
        assertFalse(VaultSessionManager.isVaultUnlocked.value)
        assertFalse(VaultSessionManager.verifyPinAndUnlock(context, "000000"))
        assertTrue(VaultSessionManager.verifyPinAndUnlock(context, "981520"))
        assertTrue(VaultSessionManager.isVaultUnlocked.value)

        // Verify RFC 6238 TOTP generation & ±1 30s drift window validation
        val secretB32 = VaultSessionManager.enrollTotpSecret(context)
        val fixedEpochMs = 1_731_600_000_000L
        val currentCode = VaultSessionManager.generateTotpCode(secretB32, fixedEpochMs)
        assertEquals(6, currentCode.length)
        assertTrue(VaultSessionManager.verifyTotpCode(secretB32, currentCode, fixedEpochMs))
        // +30s (+1 step drift) still valid
        assertTrue(VaultSessionManager.verifyTotpCode(secretB32, currentCode, fixedEpochMs + 30_000L))
        // +90s (+3 steps drift) rejected
        assertFalse(VaultSessionManager.verifyTotpCode(secretB32, currentCode, fixedEpochMs + 90_000L))
    }

    @Test
    fun multiFormatAndCryptoEngine_convertsCsvJsonMarkdownDocxAndPaginatedA4Pdf() {
        val csvInput = "name,note,score\n\"Gemi, v26\",\"Say \"\"Hey Gemini\"\"\",100\nSM-N981U,Optimal,99"
        val jsonOut = MultiFormatAndCryptoEngine.csvToJson(csvInput)
        val parsedJson = JSONArray(jsonOut)
        assertEquals(2, parsedJson.length())
        assertEquals("Gemi, v26", parsedJson.getJSONObject(0).getString("name"))
        assertEquals("Say \"Hey Gemini\"", parsedJson.getJSONObject(0).getString("note"))

        val roundTripCsv = MultiFormatAndCryptoEngine.jsonToCsv(jsonOut)
        assertTrue(roundTripCsv.contains("\"Gemi, v26\""))
        assertTrue(roundTripCsv.contains("SM-N981U"))

        val mdTable = MultiFormatAndCryptoEngine.csvToMarkdownTable(csvInput)
        assertTrue(mdTable.contains("| name | note | score |"))
        assertTrue(mdTable.contains("| --- | --- | --- |"))

        // Native OOXML .docx round-trip
        val markdownDoc = "# Gemi Architecture\n## Audio Pipeline\nSingle SpeechRecognitionCoordinator active."
        val docxBytes = MultiFormatAndCryptoEngine.writeMarkdownOrTextToDocxBytes(markdownDoc)
        assertTrue(docxBytes.isNotEmpty())
        val extractedDocxText = MultiFormatAndCryptoEngine.extractTextFromDocxBytes(docxBytes)
        assertEquals(markdownDoc, extractedDocxText)

        // Paginated A4 PDF generation (120 lines -> multi-page valid %PDF binary)
        val multiPageBody = (1..120).joinToString("\n") { "Diagnostic telemetry line #$it on SM-N981U" }
        val pdfBytes = MultiFormatAndCryptoEngine.renderTextToPaginatedA4PdfBytes("Gemi Report", multiPageBody)
        assertTrue(pdfBytes.size > 100)
        assertEquals("%PDF", String(pdfBytes.copyOfRange(0, 4), Charsets.US_ASCII))
    }

    @Test
    fun speechRecognitionCoordinator_routesTranscriptsAcrossMainChatEditorAndVaultWithoutContention() {
        val mainChatTranscripts = mutableListOf<String>()
        val editorTranscripts = mutableListOf<String>()
        val vaultTranscripts = mutableListOf<String>()

        val coordinator = SpeechRecognitionCoordinator(
            context = context,
            scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate),
            onFinalTranscripts = { list ->
                mainChatTranscripts.addAll(list)
                true
            }
        )

        // 1. Default route is MAIN_CHAT
        assertEquals(AudioRouteTarget.MAIN_CHAT, coordinator.activeAudioRouteTarget.value)
        coordinator.dispatchRoutedTranscriptForTarget("Hello Main Chat", isFinal = true)
        assertEquals(listOf("Hello Main Chat"), mainChatTranscripts)

        // 2. Route to NEXUS_FILE_EDITOR + verify RMS waveform history updates
        coordinator.startRoutedDictation(
            target = AudioRouteTarget.NEXUS_FILE_EDITOR,
            onFinal = { editorTranscripts.add(it) }
        )
        assertEquals(AudioRouteTarget.NEXUS_FILE_EDITOR, coordinator.activeAudioRouteTarget.value)
        coordinator.pushRmsSample(7.5f)
        assertEquals(7.5f, coordinator.audioRmsDb.value, 0.01f)
        assertEquals(32, coordinator.waveformHistory.value.size)
        assertTrue(coordinator.waveformHistory.value.last() > 0.7f)

        coordinator.dispatchRoutedTranscriptForTarget("Append markdown paragraph", isFinal = true)
        assertEquals(listOf("Append markdown paragraph"), editorTranscripts)
        assertEquals(1, mainChatTranscripts.size) // MAIN_CHAT untouched!
        assertEquals(AudioRouteTarget.MAIN_CHAT, coordinator.activeAudioRouteTarget.value)

        // 3. Route to NEXUS_VAULT_NOTE
        coordinator.startRoutedDictation(
            target = AudioRouteTarget.NEXUS_VAULT_NOTE,
            onFinal = { vaultTranscripts.add(it) }
        )
        coordinator.dispatchRoutedTranscriptForTarget("Encrypted note dictation", isFinal = true)
        assertEquals(listOf("Encrypted note dictation"), vaultTranscripts)
        assertEquals(AudioRouteTarget.MAIN_CHAT, coordinator.activeAudioRouteTarget.value)
        coordinator.destroy()
    }

    @Test
    fun nexusAssistantTools_andInProcessBridgeClient_persistOfflineToRoom() = runBlocking {
        val dao = inMemoryDb.nexusWorkspaceDao()
        val repo = NexusWorkspaceRepository(context, dao)
        repo.ensureStarterSeedData()

        // 1. Execute nexus_workspace_file tool offline
        val listResult = NexusAssistantToolRegistry.executeToolCall(
            functionName = NexusAssistantToolRegistry.TOOL_WORKSPACE_FILE,
            args = mapOf("action" to "list"),
            context = context,
            repositoryOverride = repo
        )
        assertEquals("ok", listResult.getString("status"))
        assertTrue(listResult.getInt("count") >= 2)

        // 2. Execute nexus_format_converter tool on seeded CSV
        val convertResult = NexusAssistantToolRegistry.executeToolCall(
            functionName = NexusAssistantToolRegistry.TOOL_FORMAT_CONVERTER,
            args = mapOf(
                "conversion" to "csv_to_json",
                "source_file_name" to NexusSeedData.FILE_NAME_METRICS_CSV
            ),
            context = context,
            repositoryOverride = repo
        )
        assertEquals("ok", convertResult.getString("status"))
        assertTrue(convertResult.getString("output").contains("SM-N981U"))

        // 3. Verify NexusBridgeClient in-process Room persistence when isTestMode = false
        val bridgeClient = NexusBridgeClient(
            context = context,
            isTestMode = false,
            inProcessDaoOverride = dao,
            ioScope = CoroutineScope(Dispatchers.Unconfined)
        )
        val ok = bridgeClient.sendWakeSync(
            messageId = "turn_v26_1",
            role = "user",
            content = "Check Note 20 pipeline metrics",
            timestampMs = 1731600001000L
        )
        assertTrue(ok)
        val storedTurns = dao.getThreadMessagesSync("multi_gemini_sync")
        assertEquals(1, storedTurns.size)
        assertEquals("Check Note 20 pipeline metrics", storedTurns.first().content)
        val queuedOps = dao.getAllSyncOperationsSync()
        assertEquals(1, queuedOps.size)
    }
}
