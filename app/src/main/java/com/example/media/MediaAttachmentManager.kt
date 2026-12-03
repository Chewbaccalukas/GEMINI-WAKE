package com.example.media

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.media.MediaMetadataRetriever
import android.media.ExifInterface
import android.net.Uri
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.io.InputStream
import java.util.UUID
import kotlin.math.max

sealed class CachedCopyResult {
    data class Success(val uri: Uri, val byteCount: Long, val headerBytes: ByteArray) : CachedCopyResult()
    data class TooLarge(val limitBytes: Long) : CachedCopyResult()
    data class Error(val message: String) : CachedCopyResult()
}

data class UriMetadataInfo(
    val displayName: String,
    val reportedSizeBytes: Long?
)

/**
 * Manages compression, caching, and downscaling of media attachments for Gemini vision/multimodal chat.
 * Optimized for high-resolution cameras such as the Samsung Galaxy Note 20 5G (up to 64MP/8K).
 */
object MediaAttachmentManager {

    private const val MAX_DIMENSION = 1536
    private const val JPEG_QUALITY = 85
    private const val UPLOAD_CACHE_SUBDIR = "vision_uploads"
    const val OFFLINE_ATTACHMENTS_SUBDIR = "offline_attachments"

    fun getOfflineAttachmentsDir(context: Context): File {
        return File(context.filesDir, OFFLINE_ATTACHMENTS_SUBDIR).apply {
            if (!exists()) mkdirs()
        }
    }

    fun queryDisplayNameAndSize(context: Context, uri: Uri): UriMetadataInfo {
        var name = ""
        var size: Long? = null
        runCatching {
            context.contentResolver.query(uri, null, null, null, null)?.use { cursor ->
                if (cursor.moveToFirst()) {
                    val nameIdx = cursor.getColumnIndex(android.provider.OpenableColumns.DISPLAY_NAME)
                    if (nameIdx != -1) {
                        val candidate = cursor.getString(nameIdx)
                        if (!candidate.isNullOrBlank()) name = candidate
                    }
                    val sizeIdx = cursor.getColumnIndex(android.provider.OpenableColumns.SIZE)
                    if (sizeIdx != -1 && !cursor.isNull(sizeIdx)) {
                        val s = cursor.getLong(sizeIdx)
                        if (s >= 0L) size = s
                    }
                }
            }
        }
        if (name.isBlank()) {
            val lastSeg = uri.lastPathSegment?.substringAfterLast('/')?.trim().orEmpty()
            name = if (lastSeg.contains('.')) lastSeg else "attachment"
        }
        return UriMetadataInfo(displayName = name, reportedSizeBytes = size)
    }

    fun copyUriToPrivateCache(context: Context, uri: Uri, originalFileName: String): Uri? {
        return try {
            val attachmentsDir = getOfflineAttachmentsDir(context)
            val sanitizedName = originalFileName.replace(Regex("[^A-Za-z0-9._-]"), "_")
            val destFile = File(attachmentsDir, "${UUID.randomUUID()}_$sanitizedName")
            openInputStreamWithFileFallback(context, uri)?.use { input ->
                FileOutputStream(destFile).use { output ->
                    input.copyTo(output)
                }
            } ?: return null
            Uri.fromFile(destFile)
        } catch (e: Exception) {
            android.util.Log.e("ChatAttachment", "Failed to copy URI to offline_attachments", e)
            null
        }
    }

    fun copyUriToOfflineAttachmentsBounded(
        context: Context,
        uri: Uri,
        originalFileName: String,
        maxBytes: Long
    ): CachedCopyResult {
        return copyUriToPrivateCacheBounded(
            context = context,
            uri = uri,
            originalFileName = originalFileName,
            maxBytes = maxBytes
        )
    }

