package com.example.data.repository

import com.example.data.dao.ProjectStudioDao
import com.example.data.model.MediaAssetQueueEntity
import com.example.data.model.ProjectStudioEntity
import com.example.data.model.VideoClipboardSnippetEntity
import kotlinx.coroutines.flow.Flow

/**
 * MVVM Repository abstracting local Room persistence for Project Studio wizard state,
 * chunked Drive media upload queues, and video clipboard snippets.
 */
class ProjectStudioRepository(
    private val projectStudioDao: ProjectStudioDao
) {
    // -------------------------------------------------------------------------
    // Project Studio Wizard & EDL State
    // -------------------------------------------------------------------------

    val allProjectStudios: Flow<List<ProjectStudioEntity>> =
        projectStudioDao.observeAllProjectStudios()

    fun observeProjectStudio(projectId: String): Flow<ProjectStudioEntity?> =
        projectStudioDao.observeProjectStudio(projectId)

    suspend fun getProjectStudioSync(projectId: String): ProjectStudioEntity? =
        projectStudioDao.getProjectStudioSync(projectId)

    suspend fun getAllProjectStudiosSync(): List<ProjectStudioEntity> =
        projectStudioDao.getAllProjectStudiosSync()

    suspend fun saveProjectStudio(studio: ProjectStudioEntity) {
        projectStudioDao.upsertProjectStudio(studio)
    }

    suspend fun updateWizardStep(
        projectId: String,
        currentStep: Int,
        isDirty: Boolean = true
    ) {
        projectStudioDao.updateWizardStepAndDirtyState(
            projectId = projectId,
            currentStep = currentStep,
            isDirty = isDirty
        )
    }

    suspend fun updateScriptAndTimeline(
        projectId: String,
        scriptText: String,
        bufferedImagesJson: String,
        videoTimelineEdlJson: String,
        isDirty: Boolean = true
    ) {
        projectStudioDao.updateScriptAndTimeline(
            projectId = projectId,
            scriptText = scriptText,
            bufferedImagesJson = bufferedImagesJson,
            videoTimelineEdlJson = videoTimelineEdlJson,
            isDirty = isDirty
        )
    }

    suspend fun bindDriveFolder(
        projectId: String,
        boundDriveFolderId: String?,
        isDirty: Boolean = false
    ) {
        projectStudioDao.bindDriveFolder(
            projectId = projectId,
            boundDriveFolderId = boundDriveFolderId,
            isDirty = isDirty
        )
    }

    suspend fun deleteProjectCascade(projectId: String) {
        projectStudioDao.deleteProjectAndAssociatedRecords(projectId)
    }

    // -------------------------------------------------------------------------
    // Media Asset Upload Queue
    // -------------------------------------------------------------------------

    val pendingAssetUploads: Flow<List<MediaAssetQueueEntity>> =
        projectStudioDao.observePendingAssetUploads()

    fun observeAssetQueue(projectId: String): Flow<List<MediaAssetQueueEntity>> =
        projectStudioDao.observeAssetQueueForProject(projectId)

    suspend fun getAssetQueueSync(projectId: String): List<MediaAssetQueueEntity> =
        projectStudioDao.getAssetQueueForProjectSync(projectId)

    suspend fun getNextPendingUploads(limit: Int = 20): List<MediaAssetQueueEntity> =
        projectStudioDao.getNextPendingUploads(limit)

    suspend fun getAssetByIdSync(assetId: String): MediaAssetQueueEntity? =
        projectStudioDao.getAssetByIdSync(assetId)

    suspend fun enqueueMediaAsset(asset: MediaAssetQueueEntity) {
        projectStudioDao.upsertMediaAsset(asset)
    }

    suspend fun enqueueMediaAssets(assets: List<MediaAssetQueueEntity>) {
        if (assets.isNotEmpty()) {
            projectStudioDao.upsertMediaAssets(assets)
        }
    }

    suspend fun markAssetUploaded(
        assetId: String,
        remoteDriveFileId: String,
        localFileDeleted: Boolean = false
    ) {
        projectStudioDao.markAssetUploaded(
            assetId = assetId,
            remoteDriveFileId = remoteDriveFileId,
            localFileDeleted = localFileDeleted
        )
    }

    suspend fun markLocalAssetDeleted(assetId: String, localFileDeleted: Boolean = true) {
        projectStudioDao.markLocalAssetDeleted(assetId, localFileDeleted)
    }

    suspend fun removeMediaAsset(assetId: String) {
        projectStudioDao.deleteMediaAssetById(assetId)
    }

    // -------------------------------------------------------------------------
    // Video Clipboard Snippets
    // -------------------------------------------------------------------------

    fun observeSnippets(projectId: String): Flow<List<VideoClipboardSnippetEntity>> =
        projectStudioDao.observeSnippetsForProject(projectId)

    fun observeSelectedSnippetsOrdered(projectId: String): Flow<List<VideoClipboardSnippetEntity>> =
        projectStudioDao.observeSelectedSnippetsOrdered(projectId)

    suspend fun getSnippetsSync(projectId: String): List<VideoClipboardSnippetEntity> =
        projectStudioDao.getSnippetsForProjectSync(projectId)

    suspend fun getSelectedSnippetsOrderedSync(projectId: String): List<VideoClipboardSnippetEntity> =
        projectStudioDao.getSelectedSnippetsOrderedSync(projectId)

    suspend fun getSnippetByIdSync(snippetId: String): VideoClipboardSnippetEntity? =
        projectStudioDao.getSnippetByIdSync(snippetId)

    suspend fun saveVideoSnippet(snippet: VideoClipboardSnippetEntity) {
        projectStudioDao.upsertVideoSnippet(snippet)
    }

    suspend fun saveVideoSnippets(snippets: List<VideoClipboardSnippetEntity>) {
        if (snippets.isNotEmpty()) {
            projectStudioDao.upsertVideoSnippets(snippets)
        }
    }

    suspend fun setSnippetSelection(
        snippetId: String,
        isSelected: Boolean,
        selectionOrderIndex: Int
    ) {
        projectStudioDao.updateSnippetSelection(
            snippetId = snippetId,
            isSelected = isSelected,
            selectionOrderIndex = selectionOrderIndex
        )
    }

    suspend fun markSnippetSavedToDrive(snippetId: String, isSavedToDrive: Boolean = true) {
        projectStudioDao.markSnippetSavedToDrive(snippetId, isSavedToDrive)
    }

    suspend fun removeVideoSnippet(snippetId: String) {
        projectStudioDao.deleteVideoSnippetById(snippetId)
    }
}
