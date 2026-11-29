package com.example.media

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import android.media.MediaMuxer
import android.net.Uri
import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteBuffer
import kotlin.math.ceil
import kotlin.math.min
import kotlin.math.sqrt

/**
 * Result of sampling a user-selected video into multimodal parts bounded under Gemini's 20 MB inline limit.
 */
data class SampledVideoBundle(
    val clipBytes: ByteArray?,
    val clipMimeType: String,
    val storyboardBytes: ByteArray?,
    val storyboardMimeType: String = "image/jpeg",
    val durationMs: Long,
    val originalSizeBytes: Long,
    val sampledFramesCount: Int,
    val summaryNote: String
) {
    val primaryBytes: ByteArray
        get() = clipBytes ?: storyboardBytes ?: byteArrayOf()

    val primaryMimeType: String
        get() = if (clipBytes != null) clipMimeType else storyboardMimeType

    val additionalParts: List<Pair<ByteArray, String>>
        get() = if (clipBytes != null && storyboardBytes != null) {
            listOf(storyboardBytes to storyboardMimeType)
        } else {
            emptyList()
        }
}

/**
 * Extracts a keyframe JPEG storyboard + bounded/trimmed short `.mp4` clip from a staged or
 * user-selected video so large mobile recordings (e.g., 4K/8K on Galaxy Note 20 5G) succeed inside
 * Gemini multimodal chat requests without exceeding the 20 MB inline limit or hitting MIME rejections.
 */
object VideoMultimodalSampler {

    private const val TAG = "VideoMultimodalSampler"
    const val MAX_INLINE_VIDEO_TOTAL_BYTES = 14 * 1024 * 1024 // Leaves safe headroom under 20 MB base64 JSON payload
    private const val MAX_CLIP_DURATION_MS = 15_000L
    private const val KEYFRAME_COUNT = 6
    private const val TILE_MAX_WIDTH = 480
    private const val TILE_MAX_HEIGHT = 270
    private const val STORYBOARD_JPEG_QUALITY = 82

    suspend fun sampleVideoForGemini(
        context: Context,
        videoUri: Uri,
        sourceFile: File? = null,
        maxInlineTotalBytes: Int = MAX_INLINE_VIDEO_TOTAL_BYTES
    ): SampledVideoBundle = withContext(Dispatchers.IO) {
        val originalBytes = sourceFile?.takeIf { it.exists() }?.length()
            ?: runCatching {
                context.contentResolver.openAssetFileDescriptor(videoUri, "r")?.use { it.length }
            }.getOrNull()?.takeIf { it > 0L }
            ?: 0L

        val durationMs = probeDurationMs(context, videoUri, sourceFile)
        val storyboardBytes = extractKeyframeStoryboardJpeg(context, videoUri, sourceFile, durationMs)
        val clipBudgetBytes = (maxInlineTotalBytes - (storyboardBytes?.size ?: 0)).coerceAtLeast(1024 * 1024)

        var resolvedClipBytes: ByteArray? = null
        var resolvedMime = "video/mp4"

        if (sourceFile != null && sourceFile.exists() && sourceFile.length() in 1L..clipBudgetBytes.toLong()) {
            resolvedClipBytes = runCatching { sourceFile.readBytes() }.getOrNull()
        } else if (originalBytes in 1L..clipBudgetBytes.toLong()) {
            resolvedClipBytes = runCatching {
                context.contentResolver.openInputStream(videoUri)?.use { it.readBytes() }
            }.getOrNull()?.takeIf { it.isNotEmpty() && it.size <= clipBudgetBytes }
        }

        if (resolvedClipBytes == null) {
            val trimmedFile = trimVideoClipToBudget(
                context = context,
                videoUri = videoUri,
                sourceFile = sourceFile,
                maxDurationMs = MAX_CLIP_DURATION_MS,
                maxBytes = clipBudgetBytes
            )
            if (trimmedFile != null && trimmedFile.exists()) {
                try {
                    if (trimmedFile.length() in 1L..clipBudgetBytes.toLong()) {
                        resolvedClipBytes = runCatching { trimmedFile.readBytes() }.getOrNull()
                            ?.takeIf { it.isNotEmpty() && it.size <= clipBudgetBytes }
                    }
                } finally {
                    runCatching { trimmedFile.delete() }
                }
            }
        }

        val summary = buildString {
            append("[Video sampled")
            if (durationMs > 0L) append(" • ${durationMs / 1000.0}s")
            if (resolvedClipBytes != null) {
                append(" • short MP4 clip (${resolvedClipBytes.size / 1024} KB)")
            }
            if (storyboardBytes != null) {
                append(" • ${KEYFRAME_COUNT}-frame JPEG storyboard (${storyboardBytes.size / 1024} KB)")
            }
            append("]")
        }

        SampledVideoBundle(
            clipBytes = resolvedClipBytes,
            clipMimeType = resolvedMime,
            storyboardBytes = storyboardBytes,
            storyboardMimeType = "image/jpeg",
            durationMs = durationMs,
            originalSizeBytes = originalBytes,
            sampledFramesCount = if (storyboardBytes != null) KEYFRAME_COUNT else 0,
            summaryNote = summary
        )
    }

