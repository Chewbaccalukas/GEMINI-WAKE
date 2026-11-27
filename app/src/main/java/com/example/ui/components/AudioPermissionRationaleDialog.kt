package com.example.ui.components

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.MicOff
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.example.R
import com.example.importer.FileProcessingService
import com.example.ui.theme.LocalGemiExtendedColors
import com.example.util.AppSettingsManager

fun Context.findHostActivity(): Activity? {
    var cur: Context? = this
    while (cur is ContextWrapper) {
        if (cur is Activity) return cur
        cur = cur.baseContext
    }
    return null
}

fun isRecordAudioGranted(context: Context): Boolean =
    ContextCompat.checkSelfPermission(
        context,
        Manifest.permission.RECORD_AUDIO
    ) == PackageManager.PERMISSION_GRANTED

fun isRecordAudioPermanentlyDenied(context: Context): Boolean {
    if (isRecordAudioGranted(context)) return false
    if (!AppSettingsManager.hasRequestedRecordAudioBefore(context)) return false
    val activity = context.findHostActivity() ?: return false
    return !ActivityCompat.shouldShowRequestPermissionRationale(
        activity,
        Manifest.permission.RECORD_AUDIO
    )
}

fun openAppPermissionSettings(context: Context): Boolean {
    return try {
        val intent = Intent(
            Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
            Uri.fromParts("package", context.packageName, null)
        ).apply {
            if (context.findHostActivity() == null) {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
        }
        context.startActivity(intent)
        true
    } catch (_: Exception) {
        false
    }
}

@Stable
class PrimaryMicPermissionController internal constructor(
    val isMicPermissionGranted: Boolean,
    private val onTapAction: () -> Unit,
    private val onLongPressAction: () -> Unit
) {
    fun onMicTap() = onTapAction()
    fun onMicLongPress() = onLongPressAction()
}

/**
 * Reusable permission & voice controller for primary microphone buttons across Chat, Home Radar,
 * and Permission Hero surfaces:
 * - When `RECORD_AUDIO` is ungranted: tapping directly launches `RequestPermission(RECORD_AUDIO)`
 *   (or opens Android App Permission Settings `ACTION_APPLICATION_DETAILS_SETTINGS` if permanently denied).
 * - When `RECORD_AUDIO` is granted: tapping invokes [onGrantedTap], while long-pressing opens
 *   the Microphone Permissions & Readiness checklist sheet.
 */
@Composable
fun rememberPrimaryMicPermissionController(
    onGrantedTap: () -> Unit,
    onPermissionResult: ((Boolean) -> Unit)? = null
): PrimaryMicPermissionController {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val latestOnGrantedTap by rememberUpdatedState(onGrantedTap)
    val latestOnPermissionResult by rememberUpdatedState(onPermissionResult)

    var micGranted by remember { mutableStateOf(isRecordAudioGranted(context)) }
    var showPermissionsSheet by remember { mutableStateOf(false) }

    DisposableEffect(lifecycleOwner, context) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                micGranted = isRecordAudioGranted(context)
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    val micPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { granted ->
        micGranted = granted
        latestOnPermissionResult?.invoke(granted)
        if (granted) {
            latestOnGrantedTap()
        } else {
            showPermissionsSheet = true
        }
    }

    val safLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri: Uri? ->
        if (uri != null) {
            runCatching {
                context.contentResolver.takePersistableUriPermission(
                    uri,
                    Intent.FLAG_GRANT_READ_URI_PERMISSION
                )
            }
        }
    }

    if (showPermissionsSheet) {
        AudioPermissionRationaleDialog(
            onDismiss = { showPermissionsSheet = false },
            onRetryPermissionRequest = {
                if (isRecordAudioGranted(context)) {
                    micGranted = true
                    latestOnGrantedTap()
                } else if (isRecordAudioPermanentlyDenied(context)) {
                    openAppPermissionSettings(context)
                } else {
                    AppSettingsManager.markRecordAudioPermissionRequested(context)
                    runCatching {
                        micPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
                    }.onFailure {
                        openAppPermissionSettings(context)
                    }
                }
            },
            onRequestFileAccess = {
                runCatching { safLauncher.launch(FileProcessingService.SUPPORTED_MIME_TYPES) }
            }
        )
    }

    return remember(micGranted) {
        PrimaryMicPermissionController(
            isMicPermissionGranted = micGranted,
            onTapAction = {
                val currentlyGranted = isRecordAudioGranted(context)
                micGranted = currentlyGranted
                if (currentlyGranted) {
                    latestOnGrantedTap()
                } else if (isRecordAudioPermanentlyDenied(context)) {
                    openAppPermissionSettings(context)
                } else {
                    AppSettingsManager.markRecordAudioPermissionRequested(context)
                    runCatching {
                        micPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
                    }.onFailure {
                        if (!openAppPermissionSettings(context)) {
                            showPermissionsSheet = true
                        }
                    }
                }
            },
            onLongPressAction = {
                micGranted = isRecordAudioGranted(context)
                showPermissionsSheet = true
            }
        )
    }
}

