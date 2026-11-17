package com.example.data.db

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import androidx.room.Room
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.test.core.app.ApplicationProvider
import com.example.data.model.ChatMessage
import com.example.data.model.ChatSession
import com.example.data.model.MediaAssetQueueEntity
import com.example.data.model.ProjectStudioEntity
import com.example.data.model.VideoClipboardSnippetEntity
import com.example.data.repository.ProjectStudioRepository
import com.example.nexus.data.WorkspaceFileEntity
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class Migration28To29StudioDatabaseTest {

    private lateinit var context: Context
    private val createdDbNames = mutableListOf<String>()

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
    }

    @After
    fun tearDown() {
        AppDatabase.clearInstanceForTesting()
        createdDbNames.forEach { dbName ->
            runCatching { SQLiteDatabase.deleteDatabase(context.getDatabasePath(dbName)) }
        }
        createdDbNames.clear()
    }

    private data class ColumnSpec(
        val name: String,
        val type: String,
        val notNull: Boolean,
        val pk: Int
    )

    private fun readTableColumns(db: SupportSQLiteDatabase, tableName: String): List<ColumnSpec> {
        val result = mutableListOf<ColumnSpec>()
        db.query("PRAGMA table_info($tableName)").use { cursor ->
            val nameIdx = cursor.getColumnIndexOrThrow("name")
            val typeIdx = cursor.getColumnIndexOrThrow("type")
            val notNullIdx = cursor.getColumnIndexOrThrow("notnull")
            val pkIdx = cursor.getColumnIndexOrThrow("pk")
            while (cursor.moveToNext()) {
                result.add(
                    ColumnSpec(
                        name = cursor.getString(nameIdx),
                        type = cursor.getString(typeIdx),
                        notNull = cursor.getInt(notNullIdx) == 1,
                        pk = cursor.getInt(pkIdx)
                    )
                )
            }
        }
        return result
    }

    @Test
    fun `migration 26 to 29 via ALL_MIGRATIONS validates Room schema without destructive fallback and preserves chats and workspace files`() = runBlocking {
        val dbName = "test_upgrade_26_to_29_${System.nanoTime()}.db"
        createdDbNames.add(dbName)

        // 1. Seed a full Room database with chat_sessions, chat_messages, and workspace_files
        val initialDb = Room.databaseBuilder(context, AppDatabase::class.java, dbName)
            .allowMainThreadQueries()
            .build()

        val chatId = initialDb.chatDao().insertChat(
            ChatSession(
                title = "Galaxy Note 20 Studio Brief",
                wakeWord = "Hey Studio",
                isPersistent = true
            )
        )
        val msgId = initialDb.messageDao().insertMessage(
            ChatMessage(
                chatId = chatId,
                sender = "user",
                content = "Preserve my Note 20 chat history across Room v29 migration!",
                timestamp = 1_731_600_123_000L
            )
        )
        initialDb.nexusWorkspaceDao().upsertWorkspaceFile(
            WorkspaceFileEntity(
                id = "ws_note20_script_1",
                name = "episode_outline.md",
                format = "md",
                mimeType = "text/markdown",
                content = "# Episode 1 Outline\nIntact across v26 -> v29 upgrade."
            )
        )
        initialDb.close()

        // 2. Downgrade raw SQLite file to v26 state (drop the 3 v29 tables & set user_version = 26)
        val dbFile = context.getDatabasePath(dbName)
        SQLiteDatabase.openDatabase(dbFile.path, null, SQLiteDatabase.OPEN_READWRITE).use { rawDb ->
            rawDb.execSQL("DROP TABLE IF EXISTS project_studios")
            rawDb.execSQL("DROP TABLE IF EXISTS media_asset_queues")
            rawDb.execSQL("DROP TABLE IF EXISTS video_clipboard_snippets")
            rawDb.version = 26
        }

        // 3. Reopen via Room with ALL_MIGRATIONS and NO fallbackToDestructiveMigration!
        // Room executes MIGRATION_26_27 -> MIGRATION_27_28 -> MIGRATION_28_29 + strict onValidateSchema
        val migratedDb = Room.databaseBuilder(context, AppDatabase::class.java, dbName)
            .addMigrations(*AppDatabase.ALL_MIGRATIONS)
            .allowMainThreadQueries()
            .build()

        // Force open + RoomOpenHelper.onValidateSchema
        val sqLiteDb = migratedDb.openHelper.writableDatabase
        assertEquals(29, sqLiteDb.version)

        // 4. Verify pre-existing chat, message, and Nexus workspace records are 100% preserved
        val preservedChat = migratedDb.chatDao().getChatByIdSync(chatId)
        assertNotNull(preservedChat)
        assertEquals("Galaxy Note 20 Studio Brief", preservedChat?.title)

        val preservedMsg = migratedDb.messageDao().getMessageByIdSync(msgId)
        assertNotNull(preservedMsg)
        assertEquals("Preserve my Note 20 chat history across Room v29 migration!", preservedMsg?.content)

        val preservedWorkspaceFile = migratedDb.nexusWorkspaceDao().getWorkspaceFileById("ws_note20_script_1")
        assertNotNull(preservedWorkspaceFile)
        assertEquals("episode_outline.md", preservedWorkspaceFile?.name)

        // 5. Verify direct v28 -> v29 upgrade path as well + idempotent double execution of MIGRATION_28_29
        AppDatabase.MIGRATION_28_29.migrate(sqLiteDb)
        AppDatabase.MIGRATION_28_29.migrate(sqLiteDb)

        assertEquals(
            listOf(
                ColumnSpec("projectId", "TEXT", true, 1),
                ColumnSpec("currentStep", "INTEGER", true, 0),
                ColumnSpec("isDirty", "INTEGER", true, 0),
                ColumnSpec("scriptText", "TEXT", true, 0),
                ColumnSpec("bufferedImagesJson", "TEXT", true, 0),
                ColumnSpec("videoTimelineEdlJson", "TEXT", true, 0),
                ColumnSpec("boundDriveFolderId", "TEXT", false, 0)
            ),
            readTableColumns(sqLiteDb, "project_studios")
        )

        assertEquals(
            listOf(
                ColumnSpec("assetId", "TEXT", true, 1),
                ColumnSpec("projectId", "TEXT", true, 0),
                ColumnSpec("partIndex", "INTEGER", true, 0),
                ColumnSpec("priority", "INTEGER", true, 0),
                ColumnSpec("isPartialFile", "INTEGER", true, 0),
                ColumnSpec("remoteDriveFileId", "TEXT", false, 0),
                ColumnSpec("localFileDeleted", "INTEGER", true, 0),
                ColumnSpec("sha256Checksum", "TEXT", true, 0),
                ColumnSpec("mimeCategory", "TEXT", true, 0),
                ColumnSpec("byteSize", "INTEGER", true, 0)
            ),
            readTableColumns(sqLiteDb, "media_asset_queues")
        )

        assertEquals(
            listOf(
                ColumnSpec("snippetId", "TEXT", true, 1),
                ColumnSpec("projectId", "TEXT", true, 0),
                ColumnSpec("sourceVideoId", "TEXT", true, 0),
                ColumnSpec("localClipPath", "TEXT", true, 0),
                ColumnSpec("startMs", "INTEGER", true, 0),
                ColumnSpec("endMs", "INTEGER", true, 0),
                ColumnSpec("durationMs", "INTEGER", true, 0),
                ColumnSpec("sha256Checksum", "TEXT", true, 0),
                ColumnSpec("isSelected", "INTEGER", true, 0),
                ColumnSpec("selectionOrderIndex", "INTEGER", true, 0),
                ColumnSpec("originalStateJson", "TEXT", true, 0),
                ColumnSpec("isSavedToDrive", "INTEGER", true, 0),
                ColumnSpec("createdAt", "INTEGER", true, 0)
            ),
            readTableColumns(sqLiteDb, "video_clipboard_snippets")
        )

        migratedDb.close()
    }

    @Test
    fun `ProjectStudioRepository and ProjectStudioDao persist studios, prioritized asset queues, and ordered video snippets`() = runBlocking {
        val db = AppDatabase.buildInMemory(context, allowMainThreadQueries = true)
        val repo = ProjectStudioRepository(db.projectStudioDao())

        try {
            // 1. Save & update ProjectStudioEntity
            repo.saveProjectStudio(
                ProjectStudioEntity(
                    projectId = "proj_alpha",
                    currentStep = 1,
                    isDirty = true,
                    scriptText = "Scene 1: Opening monologue",
                    bufferedImagesJson = "[\"img_1.png\"]",
                    videoTimelineEdlJson = "[{\"clip\":\"s1\",\"in\":0,\"out\":2500}]",
                    boundDriveFolderId = null
                )
            )

            val initialStudio = repo.observeProjectStudio("proj_alpha").first()
            assertNotNull(initialStudio)
            assertEquals(1, initialStudio?.currentStep)
            assertTrue(initialStudio?.isDirty == true)
            assertNull(initialStudio?.boundDriveFolderId)

            repo.updateWizardStep(projectId = "proj_alpha", currentStep = 3, isDirty = true)
            repo.bindDriveFolder(projectId = "proj_alpha", boundDriveFolderId = "drive_folder_xyz", isDirty = false)

            val boundStudio = repo.getProjectStudioSync("proj_alpha")
            assertEquals(3, boundStudio?.currentStep)
            assertFalse(boundStudio?.isDirty ?: true)
            assertEquals("drive_folder_xyz", boundStudio?.boundDriveFolderId)

            // 2. Enqueue chunked MediaAssetQueueEntity items and verify priority DESC, partIndex ASC ordering
            repo.enqueueMediaAssets(
                listOf(
                    MediaAssetQueueEntity(
                        assetId = "asset_low_p0",
                        projectId = "proj_alpha",
                        partIndex = 0,
                        priority = 1,
                        isPartialFile = false,
                        remoteDriveFileId = null,
                        localFileDeleted = false,
                        sha256Checksum = "sha_low_0",
                        mimeCategory = "image/png",
                        byteSize = 512_000L
                    ),
                    MediaAssetQueueEntity(
                        assetId = "asset_high_p1",
                        projectId = "proj_alpha",
                        partIndex = 1,
                        priority = 10,
                        isPartialFile = true,
                        remoteDriveFileId = null,
                        localFileDeleted = false,
                        sha256Checksum = "sha_high_1",
                        mimeCategory = "video/mp4",
                        byteSize = 8_388_608L
                    ),
                    MediaAssetQueueEntity(
                        assetId = "asset_high_p0",
                        projectId = "proj_alpha",
                        partIndex = 0,
                        priority = 10,
                        isPartialFile = true,
                        remoteDriveFileId = null,
                        localFileDeleted = false,
                        sha256Checksum = "sha_high_0",
                        mimeCategory = "video/mp4",
                        byteSize = 8_388_608L
                    )
                )
            )

            val pendingBeforeUpload = repo.getNextPendingUploads()
            assertEquals(
                listOf("asset_high_p0", "asset_high_p1", "asset_low_p0"),
                pendingBeforeUpload.map { it.assetId }
            )

            repo.markAssetUploaded(
                assetId = "asset_high_p0",
                remoteDriveFileId = "drive_file_chunk_0",
                localFileDeleted = true
            )

            val uploadedChunk = repo.getAssetByIdSync("asset_high_p0")
            assertEquals("drive_file_chunk_0", uploadedChunk?.remoteDriveFileId)
            assertTrue(uploadedChunk?.localFileDeleted == true)
            assertEquals(
                listOf("asset_high_p1", "asset_low_p0"),
                repo.pendingAssetUploads.first().map { it.assetId }
            )

            // 3. Save VideoClipboardSnippetEntity items and verify selectionOrderIndex ASC ordering
            repo.saveVideoSnippets(
                listOf(
                    VideoClipboardSnippetEntity(
                        snippetId = "snip_b",
                        projectId = "proj_alpha",
                        sourceVideoId = "src_vid_1",
                        localClipPath = "/data/user/0/clips/snip_b.mp4",
                        startMs = 5_000L,
                        endMs = 9_500L,
                        durationMs = 4_500L,
                        sha256Checksum = "sha_snip_b",
                        isSelected = true,
                        selectionOrderIndex = 2,
                        originalStateJson = "{\"trim\":\"b\"}",
                        isSavedToDrive = false,
                        createdAt = 1_000L
                    ),
                    VideoClipboardSnippetEntity(
                        snippetId = "snip_a",
                        projectId = "proj_alpha",
                        sourceVideoId = "src_vid_1",
                        localClipPath = "/data/user/0/clips/snip_a.mp4",
                        startMs = 0L,
                        endMs = 3_000L,
                        durationMs = 3_000L,
                        sha256Checksum = "sha_snip_a",
                        isSelected = true,
                        selectionOrderIndex = 1,
                        originalStateJson = "{\"trim\":\"a\"}",
                        isSavedToDrive = false,
                        createdAt = 2_000L
                    ),
                    VideoClipboardSnippetEntity(
                        snippetId = "snip_unselected",
                        projectId = "proj_alpha",
                        sourceVideoId = "src_vid_2",
                        localClipPath = "/data/user/0/clips/snip_c.mp4",
                        startMs = 1_000L,
                        endMs = 2_000L,
                        durationMs = 1_000L,
                        sha256Checksum = "sha_snip_c",
                        isSelected = false,
                        selectionOrderIndex = 0,
                        originalStateJson = "{\"trim\":\"c\"}",
                        isSavedToDrive = false,
                        createdAt = 3_000L
                    )
                )
            )

            val selectedSnippets = repo.observeSelectedSnippetsOrdered("proj_alpha").first()
            assertEquals(listOf("snip_a", "snip_b"), selectedSnippets.map { it.snippetId })

            repo.markSnippetSavedToDrive("snip_a", isSavedToDrive = true)
            assertTrue(repo.getSnippetByIdSync("snip_a")?.isSavedToDrive == true)

            // 4. Cascade delete project and verify cleanup
            repo.deleteProjectCascade("proj_alpha")
            assertNull(repo.getProjectStudioSync("proj_alpha"))
            assertTrue(repo.getAssetQueueSync("proj_alpha").isEmpty())
            assertTrue(repo.getSnippetsSync("proj_alpha").isEmpty())
        } finally {
            db.close()
        }
    }
}
