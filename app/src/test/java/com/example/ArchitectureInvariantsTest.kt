package com.example

import androidx.room.RoomDatabase
import com.example.data.db.AppDatabase
import com.example.data.model.ChatCacheEntity
import com.example.data.model.ChatMessage
import com.example.data.model.ChatSession
import com.example.data.model.MediaAssetQueueEntity
import com.example.data.model.ProjectStudioEntity
import com.example.data.model.VideoClipboardSnippetEntity
import com.example.data.model.VoiceCommandEntity
import com.example.data.model.WakeWord
import com.example.data.model.WakeWordSample
import com.example.game.AdventureGameEntity
import com.example.game.AdventureQuestHistoryEntity
import com.example.game.PlayerPresence
import com.example.game.world3d.AdventureAssetCacheEntity
import com.example.game.world3d.AdventureWorldDeltaEntity
import com.example.nexus.data.ChatThreadMessageEntity
import com.example.nexus.data.DiagnosticLogEntity
import com.example.nexus.data.FileVersionEntity
import com.example.nexus.data.SyncQueueOperationEntity
import com.example.nexus.data.TaskAndNoteEntity
import com.example.nexus.data.WorkspaceFileEntity
import com.example.profile.HardwareProfileModels
import com.example.profile.HardwareTargetKey
import com.example.voice.WakeWordManager
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.lang.reflect.Modifier

/**
 * IMMUTABLE MULTI-MODEL FAIL-FAST ARCHITECTURE INVARIANTS TEST (`STAGE 2`).
 *
 * Per `/ARCHITECTURE_LOCKS.md`, models MUST NEVER edit, weaken, or comment out assertions in this
 * test to force a green build without an explicit `[KARA_UNLOCK: <LOCK_NAME>]` token from the user.
 */
class ArchitectureInvariantsTest {

    private fun locateRepoRootFile(relativePath: String): File {
        val candidates = listOf(
            File(relativePath),
            File("../$relativePath"),
            File("/app/applet/$relativePath")
        )
        return candidates.firstOrNull { it.exists() }
            ?: error("Unable to locate $relativePath from working directory ${File(".").absolutePath}")
    }

    @Test
    fun tier1Lock_handoffStateMatchesBuildConfigAndWakeUpIdentity() {
        val handoffFile = locateRepoRootFile("handoff_state.json")
        val root = Json.parseToJsonElement(handoffFile.readText(Charsets.UTF_8)).jsonObject
        val active = root.getValue("active_version").jsonObject

        val expectedVersionCode = active.getValue("versionCode").jsonPrimitive.int
        val expectedVersionName = active.getValue("versionName").jsonPrimitive.content
        val expectedApplicationId = active.getValue("applicationId").jsonPrimitive.content
        val expectedRoomVersion = active.getValue("roomVersion").jsonPrimitive.int
        val expectedSettleBufferMs = active.getValue("postTtsSettleBufferMs").jsonPrimitive.long

        assertEquals("com.aistudio.geminiwake.vztrkq", expectedApplicationId)
        assertEquals(expectedApplicationId, BuildConfig.APPLICATION_ID)
        assertEquals(expectedVersionCode, BuildConfig.VERSION_CODE)
        assertEquals(expectedVersionName, BuildConfig.VERSION_NAME)
        assertTrue("Play versionCode must be >= 64", BuildConfig.VERSION_CODE >= 64)
        assertEquals(29, expectedRoomVersion)
        assertEquals(300L, expectedSettleBufferMs)
        assertEquals(expectedSettleBufferMs, WakeWordManager.POST_TTS_SETTLE_BUFFER_MS)
    }

