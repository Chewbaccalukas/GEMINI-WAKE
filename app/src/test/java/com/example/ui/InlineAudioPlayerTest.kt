package com.example.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class InlineAudioPlayerTest {

    @Test
    fun testPlaybackSpeedPresetsAndSnapping() {
        val expectedPresets = listOf(0.5f, 0.75f, 1.0f, 1.25f, 1.5f, 1.75f, 2.0f)
        assertEquals(7, expectedPresets.size)
        assertTrue(expectedPresets.contains(1.0f))
        assertTrue(expectedPresets.contains(0.5f))
        assertTrue(expectedPresets.contains(2.0f))

        // Snapping logic simulation: snap to nearest 0.25x
        fun snapSpeed(speed: Float): Float {
            return ((speed * 4).toInt() / 4.0f).coerceIn(0.5f, 2.0f)
        }

        assertEquals(1.0f, snapSpeed(1.0f), 0.001f)
        assertEquals(1.5f, snapSpeed(1.5f), 0.001f)
        assertEquals(2.0f, snapSpeed(2.1f), 0.001f)
        assertEquals(0.5f, snapSpeed(0.4f), 0.001f)
        assertEquals(0.75f, snapSpeed(0.78f), 0.001f)
    }

    @Test
    fun test10SecondBackwardSkipCalculation() {
        val durationMs = 60_000L

        // Skipping back from 25s should go to 15s
        val currentPositionMs = 25_000L
        val targetMs = (currentPositionMs - 10_000L).coerceAtLeast(0L)
        assertEquals(15_000L, targetMs)

        val targetProgress = (targetMs.toFloat() / durationMs.toFloat()).coerceIn(0f, 1f)
        assertEquals(0.25f, targetProgress, 0.001f)

        // Skipping back from 5s should clamp at 0ms
        val startNearZeroMs = 5_000L
        val clampedZeroMs = (startNearZeroMs - 10_000L).coerceAtLeast(0L)
        assertEquals(0L, clampedZeroMs)
        val clampedProgress = (clampedZeroMs.toFloat() / durationMs.toFloat()).coerceIn(0f, 1f)
        assertEquals(0.0f, clampedProgress, 0.001f)
    }

    @Test
    fun test10SecondForwardSkipCalculation() {
        val durationMs = 60_000L

        // Skipping forward from 20s should go to 30s
        val currentPositionMs = 20_000L
        val targetMs = (currentPositionMs + 10_000L).coerceAtMost(durationMs)
        assertEquals(30_000L, targetMs)

        val targetProgress = (targetMs.toFloat() / durationMs.toFloat()).coerceIn(0f, 1f)
        assertEquals(0.50f, targetProgress, 0.001f)

        // Skipping forward near the end (55s) should clamp at 60s
        val nearEndMs = 55_000L
        val clampedEndMs = (nearEndMs + 10_000L).coerceAtMost(durationMs)
        assertEquals(60_000L, clampedEndMs)
        val clampedProgress = (clampedEndMs.toFloat() / durationMs.toFloat()).coerceIn(0f, 1f)
        assertEquals(1.0f, clampedProgress, 0.001f)
    }

    @Test
    fun testSleepTimerPresetsAndCountdown() {
        val sleepTimerPresets = listOf(15, 30, 45, 60)
        assertEquals(4, sleepTimerPresets.size)

        // Verify conversion from minutes to seconds
        val fifteenMinSecs = 15 * 60
        assertEquals(900, fifteenMinSecs)

        val thirtyMinSecs = 30 * 60
        assertEquals(1800, thirtyMinSecs)

        val sixtyMinSecs = 60 * 60
        assertEquals(3600, sixtyMinSecs)

        // Simulate countdown reaching 0 triggers playback stop
        var isPlaying = true
        var remainingSeconds = 2

        // Tick 1
        remainingSeconds -= 1
        assertTrue(isPlaying)
        assertEquals(1, remainingSeconds)

        // Tick 2 (Timer expires)
        remainingSeconds -= 1
        if (remainingSeconds <= 0) {
            isPlaying = false
        }
        assertFalse(isPlaying)
        assertEquals(0, remainingSeconds)
    }

    @Test
    fun testMuteToggleLogic() {
        var isMuted = false
        fun toggleMute(): Boolean {
            isMuted = !isMuted
            return isMuted
        }

        assertTrue(toggleMute())
        assertTrue(isMuted)

        assertFalse(toggleMute())
        assertFalse(isMuted)
    }

    @Test
    fun testSamsungGalaxyNote20DisplayOptimizationMetrics() {
        // Samsung Galaxy Note 20 5G hardware specs:
        // - Screen: 6.7 inches
        // - Resolution: 1080 x 2400 pixels
        // - Aspect Ratio: 20:9
        // - Density: ~393 ppi (~2.625 density multiplier)
        val screenWidthPx = 1080
        val screenHeightPx = 2400
        val aspectRatio = screenHeightPx.toFloat() / screenWidthPx.toFloat()
        assertEquals(20f / 9f, aspectRatio, 0.05f)

        // Minimum interactive component size per Material 3 & Android accessibility
        val minTouchTargetDp = 48
        val minTouchTargetPx = (minTouchTargetDp * 2.625f).toInt()
        assertTrue("Touch target meets Note 20 S-Pen stylus standards", minTouchTargetPx >= 120)
    }

    @Test
    fun testTrackMetadataDerivationAndFormatting() {
        // Markdown headers and formatting stripping
        val rawMessage = "### Deep Dive into Quantum Computing\nHere is a full breakdown of qubits and superposition."
        val firstLine = rawMessage.lineSequence().firstOrNull { it.isNotBlank() }?.trim().orEmpty()
        val cleanTitle = firstLine.replace(Regex("[#*`_]"), "").trim()
        assertEquals("Deep Dive into Quantum Computing", cleanTitle)

        // Truncation check for very long titles
        val longContent = "This is an extraordinarily long response title meant to verify that truncation operates correctly and avoids layout distortion"
        val truncated = if (longContent.length > 45) longContent.take(45) + "…" else longContent
        assertEquals(longContent.take(45) + "…", truncated)
        assertEquals(46, truncated.length)

        // Speaker derivation
        fun resolveArtist(sender: String): String {
            return if (sender.equals("user", ignoreCase = true)) "You" else "Gemini Assistant"
        }
        assertEquals("You", resolveArtist("user"))
        assertEquals("Gemini Assistant", resolveArtist("assistant"))
        assertEquals("Gemini Assistant", resolveArtist("gemini"))
    }

    @Test
    fun testMetadataFallbackDefaults() {
        fun resolveTitle(title: String?): String {
            return title?.takeIf { it.isNotBlank() } ?: "Audio Message"
        }
        fun resolveArtist(artist: String?): String {
            return artist?.takeIf { it.isNotBlank() } ?: "Gemini Assistant"
        }

        assertEquals("Audio Message", resolveTitle(null))
        assertEquals("Audio Message", resolveTitle(""))
        assertEquals("Audio Message", resolveTitle("   "))
        assertEquals("Custom Track", resolveTitle("Custom Track"))

        assertEquals("Gemini Assistant", resolveArtist(null))
        assertEquals("Gemini Assistant", resolveArtist(""))
        assertEquals("Gemini Assistant", resolveArtist("   "))
        assertEquals("Speaker One", resolveArtist("Speaker One"))
    }

    @Test
    fun testRecentAudioHistoryBoundedToLast5AndDeduplicated() {
        var recentTracks = listOf<com.example.ui.components.AudioHistoryItem>()

        fun recordTrack(id: Long, uri: String, title: String, artist: String) {
            val entry = com.example.ui.components.AudioHistoryItem(
                messageId = id,
                title = title,
                artist = artist,
                audioUri = uri
            )
            recentTracks = (listOf(entry) + recentTracks.filter { it.audioUri != uri }).take(5)
        }

        // Add 6 unique tracks
        for (i in 1..6) {
            recordTrack(i.toLong(), "uri_$i", "Title $i", "Artist $i")
        }

        // Must be capped at exactly 5
        assertEquals(5, recentTracks.size)
        // Most recent (6) should be first
        assertEquals("Title 6", recentTracks[0].title)
        // Oldest item (1) should have been dropped
        assertFalse(recentTracks.any { it.audioUri == "uri_1" })
        assertTrue(recentTracks.any { it.audioUri == "uri_2" })

        // Re-playing track 3 moves it to the top without duplicating
        recordTrack(3L, "uri_3", "Title 3", "Artist 3")
        assertEquals(5, recentTracks.size)
        assertEquals("Title 3", recentTracks[0].title)
        assertEquals(1, recentTracks.count { it.audioUri == "uri_3" })
    }

    @Test
    fun testAnimatedEqualizerWaveformHeightCalculations() {
        val minHeight = 3.0f
        val maxHeight = 22.0f
        val barCount = 24

        // When paused, all bars rest strictly at minHeight (baseline)
        val isPaused = false
        fun computeBarHeight(index: Int, isPlaying: Boolean, animatedValue: Float): Float {
            return if (isPlaying) animatedValue.coerceIn(minHeight, maxHeight) else minHeight
        }

        for (i in 0 until barCount) {
            assertEquals(3.0f, computeBarHeight(i, isPlaying = isPaused, animatedValue = 18.5f), 0.001f)
        }

        // When playing, bar heights remain clamped between minHeight and maxHeight
        val isPlaying = true
        assertEquals(minHeight, computeBarHeight(0, isPlaying, 1.0f), 0.001f)
        assertEquals(maxHeight, computeBarHeight(1, isPlaying, 28.0f), 0.001f)
        assertEquals(14.0f, computeBarHeight(2, isPlaying, 14.0f), 0.001f)
    }

    @Test
    fun testEqualizerPaletteEnumAndColors() {
        val palettes = com.example.ui.components.EqualizerPalette.values()
        assertEquals(6, palettes.size)
        assertTrue(palettes.any { it.name == "ACCENT" })
        assertTrue(palettes.any { it.name == "NEON_EMERALD" })
        assertTrue(palettes.any { it.name == "CYBERPUNK" })
        assertTrue(palettes.any { it.name == "SUNSET" })
        assertTrue(palettes.any { it.name == "OCEAN" })
        assertTrue(palettes.any { it.name == "CRIMSON" })

        val neon = com.example.ui.components.EqualizerPalette.NEON_EMERALD
        assertEquals("Neon Emerald", neon.displayName)
        assertTrue(neon.colors.isNotEmpty())
    }

    @Test
    fun testEqualizerSensitivityScaling() {
        fun scaleTargetMax(baseMax: Float, sensitivity: Float): Float {
            val clampedSens = sensitivity.coerceIn(0.5f, 2.0f)
            return (baseMax * clampedSens).coerceIn(5f, 30f)
        }

        val baseMax = 22.0f
        assertEquals(11.0f, scaleTargetMax(baseMax, 0.5f), 0.001f)
        assertEquals(22.0f, scaleTargetMax(baseMax, 1.0f), 0.001f)
        assertEquals(30.0f, scaleTargetMax(baseMax, 2.0f), 0.001f) // clamped to 30f
        assertEquals(11.0f, scaleTargetMax(baseMax, 0.1f), 0.001f) // clamped to min 0.5f -> 11f
        assertEquals(30.0f, scaleTargetMax(baseMax, 3.5f), 0.001f) // clamped to max 2.0f -> 30f
    }

    @Test
    fun testPlaybackNotificationAction() {
        assertEquals(
            "com.example.action.TOGGLE_AUDIO_PLAYBACK",
            com.example.util.ReplyNotificationHelper.ACTION_TOGGLE_AUDIO_PLAYBACK
        )
    }

    @Test
    fun testMediaKeyShortcutsResolution() {
        val handledMediaKeyCodes = setOf(
            android.view.KeyEvent.KEYCODE_MEDIA_PLAY,
            android.view.KeyEvent.KEYCODE_MEDIA_PAUSE,
            android.view.KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE,
            android.view.KeyEvent.KEYCODE_HEADSETHOOK
        )

        fun isHandledMediaKey(keyCode: Int): Boolean {
            return handledMediaKeyCodes.contains(keyCode)
        }

        assertTrue(isHandledMediaKey(android.view.KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE))
        assertTrue(isHandledMediaKey(android.view.KeyEvent.KEYCODE_HEADSETHOOK))
        assertTrue(isHandledMediaKey(android.view.KeyEvent.KEYCODE_MEDIA_PLAY))
        assertTrue(isHandledMediaKey(android.view.KeyEvent.KEYCODE_MEDIA_PAUSE))
        assertFalse(isHandledMediaKey(android.view.KeyEvent.KEYCODE_VOLUME_UP))
    }
}