    fun copyUriToPrivateCacheBounded(
        context: Context,
        uri: Uri,
        originalFileName: String,
        maxBytes: Long
    ): CachedCopyResult {
        val attachmentsDir = getOfflineAttachmentsDir(context)
        val sanitizedName = originalFileName.replace(Regex("[^A-Za-z0-9._-]"), "_")
        val destFile = File(attachmentsDir, "${UUID.randomUUID()}_$sanitizedName")
        return try {
            val input = openInputStreamWithFileFallback(context, uri)
                ?: return CachedCopyResult.Error("Unable to open selected file stream.")
            var totalBytes = 0L
            val headerStream = java.io.ByteArrayOutputStream(64)
            input.use { inStream ->
                FileOutputStream(destFile).use { outStream ->
                    val buffer = ByteArray(16 * 1024)
                    while (true) {
                        val read = inStream.read(buffer)
                        if (read <= 0) break
                        totalBytes += read
                        if (totalBytes > maxBytes) {
                            runCatching { outStream.close() }
                            runCatching { destFile.delete() }
                            return CachedCopyResult.TooLarge(maxBytes)
                        }
                        if (headerStream.size() < 64) {
                            val headerCapture = minOf(read, 64 - headerStream.size())
                            headerStream.write(buffer, 0, headerCapture)
                        }
                        outStream.write(buffer, 0, read)
                    }
                    outStream.flush()
                }
            }
            CachedCopyResult.Success(
                uri = Uri.fromFile(destFile),
                byteCount = totalBytes,
                headerBytes = headerStream.toByteArray()
            )
        } catch (e: Exception) {
            runCatching { destFile.delete() }
            android.util.Log.e("ChatAttachment", "Bounded copy failed for $originalFileName", e)
            CachedCopyResult.Error(e.localizedMessage ?: "Failed to read file stream.")
        }
    }

    fun copyClipboardImageToOfflineAttachments(
        context: Context,
        uri: Uri,
        mimeTypeHint: String? = null,
        maxBytes: Long = 24L * 1024L * 1024L
    ): CachedCopyResult {
        val resolvedMime = runCatching { context.contentResolver.getType(uri) }
            .getOrNull()
            ?.takeIf { it.startsWith("image/", ignoreCase = true) }
            ?: mimeTypeHint?.takeIf { it.startsWith("image/", ignoreCase = true) }
            ?: "image/png"
        val ext = when (resolvedMime.substringBefore(';').trim().lowercase()) {
            "image/jpeg", "image/jpg" -> "jpg"
            "image/webp" -> "webp"
            "image/gif" -> "gif"
            "image/heic" -> "heic"
            "image/heif" -> "heif"
            else -> "png"
        }
        val fileName = "clipboard_${System.currentTimeMillis()}.$ext"
        return copyUriToPrivateCacheBounded(
            context = context,
            uri = uri,
            originalFileName = fileName,
            maxBytes = maxBytes
        )
    }

    private fun openInputStreamWithFileFallback(context: Context, uri: Uri): InputStream? {
        runCatching { context.contentResolver.openInputStream(uri) }
            .getOrNull()
            ?.let { return it }
        if (uri.scheme.equals("file", ignoreCase = true)) {
            val path = uri.path
            if (!path.isNullOrBlank()) {
                val file = File(path)
                if (file.exists() && file.canRead()) {
                    return file.inputStream()
                }
            }
        }
        return null
    }