    @Test
    fun tier1Lock_roomAppDatabaseStrictlyLockedAtVersion29WithUnmodifiedEntityColumns() {
        assertTrue(
            "AppDatabase must extend RoomDatabase",
            RoomDatabase::class.java.isAssignableFrom(AppDatabase::class.java)
        )

        // Note: @androidx.room.Database uses AnnotationRetention.BINARY (CLASS retention), so we
        // verify the @Database(entities = [...], version = 29) declaration on AppDatabase.kt AND
        // reflect directly on all 20 compiled Room @Entity classes.
        val appDatabaseSource = locateRepoRootFile("database/src/main/java/com/example/data/db/AppDatabase.kt")
            .readText(Charsets.UTF_8)
        val dbAnnotationMatch = Regex(
            """@Database\(\s*entities\s*=\s*\[([^\]]+)\]\s*,\s*version\s*=\s*(\d+)""",
            setOf(RegexOption.DOT_MATCHES_ALL)
        ).find(appDatabaseSource)
        assertTrue("AppDatabase.kt must carry @Database(entities = [...], version = ...)", dbAnnotationMatch != null)

        val declaredVersion = dbAnnotationMatch!!.groupValues[2].toInt()
        assertEquals("Room AppDatabase version MUST remain locked at 29", 29, declaredVersion)

        val declaredEntityNames = Regex("""([A-Za-z0-9_]+)::class""")
            .findAll(dbAnnotationMatch.groupValues[1])
            .map { it.groupValues[1] }
            .toList()
        assertEquals("AppDatabase entity count MUST remain locked at 20", 20, declaredEntityNames.size)

        val lockedEntityClasses: List<Class<*>> = listOf(
            ChatSession::class.java,
            ChatMessage::class.java,
            ChatCacheEntity::class.java,
            WakeWordSample::class.java,
            WakeWord::class.java,
            VoiceCommandEntity::class.java,
            AdventureGameEntity::class.java,
            AdventureQuestHistoryEntity::class.java,
            PlayerPresence::class.java,
            WorkspaceFileEntity::class.java,
            FileVersionEntity::class.java,
            ChatThreadMessageEntity::class.java,
            TaskAndNoteEntity::class.java,
            SyncQueueOperationEntity::class.java,
            DiagnosticLogEntity::class.java,
            AdventureAssetCacheEntity::class.java,
            AdventureWorldDeltaEntity::class.java,
            ProjectStudioEntity::class.java,
            MediaAssetQueueEntity::class.java,
            VideoClipboardSnippetEntity::class.java
        )
        assertEquals(
            "AppDatabase @Database entities list must match locked 20 v29 entities in exact order",
            lockedEntityClasses.map { it.simpleName },
            declaredEntityNames
        )

        // Precision Fix #2: Filter reflection fields strictly to non-synthetic, non-static, non-transient
        // persistent fields (!isSynthetic && !Modifier.isStatic(modifiers)) so Kotlin/Compose compiler
        // synthetic fields ($stable, Companion, etc.) never cause flaky false positives.
        val actualSchemaByEntity: Map<String, String> = lockedEntityClasses.associate { jClass ->
            val fieldFingerprint = jClass.declaredFields
                .filter { field ->
                    !field.isSynthetic &&
                        !Modifier.isStatic(field.modifiers) &&
                        !Modifier.isTransient(field.modifiers)
                }
                .sortedBy { it.name }
                .joinToString(", ") { "${it.name}:${it.type.simpleName}" }
            jClass.simpleName to fieldFingerprint
        }

        val lockedV29EntityFingerprints: Map<String, String> = mapOf(
            "ChatSession" to "backgroundStyle:String, category:String, colorPaletteId:String, createdAt:long, greetingMessage:String, iconName:String, id:long, isDefaultWakeChat:boolean, isDeleted:boolean, isPersistent:boolean, isPinned:boolean, lastSyncedAt:long, lastUpdatedAt:long, remoteId:String, summary:String, syncStatus:String, systemInstruction:String, themeColorHex:String, themeMode:AppTheme, title:String, totalTrackedSeconds:long, totalVoiceCommands:int, userId:String, wakeWord:String",
            "ChatMessage" to "attachmentMimeType:String, attachmentName:String, attachmentSizeBytes:Long, attachmentUri:String, audioTrackUri:String, chatId:long, content:String, id:long, isDeleted:boolean, lastSyncedAt:long, remoteId:String, sender:String, syncStatus:String, timestamp:long, triggeredByWakeWord:boolean, updatedAt:long, userId:String",
            "ChatCacheEntity" to "attachmentMimeType:String, attachmentName:String, attachmentSizeBytes:Long, attachmentUri:String, audioUri:String, chatId:long, content:String, evictedFromRamAt:long, id:long, imageUri:String, isSynced:boolean, relayAttemptCount:int, sender:String, syncedAt:Long, timestamp:long, triggeredByWakeWord:boolean",
            "WakeWordSample" to "chatId:long, durationMs:long, id:long, mimeType:String, recordedAt:long, samplePath:String, sampleUuid:String, sizeBytes:long, wakePhrase:String, wakeWordId:Long",
            "WakeWord" to "chatId:Long, chatTitle:String, commandRole:String, createdAt:long, id:long, isDeleted:boolean, isEnabled:boolean, lastSyncedAt:long, metadata:String, phrase:String, remoteId:String, sensitivity:float, sensitivityInt:int, syncStatus:String, targetChatId:Long, triggerType:TriggerType, updatedAt:long, userId:String",
            "VoiceCommandEntity" to "chatTitle:String, commandType:String, id:String, recognizedTranscript:String, timestamp:long, triggerPhrase:String",
            "AdventureGameEntity" to "attachedLoreFilesJson:String, characterClass:String, characterName:String, characterPortraitUri:String, chatId:long, inventoryJson:String, isAdventureModeEnabled:boolean, lastSavedAt:long, pendingOfflineMutations:int, questsJson:String, settingsJson:String, syncStatus:String, totalXp:int",
            "AdventureQuestHistoryEntity" to "actionType:String, chatId:long, currentStep:int, description:String, historyId:long, isCompleted:boolean, isDailyChallenge:boolean, priority:String, questId:String, syncStatus:String, title:String, totalSteps:int, updatedAt:long, xpReward:int",
            "PlayerPresence" to "completedQuestCount:int, currentActiveChatTitle:String, displayName:String, isOnline:boolean, isStealthMode:boolean, lastHeartbeatEpochMs:long, level:int, odinUid:String, sessionStartedEpochMs:long",
            "WorkspaceFileEntity" to "content:String, createdAt:long, driveFileId:String, format:String, googleDocId:String, id:String, isPinned:boolean, mimeType:String, name:String, syncStatus:String, tagsCsv:String, updatedAt:long",
            "FileVersionEntity" to "createdAt:long, fileId:String, snapshotContent:String, summary:String, versionId:long, versionNumber:int",
            "ChatThreadMessageEntity" to "audioStreamUri:String, channel:String, content:String, fileId:String, firestorePath:String, messageId:String, role:String, syncStatus:String, threadId:String, timestampMs:long",
            "TaskAndNoteEntity" to "createdAt:long, encryptedPayloadBase64:String, isCompleted:boolean, isEncrypted:boolean, itemId:String, itemType:String, plainContent:String, priority:String, syncStatus:String, title:String, updatedAt:long",
            "SyncQueueOperationEntity" to "attemptCount:int, createdAt:long, lastError:String, nextRetryEpochMs:long, opId:long, operationType:String, payloadJson:String, status:String, targetEntityId:String, updatedAt:long",
            "DiagnosticLogEntity" to "eventTag:String, level:String, logId:long, message:String, subsystem:String, timestampMs:long",
            "AdventureAssetCacheEntity" to "assetType:String, byteSize:long, chatId:long, createdAt:long, durationMs:long, lastAccessedAt:long, localFilePath:String, promptSummary:String, stateHashSha256:String, syncStatus:String",
            "AdventureWorldDeltaEntity" to "authorUid:String, biomeSeed:long, chatId:long, createdAt:long, deltaId:String, deltaType:String, payloadJson:String, realmId:String, syncStatus:String, x:float, y:float, z:float",
            "ProjectStudioEntity" to "boundDriveFolderId:String, bufferedImagesJson:String, currentStep:int, isDirty:boolean, projectId:String, scriptText:String, videoTimelineEdlJson:String",
            "MediaAssetQueueEntity" to "assetId:String, byteSize:long, isPartialFile:boolean, localFileDeleted:boolean, mimeCategory:String, partIndex:int, priority:int, projectId:String, remoteDriveFileId:String, sha256Checksum:String",
            "VideoClipboardSnippetEntity" to "createdAt:long, durationMs:long, endMs:long, isSavedToDrive:boolean, isSelected:boolean, localClipPath:String, originalStateJson:String, projectId:String, selectionOrderIndex:int, sha256Checksum:String, snippetId:String, sourceVideoId:String, startMs:long"
        )

        assertEquals(lockedV29EntityFingerprints.keys, actualSchemaByEntity.keys)
        for ((entityName, expectedColumns) in lockedV29EntityFingerprints) {
            assertEquals(
                "Room v29 @Entity '$entityName' columns were modified without [KARA_UNLOCK: ROOM_V29]!",
                expectedColumns,
                actualSchemaByEntity[entityName]
            )
        }
    }