    internal fun buildStoryboardGridFromFrames(frames: List<Bitmap>, durationMs: Long): ByteArray? {
        if (frames.isEmpty()) return null
        val cols = if (frames.size <= 2) frames.size else 3
        val rows = ceil(frames.size / cols.toDouble()).toInt().coerceAtLeast(1)
        val first = frames.first()
        val aspect = if (first.height > 0) first.width.toFloat() / first.height.toFloat() else 16f / 9f
        val tileW = TILE_MAX_WIDTH
        val tileH = (tileW / aspect).toInt().coerceIn(160, TILE_MAX_HEIGHT)
        val pad = 6
        val sheetW = cols * tileW + (cols + 1) * pad
        val sheetH = rows * tileH + (rows + 1) * pad

        val sheet = Bitmap.createBitmap(sheetW, sheetH, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(sheet)
        canvas.drawColor(Color.BLACK)
        val labelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            textSize = 20f
            setShadowLayer(2f, 1f, 1f, Color.BLACK)
        }

        frames.forEachIndexed { index, frame ->
            val col = index % cols
            val row = index / cols
            val left = pad + col * (tileW + pad)
            val top = pad + row * (tileH + pad)
            val scaled = if (frame.width != tileW || frame.height != tileH) {
                Bitmap.createScaledBitmap(frame, tileW, tileH, true)
            } else {
                frame
            }
            canvas.drawBitmap(scaled, left.toFloat(), top.toFloat(), null)
            if (scaled !== frame) scaled.recycle()

            val tsMs = if (durationMs > 0L && frames.size > 1) {
                (durationMs * index) / (frames.size - 1)
            } else {
                index * 1000L
            }
            val secLabel = String.format(java.util.Locale.US, "%.1fs", tsMs / 1000.0)
            canvas.drawText(secLabel, left + 8f, top + tileH - 10f, labelPaint)
        }

        val out = ByteArrayOutputStream()
        sheet.compress(Bitmap.CompressFormat.JPEG, STORYBOARD_JPEG_QUALITY, out)
        sheet.recycle()
        return out.toByteArray()
    }

    private fun probeDurationMs(context: Context, videoUri: Uri, sourceFile: File?): Long {
        val retriever = MediaMetadataRetriever()
        return try {
            if (sourceFile != null && sourceFile.exists()) {
                retriever.setDataSource(sourceFile.absolutePath)
            } else {
                retriever.setDataSource(context, videoUri)
            }
            retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
        } catch (_: Throwable) {
            0L
        } finally {
            runCatching { retriever.release() }
        }
    }