    /**
     * Downscales the picked image from [uri] to a maximum dimension of 2048px, preserving aspect ratio,
     * corrects EXIF rotation, and compresses it as an 85% JPEG into `cacheDir/vision_uploads`.
     *
     * Runs strictly on [Dispatchers.IO].
     */
    suspend fun compressAndCacheImage(context: Context, uri: Uri): Uri = withContext(Dispatchers.IO) {
        val targetDir = File(context.cacheDir, UPLOAD_CACHE_SUBDIR).apply {
            if (!exists()) mkdirs()
        }
        val outputFile = File(targetDir, "img_${System.currentTimeMillis()}_${UUID.randomUUID().toString().take(6)}.jpg")

        val isHeic = isHeicUri(context, uri)

        // 1. If HEIC format is detected, decode via ImageDecoder (API 28+) or fallback to ensure 100% normalized JPEG output
        if (isHeic && android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.P) {
            val decodedHeicBitmap = decodeHeicWithImageDecoder(context, uri)
            if (decodedHeicBitmap != null) {
                val normalizedBitmap = downscaleAndRotateBitmap(context, uri, decodedHeicBitmap)
                FileOutputStream(outputFile).use { fos ->
                    normalizedBitmap.compress(Bitmap.CompressFormat.JPEG, JPEG_QUALITY, fos)
                    fos.flush()
                }
                if (normalizedBitmap != decodedHeicBitmap) {
                    decodedHeicBitmap.recycle()
                }
                normalizedBitmap.recycle()
                return@withContext Uri.fromFile(outputFile)
            }
        }

        // Standard decode path with bounds checking to prevent OutOfMemoryError on 64MP Note 20 camera captures
        val boundsOptions = BitmapFactory.Options().apply {
            inJustDecodeBounds = true
        }
        openInputStreamSafely(context, uri)?.use { stream ->
            BitmapFactory.decodeStream(stream, null, boundsOptions)
        }

        val origWidth = boundsOptions.outWidth
        val origHeight = boundsOptions.outHeight

        if (origWidth <= 0 || origHeight <= 0) {
            // Fallback: Copy directly if decoding bounds failed
            val copiedBytes = try {
                openInputStreamSafely(context, uri)?.use { input ->
                    FileOutputStream(outputFile).use { output ->
                        input.copyTo(output)
                    }
                } ?: 0L
            } catch (t: Throwable) {
                runCatching { outputFile.delete() }
                throw t
            }
            if (copiedBytes <= 0L || !outputFile.exists() || outputFile.length() <= 0L) {
                runCatching { outputFile.delete() }
                throw IllegalStateException("Failed to open or copy fallback image stream for uri: $uri")
            }
            return@withContext Uri.fromFile(outputFile)
        }

        // 2. Compute inSampleSize for fast memory-safe sub-sampling
        var inSampleSize = 1
        val maxOriginalDimension = max(origWidth, origHeight)
        while ((maxOriginalDimension / (inSampleSize * 2)) >= MAX_DIMENSION) {
            inSampleSize *= 2
        }

        val decodeOptions = BitmapFactory.Options().apply {
            this.inSampleSize = inSampleSize
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }

        val sampledBitmap = openInputStreamSafely(context, uri)?.use { stream ->
            BitmapFactory.decodeStream(stream, null, decodeOptions)
        } ?: throw IllegalStateException("Failed to decode image from uri: $uri")

        // 3. Inspect EXIF orientation
        val rotationDegrees = getExifRotation(context, uri)

        // 4. Scale down precisely to MAX_DIMENSION (1536px) max dimension if still larger
        val curWidth = sampledBitmap.width
        val curHeight = sampledBitmap.height
        val maxSampledDimension = max(curWidth, curHeight)

        val scale = if (maxSampledDimension > MAX_DIMENSION) {
            MAX_DIMENSION.toFloat() / maxSampledDimension.toFloat()
        } else {
            1.0f
        }

        val matrix = Matrix().apply {
            if (scale != 1.0f) {
                postScale(scale, scale)
            }
            if (rotationDegrees != 0f) {
                postRotate(rotationDegrees)
            }
        }

        val finalBitmap = if (scale != 1.0f || rotationDegrees != 0f) {
            val transformed = Bitmap.createBitmap(
                sampledBitmap, 0, 0, curWidth, curHeight, matrix, true
            )
            if (transformed != sampledBitmap) {
                sampledBitmap.recycle()
            }
            transformed
        } else {
            sampledBitmap
        }

        // 5. Compress and save 85% JPEG
        FileOutputStream(outputFile).use { fos ->
            finalBitmap.compress(Bitmap.CompressFormat.JPEG, JPEG_QUALITY, fos)
            fos.flush()
        }
        finalBitmap.recycle()

        Uri.fromFile(outputFile)
    }

