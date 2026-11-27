package com.example.ui.components

import android.widget.Toast
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.*
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.VolumeOff
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.Bedtime
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Forward10
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Replay10
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.Timer
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.R
import com.example.voice.NeuralVoiceAudioConverter
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.util.Locale

/**
 * Supported color schemes for the animated equalizer waveform.
 */
enum class EqualizerPalette(val displayName: String, val colors: List<Long>) {
    ACCENT("Chat Accent", emptyList()),
    NEON_EMERALD("Neon Emerald", listOf(0xFF10B981, 0xFF059669, 0xFF047857)),
    CYBERPUNK("Cyberpunk Violet", listOf(0xFFA855F7, 0xFFEC4899, 0xFF8B5CF6)),
    SUNSET("Sunset Amber", listOf(0xFFF59E0B, 0xFFEF4444, 0xFFB45309)),
    OCEAN("Ocean Turquoise", listOf(0xFF06B6D4, 0xFF3B82F6, 0xFF1D4ED8)),
    CRIMSON("Crimson Fire", listOf(0xFFEF4444, 0xFF991B1B, 0xFF7F1D1D))
}

/**
 * Data model representing a recently played audio track.
 */
data class AudioHistoryItem(
    val messageId: Long,
    val title: String,
    val artist: String,
    val audioUri: String,
    val timestamp: Long = System.currentTimeMillis()
)

/**
 * Modern, responsive inline audio player component optimized for mobile devices,
 * including high-refresh-rate displays and S-Pen stylus precision on Samsung Galaxy Note 20 5G.
 *
 * Features:
 * - Two-line track metadata header (Title and Artist) directly above the waveform & seek bar
 * - Recent history button with dropdown menu overlay showing the last 5 played tracks
 * - Real-time animated equalizer waveform with accent glow and tap-to-customize dialog (color & sensitivity)
 * - Play/Pause with animated halo feedback
 * - 10-second forward and backward skip navigation buttons
 * - Interactive seeking progress bar with responsive drag scrubbing
 * - Dropdown menu and continuous slider for playback speed adjustment (0.5x - 2.0x)
 * - Sleep timer with preset countdowns (15m, 30m, 45m, 60m) and auto-stop
 * - Fast mute toggle button directly next to the playback speed controls
 * - Stylus hover feedback and minimum 48dp touch targets for accessibility and S-Pen accuracy
 */
