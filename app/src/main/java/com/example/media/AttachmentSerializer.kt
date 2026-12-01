package com.example.media

import android.content.ContentResolver
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.provider.OpenableColumns
import android.util.Base64
import android.util.Log
import com.example.util.rethrowIfCancellation
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.BufferedReader
import java.io.ByteArrayOutputStream
import java.io.InputStreamReader
import java.util.Locale

sealed class AttachmentSerializationResult {
    data class PdfInline(val dataBytes: ByteArray, val mimeType: String, val fileName: String) : AttachmentSerializationResult()
    data class ImageInline(val dataBytes: ByteArray, val mimeType: String, val fileName: String) : AttachmentSerializationResult()
    data class Utf8TextPart(val formattedText: String, val mimeType: String, val fileName: String) : AttachmentSerializationResult()
    data class UnsupportedBinary(val fileName: String, val mimeType: String, val reason: String) : AttachmentSerializationResult()
    data class Error(val message: String) : AttachmentSerializationResult()
}

object AttachmentSerializer {
    private const val TAG = "Attachment-Trace"
    private const val MAX_IMAGE_DIMENSION = 2048
    private const val MAX_TEXT_CHARS = 30000

    fun resolveFileName(context: Context, uri: Uri): String {
        var name = "attachment"
        try {
            val cursor = context.contentResolver.query(uri, null, null, null, null)
            cursor?.use {
                if (it.moveToFirst()) {
                    val nameIndex = it.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    if (nameIndex != -1) {
                        val resolved = it.getString(nameIndex)
                        if (!resolved.isNullOrBlank()) {
                            name = resolved
                        }
                    }
                }
            }
        } catch (e: Exception) {
            Log.w(TAG, "Failed to resolve file name from cursor: ${e.message}")
        }
        if (name == "attachment") {
            val lastSegment = uri.lastPathSegment
            if (!lastSegment.isNullOrBlank()) {
                name = lastSegment.substringAfterLast('/')
            }
        }
        return name
    }

    fun resolveMimeType(context: Context, uri: Uri): String {
        val resolver = context.contentResolver
        var mime = resolver.getType(uri)
        val fileName = resolveFileName(context, uri).lowercase(Locale.US)

        if (mime.isNullOrBlank() || mime == "application/octet-stream") {
            mime = when {
                fileName.endsWith(".pdf") -> "application/pdf"
                fileName.endsWith(".png") -> "image/png"
                fileName.endsWith(".jpg") || fileName.endsWith(".jpeg") -> "image/jpeg"
                fileName.endsWith(".webp") -> "image/webp"
                fileName.endsWith(".gif") -> "image/gif"
                fileName.endsWith(".heic") -> "image/heic"
                fileName.endsWith(".md") || fileName.endsWith(".markdown") -> "text/markdown"
                fileName.endsWith(".kt") || fileName.endsWith(".kts") -> "text/x-kotlin"
                fileName.endsWith(".java") -> "text/x-java"
                fileName.endsWith(".py") -> "text/x-python"
                fileName.endsWith(".js") || fileName.endsWith(".ts") ||
                fileName.endsWith(".jsx") || fileName.endsWith(".tsx") -> "text/javascript"
                fileName.endsWith(".html") || fileName.endsWith(".htm") -> "text/html"
                fileName.endsWith(".css") -> "text/css"
                fileName.endsWith(".json") -> "application/json"
                fileName.endsWith(".xml") -> "application/xml"
                fileName.endsWith(".yaml") || fileName.endsWith(".yml") -> "text/yaml"
                fileName.endsWith(".toml") || fileName.endsWith(".ini") ||
                fileName.endsWith(".cfg") || fileName.endsWith(".conf") ||
                fileName.endsWith(".properties") || fileName.endsWith(".sql") ||
                fileName.endsWith(".c") || fileName.endsWith(".cpp") ||
                fileName.endsWith(".h") || fileName.endsWith(".hpp") ||
                fileName.endsWith(".rs") || fileName.endsWith(".go") ||
                fileName.endsWith(".swift") || fileName.endsWith(".rb") ||
                fileName.endsWith(".php") || fileName.endsWith(".bat") ||
                fileName.endsWith(".ps1") || fileName.endsWith(".gradle") -> "text/plain"
                fileName.endsWith(".sh") -> "application/x-sh"
                fileName.endsWith(".csv") -> "text/csv"
                fileName.endsWith(".tsv") -> "text/tab-separated-values"
                fileName.endsWith(".doc") -> "application/msword"
                fileName.endsWith(".docx") -> "application/vnd.openxmlformats-officedocument.wordprocessingml.document"
                fileName.endsWith(".rtf") -> "application/rtf"
                fileName.endsWith(".log") || fileName.endsWith(".txt") -> "text/plain"
                DocumentTextExtractor.isExplicitlyUnsupportedBinary(fileName, null) -> "application/x-unsupported-binary"
                else -> "text/plain"
            }
        } else {
            // Check extension overrides for octet-stream / generic types
            if (fileName.endsWith(".md") || fileName.endsWith(".markdown")) mime = "text/markdown"
            else if (fileName.endsWith(".kt") || fileName.endsWith(".kts")) mime = "text/x-kotlin"
            else if (fileName.endsWith(".py")) mime = "text/x-python"
            else if (fileName.endsWith(".json")) mime = "application/json"
            else if (fileName.endsWith(".js") || fileName.endsWith(".ts") ||
                fileName.endsWith(".jsx") || fileName.endsWith(".tsx")
            ) mime = "text/javascript"
            else if (fileName.endsWith(".html") || fileName.endsWith(".htm")) mime = "text/html"
            else if (fileName.endsWith(".css")) mime = "text/css"
            else if (fileName.endsWith(".csv")) mime = "text/csv"
            else if (fileName.endsWith(".tsv")) mime = "text/tab-separated-values"
            else if (fileName.endsWith(".docx")) mime = "application/vnd.openxmlformats-officedocument.wordprocessingml.document"
            else if (fileName.endsWith(".doc")) mime = "application/msword"
            else if (fileName.endsWith(".rtf")) mime = "application/rtf"
        }

        Log.d(TAG, "Resolved MIME type for URI $uri ($fileName): $mime")
        return mime
    }

