package com.example.workspace

import android.content.Context
import android.util.Log
import com.example.ui.auth.GoogleAuthManager
import com.example.util.rethrowIfCancellation
import com.google.api.client.http.ByteArrayContent
import com.google.api.client.http.FileContent
import com.google.api.client.http.HttpRequestInitializer
import com.google.api.client.http.javanet.NetHttpTransport
import com.google.api.client.json.gson.GsonFactory
import com.google.api.services.docs.v1.Docs
import com.google.api.services.docs.v1.model.BatchUpdateDocumentRequest
import com.google.api.services.docs.v1.model.Document
import com.google.api.services.docs.v1.model.InsertTextRequest
import com.google.api.services.docs.v1.model.Location
import com.google.api.services.docs.v1.model.ParagraphStyle
import com.google.api.services.docs.v1.model.Range
import com.google.api.services.docs.v1.model.Request
import com.google.api.services.docs.v1.model.StructuralElement
import com.google.api.services.docs.v1.model.UpdateParagraphStyleRequest
import com.google.api.services.drive.Drive
import com.google.api.services.drive.model.File as DriveFile
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.charset.StandardCharsets

/**
 * Authenticated Google Workspace API client for Google Drive API v3 and Google Docs API v1.
 *
 * Uses the user's OAuth 2.0 Bearer access token (granted with `drive.readonly` and
 * `documents.readonly` scopes via [GoogleAuthManager]) and executes all network and
 * document-parsing operations strictly on [Dispatchers.IO].
 */
