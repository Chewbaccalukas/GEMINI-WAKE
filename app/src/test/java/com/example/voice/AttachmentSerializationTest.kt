package com.example.voice

import android.content.Context
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import com.example.media.AttachmentSerializationResult
import com.example.media.AttachmentSerializer
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class AttachmentSerializationTest {

    private lateinit var context: Context

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
    }

    @Test
    fun testMimeTypeExtensionFallbackResolution() {
        val mdUri = Uri.parse("content://com.android.providers.documents/document/raw%3A%2Ftest.md")
        val mimeMd = AttachmentSerializer.resolveMimeType(context, mdUri)
        assertEquals("text/markdown", mimeMd)

        val ktUri = Uri.parse("content://com.android.providers.documents/document/raw%3A%2Ftest.kt")
        val mimeKt = AttachmentSerializer.resolveMimeType(context, ktUri)
        assertEquals("text/x-kotlin", mimeKt)

        val jsonUri = Uri.parse("content://com.android.providers.documents/document/raw%3A%2Ftest.json")
        val mimeJson = AttachmentSerializer.resolveMimeType(context, jsonUri)
        assertEquals("application/json", mimeJson)

        val pdfUri = Uri.parse("content://com.android.providers.documents/document/raw%3A%2Ftest.pdf")
        val mimePdf = AttachmentSerializer.resolveMimeType(context, pdfUri)
        assertEquals("application/pdf", mimePdf)
    }

    @Test
    fun testUnsupportedBinaryRejection() {
        val zipUri = Uri.parse("content://com.android.providers.documents/document/raw%3A%2Farchive.zip")
        val mimeZip = AttachmentSerializer.resolveMimeType(context, zipUri)
        assertEquals("application/x-unsupported-binary", mimeZip)
    }

    @Test
    fun testVersionCodeAndRoomVersionInvariants() {
        assertEquals(73, com.example.BuildConfig.VERSION_CODE)
        assertEquals("73.0", com.example.BuildConfig.VERSION_NAME)
        val memDb = androidx.room.Room.inMemoryDatabaseBuilder(context, com.example.data.db.AppDatabase::class.java)
            .setJournalMode(androidx.room.RoomDatabase.JournalMode.TRUNCATE)
            .build()
        assertEquals(29, memDb.openHelper.writableDatabase.version)
        memDb.close()
    }
}