    @Test
    fun tier1Lock_playConsoleManifestHygieneAndAppNamePreserved() {
        val manifestText = locateRepoRootFile("app/src/main/AndroidManifest.xml").readText(Charsets.UTF_8)
        val stringsText = locateRepoRootFile("app/src/main/res/values/strings.xml").readText(Charsets.UTF_8)

        assertTrue(
            "strings.xml must preserve app_name = Gemi",
            stringsText.contains("<string name=\"app_name\">Gemi</string>")
        )
        assertTrue(
            "AndroidManifest.xml must declare FileProvider \${applicationId}.fileprovider",
            manifestText.contains("android:authorities=\"\${applicationId}.fileprovider\"")
        )

        val forbiddenBroadStoragePerms = listOf(
            "android.permission.READ_EXTERNAL_STORAGE",
            "android.permission.WRITE_EXTERNAL_STORAGE",
            "android.permission.MANAGE_EXTERNAL_STORAGE",
            "android.permission.READ_MEDIA_IMAGES",
            "android.permission.READ_MEDIA_VIDEO",
            "android.permission.READ_MEDIA_AUDIO"
        )
        for (perm in forbiddenBroadStoragePerms) {
            val nonRemovedPattern = Regex("""<uses-permission[^>]*android:name="$perm"(?![^>]*tools:node="remove")[^>]*>""")
            assertFalse("Forbidden Play Console permission present: $perm", nonRemovedPattern.containsMatchIn(manifestText))
        }

        val activeAdIdPattern = Regex("""<uses-permission[^>]*com\.google\.android\.gms\.permission\.AD_ID(?![^>]*tools:node="remove")[^>]*>""")
        assertFalse("Active AD_ID permission must never be present in AndroidManifest.xml", activeAdIdPattern.containsMatchIn(manifestText))

        val unusedRemoteMessagingFgs = Regex("""<uses-permission[^>]*android\.permission\.FOREGROUND_SERVICE_REMOTE_MESSAGING(?![^>]*tools:node="remove")[^>]*>""")
        assertFalse("Unused FOREGROUND_SERVICE_REMOTE_MESSAGING permission must not be declared without a remoteMessaging service", unusedRemoteMessagingFgs.containsMatchIn(manifestText))
    }

