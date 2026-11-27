package com.example.data.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import androidx.room.Update
import com.example.data.model.MediaAssetQueueEntity
import com.example.data.model.ProjectStudioEntity
import com.example.data.model.VideoClipboardSnippetEntity
import kotlinx.coroutines.flow.Flow

/**
 * Reactive Room DAO for `project_studios`, `media_asset_queues`, and `video_clipboard_snippets`
 * introduced in `AppDatabase.MIGRATION_28_29`.
 */
@Dao
interface ProjectStudioDao {

    // -------------------------------------------------------------------------
    // 1. Project Studios (`project_studios`)
    // -------------------------------------------------------------------------

    @Query("SELECT * FROM project_studios ORDER BY projectId ASC")
    fun observeAllProjectStudios(): Flow<List<ProjectStudioEntity>>

    @Query("SELECT * FROM project_studios WHERE projectId = :projectId LIMIT 1")
    fun observeProjectStudio(projectId: String): Flow<ProjectStudioEntity?>

    @Query("SELECT * FROM project_studios WHERE projectId = :projectId LIMIT 1")
    suspend fun getProjectStudioSync(projectId: String): ProjectStudioEntity?

    @Query("SELECT * FROM project_studios ORDER BY projectId ASC")
    suspend fun getAllProjectStudiosSync(): List<ProjectStudioEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertProjectStudio(studio: ProjectStudioEntity)

    @Update
    suspend fun updateProjectStudio(studio: ProjectStudioEntity)

    @Query(
        """
        UPDATE project_studios
        SET currentStep = :currentStep, isDirty = :isDirty
        WHERE projectId = :projectId
        """
    )
    suspend fun updateWizardStepAndDirtyState(
        projectId: String,
        currentStep: Int,
        isDirty: Boolean
    )

    @Query(
        """
        UPDATE project_studios
        SET scriptText = :scriptText,
            bufferedImagesJson = :bufferedImagesJson,
            videoTimelineEdlJson = :videoTimelineEdlJson,
            isDirty = :isDirty
        WHERE projectId = :projectId
        """
    )
    suspend fun updateScriptAndTimeline(
        projectId: String,
        scriptText: String,
        bufferedImagesJson: String,
        videoTimelineEdlJson: String,
        isDirty: Boolean = true
    )

    @Query(
        """
        UPDATE project_studios
        SET boundDriveFolderId = :boundDriveFolderId, isDirty = :isDirty
        WHERE projectId = :projectId
        """
    )
    suspend fun bindDriveFolder(
        projectId: String,
        boundDriveFolderId: String?,
        isDirty: Boolean = false
    )

    @Query("DELETE FROM project_studios WHERE projectId = :projectId")
    suspend fun deleteProjectStudioById(projectId: String)

    // -------------------------------------------------------------------------
    // 2. Media Asset Queues (`media_asset_queues`)
    // -------------------------------------------------------------------------

    @Query(
        """
        SELECT * FROM media_asset_queues
        WHERE projectId = :projectId
        ORDER BY priority DESC, partIndex ASC
        """
    )
    fun observeAssetQueueForProject(projectId: String): Flow<List<MediaAssetQueueEntity>>

    @Query(
        """
        SELECT * FROM media_asset_queues
        WHERE remoteDriveFileId IS NULL
        ORDER BY priority DESC, partIndex ASC
        """
    )
    fun observePendingAssetUploads(): Flow<List<MediaAssetQueueEntity>>

    @Query(
        """
        SELECT * FROM media_asset_queues
        WHERE projectId = :projectId
        ORDER BY priority DESC, partIndex ASC
        """
    )
    suspend fun getAssetQueueForProjectSync(projectId: String): List<MediaAssetQueueEntity>

    @Query(
        """
        SELECT * FROM media_asset_queues
        WHERE remoteDriveFileId IS NULL
        ORDER BY priority DESC, partIndex ASC
        LIMIT :limit
        """
    )
    suspend fun getNextPendingUploads(limit: Int = 20): List<MediaAssetQueueEntity>

    @Query(
        """
        SELECT * FROM media_asset_queues
        WHERE (remoteDriveFileId IS NULL OR remoteDriveFileId = '')
          AND localFileDeleted = 0
        ORDER BY priority DESC, partIndex ASC
        LIMIT :limit
        """
    )
    suspend fun getPendingUploadsOrderedSync(limit: Int = 100): List<MediaAssetQueueEntity>

    @Query(
        """
        SELECT * FROM media_asset_queues
        ORDER BY priority DESC, partIndex ASC
        """
    )
    suspend fun getAllMediaAssetsSync(): List<MediaAssetQueueEntity>

    @Query(
        """
        SELECT * FROM media_asset_queues
        WHERE remoteDriveFileId IS NOT NULL
          AND remoteDriveFileId != ''
          AND localFileDeleted = 0
        ORDER BY priority ASC, partIndex ASC
        """
    )
    suspend fun getAllUploadedUnprunedAssetsSync(): List<MediaAssetQueueEntity>

