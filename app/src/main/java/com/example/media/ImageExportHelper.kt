package com.example.media

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.graphics.drawable.BitmapDrawable
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.widget.Toast
import coil.ImageLoader
import coil.request.ImageRequest
import coil.request.SuccessResult
import com.example.util.rethrowIfCancellation
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream

/**
 * Exports generated or received Gemini images to the device gallery under `Pictures/GeminiWake`.
 *
 * Designed for Android 10+ (API 29+, including Samsung Galaxy Note 20 5G on One UI) using
 * modern zero-permission MediaStore scoped storage APIs.
 */
object ImageExportHelper {

    private const val GALLERY_FOLDER_NAME = "Pictures/GeminiWake"
    private const val ALBUM_SUBDIR = "GeminiWake"

    /**
     * Loads the image from [imageUrl] via Coil with [allowHardware(false)] (to avoid hardware
     * bitmap crashes during Bitmap.compress on Samsung GPU buffers), saves it to `Pictures/GeminiWake`
     * using MediaStore, and presents a user-facing Toast confirmation with the file destination.
     *
     * Runs on [Dispatchers.IO].
     */
    suspend fun saveImageToGallery(context: Context, imageUrl: String): Result<String> = withContext(Dispatchers.IO) {
        try {
            val imageLoader = ImageLoader.Builder(context).build()
            val request = ImageRequest.Builder(context)
                .data(imageUrl)
                .allowHardware(false) // Critical: Software bitmap required for Bitmap.compress
                .build()

            val response = imageLoader.execute(request)
            if (response !is SuccessResult) {
                return@withContext Result.failure(
                    IllegalStateException("Failed to load image for gallery export: $imageUrl")
                )
            }

            val drawable = response.drawable
            val bitmap = (drawable as? BitmapDrawable)?.bitmap
                ?: return@withContext Result.failure(
                    IllegalStateException("Loaded drawable is not a valid Bitmap")
                )

            val fileName = "GeminiWake_${System.currentTimeMillis()}.jpg"
            val resolver = context.contentResolver

            val finalDisplayPath: String

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                val contentValues = ContentValues().apply {
                    put(MediaStore.Images.Media.DISPLAY_NAME, fileName)
                    put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg")
                    put(MediaStore.Images.Media.RELATIVE_PATH, GALLERY_FOLDER_NAME)
                    put(MediaStore.Images.Media.IS_PENDING, 1)
                }

                val targetUri = resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, contentValues)
                    ?: return@withContext Result.failure(IllegalStateException("Could not create MediaStore record"))

                try {
                    resolver.openOutputStream(targetUri)?.use { outStream ->
                        bitmap.compress(Bitmap.CompressFormat.JPEG, 95, outStream)
                        outStream.flush()
                    } ?: throw IllegalStateException("Failed to open MediaStore output stream")

                    contentValues.clear()
                    contentValues.put(MediaStore.Images.Media.IS_PENDING, 0)
                    resolver.update(targetUri, contentValues, null, null)
                } catch (e: Exception) {
                    resolver.delete(targetUri, null, null)
                    throw e
                }

                finalDisplayPath = "$GALLERY_FOLDER_NAME/$fileName"
            } else {
                @Suppress("DEPRECATION")
                val picturesDir = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_PICTURES)
                val targetDir = File(picturesDir, ALBUM_SUBDIR).apply { if (!exists()) mkdirs() }
                val targetFile = File(targetDir, fileName)

                FileOutputStream(targetFile).use { fos ->
                    bitmap.compress(Bitmap.CompressFormat.JPEG, 95, fos)
                    fos.flush()
                }

                finalDisplayPath = targetFile.absolutePath
            }

            withContext(Dispatchers.Main) {
                Toast.makeText(
                    context,
                    "Saved to $finalDisplayPath",
                    Toast.LENGTH_LONG
                ).show()
            }

            Result.success(finalDisplayPath)
        } catch (e: Exception) {
            rethrowIfCancellation(e)
            withContext(Dispatchers.Main) {
                Toast.makeText(
                    context,
                    "Failed to save image: ${e.localizedMessage ?: "Unknown error"}",
                    Toast.LENGTH_SHORT
                ).show()
            }
            Result.failure(e)
        }
    }
}