/**
 * Modal rationale & status dialog for `RECORD_AUDIO` and zero-permission SAF file access.
 * Features an interactive primary-colored hero microphone button with a secondary highlight ring
 * (`permission_dialog_hero_mic_button`) that directly requests `RECORD_AUDIO` (or opens App Info
 * Settings if permanently denied).
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun AudioPermissionRationaleDialog(
    onDismiss: () -> Unit,
    onOpenSettings: () -> Unit = {},
    onRetryPermissionRequest: (() -> Unit)? = null,
    onRequestFileAccess: (() -> Unit)? = null
) {
    val context = LocalContext.current
    val extendedColors = LocalGemiExtendedColors.current
    var micGranted by remember { mutableStateOf(isRecordAudioGranted(context)) }
    val persistedUriCount = remember {
        runCatching { context.contentResolver.persistedUriPermissions.size }.getOrDefault(0)
    }

    val fallbackPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { granted ->
        micGranted = granted
        if (granted) onDismiss()
    }

    val triggerHeroMicPermissionAction: () -> Unit = {
        val currentlyGranted = isRecordAudioGranted(context)
        micGranted = currentlyGranted
        if (currentlyGranted) {
            onDismiss()
            onRetryPermissionRequest?.invoke()
        } else if (isRecordAudioPermanentlyDenied(context)) {
            onOpenSettings()
            openAppPermissionSettings(context)
            onDismiss()
        } else if (onRetryPermissionRequest != null) {
            AppSettingsManager.markRecordAudioPermissionRequested(context)
            onDismiss()
            onRetryPermissionRequest()
        } else {
            AppSettingsManager.markRecordAudioPermissionRequested(context)
            runCatching {
                fallbackPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
            }.onFailure {
                onOpenSettings()
                openAppPermissionSettings(context)
                onDismiss()
            }
        }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        modifier = Modifier.testTag("audio_permission_rationale_dialog"),
        icon = {
            Box(
                modifier = Modifier
                    .size(64.dp)
                    .clip(CircleShape)
                    .background(MaterialTheme.colorScheme.primary)
                    .border(
                        width = 2.5.dp,
                        color = extendedColors.micHighlightRing,
                        shape = CircleShape
                    )
                    .combinedClickable(
                        role = Role.Button,
                        onClick = triggerHeroMicPermissionAction,
                        onLongClick = {
                            onOpenSettings()
                            openAppPermissionSettings(context)
                        }
                    )
                    .testTag("permission_dialog_hero_mic_button"),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = Icons.Default.Mic,
                    contentDescription = if (micGranted) {
                        "Microphone permission ready"
                    } else {
                        "Grant Microphone Permission"
                    },
                    tint = MaterialTheme.colorScheme.onPrimary,
                    modifier = Modifier.size(30.dp)
                )
            }
        },
        title = {
            Text(
                text = if (micGranted) {
                    "Microphone Permissions Ready"
                } else {
                    "Microphone, Location & File Access"
                },
                style = MaterialTheme.typography.titleLarge,
                textAlign = TextAlign.Center,
                modifier = Modifier.fillMaxWidth()
            )
        },
        text = {
            Column(
                modifier = Modifier.fillMaxWidth(),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Text(
                    text = if (micGranted) {
                        "RECORD_AUDIO is active for wake-word detection and voice dictation • SAF persisted files: $persistedUriCount."
                    } else {
                        "Gemi Wake up requires microphone access (RECORD_AUDIO) to listen for custom wake words, dictate voice messages, and capture training snippets. Tap the primary mic orb above to grant access."
                    },
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center
                )
                Spacer(modifier = Modifier.height(10.dp))
                Text(
                    text = "Voice audio is processed on-device for wake-word matching, and file imports use Android's zero-permission Storage Access Framework (SAF) picker.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.outline,
                    textAlign = TextAlign.Center
                )
                if (onRetryPermissionRequest != null || onRequestFileAccess != null) {
                    Spacer(modifier = Modifier.height(14.dp))
                    Column(
                        modifier = Modifier.fillMaxWidth(),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        if (onRetryPermissionRequest != null && !micGranted) {
                            FilledTonalButton(
                                onClick = triggerHeroMicPermissionAction,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(48.dp)
                                    .testTag("retry_microphone_permission_button")
                            ) {
                                Icon(
                                    imageVector = Icons.Default.Refresh,
                                    contentDescription = null,
                                    modifier = Modifier.size(18.dp)
                                )
                                Spacer(modifier = Modifier.width(6.dp))
                                Text(
                                    text = "Grant Microphone Permission",
                                    style = MaterialTheme.typography.labelLarge
                                )
                            }
                        }
                        if (onRequestFileAccess != null) {
                            OutlinedButton(
                                onClick = {
                                    onDismiss()
                                    onRequestFileAccess()
                                },
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(48.dp)
                                    .testTag("rationale_grant_file_access_button")
                            ) {
                                Icon(
                                    imageVector = Icons.Default.FolderOpen,
                                    contentDescription = null,
                                    modifier = Modifier.size(18.dp)
                                )
                                Spacer(modifier = Modifier.width(6.dp))
                                Text(
                                    text = "SAF File Access Picker",
                                    style = MaterialTheme.typography.labelLarge
                                )
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    onOpenSettings()
                    openAppPermissionSettings(context)
                    onDismiss()
                },
                modifier = Modifier
                    .defaultMinSize(minHeight = 48.dp)
                    .testTag("open_settings_permission_button")
            ) {
                Icon(Icons.Default.Settings, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(modifier = Modifier.size(6.dp))
                Text("Open Settings", style = MaterialTheme.typography.labelLarge)
            }
        },
        dismissButton = {
            TextButton(
                onClick = onDismiss,
                modifier = Modifier
                    .defaultMinSize(minHeight = 48.dp)
                    .testTag("dismiss_permission_dialog_button")
            ) {
                Text(if (micGranted) "Done" else "Not Now", style = MaterialTheme.typography.labelLarge)
            }
        }
    )
}

/**
 * Compact, balanced runtime permission & Mic Ready status bar for General Settings and
 * `Screen.WakeWordSettings`.
 *
 * Uses a clean single-row `48.dp` capsule pill bar (`Mic Ready` / `Grant Mic`, `SAF Files`,
 * `Settings`) with `paddingHorizontal = 16.dp` and `MaterialTheme.typography.labelLarge` so
 * controls meet `>= 48dp` accessibility touch targets without dominating vertical space on
 * Samsung Galaxy Note 20 5G (`412×915dp`) or Lenovo IdeaTab Gen 2 (`800×1280dp`).
 */
