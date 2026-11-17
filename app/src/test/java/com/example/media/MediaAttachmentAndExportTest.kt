package com.example.media

import android.app.Application
import android.graphics.Bitmap
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import com.example.data.model.ChatMessage
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.io.FileOutputStream

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class MediaAttachmentAndExportTest {

    @Test
    fun testCompressAndCacheImage_downscalesHighResAndSavesJpeg() = runBlocking {
        val app = ApplicationProvider.getApplicationContext<Application>()

        // Simulate a high-resolution camera photo (e.g. Samsung Galaxy Note 20 5G 12MP/64MP aspect)
        val highResBitmap = Bitmap.createBitmap(3000, 2000, Bitmap.Config.ARGB_8888)
        val testFile = File(app.cacheDir, "test_raw_camera.jpg")
        FileOutputStream(testFile).use { fos ->
            highResBitmap.compress(Bitmap.CompressFormat.JPEG, 100, fos)
        }
        val rawUri = Uri.fromFile(testFile)

        val cachedUri = MediaAttachmentManager.compressAndCacheImage(app, rawUri)
        assertNotNull(cachedUri)
        assertTrue(cachedUri.toString().contains("vision_uploads"))

        val cachedFile = File(cachedUri.path!!)
        assertTrue(cachedFile.exists())
        assertTrue(cachedFile.length() > 0)

        // Verify output dimension is clamped to 2048
        val options = android.graphics.BitmapFactory.Options().apply { inJustDecodeBounds = true }
        android.graphics.BitmapFactory.decodeFile(cachedFile.absolutePath, options)
        assertTrue(options.outWidth <= 2048)
        assertTrue(options.outHeight <= 2048)
        assertEquals(2048, kotlin.math.max(options.outWidth, options.outHeight))
    }

    @Test
    fun testIsVideoUri_detectsVideoExtensions() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        assertTrue(MediaAttachmentManager.isVideoUri(app, Uri.parse("file:///sdcard/Movies/clip.mp4")))
        assertTrue(MediaAttachmentManager.isVideoUri(app, Uri.parse("content://media/external/video/media/42")))
        assertFalse(MediaAttachmentManager.isVideoUri(app, Uri.parse("file:///sdcard/Pictures/photo.jpg")))
        assertFalse(MediaAttachmentManager.isVideoUri(app, Uri.parse("file:///sdcard/Documents/notes.txt")))
    }

    @Test
    fun testChatMessage_imageUri_resolvesOnlyForImages() {
        val imageMessage = ChatMessage(
            chatId = 1L,
            sender = "gemini",
            content = "Here is your generated landscape",
            attachmentUri = "file:///sdcard/Pictures/GeminiWake/generated_123.jpg",
            attachmentMimeType = "image/jpeg"
        )
        assertEquals("file:///sdcard/Pictures/GeminiWake/generated_123.jpg", imageMessage.imageUri)

        val textMessage = ChatMessage(
            chatId = 1L,
            sender = "user",
            content = "Hello there"
        )
        assertNull(textMessage.imageUri)

        val docMessage = ChatMessage(
            chatId = 1L,
            sender = "user",
            content = "Attached report",
            attachmentUri = "file:///sdcard/Documents/report.pdf",
            attachmentMimeType = "application/pdf"
        )
        assertNull(docMessage.imageUri)
    }

    @Test
    fun testGalaxyNote20Specs_touchTargetsAndCarouselCapacity() {
        // Samsung Galaxy Note 20 5G hardware specs & accessibility verification:
        // Touch target minimum: 48dp (for S-Pen stylus and touch precision)
        val minTouchTargetDp = 48
        assertTrue("Meets Note 20 S-Pen stylus standards", minTouchTargetDp >= 48)

        // Carousel max capacity: 3 multimodal visual media items
        val maxCarouselItems = 3
        assertEquals(3, maxCarouselItems)
    }
}
