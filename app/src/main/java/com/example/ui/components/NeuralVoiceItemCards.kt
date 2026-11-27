package com.example.ui.components

import android.speech.tts.Voice
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.CloudDone
import androidx.compose.material.icons.filled.CloudDownload
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.Language
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.voice.CloudNeuralVoicePackDescriptor
import com.example.voice.TtsVoiceOptionUi
import com.example.voice.VoicePackDownloadState
import com.example.voice.VoicePackInstallPhase
import java.util.Locale

enum class NeuralVoiceFilterMode(val labelResId: Int, val chipTag: String) {
    ALL(R.string.neural_voices_filter_all, "neural_voices_filter_all"),
    INSTALLED(R.string.neural_voices_filter_installed, "neural_voices_filter_installed"),
    DOWNLOADABLE(R.string.neural_voices_filter_downloadable, "neural_voices_filter_downloadable"),
    NEURAL_HQ(R.string.neural_voices_filter_neural_hq, "neural_voices_filter_neural_hq"),
    LOCAL_OFFLINE(R.string.neural_voices_filter_local, "neural_voices_filter_local"),
    CLOUD_STREAM(R.string.neural_voices_filter_cloud, "neural_voices_filter_cloud")
}

private fun formatQualityTierLabel(quality: Int): String = when {
    quality >= Voice.QUALITY_VERY_HIGH -> "Studio Ultra HQ"
    quality >= Voice.QUALITY_HIGH -> "Neural High"
    quality >= Voice.QUALITY_NORMAL -> "Standard"
    else -> "Compact"
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SystemNeuralVoiceItemCard(
    voice: TtsVoiceOptionUi,
    isSelected: Boolean,
    onSelectVoice: (TtsVoiceOptionUi) -> Unit,
    onPreviewVoice: (TtsVoiceOptionUi) -> Unit,
    onInstallMissingData: (TtsVoiceOptionUi) -> Unit,
    modifier: Modifier = Modifier
) {
    var isHovered by remember { mutableStateOf(false) }

    Card(
        modifier = modifier
            .fillMaxWidth()
            .pointerInput(voice.name) {
                awaitPointerEventScope {
                    while (true) {
                        val event = awaitPointerEvent()
                        when (event.type) {
                            PointerEventType.Enter -> isHovered = true
                            PointerEventType.Exit -> isHovered = false
                            else -> Unit
                        }
                    }
                }
            }
            .testTag("neural_voice_item_${voice.name}"),
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(
            containerColor = when {
                isSelected -> MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.45f)
                isHovered -> MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.35f)
                else -> MaterialTheme.colorScheme.surfaceContainerLow
            }
        ),
        border = BorderStroke(
            width = if (isSelected || isHovered) 1.5.dp else 1.dp,
            color = when {
                isSelected -> MaterialTheme.colorScheme.primary
                isHovered -> MaterialTheme.colorScheme.primary.copy(alpha = 0.65f)
                else -> MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f)
            }
        )
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.weight(1f)
                ) {
                    Box(
                        modifier = Modifier
                            .size(38.dp)
                            .clip(CircleShape)
                            .background(
                                if (isSelected) MaterialTheme.colorScheme.primary.copy(alpha = 0.20f)
                                else MaterialTheme.colorScheme.surfaceContainerHighest
                            ),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = Icons.Default.GraphicEq,
                            contentDescription = null,
                            tint = if (isSelected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(20.dp)
                        )
                    }
                    Spacer(modifier = Modifier.width(10.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = voice.displayLabel,
                            style = MaterialTheme.typography.titleSmall.copy(
                                fontWeight = if (isSelected) FontWeight.Bold else FontWeight.SemiBold
                            ),
                            color = MaterialTheme.colorScheme.onSurface,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            text = voice.name,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }

                Spacer(modifier = Modifier.width(8.dp))
                val statusLabel = when {
                    isSelected -> stringResource(R.string.neural_voices_badge_active)
                    voice.isInstalled -> stringResource(R.string.neural_voices_badge_installed)
                    else -> stringResource(R.string.neural_voices_badge_pack_needed)
                }
                val statusColor = when {
                    isSelected -> MaterialTheme.colorScheme.primary
                    voice.isInstalled -> Color(0xFF10B981)
                    else -> Color(0xFFF59E0B)
                }
                Surface(
                    shape = RoundedCornerShape(999.dp),
                    color = statusColor.copy(alpha = 0.16f)
                ) {
                    Text(
                        text = statusLabel,
                        style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
                        color = statusColor,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
                    )
                }
            }

            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                VoiceMetadataPill(
                    text = voice.localeTag.ifBlank { "en-US" }
                )
                VoiceMetadataPill(
                    text = formatQualityTierLabel(voice.quality)
                )
                VoiceMetadataPill(
                    text = if (voice.isNetworkRequired) "Cloud Neural" else "Offline Local"
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.End,
                verticalAlignment = Alignment.CenterVertically
            ) {
                if (voice.isInstalled) {
                    IconButton(
                        onClick = { onPreviewVoice(voice) },
                        modifier = Modifier
                            .minimumInteractiveComponentSize()
                            .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                            .testTag("neural_voice_preview_${voice.name}")
                    ) {
                        Icon(
                            imageVector = Icons.Default.PlayArrow,
                            contentDescription = stringResource(R.string.neural_voices_action_preview_desc, voice.displayLabel),
                            tint = MaterialTheme.colorScheme.primary
                        )
                    }
                    Spacer(modifier = Modifier.width(6.dp))
                    FilledTonalButton(
                        onClick = { onSelectVoice(voice) },
                        shape = RoundedCornerShape(12.dp),
                        colors = if (isSelected) {
                            ButtonDefaults.filledTonalButtonColors(
                                containerColor = MaterialTheme.colorScheme.primary,
                                contentColor = MaterialTheme.colorScheme.onPrimary
                            )
                        } else {
                            ButtonDefaults.filledTonalButtonColors()
                        },
                        modifier = Modifier
                            .minimumInteractiveComponentSize()
                            .defaultMinSize(minHeight = 48.dp)
                            .testTag("neural_voice_select_${voice.name}")
                    ) {
                        Icon(
                            imageVector = Icons.Default.CheckCircle,
                            contentDescription = null,
                            modifier = Modifier.size(16.dp)
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            text = if (isSelected) {
                                stringResource(R.string.neural_voices_action_selected)
                            } else {
                                stringResource(R.string.neural_voices_action_use_voice)
                            },
                            style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold)
                        )
                    }
                } else {
                    OutlinedButton(
                        onClick = { onInstallMissingData(voice) },
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier
                            .minimumInteractiveComponentSize()
                            .defaultMinSize(minHeight = 48.dp)
                            .testTag("neural_voice_install_${voice.name}")
                    ) {
                        Icon(
                            imageVector = Icons.Default.Download,
                            contentDescription = null,
                            modifier = Modifier.size(16.dp)
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            text = stringResource(R.string.neural_voices_action_install_engine),
                            style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold)
                        )
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun DownloadableNeuralVoicePackCard(
    pack: CloudNeuralVoicePackDescriptor,
    downloadState: VoicePackDownloadState,
    isSystemInstalled: Boolean,
    isActiveSelected: Boolean,
    onDownloadPack: (CloudNeuralVoicePackDescriptor) -> Unit,
    onActivatePack: (CloudNeuralVoicePackDescriptor) -> Unit,
    onPreviewPack: (CloudNeuralVoicePackDescriptor) -> Unit,
    onLaunchSystemInstaller: (CloudNeuralVoicePackDescriptor) -> Unit,
    onRemovePack: (CloudNeuralVoicePackDescriptor) -> Unit,
    isSyncAvailable: Boolean = false,
    modifier: Modifier = Modifier
) {
    var isHovered by remember { mutableStateOf(false) }
    val isDownloadedLocally = downloadState.phase == VoicePackInstallPhase.DOWNLOADED
    val isDownloading = downloadState.phase == VoicePackInstallPhase.DOWNLOADING
    val isAvailableToUse = isDownloadedLocally || isSystemInstalled

    Card(
        modifier = modifier
            .fillMaxWidth()
            .pointerInput(pack.voiceId) {
                awaitPointerEventScope {
                    while (true) {
                        val event = awaitPointerEvent()
                        when (event.type) {
                            PointerEventType.Enter -> isHovered = true
                            PointerEventType.Exit -> isHovered = false
                            else -> Unit
                        }
                    }
                }
            }
            .testTag("voice_pack_card_${pack.voiceId}"),
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(
            containerColor = when {
                isActiveSelected -> MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.42f)
                isHovered -> MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.32f)
                else -> MaterialTheme.colorScheme.surfaceContainerLow
            }
        ),
        border = BorderStroke(
            width = if (isActiveSelected || isHovered) 1.5.dp else 1.dp,
            color = when {
                isActiveSelected -> MaterialTheme.colorScheme.primary
                isAvailableToUse -> MaterialTheme.colorScheme.primary.copy(alpha = 0.45f)
                else -> MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f)
            }
        )
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.weight(1f)
                ) {
                    Box(
                        modifier = Modifier
                            .size(38.dp)
                            .clip(CircleShape)
                            .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.15f)),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = if (isAvailableToUse) Icons.Default.CloudDone else Icons.Default.CloudDownload,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(20.dp)
                        )
                    }
                    Spacer(modifier = Modifier.width(10.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = pack.title,
                            style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold),
                            color = MaterialTheme.colorScheme.onSurface,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            text = "${pack.genderOrPersona} • \"${pack.samplePhrase}\"",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }

                if (!isAvailableToUse && isSyncAvailable) {
                    Surface(
                        shape = RoundedCornerShape(999.dp),
                        color = Color(0xFF0EA5E9).copy(alpha = 0.16f),
                        border = BorderStroke(1.dp, Color(0xFF0EA5E9).copy(alpha = 0.45f)),
                        modifier = Modifier.testTag("voice_pack_sync_available_${pack.voiceId}")
                    ) {
                        Text(
                            text = stringResource(R.string.voice_pack_sync_badge),
                            style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
                            color = Color(0xFF0284C7),
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                        )
                    }
                } else if (isDownloadedLocally) {
                    IconButton(
                        onClick = { onRemovePack(pack) },
                        modifier = Modifier
                            .minimumInteractiveComponentSize()
                            .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                            .testTag("voice_pack_remove_${pack.voiceId}")
                    ) {
                        Icon(
                            imageVector = Icons.Default.Delete,
                            contentDescription = stringResource(R.string.neural_voices_action_remove_pack_desc, pack.title),
                            tint = MaterialTheme.colorScheme.error
                        )
                    }
                }
            }

            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                VoiceMetadataPill(text = pack.localeLabel)
                VoiceMetadataPill(text = pack.architectureLabel)
                VoiceMetadataPill(
                    text = String.format(Locale.US, "~%.1f MB Pack", pack.estimatedSizeMb)
                )
                if (isSystemInstalled) {
                    VoiceMetadataPill(text = "System TTS Ready")
                } else if (isDownloadedLocally) {
                    VoiceMetadataPill(text = "Cached Locally")
                }
            }

            if (isDownloading) {
                LinearProgressIndicator(
                    progress = { downloadState.progressFraction.coerceIn(0.05f, 1f) },
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("voice_pack_progress_${pack.voiceId}")
                )
            }

            if (!downloadState.errorMessage.isNullOrBlank()) {
                Text(
                    text = downloadState.errorMessage,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.error
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                OutlinedButton(
                    onClick = { onLaunchSystemInstaller(pack) },
                    shape = RoundedCornerShape(12.dp),
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                    modifier = Modifier
                        .minimumInteractiveComponentSize()
                        .defaultMinSize(minHeight = 48.dp)
                        .testTag("voice_pack_system_install_${pack.voiceId}")
                ) {
                    Icon(
                        imageVector = Icons.Default.Language,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp)
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(
                        text = stringResource(R.string.neural_voices_action_install_engine),
                        style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold)
                    )
                }

                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    IconButton(
                        onClick = { onPreviewPack(pack) },
                        modifier = Modifier
                            .minimumInteractiveComponentSize()
                            .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                            .testTag("voice_pack_preview_${pack.voiceId}")
                    ) {
                        Icon(
                            imageVector = Icons.Default.PlayArrow,
                            contentDescription = stringResource(R.string.neural_voices_action_preview_desc, pack.title),
                            tint = MaterialTheme.colorScheme.primary
                        )
                    }

                    Button(
                        onClick = {
                            if (isAvailableToUse) {
                                onActivatePack(pack)
                            } else {
                                onDownloadPack(pack)
                            }
                        },
                        enabled = !isDownloading,
                        shape = RoundedCornerShape(12.dp),
                        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 8.dp),
                        modifier = Modifier
                            .minimumInteractiveComponentSize()
                            .defaultMinSize(minHeight = 48.dp)
                            .testTag("voice_pack_primary_action_${pack.voiceId}")
                    ) {
                        Icon(
                            imageVector = if (isAvailableToUse) Icons.Default.CheckCircle else Icons.Default.CloudDownload,
                            contentDescription = null,
                            modifier = Modifier.size(16.dp)
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            text = when {
                                isDownloading -> stringResource(R.string.neural_voices_action_downloading)
                                isActiveSelected -> stringResource(R.string.neural_voices_action_selected)
                                isAvailableToUse -> stringResource(R.string.neural_voices_action_use_voice)
                                else -> stringResource(R.string.neural_voices_action_download_pack)
                            },
                            style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold)
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun VoiceMetadataPill(text: String) {
    Surface(
        shape = RoundedCornerShape(8.dp),
        color = MaterialTheme.colorScheme.surfaceContainerHighest.copy(alpha = 0.7f)
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
        )
    }
}