    @Test
    fun tier1Lock_deviceProfileKotlinWriteKeysMatchFirestoreRulesOneToOne() {
        val rulesText = locateRepoRootFile("firestore.rules").readText(Charsets.UTF_8)
        val sectionAfterMatch = rulesText.substringAfter("match /users/{userId}/device_profiles/{hardwareKey}", "")
        assertTrue("firestore.rules must declare match /users/{userId}/device_profiles/{hardwareKey}", sectionAfterMatch.isNotEmpty())

        val hasOnlyBlock = Regex("""incoming\(\)\.keys\(\)\.hasOnly\(\[([^\]]+)\]\)""")
            .find(sectionAfterMatch)
            ?.groupValues
            ?.get(1)
            .orEmpty()
        assertTrue("device_profiles rule must enforce incoming().keys().hasOnly([...])", hasOnlyBlock.isNotBlank())

        val rulesKeys: Set<String> = Regex("""'([^']+)'""")
            .findAll(hasOnlyBlock)
            .map { it.groupValues[1] }
            .toSet()

        val sampleEnvelope = HardwareProfileModels.defaultEnvelopeFor(HardwareTargetKey.SAMSUNG_SM_N981U)
        val kotlinWriteKeys = sampleEnvelope.toFirestoreWriteMap(
            userId = "test_user_123",
            nowEpochMs = 1700000000000L,
            serverTimestampValue = "SERVER_TS"
        ).keys

        assertEquals(
            "Kotlin DeviceProfileEnvelope.toFirestoreWriteMap() keys MUST match FIRESTORE_ALLOWED_KEYS 1:1",
            HardwareProfileModels.FIRESTORE_ALLOWED_KEYS,
            kotlinWriteKeys
        )
        assertEquals(
            "Kotlin DeviceProfileEnvelope.toFirestoreWriteMap() keys MUST match firestore.rules hasOnly([...]) 1:1",
            rulesKeys,
            kotlinWriteKeys
        )
    }
}