    @Query("SELECT * FROM media_asset_queues WHERE assetId = :assetId LIMIT 1")
    suspend fun getAssetByIdSync(assetId: String): MediaAssetQueueEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertMediaAsset(asset: MediaAssetQueueEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertMediaAssets(assets: List<MediaAssetQueueEntity>)

    @Query(
        """
        UPDATE media_asset_queues
        SET remoteDriveFileId = :remoteDriveFileId, localFileDeleted = :localFileDeleted
        WHERE assetId = :assetId
        """
    )
    suspend fun markAssetUploaded(
        assetId: String,
        remoteDriveFileId: String,
        localFileDeleted: Boolean = false
    )

    @Query(
        """
        UPDATE media_asset_queues
        SET localFileDeleted = :localFileDeleted
        WHERE assetId = :assetId
        """
    )
    suspend fun markLocalAssetDeleted(
        assetId: String,
        localFileDeleted: Boolean = true
    )

    @Query("DELETE FROM media_asset_queues WHERE assetId = :assetId")
    suspend fun deleteMediaAssetById(assetId: String)

    @Query("DELETE FROM media_asset_queues WHERE projectId = :projectId")
    suspend fun deleteMediaAssetsForProject(projectId: String)

    // -------------------------------------------------------------------------
    // 3. Video Clipboard Snippets (`video_clipboard_snippets`)
    // -------------------------------------------------------------------------

    @Query(
        """
        SELECT * FROM video_clipboard_snippets
        WHERE projectId = :projectId
        ORDER BY createdAt ASC
        """
    )
    fun observeSnippetsForProject(projectId: String): Flow<List<VideoClipboardSnippetEntity>>

    @Query(
        """
        SELECT * FROM video_clipboard_snippets
        WHERE projectId = :projectId AND isSelected = 1
        ORDER BY selectionOrderIndex ASC, createdAt ASC
        """
    )
    fun observeSelectedSnippetsOrdered(projectId: String): Flow<List<VideoClipboardSnippetEntity>>

    @Query(
        """
        SELECT * FROM video_clipboard_snippets
        WHERE projectId = :projectId
        ORDER BY createdAt ASC
        """
    )
    suspend fun getSnippetsForProjectSync(projectId: String): List<VideoClipboardSnippetEntity>

    @Query(
        """
        SELECT * FROM video_clipboard_snippets
        WHERE projectId = :projectId AND isSelected = 1
        ORDER BY selectionOrderIndex ASC, createdAt ASC
        """
    )
    suspend fun getSelectedSnippetsOrderedSync(projectId: String): List<VideoClipboardSnippetEntity>

    @Query(
        """
        SELECT * FROM video_clipboard_snippets
        WHERE isSelected = 0
        ORDER BY createdAt ASC
        """
    )
    suspend fun getAllUnselectedSnippetsOldestFirstSync(): List<VideoClipboardSnippetEntity>

    @Query(
        """
        SELECT * FROM video_clipboard_snippets
        WHERE isSelected = 1
        ORDER BY selectionOrderIndex ASC, createdAt ASC
        """
    )
    suspend fun getAllSelectedSnippetsSync(): List<VideoClipboardSnippetEntity>

    @Query(
        """
        SELECT * FROM video_clipboard_snippets
        ORDER BY createdAt ASC
        """
    )
    suspend fun getAllVideoSnippetsSync(): List<VideoClipboardSnippetEntity>

    @Query("SELECT * FROM video_clipboard_snippets WHERE snippetId = :snippetId LIMIT 1")
    suspend fun getSnippetByIdSync(snippetId: String): VideoClipboardSnippetEntity?

    @Query(
        """
        SELECT * FROM video_clipboard_snippets
        WHERE projectId = :projectId
        ORDER BY selectionOrderIndex ASC, createdAt ASC, snippetId ASC
        """
    )
    fun observeClipboardSnippetsOrdered(projectId: String): Flow<List<VideoClipboardSnippetEntity>>

    @Query(
        """
        SELECT * FROM video_clipboard_snippets
        WHERE projectId = :projectId
        ORDER BY selectionOrderIndex ASC, createdAt ASC, snippetId ASC
        """
    )
    suspend fun getClipboardSnippetsOrderedSync(projectId: String): List<VideoClipboardSnippetEntity>

    @Query(
        """
        SELECT * FROM video_clipboard_snippets
        WHERE projectId = :projectId AND LOWER(sha256Checksum) = LOWER(:sha256Checksum)
        LIMIT 1
        """
    )
    suspend fun findSnippetBySha256InProjectSync(
        projectId: String,
        sha256Checksum: String
    ): VideoClipboardSnippetEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertVideoSnippet(snippet: VideoClipboardSnippetEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertVideoSnippets(snippets: List<VideoClipboardSnippetEntity>)

    @Query(
        """
        UPDATE video_clipboard_snippets
        SET isSelected = :isSelected, selectionOrderIndex = :selectionOrderIndex
        WHERE snippetId = :snippetId
        """
    )
    suspend fun updateSnippetSelection(
        snippetId: String,
        isSelected: Boolean,
        selectionOrderIndex: Int
    )

    @Query(
        """
        UPDATE video_clipboard_snippets
        SET isSavedToDrive = :isSavedToDrive
        WHERE snippetId = :snippetId
        """
    )
    suspend fun markSnippetSavedToDrive(
        snippetId: String,
        isSavedToDrive: Boolean = true
    )

    @Query("DELETE FROM video_clipboard_snippets WHERE snippetId = :snippetId")
    suspend fun deleteVideoSnippetById(snippetId: String)

    @Query("DELETE FROM video_clipboard_snippets WHERE projectId = :projectId")
    suspend fun deleteVideoSnippetsForProject(projectId: String)

    @Transaction
    suspend fun deleteProjectAndAssociatedRecords(projectId: String) {
        deleteVideoSnippetsForProject(projectId)
        deleteMediaAssetsForProject(projectId)
        deleteProjectStudioById(projectId)
    }
}
