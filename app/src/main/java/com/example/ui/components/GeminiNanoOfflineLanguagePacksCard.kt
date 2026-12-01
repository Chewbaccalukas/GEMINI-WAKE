package com.example.ui.components

import android.widget.Toast
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Language
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.RecordVoiceOver
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.util.AppSettingsManager
import com.example.util.GeminiProcessingMode
import com.example.voice.OfflineLanguagePackKind
import com.example.voice.OfflineLanguagePackManager
import com.example.voice.OfflineLanguagePackStatus
import com.example.voice.VoicePackInstallPhase
import java.util.Locale
import kotlinx.coroutines.launch

enum class GeminiNanoPackFilterTab(val label: String, val tagSuffix: String) {
    ALL("All", "all"),
    STT("Offline STT", "stt"),
    TTS("Offline TTS", "tts")
}

/**
 * Settings section allowing users to download, inspect, activate, and remove
 * **Offline Speech-to-Text (STT)** and **Offline Text-to-Speech (TTS)** language packs
 * configured for **Gemini Nano / On-Device Offline Mode**.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun GeminiNanoOfflineLanguagePacksCard(
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    LaunchedEffect(context) {
        OfflineLanguagePackManager.syncPersistedPacks(context)
    }

    val packStatuses by OfflineLanguagePackManager.packStatuses.collectAsState()
    val activeLanguageTag by AppSettingsManager.geminiNanoVoiceLanguageTag.collectAsState()
    val processingMode by AppSettingsManager.geminiProcessingMode.collectAsState()
    val isOfflineNanoActive = processingMode == GeminiProcessingMode.OFFLINE

    var selectedFilter by rememberSaveable { mutableStateOf(GeminiNanoPackFilterTab.ALL) }
    var systemCheckMessage by rememberSaveable { mutableStateOf<String?>(null) }

    val orderedStatuses = remember(packStatuses) {
        OfflineLanguagePackManager.SUPPORTED_LANGUAGE_PACKS.map { descriptor ->
            packStatuses[descriptor.languageTag] ?: OfflineLanguagePackStatus(descriptor = descriptor)
        }
    }
    val readySttCount = orderedStatuses.count { it.sttPhase == VoicePackInstallPhase.DOWNLOADED }
    val readyTtsCount = orderedStatuses.count { it.ttsPhase == VoicePackInstallPhase.DOWNLOADED }

    Card(
        modifier = modifier
            .fillMaxWidth()
            .testTag("settings_gemini_nano_language_packs_card"),
        shape = RoundedCornerShape(18.dp),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceContainerLow
        ),
        border = BorderStroke(
            width = 1.dp,
            color = MaterialTheme.colorScheme.primary.copy(alpha = 0.38f)
        )
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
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
                        imageVector = Icons.Default.Language,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(22.dp)
                    )
                    Spacer(modifier = Modifier.width(10.dp))
                    Column {
                        Text(
                            text = stringResource(R.string.gemini_nano_packs_title),
                            style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold)
                        )
                        Text(
                            text = stringResource(R.string.gemini_nano_packs_subtitle),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
                Spacer(modifier = Modifier.width(8.dp))
                Surface(
                    shape = RoundedCornerShape(999.dp),
                    color = if (isOfflineNanoActive) {
                        MaterialTheme.colorScheme.primary
                    } else {
                        MaterialTheme.colorScheme.secondaryContainer
                    },
                    modifier = Modifier.testTag("gemini_nano_packs_mode_badge")
                ) {
                    Text(
                        text = if (isOfflineNanoActive) "Nano Offline ON" else "Nano Standby",
                        style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold),
                        color = if (isOfflineNanoActive) {
                            MaterialTheme.colorScheme.onPrimary
                        } else {
                            MaterialTheme.colorScheme.onSecondaryContainer
                        },
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp)
                    )
                }
            }

            Surface(
                shape = RoundedCornerShape(12.dp),
                color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.28f),
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 8.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "Active Pack: $activeLanguageTag • STT $readySttCount/${orderedStatuses.size} • TTS $readyTtsCount/${orderedStatuses.size}",
                        style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                        color = MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier
                            .weight(1f)
                            .testTag("gemini_nano_packs_summary_text")
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    OutlinedButton(
                        onClick = {
                            val nextMode = if (isOfflineNanoActive) {
                                GeminiProcessingMode.ONLINE
                            } else {
                                GeminiProcessingMode.OFFLINE
                            }
                            AppSettingsManager.setGeminiProcessingMode(context, nextMode)
                        },
                        modifier = Modifier
                            .defaultMinSize(minHeight = 48.dp)
                            .minimumInteractiveComponentSize()
                            .testTag("gemini_nano_toggle_offline_mode_button")
                    ) {
                        Text(
                            text = if (isOfflineNanoActive) "Use Online" else "Enable Nano",
                            style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold)
                        )
                    }
                }
            }

            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                GeminiNanoPackFilterTab.entries.forEach { tab ->
                    FilterChip(
                        selected = selectedFilter == tab,
                        onClick = { selectedFilter = tab },
                        label = { Text(tab.label) },
                        modifier = Modifier
                            .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                            .minimumInteractiveComponentSize()
                            .testTag("gemini_nano_packs_filter_${tab.tagSuffix}")
                    )
                }
                OutlinedButton(
                    onClick = {
                        OfflineLanguagePackManager.checkAndTriggerSystemOfflineSttModelDownload(
                            context = context,
                            languageTag = activeLanguageTag,
                            triggerDownloadIfSupported = true
                        ) { msg ->
                            systemCheckMessage = msg
                        }
                    },
                    modifier = Modifier
                        .defaultMinSize(minHeight = 48.dp)
                        .minimumInteractiveComponentSize()
                        .testTag("gemini_nano_check_os_stt_button")
                ) {
                    Text(stringResource(R.string.gemini_nano_packs_system_stt_button))
                }
                OutlinedButton(
                    onClick = {
                        OfflineLanguagePackManager.launchSystemTtsLanguageInstaller(context)
                    },
                    modifier = Modifier
                        .defaultMinSize(minHeight = 48.dp)
                        .minimumInteractiveComponentSize()
                        .testTag("gemini_nano_system_tts_installer_button")
                ) {
                    Text(stringResource(R.string.gemini_nano_packs_system_tts_button))
                }
            }

            if (!systemCheckMessage.isNullOrBlank()) {
                Text(
                    text = systemCheckMessage!!,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.testTag("gemini_nano_system_check_status")
                )
            }

            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))

            Column(
                verticalArrangement = Arrangement.spacedBy(10.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                orderedStatuses.forEach { status ->
                    val tag = status.descriptor.languageTag
                    val isSelectedForNano = activeLanguageTag.equals(tag, ignoreCase = true)
                    GeminiNanoLanguagePackRow(
                        status = status,
                        filter = selectedFilter,
                        isSelectedForNano = isSelectedForNano,
                        onDownloadStt = {
                            scope.launch {
                                OfflineLanguagePackManager.downloadLanguagePack(
                                    context = context,
                                    languageTag = tag,
                                    kind = OfflineLanguagePackKind.STT
                                )
                            }
                        },
                        onRemoveStt = {
                            scope.launch {
                                OfflineLanguagePackManager.removeLanguagePack(
                                    context = context,
                                    languageTag = tag,
                                    kind = OfflineLanguagePackKind.STT
                                )
                            }
                        },
                        onDownloadTts = {
                            scope.launch {
                                OfflineLanguagePackManager.downloadLanguagePack(
                                    context = context,
                                    languageTag = tag,
                                    kind = OfflineLanguagePackKind.TTS
                                )
                            }
                        },
                        onRemoveTts = {
                            scope.launch {
                                OfflineLanguagePackManager.removeLanguagePack(
                                    context = context,
                                    languageTag = tag,
                                    kind = OfflineLanguagePackKind.TTS
                                )
                            }
                        },
                        onActivateForNano = {
                            OfflineLanguagePackManager.activateForGeminiNano(context, tag)
                            Toast.makeText(
                                context,
                                "Activated ${status.descriptor.displayName} for Gemini Nano",
                                Toast.LENGTH_SHORT
                            ).show()
                        }
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun GeminiNanoLanguagePackRow(
    status: OfflineLanguagePackStatus,
    filter: GeminiNanoPackFilterTab,
    isSelectedForNano: Boolean,
    onDownloadStt: () -> Unit,
    onRemoveStt: () -> Unit,
    onDownloadTts: () -> Unit,
    onRemoveTts: () -> Unit,
    onActivateForNano: () -> Unit
) {
    val desc = status.descriptor
    val tag = desc.languageTag
    val showStt = filter == GeminiNanoPackFilterTab.ALL || filter == GeminiNanoPackFilterTab.STT
    val showTts = filter == GeminiNanoPackFilterTab.ALL || filter == GeminiNanoPackFilterTab.TTS

    Surface(
        shape = RoundedCornerShape(14.dp),
        color = if (isSelectedForNano) {
            MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.24f)
        } else {
            MaterialTheme.colorScheme.surface
        },
        border = BorderStroke(
            width = if (isSelectedForNano) 1.5.dp else 1.dp,
            color = if (isSelectedForNano) {
                MaterialTheme.colorScheme.primary
            } else {
                MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f)
            }
        ),
        modifier = Modifier
            .fillMaxWidth()
            .testTag("gemini_nano_pack_row_$tag")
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
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = desc.displayName,
                        style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Bold)
                    )
                    Text(
                        text = desc.nativeSubtitle,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Text(
                        text = desc.geminiNanoSupportNote,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Spacer(modifier = Modifier.width(8.dp))
                OutlinedButton(
                    onClick = onActivateForNano,
                    colors = if (isSelectedForNano) {
                        ButtonDefaults.outlinedButtonColors(
                            containerColor = MaterialTheme.colorScheme.primary.copy(alpha = 0.14f)
                        )
                    } else {
                        ButtonDefaults.outlinedButtonColors()
                    },
                    modifier = Modifier
                        .defaultMinSize(minHeight = 48.dp)
                        .minimumInteractiveComponentSize()
                        .testTag("gemini_nano_activate_pack_$tag")
                ) {
                    if (isSelectedForNano) {
                        Icon(
                            imageVector = Icons.Default.CheckCircle,
                            contentDescription = "Active Gemini Nano pack",
                            modifier = Modifier.size(16.dp)
                        )
                        Spacer(modifier = Modifier.width(4.dp))
                    }
                    Text(if (isSelectedForNano) "Active" else "Use Pack")
                }
            }

            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                if (showStt) {
                    PackActionControl(
                        kindLabel = "STT",
                        sizeLabel = String.format(Locale.US, "%.1f MB", desc.sttEstimatedSizeMb),
                        phase = status.sttPhase,
                        icon = {
                            Icon(
                                imageVector = Icons.Default.Mic,
                                contentDescription = null,
                                modifier = Modifier.size(16.dp)
                            )
                        },
                        actionTestTag = "gemini_nano_download_stt_$tag",
                        removeTestTag = "gemini_nano_remove_stt_$tag",
                        onDownload = onDownloadStt,
                        onRemove = onRemoveStt
                    )
                }
                if (showTts) {
                    PackActionControl(
                        kindLabel = "TTS",
                        sizeLabel = String.format(Locale.US, "%.1f MB", desc.ttsEstimatedSizeMb),
                        phase = status.ttsPhase,
                        icon = {
                            Icon(
                                imageVector = Icons.Default.RecordVoiceOver,
                                contentDescription = null,
                                modifier = Modifier.size(16.dp)
                            )
                        },
                        actionTestTag = "gemini_nano_download_tts_$tag",
                        removeTestTag = "gemini_nano_remove_tts_$tag",
                        onDownload = onDownloadTts,
                        onRemove = onRemoveTts
                    )
                }
            }
        }
    }
}

@Composable
private fun PackActionControl(
    kindLabel: String,
    sizeLabel: String,
    phase: VoicePackInstallPhase,
    icon: @Composable () -> Unit,
    actionTestTag: String,
    removeTestTag: String,
    onDownload: () -> Unit,
    onRemove: () -> Unit
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        when (phase) {
            VoicePackInstallPhase.NOT_DOWNLOADED,
            VoicePackInstallPhase.ERROR -> {
                Button(
                    onClick = onDownload,
                    modifier = Modifier
                        .defaultMinSize(minHeight = 48.dp)
                        .minimumInteractiveComponentSize()
                        .testTag(actionTestTag)
                ) {
                    icon()
                    Spacer(modifier = Modifier.width(6.dp))
                    Icon(
                        imageVector = Icons.Default.Download,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp)
                    )
                    Spacer(modifier = Modifier.width(4.dp))
                    Text("Get $kindLabel ($sizeLabel)")
                }
            }
            VoicePackInstallPhase.DOWNLOADING -> {
                OutlinedButton(
                    onClick = {},
                    enabled = false,
                    modifier = Modifier
                        .defaultMinSize(minHeight = 48.dp)
                        .minimumInteractiveComponentSize()
                        .testTag(actionTestTag)
                ) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(14.dp),
                        strokeWidth = 2.dp
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("Downloading $kindLabel…")
                }
            }
            VoicePackInstallPhase.DOWNLOADED -> {
                OutlinedButton(
                    onClick = {},
                    enabled = true,
                    modifier = Modifier
                        .defaultMinSize(minHeight = 48.dp)
                        .minimumInteractiveComponentSize()
                        .testTag(actionTestTag)
                ) {
                    icon()
                    Spacer(modifier = Modifier.width(4.dp))
                    Icon(
                        imageVector = Icons.Default.CheckCircle,
                        contentDescription = "$kindLabel Ready",
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(16.dp)
                    )
                    Spacer(modifier = Modifier.width(4.dp))
                    Text("$kindLabel Ready")
                }
                IconButton(
                    onClick = onRemove,
                    modifier = Modifier
                        .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                        .minimumInteractiveComponentSize()
                        .testTag(removeTestTag)
                ) {
                    Icon(
                        imageVector = Icons.Default.Delete,
                        contentDescription = "Remove offline $kindLabel language pack",
                        tint = MaterialTheme.colorScheme.error
                    )
                }
            }
        }
    }
}
