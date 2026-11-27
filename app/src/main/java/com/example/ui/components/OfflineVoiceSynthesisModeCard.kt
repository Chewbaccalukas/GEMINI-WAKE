package com.example.ui.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Bolt
import androidx.compose.material.icons.filled.CloudDone
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.voice.OfflineVoicePreCacheState
import com.example.voice.OfflineVoicePreCacheStatus
import com.example.voice.OfflineVoicePreCacheWorker

/**
 * Material 3 Settings component allowing the user to switch between `'Online Neural'`
 * and `'Pre-Cached Offline'` voice synthesis modes via a Material 3 [Switch], displaying
 * live WorkManager pre-caching progress whenever `'Pre-Cached Offline'` mode is selected.
 */
@Composable
fun OfflineVoiceSynthesisModeCard(
    isOfflineModeSelected: Boolean,
    onToggleOfflineMode: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
    preCacheStateOverride: OfflineVoicePreCacheState? = null,
    onTriggerPreCacheNow: (() -> Unit)? = null
) {
    val context = LocalContext.current
    val observedState by OfflineVoicePreCacheWorker.preCacheState.collectAsState()
    val preCacheState = preCacheStateOverride ?: observedState

    LaunchedEffect(context, isOfflineModeSelected) {
        if (preCacheStateOverride == null) {
            OfflineVoicePreCacheWorker.refreshCachedStatus(context)
        }
    }

    val containerColor = if (isOfflineModeSelected) {
        MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.42f)
    } else {
        MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f)
    }
    val borderColor = if (isOfflineModeSelected) {
        MaterialTheme.colorScheme.secondary.copy(alpha = 0.55f)
    } else {
        MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f)
    }

    Surface(
        shape = RoundedCornerShape(14.dp),
        color = containerColor,
        border = BorderStroke(1.dp, borderColor),
        modifier = modifier
            .fillMaxWidth()
            .testTag("settings_voice_synthesis_mode_card")
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .defaultMinSize(minHeight = 48.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.weight(1f)
                ) {
                    Icon(
                        imageVector = if (isOfflineModeSelected) {
                            Icons.Default.Bolt
                        } else {
                            Icons.Default.CloudDone
                        },
                        contentDescription = null,
                        tint = if (isOfflineModeSelected) {
                            MaterialTheme.colorScheme.secondary
                        } else {
                            MaterialTheme.colorScheme.primary
                        },
                        modifier = Modifier.size(22.dp)
                    )
                    Spacer(modifier = Modifier.width(10.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = stringResource(R.string.voice_synthesis_mode_title),
                            style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold)
                        )
                        Text(
                            text = if (isOfflineModeSelected) {
                                stringResource(R.string.voice_synthesis_mode_offline_label)
                            } else {
                                stringResource(R.string.voice_synthesis_mode_online_label)
                            },
                            style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                            color = if (isOfflineModeSelected) {
                                MaterialTheme.colorScheme.secondary
                            } else {
                                MaterialTheme.colorScheme.primary
                            },
                            modifier = Modifier.testTag("settings_voice_synthesis_mode_status_badge")
                        )
                    }
                }

                Spacer(modifier = Modifier.width(8.dp))

                val switchDesc = if (isOfflineModeSelected) {
                    "Switch voice synthesis from Pre-Cached Offline to Online Neural"
                } else {
                    "Switch voice synthesis from Online Neural to Pre-Cached Offline"
                }
                Switch(
                    checked = isOfflineModeSelected,
                    onCheckedChange = onToggleOfflineMode,
                    modifier = Modifier
                        .minimumInteractiveComponentSize()
                        .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                        .semantics { contentDescription = switchDesc }
                        .testTag("settings_voice_synthesis_mode_switch")
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = if (isOfflineModeSelected) {
                        stringResource(R.string.voice_synthesis_mode_offline_desc)
                    } else {
                        stringResource(R.string.voice_synthesis_mode_online_desc)
                    },
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.weight(1f)
                )
            }

            AnimatedVisibility(
                visible = isOfflineModeSelected,
                enter = fadeIn() + expandVertically(),
                exit = fadeOut() + shrinkVertically()
            ) {
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = MaterialTheme.colorScheme.surface,
                    border = BorderStroke(
                        1.dp,
                        MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.65f)
                    ),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("settings_offline_voice_precache_progress_container")
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier.weight(1f)
                            ) {
                                Icon(
                                    imageVector = when (preCacheState.status) {
                                        OfflineVoicePreCacheStatus.COMPLETED -> Icons.Default.CloudDone
                                        OfflineVoicePreCacheStatus.CACHING -> Icons.Default.Download
                                        else -> Icons.Default.Bolt
                                    },
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier.size(18.dp)
                                )
                                Spacer(modifier = Modifier.width(6.dp))
                                Text(
                                    text = preCacheState.activeModelTitle.ifBlank {
                                        "Offline Voice Models (${preCacheState.cachedCount}/${preCacheState.totalCount})"
                                    },
                                    style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                            Text(
                                text = "${preCacheState.progressPercent}% (${preCacheState.cachedCount}/${preCacheState.totalCount})",
                                style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
                                color = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.testTag("settings_offline_voice_precache_percent_text")
                            )
                        }

                        LinearProgressIndicator(
                            progress = { preCacheState.progressFraction.coerceIn(0f, 1f) },
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(8.dp)
                                .clip(RoundedCornerShape(999.dp))
                                .testTag("settings_offline_voice_precache_progress_bar")
                        )

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = when (preCacheState.status) {
                                    OfflineVoicePreCacheStatus.CACHING ->
                                        "Background WorkManager caching neural voice packs…"
                                    OfflineVoicePreCacheStatus.COMPLETED ->
                                        "Ready for zero-network offline speech synthesis"
                                    OfflineVoicePreCacheStatus.ERROR ->
                                        preCacheState.errorMessage ?: "Retry pre-caching offline models"
                                    OfflineVoicePreCacheStatus.IDLE ->
                                        "Tap Re-Cache to pre-load missing offline models"
                                },
                                style = MaterialTheme.typography.labelSmall,
                                color = if (preCacheState.status == OfflineVoicePreCacheStatus.ERROR) {
                                    MaterialTheme.colorScheme.error
                                } else {
                                    MaterialTheme.colorScheme.onSurfaceVariant
                                },
                                modifier = Modifier.weight(1f)
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            FilledTonalButton(
                                onClick = {
                                    if (onTriggerPreCacheNow != null) {
                                        onTriggerPreCacheNow()
                                    } else {
                                        OfflineVoicePreCacheWorker.enqueuePreCacheOnBootOrStart(
                                            context = context,
                                            replaceIfRunning = true
                                        )
                                    }
                                },
                                modifier = Modifier
                                    .defaultMinSize(minHeight = 48.dp)
                                    .minimumInteractiveComponentSize()
                                    .testTag("settings_offline_voice_precache_trigger_button")
                            ) {
                                Icon(
                                    imageVector = Icons.Default.Refresh,
                                    contentDescription = "Re-cache offline voice models",
                                    modifier = Modifier.size(16.dp)
                                )
                                Spacer(modifier = Modifier.width(4.dp))
                                Text(
                                    text = stringResource(R.string.voice_synthesis_precache_button),
                                    style = MaterialTheme.typography.labelSmall,
                                    maxLines = 1
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}