@Composable
fun MicrophonePermissionStatusBanner(
    modifier: Modifier = Modifier,
    hideWhenGranted: Boolean = false,
    onMicrophonePermissionChanged: (Boolean) -> Unit = {},
    onActivateVoiceListening: (() -> Unit)? = null,
    onFileAccessGranted: ((Uri) -> Unit)? = null,
    testTag: String = "microphone_permission_status_banner"
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val extendedColors = LocalGemiExtendedColors.current

    fun countPersistedSafUris(): Int = try {
        context.contentResolver.persistedUriPermissions.size
    } catch (_: Exception) {
        0
    }

    var isMicGranted by remember { mutableStateOf(isRecordAudioGranted(context)) }
    var persistedFileUriCount by remember { mutableIntStateOf(countPersistedSafUris()) }
    var showLocalRationaleDialog by remember { mutableStateOf(false) }

    DisposableEffect(lifecycleOwner, context) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                val grantedNow = isRecordAudioGranted(context)
                if (grantedNow != isMicGranted) {
                    isMicGranted = grantedNow
                    onMicrophonePermissionChanged(grantedNow)
                } else {
                    isMicGranted = grantedNow
                }
                persistedFileUriCount = countPersistedSafUris()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
        }
    }

    val runtimeMicPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { granted ->
        isMicGranted = granted
        onMicrophonePermissionChanged(granted)
        if (granted) {
            onActivateVoiceListening?.invoke()
        } else {
            showLocalRationaleDialog = true
        }
    }

    val safFileAccessLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri: Uri? ->
        if (uri != null) {
            try {
                context.contentResolver.takePersistableUriPermission(
                    uri,
                    Intent.FLAG_GRANT_READ_URI_PERMISSION
                )
            } catch (_: SecurityException) {}
            persistedFileUriCount = countPersistedSafUris()
            onFileAccessGranted?.invoke(uri)
        }
    }

    val launchMicGrantOrSettings: () -> Unit = {
        if (isRecordAudioGranted(context)) {
            isMicGranted = true
            if (onActivateVoiceListening != null) {
                onActivateVoiceListening()
            } else {
                showLocalRationaleDialog = true
            }
        } else if (isRecordAudioPermanentlyDenied(context)) {
            openAppPermissionSettings(context)
        } else {
            AppSettingsManager.markRecordAudioPermissionRequested(context)
            runCatching {
                runtimeMicPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
            }.onFailure {
                openAppPermissionSettings(context)
            }
        }
    }

    if (showLocalRationaleDialog) {
        AudioPermissionRationaleDialog(
            onDismiss = { showLocalRationaleDialog = false },
            onRetryPermissionRequest = launchMicGrantOrSettings,
            onRequestFileAccess = {
                safFileAccessLauncher.launch(FileProcessingService.SUPPORTED_MIME_TYPES)
            }
        )
    }

    AnimatedVisibility(visible = !hideWhenGranted || !isMicGranted) {
        val statusAccent = if (isMicGranted) {
            MaterialTheme.colorScheme.primary
        } else {
            MaterialTheme.colorScheme.error
        }

        Card(
            modifier = modifier
                .fillMaxWidth()
                .testTag(testTag),
            shape = RoundedCornerShape(16.dp),
            colors = CardDefaults.cardColors(
                containerColor = MaterialTheme.colorScheme.surfaceContainer
            ),
            border = BorderStroke(
                width = 1.dp,
                color = if (isMicGranted) {
                    MaterialTheme.colorScheme.outline.copy(alpha = 0.55f)
                } else {
                    MaterialTheme.colorScheme.primary.copy(alpha = 0.65f)
                }
            )
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 10.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                // Compact single-line status summary header
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier.weight(1f)
                    ) {
                        Icon(
                            imageVector = if (isMicGranted) Icons.Default.Mic else Icons.Default.MicOff,
                            contentDescription = if (isMicGranted) {
                                "Microphone permission granted"
                            } else {
                                "Microphone permission required"
                            },
                            tint = if (isMicGranted) MaterialTheme.colorScheme.primary else statusAccent,
                            modifier = Modifier.size(18.dp)
                        )
                        Text(
                            text = if (isMicGranted) {
                                "Permissions • Audio Granted • SAF ($persistedFileUriCount)"
                            } else {
                                "Microphone Access Required for Wake & Voice"
                            },
                            style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
                            color = MaterialTheme.colorScheme.onSurface,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }

                    Spacer(modifier = Modifier.width(8.dp))

                    Surface(
                        shape = RoundedCornerShape(999.dp),
                        color = if (isMicGranted) {
                            extendedColors.wakeWordHighlight.copy(alpha = 0.20f)
                        } else {
                            statusAccent.copy(alpha = 0.16f)
                        },
                        modifier = Modifier.testTag("${testTag}_status_badge")
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            if (isMicGranted) {
                                Icon(
                                    imageVector = Icons.Default.CheckCircle,
                                    contentDescription = null,
                                    tint = if (extendedColors.isDark) extendedColors.wakeWordHighlight else extendedColors.headerAndCompactPill,
                                    modifier = Modifier.size(12.dp)
                                )
                            }
                            Text(
                                text = if (isMicGranted) "GRANTED" else "REQUIRED",
                                style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
                                color = if (isMicGranted) {
                                    if (extendedColors.isDark) extendedColors.wakeWordHighlight else extendedColors.headerAndCompactPill
                                } else {
                                    statusAccent
                                }
                            )
                        }
                    }
                }

                // Balanced single-row inline 48dp compact status pills
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    val pillShape = RoundedCornerShape(999.dp)
                    val pillPadding = PaddingValues(horizontal = 16.dp, vertical = 0.dp)

                    if (!isMicGranted) {
                        Button(
                            onClick = launchMicGrantOrSettings,
                            shape = pillShape,
                            contentPadding = pillPadding,
                            colors = ButtonDefaults.buttonColors(
                                containerColor = MaterialTheme.colorScheme.primary,
                                contentColor = MaterialTheme.colorScheme.onPrimary
                            ),
                            border = BorderStroke(1.5.dp, extendedColors.micHighlightRing),
                            modifier = Modifier
                                .height(48.dp)
                                .minimumInteractiveComponentSize()
                                .testTag("${testTag}_grant_mic_button")
                        ) {
                            Icon(
                                imageVector = Icons.Default.Mic,
                                contentDescription = null,
                                modifier = Modifier.size(16.dp)
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(
                                text = stringResource(R.string.mic_status_pill_grant),
                                style = MaterialTheme.typography.labelLarge,
                                maxLines = 1,
                                softWrap = false
                            )
                        }
                    } else {
                        FilledTonalButton(
                            onClick = {
                                if (onActivateVoiceListening != null) {
                                    onActivateVoiceListening()
                                } else {
                                    showLocalRationaleDialog = true
                                }
                            },
                            shape = pillShape,
                            contentPadding = pillPadding,
                            colors = ButtonDefaults.filledTonalButtonColors(
                                containerColor = extendedColors.headerAndCompactPill,
                                contentColor = extendedColors.onHeaderAndCompactPill
                            ),
                            border = BorderStroke(
                                width = 1.dp,
                                color = MaterialTheme.colorScheme.primary.copy(alpha = 0.55f)
                            ),
                            modifier = Modifier
                                .height(48.dp)
                                .minimumInteractiveComponentSize()
                                .testTag("${testTag}_grant_mic_button")
                        ) {
                            Icon(
                                imageVector = Icons.Default.Mic,
                                contentDescription = null,
                                modifier = Modifier.size(16.dp)
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(
                                text = stringResource(R.string.mic_status_pill_ready),
                                style = MaterialTheme.typography.labelLarge,
                                maxLines = 1,
                                softWrap = false
                            )
                        }
                    }

                    OutlinedButton(
                        onClick = {
                            safFileAccessLauncher.launch(FileProcessingService.SUPPORTED_MIME_TYPES)
                        },
                        shape = pillShape,
                        contentPadding = pillPadding,
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                        modifier = Modifier
                            .height(48.dp)
                            .weight(1f, fill = false)
                            .minimumInteractiveComponentSize()
                            .testTag("${testTag}_grant_file_button")
                    ) {
                        Icon(
                            imageVector = Icons.Default.FolderOpen,
                            contentDescription = null,
                            modifier = Modifier.size(16.dp)
                        )
                        Spacer(modifier = Modifier.width(5.dp))
                        Text(
                            text = stringResource(R.string.mic_status_pill_saf),
                            style = MaterialTheme.typography.labelLarge,
                            maxLines = 1,
                            softWrap = false,
                            overflow = TextOverflow.Ellipsis
                        )
                    }

                    OutlinedButton(
                        onClick = { openAppPermissionSettings(context) },
                        shape = pillShape,
                        contentPadding = pillPadding,
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.7f)),
                        modifier = Modifier
                            .height(48.dp)
                            .minimumInteractiveComponentSize()
                            .testTag("${testTag}_open_settings_button")
                    ) {
                        Icon(
                            imageVector = Icons.Default.Settings,
                            contentDescription = "Open App Permission Settings",
                            modifier = Modifier.size(16.dp)
                        )
                        Spacer(modifier = Modifier.width(4.dp))
                        Text(
                            text = stringResource(R.string.mic_status_pill_settings),
                            style = MaterialTheme.typography.labelLarge,
                            maxLines = 1,
                            softWrap = false
                        )
                    }
                }
            }
        }
    }
}