    /**
     * Extracts a frame thumbnail from a video URI for carousel preview on Note 20 5G.
     */
    suspend fun extractVideoThumbnail(context: Context, videoUri: Uri): Bitmap? = withContext(Dispatchers.IO) {
        val retriever = MediaMetadataRetriever()
        try {
            retriever.setDataSource(context, videoUri)
            retriever.getFrameAtTime(0, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
        } catch (_: Exception) {
            null
        } finally {
            try {
                retriever.release()
            } catch (_: Exception) {}
        }
    }

    /**
     * Determines whether the given URI corresponds to a video.
     */
    fun isVideoUri(context: Context, uri: Uri): Boolean {
        val type = try {
            context.contentResolver.getType(uri)
        } catch (_: Exception) {
            null
        }
        if (type != null && type.startsWith("video/")) return true
        val path = uri.toString().lowercase()
        return path.endsWith(".mp4") || path.endsWith(".mkv") || path.endsWith(".mov") || path.endsWith(".3gp") || path.contains("/video/")
    }

    /**
     * Determines whether the given URI corresponds to a HEIC or HEIF image.
     */
     fun isHeicUri(context: Context, uri: Uri): Boolean {
         val type = try {
             context.contentResolver.getType(uri)?.lowercase()
         } catch (_: Exception) {
             null
         }
         if (type == "image/heic" || type == "image/heif" || type == "image/heic-sequence" || type == "image/heif-sequence") {
             return true
         }
         val path = uri.toString().lowercase()
         return path.endsWith(".heic") || path.endsWith(".heif") || path.contains("format=heic") || path.contains("format=heif")
     }

     @androidx.annotation.RequiresApi(android.os.Build.VERSION_CODES.P)
     private fun decodeHeicWithImageDecoder(context: Context, uri: Uri): Bitmap? {
         return try {
             val source = android.graphics.ImageDecoder.createSource(context.contentResolver, uri)
             android.graphics.ImageDecoder.decodeBitmap(source) { decoder, info, _ ->
                 decoder.allocator = android.graphics.ImageDecoder.ALLOCATOR_SOFTWARE
                 val origW = info.size.width
                 val origH = info.size.height
                 val maxDim = max(origW, origH)
                 if (maxDim > MAX_DIMENSION) {
                     val ratio = MAX_DIMENSION.toFloat() / maxDim.toFloat()
                     decoder.setTargetSize((origW * ratio).toInt(), (origH * ratio).toInt())
                 }
             }
         } catch (_: Throwable) {
             null
         }
     }

     private fun downscaleAndRotateBitmap(context: Context, uri: Uri, source: Bitmap): Bitmap {
         val curWidth = source.width
         val curHeight = source.height
         val maxSampledDimension = max(curWidth, curHeight)

         val scale = if (maxSampledDimension > MAX_DIMENSION) {
             MAX_DIMENSION.toFloat() / maxSampledDimension.toFloat()
         } else {
             1.0f
         }

         val rotationDegrees = getExifRotation(context, uri)

         if (scale == 1.0f && rotationDegrees == 0f) {
             return source
         }

         val matrix = Matrix().apply {
             if (scale != 1.0f) postScale(scale, scale)
             if (rotationDegrees != 0f) postRotate(rotationDegrees)
         }

         return Bitmap.createBitmap(source, 0, 0, curWidth, curHeight, matrix, true)
     }

    private fun openInputStreamSafely(context: Context, uri: Uri): InputStream? {
        return try {
            context.contentResolver.openInputStream(uri)
        } catch (_: Exception) {
            null
        }
    }

    private fun getExifRotation(context: Context, uri: Uri): Float {
        return try {
            openInputStreamSafely(context, uri)?.use { stream ->
                val exif = ExifInterface(stream)
                when (exif.getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)) {
                    ExifInterface.ORIENTATION_ROTATE_90 -> 90f
                    ExifInterface.ORIENTATION_ROTATE_180 -> 180f
                    ExifInterface.ORIENTATION_ROTATE_270 -> 270f
                    else -> 0f
                }
            } ?: 0f
        } catch (_: Exception) {
            0f
        }
    }
}