@Composable
fun InlineAudioPlayer(
    isPlaying: Boolean,
    progress: Float,
    playbackSpeed: Float,
    currentPositionMs: Long = 0L,
    durationMs: Long = 0L,
    isMuted: Boolean = false,
    sleepTimerMinutes: Int? = null,
    trackTitle: String? = null,
    trackArtist: String? = null,
    recentHistory: List<AudioHistoryItem> = emptyList(),
    equalizerPalette: EqualizerPalette = EqualizerPalette.ACCENT,
    equalizerSensitivity: Float = 1.0f,
    onTogglePlay: () -> Unit,
    onSeek: (Float) -> Unit,
    onSpeedChange: (Float) -> Unit,
    onToggleMute: () -> Unit,
    onSkipBackward: (() -> Unit)? = null,
    onSkipForward: (() -> Unit)? = null,
    onSetSleepTimer: ((Int?) -> Unit)? = null,
    onSelectHistoryTrack: ((AudioHistoryItem) -> Unit)? = null,
    onEqualizerSettingsChange: ((palette: EqualizerPalette, sensitivity: Float) -> Unit)? = null,
    audioUri: String? = null,
    voiceBadgeLabel: String? = null,
    onSaveWav: ((String) -> Unit)? = null,
    onShareAudio: ((String) -> Unit)? = null,
    accentColor: Color,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val coroutineScope = rememberCoroutineScope()
    val hasRegistryOwner = LocalActivityResultRegistryOwner.current != null
    val infiniteTransition = rememberInfiniteTransition(label = "audio_feedback")
    
    val haloScale by infiniteTransition.animateFloat(
        initialValue = 1.0f,
        targetValue = 1.6f,
        animationSpec = infiniteRepeatable(
            animation = tween(1200, easing = LinearEasing),
            repeatMode = RepeatMode.Restart
        ),
        label = "halo_scale"
    )
    
    val haloAlpha by infiniteTransition.animateFloat(
        initialValue = 0.5f,
        targetValue = 0.0f,
        animationSpec = infiniteRepeatable(
            animation = tween(1200, easing = LinearEasing),
            repeatMode = RepeatMode.Restart
        ),
        label = "halo_alpha"
    )

    // Local scrubbing state so dragging the seek bar feels completely responsive with touch or S-Pen stylus
    var isScrubbing by remember { mutableStateOf(false) }
    var scrubProgress by remember { mutableFloatStateOf(0f) }

    val displayProgress = if (isScrubbing) scrubProgress else progress
    val displayCurrentMs = if (isScrubbing && durationMs > 0) {
        (scrubProgress * durationMs).toLong()
    } else {
        currentPositionMs
    }

    val formattedTime = remember(displayCurrentMs, durationMs) {
        val curSeconds = (displayCurrentMs / 1000).coerceAtLeast(0)
        val curMin = curSeconds / 60
        val curSec = curSeconds % 60

        val totalSeconds = (durationMs / 1000).coerceAtLeast(0)
        val totalMin = totalSeconds / 60
        val totalSec = totalSeconds % 60

        String.format(Locale.US, "%d:%02d / %d:%02d", curMin, curSec, totalMin, totalSec)
    }

    // Dropdown menu state for playback speed
    var speedMenuExpanded by remember { mutableStateOf(false) }
    val speedPresets = remember { listOf(0.5f, 0.75f, 1.0f, 1.25f, 1.5f, 1.75f, 2.0f) }

    // Sleep timer state: countdown seconds and menu visibility
    var showSleepTimerMenu by remember { mutableStateOf(false) }
    var remainingSleepSeconds by remember { mutableIntStateOf(0) }

    // Recent history dropdown menu state
    var showHistoryMenu by remember { mutableStateOf(false) }

    // Equalizer customization state
    var showEqualizerSettings by remember { mutableStateOf(false) }
    var localPalette by remember(equalizerPalette) { mutableStateOf(equalizerPalette) }
    var localSensitivity by remember(equalizerSensitivity) { mutableFloatStateOf(equalizerSensitivity) }

    LaunchedEffect(sleepTimerMinutes) {
        if (sleepTimerMinutes != null && sleepTimerMinutes > 0) {
            remainingSleepSeconds = sleepTimerMinutes * 60
        } else if (sleepTimerMinutes == null) {
            remainingSleepSeconds = 0
        }
    }

    // Active sleep timer countdown loop
    LaunchedEffect(remainingSleepSeconds, isPlaying) {
        if (remainingSleepSeconds > 0 && isPlaying) {
            delay(1000L)
            remainingSleepSeconds -= 1
            if (remainingSleepSeconds <= 0) {
                if (isPlaying) {
                    onTogglePlay()
                }
                onSetSleepTimer?.invoke(null)
                Toast.makeText(context, "Sleep timer finished: Audio playback stopped", Toast.LENGTH_SHORT).show()
            }
        }
    }

    // Skip 10 seconds backward handler
    val handleSkipBackward: () -> Unit = {
        if (onSkipBackward != null) {
            onSkipBackward()
        } else {
            val targetMs = (currentPositionMs - 10_000L).coerceAtLeast(0L)
            val newProgress = if (durationMs > 0) (targetMs.toFloat() / durationMs.toFloat()).coerceIn(0f, 1f) else 0f
            onSeek(newProgress)
        }
    }

    // Skip 10 seconds forward handler
    val handleSkipForward: () -> Unit = {
        if (onSkipForward != null) {
            onSkipForward()
        } else {
            val targetMs = (currentPositionMs + 10_000L).coerceAtMost(durationMs)
            val newProgress = if (durationMs > 0) (targetMs.toFloat() / durationMs.toFloat()).coerceIn(0f, 1f) else 1f
            onSeek(newProgress)
        }
    }

    // Resolved track metadata & neural conversion attribution
    val cachedConversionMeta = remember(audioUri) {
        NeuralVoiceAudioConverter.getCachedMetadata(audioUri)
    }
    val resolvedBadge = remember(voiceBadgeLabel, cachedConversionMeta) {
        voiceBadgeLabel?.takeIf { it.isNotBlank() } ?: cachedConversionMeta?.formattedBadgeLabel
    }
    val effectiveTitle = trackTitle?.takeIf { it.isNotBlank() } ?: "Audio Message"
    val effectiveArtist = remember(trackArtist, resolvedBadge) {
        val baseArtist = trackArtist?.takeIf { it.isNotBlank() } ?: "Gemini Assistant"
        if (!resolvedBadge.isNullOrBlank() && !baseArtist.contains("WAV", ignoreCase = true)) {
            "$baseArtist · $resolvedBadge"
        } else {
            baseArtist
        }
    }

    var pendingExportSourceUri by remember { mutableStateOf<String?>(null) }
    val createWavDocumentLauncher = if (hasRegistryOwner) {
        rememberLauncherForActivityResult(
            contract = ActivityResultContracts.CreateDocument("audio/wav")
        ) { destinationUri ->
            val srcUri = pendingExportSourceUri
            pendingExportSourceUri = null
            if (destinationUri != null && !srcUri.isNullOrBlank()) {
                coroutineScope.launch {
                    val exportResult = NeuralVoiceAudioConverter.exportWavToDestinationUri(
                        context = context,
                        sourceAudioUriString = srcUri,
                        destinationUri = destinationUri
                    )
                    exportResult.fold(
                        onSuccess = { bytesWritten ->
                            val kbStr = String.format(Locale.US, "%.1f", bytesWritten / 1024.0)
                            Toast.makeText(
                                context,
                                context.getString(R.string.inline_audio_save_wav_success, kbStr),
                                Toast.LENGTH_SHORT
                            ).show()
                        },
                        onFailure = { err ->
                            Toast.makeText(
                                context,
                                context.getString(
                                    R.string.inline_audio_save_wav_failed,
                                    err.localizedMessage ?: "I/O error"
                                ),
                                Toast.LENGTH_SHORT
                            ).show()
                        }
                    )
                }
            }
        }
    } else {
        null
    }

    // Equalizer brush resolution
    val equalizerBrush = remember(localPalette, accentColor, isPlaying) {
        val colors = when (localPalette) {
            EqualizerPalette.ACCENT -> listOf(
                accentColor,
                accentColor.copy(alpha = if (isPlaying) 0.85f else 0.35f),
                accentColor.copy(alpha = 0.2f)
            )
            else -> localPalette.colors.map { Color(it) }
        }
        Brush.verticalGradient(colors)
    }

    Surface(
        modifier = modifier
            .fillMaxWidth()
            .padding(top = 8.dp),
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f),
        tonalElevation = 2.dp
    ) {
        Column(modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp)) {
            // Two-Line Metadata Header: Track Title, Artist, Recent History Button, and Sleep Status
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(bottom = 4.dp, start = 2.dp, end = 2.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Row(
                    modifier = Modifier.weight(1f),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    // Audio badge icon
                    Surface(
                        shape = CircleShape,
                        color = accentColor.copy(alpha = 0.15f),
                        modifier = Modifier.size(24.dp)
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Icon(
                                imageVector = Icons.Default.MusicNote,
                                contentDescription = null,
                                tint = accentColor,
                                modifier = Modifier.size(14.dp)
                            )
                        }
                    }

                    // Title and Artist two-line column
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = effectiveTitle,
                            style = MaterialTheme.typography.titleSmall.copy(
                                fontWeight = FontWeight.SemiBold,
                                fontSize = 12.5.sp
                            ),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            color = MaterialTheme.colorScheme.onSurface,
                            modifier = Modifier.testTag("inline_audio_track_title")
                        )
                        Text(
                            text = effectiveArtist,
                            style = MaterialTheme.typography.bodySmall.copy(
                                fontSize = 10.5.sp,
                                fontWeight = FontWeight.Normal
                            ),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.75f),
                            modifier = Modifier.testTag("inline_audio_track_artist")
                        )
                    }
                }

                // Header Action Buttons: WAV Save, Share Audio, Recent History Overlay Trigger & Sleep Status
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(0.dp)
                ) {
                    val hasExportableAudio = !audioUri.isNullOrBlank() || onSaveWav != null || onShareAudio != null
                    if (hasExportableAudio) {
                        IconButton(
                            onClick = {
                                val resolvedUri = audioUri.orEmpty()
                                if (onSaveWav != null) {
                                    onSaveWav(resolvedUri)
                                } else if (resolvedUri.isNotBlank() && createWavDocumentLauncher != null) {
                                    pendingExportSourceUri = resolvedUri
                                    val suggestedName = NeuralVoiceAudioConverter.suggestExportFileName(
                                        trackTitle = effectiveTitle,
                                        voiceProfile = cachedConversionMeta?.voiceProfile
                                    )
                                    createWavDocumentLauncher.launch(suggestedName)
                                }
                            },
                            modifier = Modifier
                                .testTag("inline_audio_save_wav_button")
                                .minimumInteractiveComponentSize()
                                .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                .pointerHoverIcon(PointerIcon.Hand)
                        ) {
                            Icon(
                                imageVector = Icons.Default.Download,
                                contentDescription = stringResource(R.string.inline_audio_save_wav_desc),
                                tint = accentColor,
                                modifier = Modifier.size(18.dp)
                            )
                        }

                        IconButton(
                            onClick = {
                                val resolvedUri = audioUri.orEmpty()
                                if (onShareAudio != null) {
                                    onShareAudio(resolvedUri)
                                } else if (resolvedUri.isNotBlank()) {
                                    val shared = NeuralVoiceAudioConverter.shareWavAudioTrack(
                                        context = context,
                                        sourceAudioUriString = resolvedUri,
                                        trackTitle = effectiveTitle
                                    )
                                    if (!shared) {
                                        Toast.makeText(
                                            context,
                                            "Unable to open share menu for audio track",
                                            Toast.LENGTH_SHORT
                                        ).show()
                                    }
                                }
                            },
                            modifier = Modifier
                                .testTag("inline_audio_share_button")
                                .minimumInteractiveComponentSize()
                                .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                .pointerHoverIcon(PointerIcon.Hand)
                        ) {
                            Icon(
                                imageVector = Icons.Default.Share,
                                contentDescription = stringResource(R.string.inline_audio_share_desc),
                                tint = accentColor,
                                modifier = Modifier.size(18.dp)
                            )
                        }
                    }

                    // Recent History Button with anchored DropdownMenu (Last 5 played tracks)
                    Box {
                        IconButton(
                            onClick = { showHistoryMenu = true },
                            modifier = Modifier
                                .testTag("inline_audio_history_button")
                                .minimumInteractiveComponentSize()
                                .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                .pointerHoverIcon(PointerIcon.Hand)
                        ) {
                            Icon(
                                imageVector = Icons.Default.History,
                                contentDescription = "Recent audio history",
                                tint = if (recentHistory.isNotEmpty()) accentColor else MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.7f),
                                modifier = Modifier.size(18.dp)
                            )
                        }

                        DropdownMenu(
                            expanded = showHistoryMenu,
                            onDismissRequest = { showHistoryMenu = false },
                            modifier = Modifier
                                .widthIn(min = 220.dp, max = 280.dp)
                                .testTag("inline_audio_history_menu")
                        ) {
                            Text(
                                text = "Recent Tracks (Last 5)",
                                style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
                                color = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.padding(horizontal = 14.dp, vertical = 6.dp)
                            )
                            HorizontalDivider()

                            if (recentHistory.isEmpty()) {
                                DropdownMenuItem(
                                    text = {
                                        Text(
                                            text = "No previous tracks yet",
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                    },
                                    onClick = { showHistoryMenu = false },
                                    enabled = false
                                )
                            } else {
                                recentHistory.take(5).forEachIndexed { index, item ->
                                    DropdownMenuItem(
                                        text = {
                                            Column {
                                                Text(
                                                    text = "${index + 1}. ${item.title}",
                                                    style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.Medium),
                                                    maxLines = 1,
                                                    overflow = TextOverflow.Ellipsis
                                                )
                                                Text(
                                                    text = item.artist,
                                                    style = MaterialTheme.typography.labelSmall.copy(fontSize = 10.sp),
                                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                                )
                                            }
                                        },
                                        leadingIcon = {
                                            Icon(
                                                imageVector = Icons.Default.PlayArrow,
                                                contentDescription = null,
                                                tint = accentColor,
                                                modifier = Modifier.size(18.dp)
                                            )
                                        },
                                        onClick = {
                                            showHistoryMenu = false
                                            onSelectHistoryTrack?.invoke(item)
                                        },
                                        modifier = Modifier.testTag("inline_audio_history_item_${item.messageId}")
                                    )
                                }
                            }
                        }
                    }

                    // Sleep timer status tag if active
                    if (remainingSleepSeconds > 0) {
                        Surface(
                            shape = RoundedCornerShape(10.dp),
                            color = accentColor.copy(alpha = 0.15f)
                        ) {
                            Text(
                                text = "🌙 ${remainingSleepSeconds / 60}:${(remainingSleepSeconds % 60).toString().padStart(2, '0')}",
                                style = MaterialTheme.typography.labelSmall.copy(
                                    fontSize = 10.sp,
                                    fontFamily = FontFamily.Monospace,
                                    fontWeight = FontWeight.Bold
                                ),
                                color = accentColor,
                                modifier = Modifier
                                    .padding(horizontal = 6.dp, vertical = 2.dp)
                                    .testTag("inline_audio_sleep_timer_status")
                            )
                        }
                    }
                }
            }

            // Real-Time Animated Equalizer Waveform with Accent Glow
            // Placed between the metadata header and the seek bar controls
            // Tapping opens the Equalizer Customization Dialog
            val targetBarMax = (22f * localSensitivity).coerceIn(5f, 30f)
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(26.dp)
                    .padding(horizontal = 4.dp, vertical = 2.dp)
                    .pointerHoverIcon(PointerIcon.Hand)
                    .clickable { showEqualizerSettings = true }
                    .testTag("inline_audio_equalizer_waveform"),
                contentAlignment = Alignment.Center
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    val barCount = 24
                    repeat(barCount) { index ->
                        val animatedHeight by infiniteTransition.animateFloat(
                            initialValue = 3f,
                            targetValue = targetBarMax,
                            animationSpec = infiniteRepeatable(
                                animation = tween(
                                    durationMillis = 320 + (index % 5) * 110,
                                    delayMillis = (index % 4) * 45,
                                    easing = FastOutSlowInEasing
                                ),
                                repeatMode = RepeatMode.Reverse
                            ),
                            label = "waveform_bar_$index"
                        )

                        // When isPlaying is false, gracefully rest at a subtle 3dp baseline
                        val currentHeight = if (isPlaying) animatedHeight.dp else 3.dp

                        Box(
                            modifier = Modifier
                                .width(3.dp)
                                .height(currentHeight)
                                .background(
                                    brush = equalizerBrush,
                                    shape = RoundedCornerShape(1.5.dp)
                                )
                        )
                    }
                }
            }

            // Controls Row: Skip Back 10s, Play/Pause, Skip Forward 10s, Scrubbing Seek Bar, Equalizer, Sleep Timer
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                // 10-Second Skip Backward Button
                IconButton(
                    onClick = handleSkipBackward,
                    modifier = Modifier
                        .size(36.dp)
                        .pointerHoverIcon(PointerIcon.Hand)
                        .testTag("inline_audio_skip_back_button")
                ) {
                    Icon(
                        imageVector = Icons.Default.Replay10,
                        contentDescription = "Rewind 10 seconds",
                        tint = accentColor,
                        modifier = Modifier.size(22.dp)
                    )
                }

                // Play / Pause with pulsing halo
                Box(contentAlignment = Alignment.Center, modifier = Modifier.size(38.dp)) {
                    if (isPlaying) {
                        Box(
                            modifier = Modifier
                                .size(32.dp)
                                .graphicsLayer {
                                    scaleX = haloScale
                                    scaleY = haloScale
                                    alpha = haloAlpha
                                }
                                .background(accentColor.copy(alpha = 0.4f), CircleShape)
                        )
                    }
                    IconButton(
                        onClick = onTogglePlay,
                        modifier = Modifier
                            .size(36.dp)
                            .pointerHoverIcon(PointerIcon.Hand)
                            .testTag("inline_audio_play_pause_button")
                    ) {
                        Icon(
                            imageVector = if (isPlaying) Icons.Default.Pause else Icons.Default.PlayArrow,
                            contentDescription = if (isPlaying) "Pause" else "Play",
                            tint = accentColor,
                            modifier = Modifier.size(24.dp)
                        )
                    }
                }

                // 10-Second Skip Forward Button
                IconButton(
                    onClick = handleSkipForward,
                    modifier = Modifier
                        .size(36.dp)
                        .pointerHoverIcon(PointerIcon.Hand)
                        .testTag("inline_audio_skip_forward_button")
                ) {
                    Icon(
                        imageVector = Icons.Default.Forward10,
                        contentDescription = "Skip forward 10 seconds",
                        tint = accentColor,
                        modifier = Modifier.size(22.dp)
                    )
                }

                // Interactive Scrubbing Seek Bar (Note 20 S-Pen & Touch friendly)
                Slider(
                    value = displayProgress.coerceIn(0f, 1f),
                    onValueChange = {
                        isScrubbing = true
                        scrubProgress = it
                    },
                    onValueChangeFinished = {
                        onSeek(scrubProgress)
                        isScrubbing = false
                    },
                    modifier = Modifier
                        .weight(1f)
                        .height(28.dp)
                        .pointerHoverIcon(PointerIcon.Hand)
                        .testTag("inline_audio_progress_slider"),
                    colors = SliderDefaults.colors(
                        thumbColor = accentColor,
                        activeTrackColor = accentColor,
                        inactiveTrackColor = accentColor.copy(alpha = 0.2f)
                    )
                )

                // 3-Bar Static Equalizer Icon Indicator
                Row(
                    modifier = Modifier
                        .width(14.dp)
                        .height(16.dp)
                        .padding(horizontal = 1.dp),
                    horizontalArrangement = Arrangement.spacedBy(2.dp),
                    verticalAlignment = Alignment.Bottom
                ) {
                    repeat(3) { index ->
                        val barHeight by infiniteTransition.animateFloat(
                            initialValue = 3f,
                            targetValue = 14f,
                            animationSpec = infiniteRepeatable(
                                animation = tween(300 + index * 150, easing = FastOutSlowInEasing),
                                repeatMode = RepeatMode.Reverse
                            ),
                            label = "bar_$index"
                        )
                        Box(
                            modifier = Modifier
                                .width(3.dp)
                                .height(if (isPlaying) barHeight.dp else 3.dp)
                                .background(accentColor, RoundedCornerShape(1.dp))
                        )
                    }
                }

                // Sleep Timer Button with Dropdown Menu
                Box {
                    IconButton(
                        onClick = { showSleepTimerMenu = true },
                        modifier = Modifier
                            .size(34.dp)
                            .pointerHoverIcon(PointerIcon.Hand)
                            .testTag("inline_audio_sleep_timer_button")
                    ) {
                        Icon(
                            imageVector = if (remainingSleepSeconds > 0) Icons.Default.Bedtime else Icons.Default.Timer,
                            contentDescription = "Sleep timer",
                            tint = if (remainingSleepSeconds > 0) accentColor else MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.75f),
                            modifier = Modifier.size(20.dp)
                        )
                    }

                    DropdownMenu(
                        expanded = showSleepTimerMenu,
                        onDismissRequest = { showSleepTimerMenu = false },
                        modifier = Modifier.testTag("inline_audio_sleep_timer_menu")
                    ) {
                        if (remainingSleepSeconds > 0) {
                            DropdownMenuItem(
                                text = {
                                    Text(
                                        text = "Turn off timer (${remainingSleepSeconds / 60}:${(remainingSleepSeconds % 60).toString().padStart(2, '0')})",
                                        color = MaterialTheme.colorScheme.error,
                                        fontWeight = FontWeight.Medium
                                    )
                                },
                                leadingIcon = {
                                    Icon(Icons.Default.Close, contentDescription = null, tint = MaterialTheme.colorScheme.error)
                                },
                                onClick = {
                                    remainingSleepSeconds = 0
                                    onSetSleepTimer?.invoke(null)
                                    showSleepTimerMenu = false
                                    Toast.makeText(context, "Sleep timer turned off", Toast.LENGTH_SHORT).show()
                                },
                                modifier = Modifier.testTag("inline_audio_sleep_timer_option_off")
                            )
                            HorizontalDivider()
                        }

                        listOf(15, 30, 45, 60).forEach { minutes ->
                            DropdownMenuItem(
                                text = { Text("$minutes minutes") },
                                leadingIcon = {
                                    Icon(
                                        imageVector = Icons.Default.Bedtime,
                                        contentDescription = null,
                                        tint = if (remainingSleepSeconds in ((minutes - 1) * 60 + 1)..(minutes * 60)) accentColor else MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                },
                                trailingIcon = if (remainingSleepSeconds in ((minutes - 1) * 60 + 1)..(minutes * 60)) {
                                    {
                                        Icon(Icons.Default.Check, contentDescription = null, tint = accentColor, modifier = Modifier.size(16.dp))
                                    }
                                } else null,
                                onClick = {
                                    remainingSleepSeconds = minutes * 60
                                    onSetSleepTimer?.invoke(minutes)
                                    showSleepTimerMenu = false
                                    Toast.makeText(context, "Sleep timer set for $minutes minutes", Toast.LENGTH_SHORT).show()
                                },
                                modifier = Modifier.testTag("inline_audio_sleep_timer_option_${minutes}m")
                            )
                        }
                    }
                }
            }

            // Bottom row: Speed Dropdown Menu, Speed Slider, Mute Button, and Timestamps
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 4.dp, start = 2.dp, end = 2.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                // Playback Speed controls with Dropdown Menu + Slider + Mute Button
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    modifier = Modifier.weight(1f, fill = false)
                ) {
                    // Playback speed dropdown button
                    Box {
                        OutlinedButton(
                            onClick = { speedMenuExpanded = true },
                            modifier = Modifier
                                .height(28.dp)
                                .pointerHoverIcon(PointerIcon.Hand)
                                .testTag("inline_audio_speed_dropdown_button"),
                            contentPadding = PaddingValues(horizontal = 6.dp, vertical = 2.dp),
                            shape = RoundedCornerShape(14.dp),
                            colors = ButtonDefaults.outlinedButtonColors(
                                contentColor = accentColor
                            ),
                            border = BorderStroke(1.dp, accentColor.copy(alpha = 0.5f))
                        ) {
                            Text(
                                text = "${"%.2f".format(playbackSpeed).trimEnd('0').trimEnd('.')}x",
                                style = MaterialTheme.typography.labelSmall.copy(
                                    fontWeight = FontWeight.Bold,
                                    fontSize = 11.sp
                                )
                            )
                            Spacer(modifier = Modifier.width(2.dp))
                            Icon(
                                imageVector = Icons.Default.ArrowDropDown,
                                contentDescription = "Select playback speed",
                                tint = accentColor,
                                modifier = Modifier.size(16.dp)
                            )
                        }

                        DropdownMenu(
                            expanded = speedMenuExpanded,
                            onDismissRequest = { speedMenuExpanded = false },
                            modifier = Modifier.testTag("inline_audio_speed_dropdown_menu")
                        ) {
                            speedPresets.forEach { speed ->
                                val isSelected = kotlin.math.abs(playbackSpeed - speed) < 0.05f
                                DropdownMenuItem(
                                    text = {
                                        Text(
                                            text = "${speed}x" + if (speed == 1.0f) " (Normal)" else "",
                                            fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Normal,
                                            color = if (isSelected) accentColor else MaterialTheme.colorScheme.onSurface
                                        )
                                    },
                                    trailingIcon = if (isSelected) {
                                        {
                                            Icon(
                                                imageVector = Icons.Default.Check,
                                                contentDescription = null,
                                                tint = accentColor,
                                                modifier = Modifier.size(16.dp)
                                            )
                                        }
                                    } else null,
                                    onClick = {
                                        onSpeedChange(speed)
                                        speedMenuExpanded = false
                                    },
                                    modifier = Modifier.testTag("inline_audio_speed_option_${speed}x")
                                )
                            }
                        }
                    }

                    // Playback speed slider for fine-grained continuous adjustment
                    Slider(
                        value = playbackSpeed,
                        onValueChange = onSpeedChange,
                        valueRange = 0.5f..2.0f,
                        steps = 5, // 0.5, 0.75, 1.0, 1.25, 1.5, 1.75, 2.0
                        modifier = Modifier
                            .widthIn(min = 60.dp, max = 110.dp)
                            .height(20.dp)
                            .pointerHoverIcon(PointerIcon.Hand)
                            .testTag("inline_audio_speed_slider"),
                        colors = SliderDefaults.colors(
                            thumbColor = accentColor,
                            activeTrackColor = accentColor.copy(alpha = 0.6f),
                            inactiveTrackColor = accentColor.copy(alpha = 0.15f)
                        )
                    )

                    // Mute / Unmute Volume Toggle Button placed next to the playback speed controls
                    IconButton(
                        onClick = onToggleMute,
                        modifier = Modifier
                            .size(32.dp)
                            .pointerHoverIcon(PointerIcon.Hand)
                            .testTag("inline_audio_speed_row_mute_button")
                            .testTag("inline_audio_mute_toggle_button")
                    ) {
                        Icon(
                            imageVector = if (isMuted) Icons.AutoMirrored.Filled.VolumeOff else Icons.AutoMirrored.Filled.VolumeUp,
                            contentDescription = if (isMuted) "Unmute audio" else "Mute audio",
                            tint = if (isMuted) MaterialTheme.colorScheme.error else accentColor,
                            modifier = Modifier.size(18.dp)
                        )
                    }
                }

                // Playback Timestamp display
                Text(
                    text = formattedTime,
                    style = MaterialTheme.typography.labelSmall.copy(
                        fontSize = 10.sp,
                        fontFamily = FontFamily.Monospace,
                        fontWeight = FontWeight.Medium
                    ),
                    color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.85f),
                    modifier = Modifier.testTag("inline_audio_timestamp_text")
                )
            }
        }
    }

    // Equalizer Customization Dialog
    if (showEqualizerSettings) {
        AlertDialog(
            onDismissRequest = { showEqualizerSettings = false },
            title = {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Icon(
                        imageVector = Icons.Default.Tune,
                        contentDescription = null,
                        tint = accentColor
                    )
                    Text("Equalizer Customization", style = MaterialTheme.typography.titleMedium)
                }
            },
            text = {
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(16.dp)
                ) {
                    Text(
                        text = "Customize the color scheme and dynamic sensitivity of the animated waveform.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )

                    // Live Waveform Mini Preview
                    Surface(
                        shape = RoundedCornerShape(8.dp),
                        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.35f),
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(36.dp)
                            .padding(vertical = 4.dp)
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxSize()
                                .padding(horizontal = 8.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            val previewColors = when (localPalette) {
                                EqualizerPalette.ACCENT -> listOf(accentColor, accentColor.copy(alpha = 0.3f))
                                else -> localPalette.colors.map { Color(it) }
                            }
                            val previewBrush = Brush.verticalGradient(previewColors)
                            repeat(16) { idx ->
                                val barH = (6f + ((idx * 3) % 18) * localSensitivity).coerceIn(4f, 26f)
                                Box(
                                    modifier = Modifier
                                        .width(3.dp)
                                        .height(barH.dp)
                                        .background(previewBrush, RoundedCornerShape(1.dp))
                                )
                            }
                        }
                    }

                    // Color Palette Selector
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(
                            text = "Color Scheme",
                            style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold)
                        )
                        LazyRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            contentPadding = PaddingValues(vertical = 2.dp)
                        ) {
                            items(EqualizerPalette.values()) { palette ->
                                FilterChip(
                                    selected = localPalette == palette,
                                    onClick = { localPalette = palette },
                                    label = { Text(palette.displayName, fontSize = 11.sp) },
                                    leadingIcon = if (localPalette == palette) {
                                        { Icon(Icons.Default.Check, contentDescription = null, modifier = Modifier.size(14.dp)) }
                                    } else null,
                                    modifier = Modifier.testTag("equalizer_palette_chip_${palette.name.lowercase()}")
                                )
                            }
                        }
                    }

                    // Sensitivity Slider
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = "Frequency Sensitivity",
                                style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold)
                            )
                            Text(
                                text = "${"%.2f".format(localSensitivity)}x",
                                style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                                color = accentColor
                            )
                        }

                        Slider(
                            value = localSensitivity,
                            onValueChange = { localSensitivity = it },
                            valueRange = 0.5f..2.0f,
                            steps = 5,
                            modifier = Modifier.testTag("equalizer_sensitivity_slider"),
                            colors = SliderDefaults.colors(
                                thumbColor = accentColor,
                                activeTrackColor = accentColor
                            )
                        )
                    }
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        onEqualizerSettingsChange?.invoke(localPalette, localSensitivity)
                        showEqualizerSettings = false
                        Toast.makeText(context, "Equalizer settings saved", Toast.LENGTH_SHORT).show()
                    },
                    modifier = Modifier.testTag("equalizer_settings_save_button")
                ) {
                    Text("Save & Apply")
                }
            },
            dismissButton = {
                TextButton(
                    onClick = { showEqualizerSettings = false },
                    modifier = Modifier.testTag("equalizer_settings_cancel_button")
                ) {
                    Text("Cancel")
                }
            }
        )
    }
}