    suspend fun serializeAttachment(context: Context, uri: Uri): AttachmentSerializationResult = withContext(Dispatchers.IO) {
        try {
            val meta = MediaAttachmentManager.queryDisplayNameAndSize(context, uri)
            val fileName = meta.displayName
            val mimeType = resolveMimeType(context, uri).lowercase(Locale.US)
            val isMedia = mimeType.startsWith("image/") || mimeType.startsWith("video/") || mimeType.startsWith("audio/")

            Log.d(TAG, "Serializing attachment: $fileName, MIME: $mimeType, URI: $uri")

            when (val earlyCheck = DocumentTextExtractor.validateMetadataEarly(
                fileName = fileName,
                mimeType = mimeType,
                reportedSizeBytes = meta.reportedSizeBytes,
                isMediaOrAudio = isMedia
            )) {
                is DocumentValidationResult.Rejected -> {
                    Log.w(TAG, "Early validation rejected attachment $fileName: ${earlyCheck.reason}")
                    return@withContext if (earlyCheck.isUnsupportedType) {
                        AttachmentSerializationResult.UnsupportedBinary(
                            fileName = fileName,
                            mimeType = mimeType,
                            reason = earlyCheck.reason
                        )
                    } else {
                        AttachmentSerializationResult.Error(earlyCheck.reason)
                    }
                }
                DocumentValidationResult.Valid -> Unit
            }

            when {
                mimeType == "application/pdf" -> {
                    val copyRes = kotlinx.coroutines.withTimeoutOrNull(DocumentTextExtractor.STREAM_COPY_TIMEOUT_MS) {
                        MediaAttachmentManager.copyUriToPrivateCacheBounded(
                            context = context,
                            uri = uri,
                            originalFileName = fileName,
                            maxBytes = DocumentTextExtractor.MAX_PDF_DOCUMENT_BYTES
                        )
                    } ?: return@withContext AttachmentSerializationResult.Error("Timed out reading PDF ($fileName).")
                    val cachedUri = when (copyRes) {
                        is CachedCopyResult.Success -> copyRes.uri
                        is CachedCopyResult.TooLarge -> return@withContext AttachmentSerializationResult.Error("PDF ($fileName) exceeds 20 MB limit.")
                        is CachedCopyResult.Error -> return@withContext AttachmentSerializationResult.Error(copyRes.message)
                    }
                    val bytes = context.contentResolver.openInputStream(cachedUri)?.use { it.readBytes() }
                        ?: throw IllegalStateException("Unable to read PDF input stream")
                    Log.d(TAG, "Serialized PDF_INLINE: ${bytes.size} bytes")
                    AttachmentSerializationResult.PdfInline(bytes, "application/pdf", fileName)
                }
                mimeType.startsWith("image/") -> {
                    val inputStream = context.contentResolver.openInputStream(uri)
                        ?: throw IllegalStateException("Unable to read image input stream")
                    val originalBitmap = BitmapFactory.decodeStream(inputStream)
                        ?: throw IllegalStateException("Failed to decode bitmap from stream")

                    val scaledBitmap = downscaleBitmapIfNeeded(originalBitmap, MAX_IMAGE_DIMENSION)
                    val outputStream = ByteArrayOutputStream()
                    val targetFormat = if (mimeType.contains("png")) Bitmap.CompressFormat.PNG else Bitmap.CompressFormat.JPEG
                    val compressQuality = if (targetFormat == Bitmap.CompressFormat.PNG) 100 else 88
                    scaledBitmap.compress(targetFormat, compressQuality, outputStream)
                    val compressedBytes = outputStream.toByteArray()

                    if (scaledBitmap != originalBitmap) {
                        scaledBitmap.recycle()
                    }
                    originalBitmap.recycle()

                    val normalizedMime = if (targetFormat == Bitmap.CompressFormat.PNG) "image/png" else "image/jpeg"
                    Log.d(TAG, "Serialized IMAGE_INLINE: ${compressedBytes.size} bytes, MIME: $normalizedMime")
                    AttachmentSerializationResult.ImageInline(compressedBytes, normalizedMime, fileName)
                }
                else -> {
                    val copyRes = kotlinx.coroutines.withTimeoutOrNull(DocumentTextExtractor.STREAM_COPY_TIMEOUT_MS) {
                        MediaAttachmentManager.copyUriToPrivateCacheBounded(
                            context = context,
                            uri = uri,
                            originalFileName = fileName,
                            maxBytes = DocumentTextExtractor.MAX_NON_PDF_DOCUMENT_BYTES
                        )
                    } ?: return@withContext AttachmentSerializationResult.Error("Timed out reading document ($fileName).")

                    val (cachedUri, headerBytes) = when (copyRes) {
                        is CachedCopyResult.Success -> copyRes.uri to copyRes.headerBytes
                        is CachedCopyResult.TooLarge -> return@withContext AttachmentSerializationResult.Error(
                            "Document ($fileName) exceeds the 12 MB non-PDF limit."
                        )
                        is CachedCopyResult.Error -> return@withContext AttachmentSerializationResult.Error(copyRes.message)
                    }

                    when (val headerCheck = DocumentTextExtractor.validateHeaderBytes(
                        headerBytes = headerBytes,
                        fileName = fileName,
                        mimeType = mimeType,
                        isMediaOrAudio = false
                    )) {
                        is DocumentValidationResult.Rejected -> {
                            return@withContext if (headerCheck.isUnsupportedType) {
                                AttachmentSerializationResult.UnsupportedBinary(
                                    fileName = fileName,
                                    mimeType = mimeType,
                                    reason = headerCheck.reason
                                )
                            } else {
                                AttachmentSerializationResult.Error(headerCheck.reason)
                            }
                        }
                        DocumentValidationResult.Valid -> Unit
                    }

                    val rawBytes = context.contentResolver.openInputStream(cachedUri)?.use { it.readBytes() }
                        ?: throw IllegalStateException("Unable to read document input stream")
                    val extracted = DocumentTextExtractor.extractReadableText(
                        bytes = rawBytes,
                        fileName = fileName,
                        mimeType = mimeType,
                        maxChars = MAX_TEXT_CHARS + 1
                    )
                    if (extracted.isBlank()) {
                        return@withContext AttachmentSerializationResult.Error(
                            "Could not extract readable text from $fileName."
                        )
                    }
                    val boundedText = if (extracted.length > MAX_TEXT_CHARS) {
                        extracted.take(MAX_TEXT_CHARS) + "\n\n[TRUNCATED: Exceeded maximum 30,000 character limit for inline text attachments]"
                    } else {
                        extracted
                    }
                    val formattedPart = "--- Attached File: $fileName ($mimeType) ---\n$boundedText"
                    Log.d(TAG, "Serialized UTF8_TEXT_PART: ${boundedText.length} chars")
                    AttachmentSerializationResult.Utf8TextPart(formattedPart, mimeType, fileName)
                }
            }
        } catch (e: Exception) {
            rethrowIfCancellation(e)
            Log.e(TAG, "Error serializing attachment: ${e.message}", e)
            AttachmentSerializationResult.Error(e.message ?: "Unknown attachment serialization error")
        }
    }

    private fun downscaleBitmapIfNeeded(bitmap: Bitmap, maxDimension: Int): Bitmap {
        val width = bitmap.width
        val height = bitmap.height
        if (width <= maxDimension && height <= maxDimension) {
            return bitmap
        }
        val ratio = width.toFloat() / height.toFloat()
        val newWidth: Int
        val newHeight: Int
        if (width > height) {
            newWidth = maxDimension
            newHeight = (maxDimension / ratio).toInt()
        } else {
            newHeight = maxDimension
            newWidth = (maxDimension * ratio).toInt()
        }
        Log.d(TAG, "Downscaling image from ${width}x${height} to ${newWidth}x${newHeight}")
        return Bitmap.createScaledBitmap(bitmap, newWidth, newHeight, true)
    }
}