    private fun extractKeyframeStoryboardJpeg(
        context: Context,
        videoUri: Uri,
        sourceFile: File?,
        durationMs: Long
    ): ByteArray? {
        val retriever = MediaMetadataRetriever()
        val captured = mutableListOf<Bitmap>()
        return try {
            if (sourceFile != null && sourceFile.exists()) {
                retriever.setDataSource(sourceFile.absolutePath)
            } else {
                retriever.setDataSource(context, videoUri)
            }
            val effectiveDurationUs = (durationMs.coerceAtLeast(1000L)) * 1000L
            for (i in 0 until KEYFRAME_COUNT) {
                val timeUs = if (KEYFRAME_COUNT == 1) 0L else (effectiveDurationUs * i) / (KEYFRAME_COUNT - 1)
                val frame = retriever.getFrameAtTime(timeUs, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
                if (frame != null) {
                    captured.add(frame)
                }
            }
            if (captured.isEmpty()) {
                retriever.getFrameAtTime(0L, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)?.let { captured.add(it) }
            }
            buildStoryboardGridFromFrames(captured, durationMs)
        } catch (t: Throwable) {
            Log.w(TAG, "Keyframe storyboard extraction fallback failed: ${t.message}")
            null
        } finally {
            captured.forEach { runCatching { if (!it.isRecycled) it.recycle() } }
            runCatching { retriever.release() }
        }
    }

    private fun trimVideoClipToBudget(
        context: Context,
        videoUri: Uri,
        sourceFile: File?,
        maxDurationMs: Long,
        maxBytes: Int
    ): File? {
        val outDir = File(context.cacheDir, "video_snippet_clipboard/multimodal_tmp").apply {
            if (!exists()) mkdirs()
        }
        val outFile = File(outDir, "sampled_clip_${System.currentTimeMillis()}.mp4")
        val extractor = MediaExtractor()
        var muxer: MediaMuxer? = null
        return try {
            if (sourceFile != null && sourceFile.exists()) {
                extractor.setDataSource(sourceFile.absolutePath)
            } else {
                extractor.setDataSource(context, videoUri, null)
            }
            val trackCount = extractor.trackCount
            if (trackCount <= 0) return null

            muxer = MediaMuxer(outFile.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
            val trackMap = HashMap<Int, Int>()
            for (i in 0 until trackCount) {
                val format = extractor.getTrackFormat(i)
                val mime = format.getString(MediaFormat.KEY_MIME).orEmpty()
                if (mime.startsWith("video/") || mime.startsWith("audio/")) {
                    extractor.selectTrack(i)
                    trackMap[i] = muxer.addTrack(format)
                }
            }
            if (trackMap.isEmpty()) return null

            muxer.start()
            val buffer = ByteBuffer.allocate(512 * 1024)
            val bufferInfo = MediaCodec.BufferInfo()
            val maxEndUs = maxDurationMs * 1000L
            var approxBytes = 0L

            while (true) {
                val trackIdx = extractor.sampleTrackIndex
                if (trackIdx < 0) break
                val sampleTimeUs = extractor.sampleTime
                if (sampleTimeUs > maxEndUs) break

                val sampleSize = extractor.readSampleData(buffer, 0)
                if (sampleSize < 0) break
                approxBytes += sampleSize
                if (approxBytes > (maxBytes * 0.92).toLong()) break

                val mappedTrack = trackMap[trackIdx]
                if (mappedTrack != null) {
                    bufferInfo.offset = 0
                    bufferInfo.size = sampleSize
                    bufferInfo.presentationTimeUs = sampleTimeUs
                    bufferInfo.flags = extractor.sampleFlags
                    muxer.writeSampleData(mappedTrack, buffer, bufferInfo)
                }
                extractor.advance()
            }
            runCatching { muxer.stop() }
            if (outFile.exists() && outFile.length() in 1L..maxBytes.toLong()) outFile else {
                runCatching { outFile.delete() }
                null
            }
        } catch (t: Throwable) {
            Log.w(TAG, "trimVideoClipToBudget failed: ${t.message}")
            runCatching { outFile.delete() }
            null
        } finally {
            runCatching { muxer?.release() }
            runCatching { extractor.release() }
        }
    }
}