open class GoogleWorkspaceClient(
    private val accessTokenProvider: suspend (Context?) -> String? = { ctx ->
        val cached = GoogleAuthManager.workspaceAccessToken.value
        if (!cached.isNullOrBlank()) {
            cached
        } else if (ctx != null) {
            GoogleAuthManager.requestWorkspaceAuthorization(ctx)?.accessToken
        } else {
            null
        }
    }
) {
    companion object {
        private const val TAG = "GoogleWorkspaceClient"
        private const val APPLICATION_NAME = "Gemi"
        const val GOOGLE_DOC_MIME_TYPE = "application/vnd.google-apps.document"
        const val GOOGLE_DRIVE_FOLDER_MIME_TYPE = "application/vnd.google-apps.folder"
        const val GEMI_DEDICATED_FOLDER_NAME = "Gemi"
        const val CONNECT_TIMEOUT_MS = 5_000
        const val READ_TIMEOUT_MS = 6_000
        const val MAX_WORKSPACE_READ_CHARS = 24_000

        @Volatile
        var testOverrideClient: GoogleWorkspaceClient? = null

        /**
         * Extracts plain readable text from a Google Docs API v1 [Document] body.
         */
        fun extractTextFromGoogleDoc(document: Document): String {
            val elements = document.body?.content ?: return ""
            return readStructuralElements(elements).trim()
        }

        /**
         * Converts a Google Docs API v1 [Document] AST into structured Markdown (preserving Heading 1-3).
         */
        fun convertGoogleDocAstToMarkdown(document: Document): String {
            val elements = document.body?.content ?: return ""
            val lines = mutableListOf<String>()
            for (el in elements) {
                val p = el.paragraph ?: continue
                val namedStyle = p.paragraphStyle?.namedStyleType.orEmpty()
                val prefix = when (namedStyle) {
                    "HEADING_1" -> "# "
                    "HEADING_2" -> "## "
                    "HEADING_3" -> "### "
                    else -> ""
                }
                val text = buildString {
                    for (pe in p.elements.orEmpty()) {
                        val content = pe.textRun?.content.orEmpty()
                        append(content)
                    }
                }.trimEnd('\n', '\r')
                if (text.isNotEmpty() || prefix.isNotEmpty()) {
                    lines.add(prefix + text)
                }
            }
            return lines.joinToString("\n")
        }

        private fun readStructuralElements(elements: List<StructuralElement>?): String {
            if (elements.isNullOrEmpty()) return ""
            val sb = StringBuilder()
            for (element in elements) {
                val paragraph = element.paragraph
                if (paragraph != null) {
                    for (pe in paragraph.elements.orEmpty()) {
                        val content = pe.textRun?.content
                        if (!content.isNullOrEmpty()) {
                            sb.append(content)
                        }
                    }
                }
                val table = element.table
                if (table != null) {
                    for (row in table.tableRows.orEmpty()) {
                        for (cell in row.tableCells.orEmpty()) {
                            sb.append(readStructuralElements(cell.content))
                            sb.append("\t")
                        }
                        sb.append("\n")
                    }
                }
                val toc = element.tableOfContents
                if (toc != null) {
                    sb.append(readStructuralElements(toc.content))
                }
            }
            return sb.toString()
        }
    }

    private val httpTransport by lazy { NetHttpTransport() }
    private val jsonFactory by lazy { GsonFactory.getDefaultInstance() }

    private fun buildRequestInitializer(accessToken: String): HttpRequestInitializer {
        return HttpRequestInitializer { request ->
            request.headers.authorization = "Bearer $accessToken"
            request.connectTimeout = CONNECT_TIMEOUT_MS
            request.readTimeout = READ_TIMEOUT_MS
        }
    }

    /**
     * Builds an authenticated Google Drive API v3 client using the user's OAuth 2.0 token.
     */
    fun createDriveService(accessToken: String): Drive {
        return Drive.Builder(
            httpTransport,
            jsonFactory,
            buildRequestInitializer(accessToken)
        )
            .setApplicationName(APPLICATION_NAME)
            .build()
    }

    /**
     * Builds an authenticated Google Docs API v1 client using the user's OAuth 2.0 token.
     */
    fun createDocsService(accessToken: String): Docs {
        return Docs.Builder(
            httpTransport,
            jsonFactory,
            buildRequestInitializer(accessToken)
        )
            .setApplicationName(APPLICATION_NAME)
            .build()
    }

    /**
     * Executes `search_google_drive` on [Dispatchers.IO] using the Google Drive API v3 `files().list()`.
     */
    open suspend fun searchGoogleDrive(
        query: String,
        context: Context? = null,
        maxResults: Int = 10
    ): JSONObject = withContext(Dispatchers.IO) {
        val cleanQuery = query.trim()
        if (cleanQuery.isBlank()) {
            return@withContext JSONObject()
                .put("status", "error")
                .put("error", "Search query must not be empty.")
                .put("files", JSONArray())
        }

        val token = runCatching { accessTokenProvider(context) }.getOrNull()
        if (token.isNullOrBlank()) {
            return@withContext JSONObject()
                .put("status", "unauthorized")
                .put("query", cleanQuery)
                .put(
                    "error",
                    "Google Drive read-only access is not yet authorized. Please sign in and grant Google Drive & Docs access in Settings or Cloud Vault."
                )
                .put("files", JSONArray())
        }

        try {
            val driveService = createDriveService(token)
            val escapedQuery = cleanQuery.replace("\\", "\\\\").replace("'", "\\'")
            val driveQuery = "trashed = false and (name contains '$escapedQuery' or fullText contains '$escapedQuery')"

            val fileList = driveService.files().list()
                .setQ(driveQuery)
                .setPageSize(maxResults.coerceIn(1, 25))
                .setFields("files(id, name, mimeType, modifiedTime, webViewLink, description)")
                .setOrderBy("modifiedTime desc")
                .execute()

            val filesArray = JSONArray()
            for (file in fileList.files.orEmpty()) {
                filesArray.put(
                    JSONObject()
                        .put("fileId", file.id.orEmpty())
                        .put("name", file.name.orEmpty())
                        .put("mimeType", file.mimeType.orEmpty())
                        .put("modifiedTime", file.modifiedTime?.toString().orEmpty())
                        .put("webViewLink", file.webViewLink.orEmpty())
                )
            }

            JSONObject()
                .put("status", "ok")
                .put("query", cleanQuery)
                .put("count", filesArray.length())
                .put("files", filesArray)
        } catch (e: Exception) {
            rethrowIfCancellation(e)
            if (context != null && isUnauthorizedHttpException(e)) {
                val refreshed = runCatching { GoogleAuthManager.refreshWorkspaceAccessTokenSilently(context) }.getOrNull()
                if (!refreshed.isNullOrBlank()) {
                    return@withContext runCatching {
                        val retryDrive = createDriveService(refreshed)
                        val escapedQuery = cleanQuery.replace("\\", "\\\\").replace("'", "\\'")
                        val driveQuery = "trashed = false and (name contains '$escapedQuery' or fullText contains '$escapedQuery')"
                        val fileList = retryDrive.files().list()
                            .setQ(driveQuery)
                            .setPageSize(maxResults.coerceIn(1, 25))
                            .setFields("files(id, name, mimeType, modifiedTime, webViewLink, description)")
                            .setOrderBy("modifiedTime desc")
                            .execute()
                        val filesArray = JSONArray()
                        for (file in fileList.files.orEmpty()) {
                            filesArray.put(
                                JSONObject()
                                    .put("fileId", file.id.orEmpty())
                                    .put("name", file.name.orEmpty())
                                    .put("mimeType", file.mimeType.orEmpty())
                                    .put("modifiedTime", file.modifiedTime?.toString().orEmpty())
                                    .put("webViewLink", file.webViewLink.orEmpty())
                            )
                        }
                        JSONObject()
                            .put("status", "ok")
                            .put("query", cleanQuery)
                            .put("count", filesArray.length())
                            .put("files", filesArray)
                    }.getOrElse { retryErr ->
                        JSONObject()
                            .put("status", "error")
                            .put("query", cleanQuery)
                            .put("error", retryErr.localizedMessage ?: "Failed to search Google Drive after token refresh.")
                            .put("files", JSONArray())
                    }
                }
            }
            Log.e(TAG, "searchGoogleDrive failed for query='$cleanQuery'", e)
            JSONObject()
                .put("status", "error")
                .put("query", cleanQuery)
                .put("error", e.localizedMessage ?: "Failed to search Google Drive.")
                .put("files", JSONArray())
        }
    }

    private fun isUnauthorizedHttpException(e: Throwable): Boolean {
        if (e is com.google.api.client.http.HttpResponseException && e.statusCode == 401) return true
        val msg = e.message.orEmpty()
        return msg.contains("401") && msg.contains("Unauthorized", ignoreCase = true)
    }

    /**
     * Executes `read_google_doc` on [Dispatchers.IO] using the Google Docs API v1 (`documents().get(fileId)`)
     * with a fallback to Google Drive API v3 text export/download for non-Docs text files.
     */
    open suspend fun readGoogleDoc(
        fileId: String,
        context: Context? = null,
        maxChars: Int = MAX_WORKSPACE_READ_CHARS
    ): JSONObject = withContext(Dispatchers.IO) {
        val effectiveMaxChars = maxChars.coerceIn(1, MAX_WORKSPACE_READ_CHARS)
        val cleanFileId = fileId.trim()
        if (cleanFileId.isBlank()) {
            return@withContext JSONObject()
                .put("status", "error")
                .put("error", "fileId must not be empty.")
        }

        val token = runCatching { accessTokenProvider(context) }.getOrNull()
        if (token.isNullOrBlank()) {
            return@withContext JSONObject()
                .put("status", "unauthorized")
                .put("fileId", cleanFileId)
                .put(
                    "error",
                    "Google Docs read-only access is not yet authorized. Please sign in and grant Google Drive & Docs access in Settings or Cloud Vault."
                )
        }

        fun truncateStrictly(rawText: String): String {
            if (rawText.length <= effectiveMaxChars) return rawText
            val suffix = "\n...[truncated]"
            return if (effectiveMaxChars <= suffix.length) {
                rawText.take(effectiveMaxChars)
            } else {
                rawText.take(effectiveMaxChars - suffix.length) + suffix
            }
        }

        try {
            // 1. Attempt reading structured document via Google Docs API v1 first
            val docsService = createDocsService(token)
            val docResult = runCatching {
                docsService.documents().get(cleanFileId).execute()
            }.getOrNull()

            if (docResult != null) {
                val fullText = extractTextFromGoogleDoc(docResult)
                val truncatedText = truncateStrictly(fullText)
                return@withContext JSONObject()
                    .put("status", "ok")
                    .put("fileId", cleanFileId)
                    .put("title", docResult.title.orEmpty())
                    .put("mimeType", GOOGLE_DOC_MIME_TYPE)
                    .put("truncated", fullText.length > effectiveMaxChars)
                    .put("content", truncatedText)
            }

            // 2. Fallback: Use Google Drive API v3 metadata + export/download for plain text or other Drive files
            val driveService = createDriveService(token)
            val metadata = driveService.files().get(cleanFileId)
                .setFields("id, name, mimeType")
                .execute()
            val mimeType = metadata.mimeType.orEmpty()

            val outputStream = ByteArrayOutputStream()
            outputStream.use { out ->
                if (mimeType.startsWith("application/vnd.google-apps.")) {
                    driveService.files().export(cleanFileId, "text/plain")
                        .executeMediaAndDownloadTo(out)
                } else {
                    driveService.files().get(cleanFileId)
                        .executeMediaAndDownloadTo(out)
                }
            }
            val downloadedText = outputStream.toString(Charsets.UTF_8.name()).trim()
            val truncatedText = truncateStrictly(downloadedText)

            JSONObject()
                .put("status", "ok")
                .put("fileId", cleanFileId)
                .put("title", metadata.name.orEmpty())
                .put("mimeType", mimeType)
                .put("truncated", downloadedText.length > effectiveMaxChars)
                .put("content", truncatedText)
        } catch (e: Exception) {
            rethrowIfCancellation(e)
            Log.e(TAG, "readGoogleDoc failed for fileId='$cleanFileId'", e)
            JSONObject()
                .put("status", "error")
                .put("fileId", cleanFileId)
                .put("error", e.localizedMessage ?: "Failed to read Google Doc.")
        }
    }

    /**
     * Uploads or updates a workspace file in Google Drive v3 via multipart upload (`drive.file`).
     */
    open suspend fun uploadMultipartFileToDrive(
        fileName: String,
        mimeType: String,
        contentBytes: ByteArray,
        existingDriveFileId: String? = null,
        context: Context? = null
    ): JSONObject = withContext(Dispatchers.IO) {
        val token = runCatching {
            val existing = accessTokenProvider(context)
            if (!existing.isNullOrBlank()) existing
            else if (context != null) GoogleAuthManager.requestWorkspaceReadWriteAuthorization(context)?.accessToken
            else null
        }.getOrNull()

        if (token.isNullOrBlank()) {
            return@withContext JSONObject()
                .put("status", "unauthorized")
                .put("error", "Google Drive write authorization (`drive.file`) is not yet granted.")
        }

        try {
            val driveService = createDriveService(token)
            val metadata = DriveFile().apply {
                name = fileName.trim().ifBlank { "gemi_workspace_export.txt" }
                this.mimeType = mimeType.ifBlank { "text/plain" }
            }
            val mediaContent = ByteArrayContent(metadata.mimeType, contentBytes)
            val uploaded = if (!existingDriveFileId.isNullOrBlank()) {
                driveService.files().update(existingDriveFileId, metadata, mediaContent)
                    .setFields("id, name, mimeType, webViewLink, modifiedTime")
                    .execute()
            } else {
                driveService.files().create(metadata, mediaContent)
                    .setFields("id, name, mimeType, webViewLink, modifiedTime")
                    .execute()
            }
            JSONObject()
                .put("status", "ok")
                .put("driveFileId", uploaded.id.orEmpty())
                .put("name", uploaded.name.orEmpty())
                .put("webViewLink", uploaded.webViewLink.orEmpty())
        } catch (e: Exception) {
            rethrowIfCancellation(e)
            Log.e(TAG, "uploadMultipartFileToDrive failed for '$fileName'", e)
            JSONObject()
                .put("status", "error")
                .put("error", e.localizedMessage ?: "Google Drive multipart upload failed.")
        }
    }

    /**
     * Resolves an existing dedicated `Gemi` folder in the user's Google Drive or creates it cleanly
     * via Google Drive API v3 (`files().create`) so exported chats land in a dedicated folder.
     */
    open suspend fun ensureDedicatedGemiFolder(
        folderName: String = GEMI_DEDICATED_FOLDER_NAME,
        cachedFolderId: String? = null,
        context: Context? = null
    ): JSONObject = withContext(Dispatchers.IO) {
        val cleanFolderName = folderName.trim().ifBlank { GEMI_DEDICATED_FOLDER_NAME }
        val token = runCatching {
            val existing = accessTokenProvider(context)
            if (!existing.isNullOrBlank()) existing
            else if (context != null) {
                GoogleAuthManager.requestDriveFileAuthorization(context)?.accessToken
                    ?: GoogleAuthManager.requestWorkspaceReadWriteAuthorization(context)?.accessToken
            } else {
                null
            }
        }.getOrNull()

        if (token.isNullOrBlank()) {
            return@withContext JSONObject()
                .put("status", "unauthorized")
                .put("error", "Google Drive authorization (`drive.file`) is required to access your Gemi folder.")
        }

        suspend fun resolveOrCreateWithToken(activeToken: String): JSONObject {
            val driveService = createDriveService(activeToken)
            val cleanCachedId = cachedFolderId?.trim()?.takeIf { it.isNotBlank() }
            if (cleanCachedId != null) {
                val verified = runCatching {
                    driveService.files().get(cleanCachedId)
                        .setFields("id, name, mimeType, trashed")
                        .execute()
                }.getOrNull()
                if (verified != null && verified.trashed != true &&
                    verified.mimeType == GOOGLE_DRIVE_FOLDER_MIME_TYPE
                ) {
                    return JSONObject()
                        .put("status", "ok")
                        .put("folderId", verified.id.orEmpty())
                        .put("folderName", verified.name ?: cleanFolderName)
                        .put("createdNew", false)
                }
            }

            val escapedName = cleanFolderName.replace("\\", "\\\\").replace("'", "\\'")
            val query = "mimeType = '$GOOGLE_DRIVE_FOLDER_MIME_TYPE' and name = '$escapedName' and trashed = false"
            val existingList = runCatching {
                driveService.files().list()
                    .setQ(query)
                    .setPageSize(5)
                    .setFields("files(id, name)")
                    .setOrderBy("modifiedTime desc")
                    .execute()
            }.getOrNull()

            val existingFolder = existingList?.files?.firstOrNull { !it.id.isNullOrBlank() }
            if (existingFolder != null) {
                return JSONObject()
                    .put("status", "ok")
                    .put("folderId", existingFolder.id.orEmpty())
                    .put("folderName", existingFolder.name ?: cleanFolderName)
                    .put("createdNew", false)
            }

            val folderMetadata = DriveFile().apply {
                name = cleanFolderName
                mimeType = GOOGLE_DRIVE_FOLDER_MIME_TYPE
                description = "Dedicated backup folder for Gemi Nexus chat & document exports."
            }
            val created = driveService.files().create(folderMetadata)
                .setFields("id, name, webViewLink")
                .execute()

            return JSONObject()
                .put("status", "ok")
                .put("folderId", created.id.orEmpty())
                .put("folderName", created.name ?: cleanFolderName)
                .put("webViewLink", created.webViewLink.orEmpty())
                .put("createdNew", true)
        }

        try {
            resolveOrCreateWithToken(token)
        } catch (e: Exception) {
            rethrowIfCancellation(e)
            if (context != null && isUnauthorizedHttpException(e)) {
                val refreshed = runCatching { GoogleAuthManager.refreshWorkspaceAccessTokenSilently(context) }.getOrNull()
                if (!refreshed.isNullOrBlank()) {
                    return@withContext runCatching {
                        resolveOrCreateWithToken(refreshed)
                    }.getOrElse { retryErr ->
                        JSONObject()
                            .put("status", "error")
                            .put("error", retryErr.localizedMessage ?: "Failed to resolve Gemi Drive folder after token refresh.")
                    }
                }
            }
            Log.e(TAG, "ensureDedicatedGemiFolder failed", e)
            JSONObject()
                .put("status", "error")
                .put("error", e.localizedMessage ?: "Failed to prepare Gemi Google Drive folder.")
        }
    }

    /**
     * Automatically uploads an exported PDF or plain text file directly into the dedicated
     * `Gemi` Google Drive folder via Google Drive API v3 (`files().create` with `parents`).
     */
    open suspend fun uploadChatExportToGemiFolder(
        fileName: String,
        mimeType: String,
        contentBytes: ByteArray,
        folderName: String = GEMI_DEDICATED_FOLDER_NAME,
        cachedFolderId: String? = null,
        description: String? = null,
        context: Context? = null
    ): JSONObject = withContext(Dispatchers.IO) {
        val folderResult = ensureDedicatedGemiFolder(
            folderName = folderName,
            cachedFolderId = cachedFolderId,
            context = context
        )
        val folderStatus = folderResult.optString("status")
        if (folderStatus != "ok") {
            return@withContext folderResult
        }
        val folderId = folderResult.optString("folderId").trim()
        val resolvedFolderName = folderResult.optString("folderName", GEMI_DEDICATED_FOLDER_NAME)
        if (folderId.isBlank()) {
            return@withContext JSONObject()
                .put("status", "error")
                .put("error", "Unable to obtain target Gemi folder ID in Google Drive.")
        }

        val token = runCatching { accessTokenProvider(context) }.getOrNull()
        if (token.isNullOrBlank()) {
            return@withContext JSONObject()
                .put("status", "unauthorized")
                .put("error", "Google Drive authorization (`drive.file`) is not yet granted.")
        }

        suspend fun uploadWithToken(activeToken: String): JSONObject {
            val driveService = createDriveService(activeToken)
            val resolvedMime = mimeType.trim().ifBlank { "application/octet-stream" }
            val metadata = DriveFile().apply {
                name = fileName.trim().ifBlank { "gemi_chat_export.pdf" }
                this.mimeType = resolvedMime
                parents = listOf(folderId)
                if (!description.isNullOrBlank()) {
                    this.description = description.take(500)
                }
            }
            val mediaContent = ByteArrayContent(resolvedMime, contentBytes)
            val uploaded = driveService.files().create(metadata, mediaContent)
                .setFields("id, name, mimeType, parents, webViewLink, modifiedTime")
                .execute()

            return JSONObject()
                .put("status", "ok")
                .put("driveFileId", uploaded.id.orEmpty())
                .put("name", uploaded.name ?: fileName)
                .put("folderId", folderId)
                .put("folderName", resolvedFolderName)
                .put("webViewLink", uploaded.webViewLink.orEmpty())
        }

        try {
            uploadWithToken(token)
        } catch (e: Exception) {
            rethrowIfCancellation(e)
            if (context != null && isUnauthorizedHttpException(e)) {
                val refreshed = runCatching { GoogleAuthManager.refreshWorkspaceAccessTokenSilently(context) }.getOrNull()
                if (!refreshed.isNullOrBlank()) {
                    return@withContext runCatching {
                        uploadWithToken(refreshed)
                    }.getOrElse { retryErr ->
                        JSONObject()
                            .put("status", "error")
                            .put("error", retryErr.localizedMessage ?: "Drive auto-upload failed after token refresh.")
                    }
                }
            }
            Log.e(TAG, "uploadChatExportToGemiFolder failed for '$fileName'", e)
            JSONObject()
                .put("status", "error")
                .put("error", e.localizedMessage ?: "Google Drive auto-upload failed.")
        }
    }

    /**
     * Streams a local Studio media chunk or rendered video directly from disk to Google Drive v3
     * using [FileContent] (preventing heap OOM on large MP4 chunks) and binds `parents` to
     * [boundDriveFolderId] when provided.
     */
    open suspend fun uploadStudioFileStreamToDrive(
        localFile: File,
        fileName: String = localFile.name,
        mimeType: String,
        boundDriveFolderId: String? = null,
        existingDriveFileId: String? = null,
        context: Context? = null
    ): JSONObject = withContext(Dispatchers.IO) {
        if (!localFile.exists() || !localFile.isFile) {
            return@withContext JSONObject()
                .put("status", "error")
                .put("error", "Local Studio file does not exist: ${localFile.absolutePath}")
        }

        val token = runCatching {
            val existing = accessTokenProvider(context)
            if (!existing.isNullOrBlank()) existing
            else if (context != null) GoogleAuthManager.requestWorkspaceReadWriteAuthorization(context)?.accessToken
            else null
        }.getOrNull()

        if (token.isNullOrBlank()) {
            return@withContext JSONObject()
                .put("status", "unauthorized")
                .put("error", "Google Drive write authorization (`drive.file`) is not yet granted.")
        }

        try {
            val driveService = createDriveService(token)
            val resolvedMimeType = mimeType.trim().ifBlank { "video/mp4" }
            val cleanFolderId = boundDriveFolderId?.trim()?.takeIf { it.isNotBlank() }
            val metadata = DriveFile().apply {
                name = fileName.trim().ifBlank { localFile.name.ifBlank { "studio_asset.mp4" } }
                this.mimeType = resolvedMimeType
                if (cleanFolderId != null && existingDriveFileId.isNullOrBlank()) {
                    parents = listOf(cleanFolderId)
                }
            }
            val mediaContent = FileContent(resolvedMimeType, localFile)
            val uploaded = if (!existingDriveFileId.isNullOrBlank()) {
                driveService.files().update(existingDriveFileId, metadata, mediaContent)
                    .setFields("id, name, mimeType, parents, webViewLink, modifiedTime")
                    .execute()
            } else {
                driveService.files().create(metadata, mediaContent)
                    .setFields("id, name, mimeType, parents, webViewLink, modifiedTime")
                    .execute()
            }
            JSONObject()
                .put("status", "ok")
                .put("driveFileId", uploaded.id.orEmpty())
                .put("name", uploaded.name.orEmpty())
                .put("boundDriveFolderId", cleanFolderId.orEmpty())
                .put("webViewLink", uploaded.webViewLink.orEmpty())
        } catch (e: Exception) {
            rethrowIfCancellation(e)
            Log.e(TAG, "uploadStudioFileStreamToDrive failed for '${localFile.name}'", e)
            JSONObject()
                .put("status", "error")
                .put("error", e.localizedMessage ?: "Google Drive streaming upload failed.")
        }
    }

    /**
     * Creates or updates a Google Doc via Google Docs API v1 AST (`documents.create` + `batchUpdate`).
     */
    open suspend fun exportMarkdownToGoogleDocAst(
        title: String,
        markdownContent: String,
        existingDocId: String? = null,
        context: Context? = null
    ): JSONObject = withContext(Dispatchers.IO) {
        val token = runCatching {
            val existing = accessTokenProvider(context)
            if (!existing.isNullOrBlank()) existing
            else if (context != null) GoogleAuthManager.requestWorkspaceReadWriteAuthorization(context)?.accessToken
            else null
        }.getOrNull()

        if (token.isNullOrBlank()) {
            return@withContext JSONObject()
                .put("status", "unauthorized")
                .put("error", "Google Docs write authorization (`documents`) is not yet granted.")
        }

        try {
            val docsService = createDocsService(token)
            val docId = if (!existingDocId.isNullOrBlank()) {
                existingDocId
            } else {
                val created = docsService.documents()
                    .create(Document().setTitle(title.trim().ifBlank { "Gemi Workspace Document" }))
                    .execute()
                created.documentId
            }

            val cleanBody = buildString {
                for (rawLine in markdownContent.replace("\r\n", "\n").split('\n')) {
                    val stripped = rawLine.replace(Regex("^#{1,3}\\s+"), "")
                    append(stripped).append('\n')
                }
            }
            if (cleanBody.isNotBlank()) {
                val requests = mutableListOf<Request>()
                requests.add(
                    Request().setInsertText(
                        InsertTextRequest()
                            .setLocation(Location().setIndex(1))
                            .setText(cleanBody)
                    )
                )
                var cursor = 1
                for (rawLine in markdownContent.replace("\r\n", "\n").split('\n')) {
                    val hMatch = Regex("^(#{1,3})\\s+(.*)$").find(rawLine)
                    val strippedLen = (hMatch?.groupValues?.get(2) ?: rawLine).length + 1
                    if (hMatch != null && strippedLen > 1) {
                        val namedStyle = "HEADING_${hMatch.groupValues[1].length}"
                        requests.add(
                            Request().setUpdateParagraphStyle(
                                UpdateParagraphStyleRequest()
                                    .setRange(Range().setStartIndex(cursor).setEndIndex(cursor + strippedLen))
                                    .setParagraphStyle(ParagraphStyle().setNamedStyleType(namedStyle))
                                    .setFields("namedStyleType")
                            )
                        )
                    }
                    cursor += strippedLen
                }
                docsService.documents()
                    .batchUpdate(docId, BatchUpdateDocumentRequest().setRequests(requests))
                    .execute()
            }

            JSONObject()
                .put("status", "ok")
                .put("googleDocId", docId)
                .put("title", title)
                .put("bytesSynced", cleanBody.toByteArray(StandardCharsets.UTF_8).size)
        } catch (e: Exception) {
            rethrowIfCancellation(e)
            Log.e(TAG, "exportMarkdownToGoogleDocAst failed for '$title'", e)
            JSONObject()
                .put("status", "error")
                .put("error", e.localizedMessage ?: "Google Docs AST export failed.")
        }
    }
}
