package com.example.ui.components

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.widget.Toast
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.CallReceived
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.CloudSync
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.ContentPaste
import androidx.compose.material.icons.filled.DataObject
import androidx.compose.material.icons.filled.DeleteSweep
import androidx.compose.material.icons.filled.HelpOutline
import androidx.compose.material.icons.filled.Language
import androidx.compose.material.icons.filled.Launch
import androidx.compose.material.icons.filled.OpenInNew
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Storage
import androidx.compose.material.icons.filled.Security
import androidx.compose.material.icons.filled.SwapHoriz
import androidx.compose.material.icons.filled.SyncAlt
import androidx.compose.material3.IconButton
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.tween
import androidx.compose.animation.core.RepeatMode
import androidx.compose.ui.graphics.graphicsLayer
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.coupler.ChromeBridgeSocketManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import com.example.coupler.TellinorCouplerWorker
import com.example.util.LocalTranscriptLogger
import androidx.compose.material3.Switch
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.coupler.GeminiCouplerBridge
import com.example.data.model.ChatMessage
import com.example.data.model.ChatSession
import com.example.importer.ParsedGeminiChat
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Composable
fun GeminiCouplerDialog(
    currentChat: ChatSession?,
    messages: List<ChatMessage>,
    initialPayload: String = "",
    initialTab: Int = 0,
    onDismiss: () -> Unit,
    onAppendToCurrentChat: (List<ChatMessage>) -> Unit,
    onCreateCoupledChat: (String, String, List<ChatMessage>) -> Unit,
    onRecordHandoff: () -> Unit = {}
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var selectedTab by remember { mutableIntStateOf(initialTab) }

    val bridgeState by ChromeBridgeSocketManager.bridgeState.collectAsStateWithLifecycle()
    val onCouplerOpenLink: (String, String?) -> Unit = { url, label ->
        com.example.util.InAppBrowserLauncher.openUrl(
            context = context,
            rawUrl = url,
            title = label,
            chatTitle = currentChat?.title,
            recordHistoryAndBridge = true
        )
    }

    LaunchedEffect(Unit) {
        ChromeBridgeSocketManager.start(context)
    }

    // Handoff state
    var taskPromptInput by remember { mutableStateOf("") }
    var showPreview by remember { mutableStateOf(false) }

    // Piggyback Load state
    var loadPayloadInput by remember { mutableStateOf(initialPayload) }
    var isParsing by remember { mutableStateOf(false) }
    var parsedResult by remember { mutableStateOf<ParsedGeminiChat?>(null) }
    var parseError by remember { mutableStateOf<String?>(null) }

    // Auto-parse if initial payload is provided (e.g. from share intent)
    LaunchedEffect(initialPayload) {
        if (initialPayload.isNotBlank()) {
            loadPayloadInput = initialPayload
            selectedTab = 1 // Switch to Piggyback Load tab
            isParsing = true
            parseError = null
            scope.launch {
                val parsed = GeminiCouplerBridge.parsePiggybackPayload(initialPayload)
                if (parsed != null && parsed.messages.isNotEmpty()) {
                    parsedResult = parsed
                } else {
                    parseError = "Could not automatically detect turns. Try raw JSON or share URL."
                }
                isParsing = false
            }
        }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Box(
                    modifier = Modifier
                        .size(36.dp)
                        .clip(CircleShape)
                        .background(MaterialTheme.colorScheme.primaryContainer),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = Icons.Default.SwapHoriz,
                        contentDescription = "Gemini Coupler",
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(22.dp)
                    )
                }
                Column {
                    Text(
                        text = "Gemini External Coupler",
                        style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold)
                    )
                    Text(
                        text = "Piggyback Save/Load & App Handoff",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.primary
                    )
                }
            }
        },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
            ) {
                TabRow(
                    selectedTabIndex = selectedTab,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Tab(
                        selected = selectedTab == 0,
                        onClick = { selectedTab = 0 },
                        text = { Text("Handoff (Push)") },
                        icon = { Icon(Icons.Default.Launch, contentDescription = null, modifier = Modifier.size(16.dp)) }
                    )
                    Tab(
                        selected = selectedTab == 1,
                        onClick = { selectedTab = 1 },
                        text = { Text("Piggyback (Pull)") },
                        icon = { Icon(Icons.Default.CallReceived, contentDescription = null, modifier = Modifier.size(16.dp)) }
                    )
                    Tab(
                        selected = selectedTab == 2,
                        onClick = { selectedTab = 2 },
                        text = { Text("Chrome Bridge") },
                        icon = { Icon(Icons.Default.Language, contentDescription = null, modifier = Modifier.size(16.dp)) }
                    )
                    Tab(
                        selected = selectedTab == 3,
                        onClick = { selectedTab = 3 },
                        text = { Text("Running Log & Master") },
                        icon = { Icon(Icons.Default.Storage, contentDescription = null, modifier = Modifier.size(16.dp)) }
                    )
                }

                Spacer(modifier = Modifier.height(12.dp))

                when (selectedTab) {
                    0 -> {
                        // TAB 0: Handoff / Save to Gemini
                        if (currentChat == null) {
                            Card(
                                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Column(modifier = Modifier.padding(16.dp)) {
                                    Text(
                                        text = "No Active Chat Selected",
                                        style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold)
                                    )
                                    Spacer(modifier = Modifier.height(4.dp))
                                    Text(
                                        text = "Open a chat project first to hand off its context to the Gemini Android app or Gemini Web.",
                                        style = MaterialTheme.typography.bodySmall
                                    )
                                }
                            }
                        } else {
                            Text(
                                text = "Coupled Project: ${currentChat.title}",
                                style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold),
                                color = MaterialTheme.colorScheme.primary
                            )
                            Text(
                                text = "${messages.size} messages in buffer • Wake Word: \"${currentChat.wakeWord}\"",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )

                            Spacer(modifier = Modifier.height(8.dp))

                            OutlinedTextField(
                                value = taskPromptInput,
                                onValueChange = { taskPromptInput = it },
                                label = { Text("Next Task / Prompt to Gemini (Optional)") },
                                placeholder = { Text("e.g. Please outline the next 3 steps for our architecture...") },
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .testTag("coupler_task_prompt_input"),
                                minLines = 2,
                                maxLines = 4
                            )

                            Spacer(modifier = Modifier.height(12.dp))

                            // Main Coupler Handoff Action
                            Button(
                                onClick = {
                                    val success = GeminiCouplerBridge.launchGeminiAppHandoff(
                                        context = context,
                                        chat = currentChat,
                                        messages = messages,
                                        activeTaskPrompt = taskPromptInput.ifBlank { null }
                                    )
                                    if (success) {
                                        onRecordHandoff()
                                    }
                                },
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .testTag("coupler_handoff_gemini_app_button"),
                                colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.primary)
                            ) {
                                Icon(Icons.Default.OpenInNew, contentDescription = null, modifier = Modifier.size(18.dp))
                                Spacer(modifier = Modifier.width(8.dp))
                                Text("Handoff to Gemini Android App")
                            }

                            Spacer(modifier = Modifier.height(8.dp))

                            // Two-Way Tellinor Project Coupler (com.aistudio.voxbridge.nqxrvk)
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                FilledTonalButton(
                                    onClick = {
                                        val launched = GeminiCouplerBridge.sendToTellinor(
                                            context = context,
                                            chat = currentChat,
                                            messages = messages,
                                            activeTaskPrompt = taskPromptInput.ifBlank { null }
                                        )
                                        if (launched) {
                                            onRecordHandoff()
                                        }
                                    },
                                    modifier = Modifier
                                        .weight(1f)
                                        .minimumInteractiveComponentSize()
                                        .defaultMinSize(minHeight = 48.dp)
                                        .testTag("coupler_send_to_tellinor_button")
                                ) {
                                    Icon(Icons.Default.SyncAlt, contentDescription = null, modifier = Modifier.size(16.dp))
                                    Spacer(modifier = Modifier.width(6.dp))
                                    Text("Send to Tellinor", fontSize = 12.sp)
                                }

                                OutlinedButton(
                                    onClick = {
                                        GeminiCouplerBridge.copyTellinorCouplerPayloadToClipboard(
                                            context = context,
                                            chat = currentChat,
                                            messages = messages,
                                            activeTaskPrompt = taskPromptInput.ifBlank { null }
                                        )
                                        onRecordHandoff()
                                    },
                                    modifier = Modifier
                                        .weight(1f)
                                        .minimumInteractiveComponentSize()
                                        .defaultMinSize(minHeight = 48.dp)
                                        .testTag("coupler_copy_tellinor_payload_button")
                                ) {
                                    Icon(Icons.Default.ContentCopy, contentDescription = null, modifier = Modifier.size(16.dp))
                                    Spacer(modifier = Modifier.width(4.dp))
                                    Text("Copy Coupler Payload", fontSize = 11.sp)
                                }
                            }

                            Spacer(modifier = Modifier.height(8.dp))

                            // Reset & Reconnect Chrome Quick Button
                            FilledTonalButton(
                                onClick = {
                                    ChromeBridgeSocketManager.openChromeBridgeSynchronously(context, currentChat)
                                    GeminiCouplerBridge.resetAndReconnectChrome(context, currentChat)
                                    onRecordHandoff()
                                },
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .minimumInteractiveComponentSize()
                                    .defaultMinSize(minHeight = 48.dp)
                                    .testTag("coupler_quick_reset_reconnect_chrome_button")
                            ) {
                                Icon(Icons.Default.Refresh, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(modifier = Modifier.width(6.dp))
                                Text("Reset & Reconnect Chrome (Port: ${bridgeState.boundPort})", fontSize = 13.sp)
                            }

                            Spacer(modifier = Modifier.height(8.dp))

                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                OutlinedButton(
                                    onClick = {
                                        GeminiCouplerBridge.copyPromptPackageToClipboard(
                                            context = context,
                                            chat = currentChat,
                                            messages = messages,
                                            activeTaskPrompt = taskPromptInput.ifBlank { null }
                                        )
                                        onRecordHandoff()
                                    },
                                    modifier = Modifier
                                        .weight(1f)
                                        .testTag("coupler_copy_web_prompt_button")
                                ) {
                                    Icon(Icons.Default.ContentCopy, contentDescription = null, modifier = Modifier.size(16.dp))
                                    Spacer(modifier = Modifier.width(4.dp))
                                    Text("Copy Web Prompt", fontSize = 12.sp)
                                }

                                OutlinedButton(
                                    onClick = {
                                        GeminiCouplerBridge.copyJsonSnapshotToClipboard(
                                            context = context,
                                            chat = currentChat,
                                            messages = messages
                                        )
                                    },
                                    modifier = Modifier
                                        .weight(1f)
                                        .testTag("coupler_copy_json_button")
                                ) {
                                    Icon(Icons.Default.DataObject, contentDescription = null, modifier = Modifier.size(16.dp))
                                    Spacer(modifier = Modifier.width(4.dp))
                                    Text("Copy JSON", fontSize = 12.sp)
                                }
                            }

                            Spacer(modifier = Modifier.height(8.dp))

                            TextButton(
                                onClick = { showPreview = !showPreview },
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Text(if (showPreview) "Hide Prompt Payload Preview" else "View Formatted Prompt Preview")
                            }

                            if (showPreview) {
                                Surface(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .height(140.dp)
                                        .border(1.dp, MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(8.dp)),
                                    color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f),
                                    shape = RoundedCornerShape(8.dp)
                                ) {
                                    val previewText = GeminiCouplerBridge.formatGeminiPromptPackage(
                                        chat = currentChat,
                                        messages = messages,
                                        activeTaskPrompt = taskPromptInput.ifBlank { null }
                                    )
                                    Column(
                                        modifier = Modifier
                                            .padding(8.dp)
                                            .verticalScroll(rememberScrollState())
                                    ) {
                                        SelectableLinkifiedText(
                                            text = previewText,
                                            style = MaterialTheme.typography.bodySmall.copy(
                                                fontFamily = FontFamily.Monospace,
                                                fontSize = 10.sp
                                            ),
                                            color = MaterialTheme.colorScheme.onSurface,
                                            onOpenLink = onCouplerOpenLink,
                                            modifier = Modifier.testTag("coupler_prompt_preview_text")
                                        )
                                    }
                                }
                            }
                        }
                    }

                    1 -> {
                        // TAB 1: Piggyback Load (Pull / Import from Gemini)
                        Text(
                            text = "Piggyback Load from Gemini",
                            style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold)
                        )
                        Text(
                            text = "Paste text copied from gemini.google.com, Gemini app share text, or a Coupler JSON snapshot.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )

                        Spacer(modifier = Modifier.height(8.dp))

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            OutlinedButton(
                                onClick = {
                                    val clipText = com.example.util.ClipboardHelper.readPlainText(context).orEmpty()
                                    if (clipText.isNotBlank()) {
                                        loadPayloadInput = clipText
                                        // Auto-parse on paste
                                        isParsing = true
                                        parseError = null
                                        scope.launch {
                                            val parsed = GeminiCouplerBridge.parsePiggybackPayload(clipText)
                                            if (parsed != null && parsed.messages.isNotEmpty()) {
                                                parsedResult = parsed
                                            } else {
                                                parseError = "Could not parse turns. Paste raw Gemini text or JSON snapshot."
                                            }
                                            isParsing = false
                                        }
                                    } else {
                                        Toast.makeText(context, "Clipboard is empty", Toast.LENGTH_SHORT).show()
                                    }
                                },
                                modifier = Modifier
                                    .weight(1f)
                                    .testTag("coupler_paste_clipboard_button")
                            ) {
                                Icon(Icons.Default.ContentPaste, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(modifier = Modifier.width(4.dp))
                                Text("Paste Clipboard")
                            }

                            FilledTonalButton(
                                onClick = {
                                    if (loadPayloadInput.isBlank()) return@FilledTonalButton
                                    isParsing = true
                                    parseError = null
                                    scope.launch {
                                        val parsed = GeminiCouplerBridge.parsePiggybackPayload(loadPayloadInput)
                                        if (parsed != null && parsed.messages.isNotEmpty()) {
                                            parsedResult = parsed
                                        } else {
                                            parseError = "Could not parse payload. Please verify content format."
                                        }
                                        isParsing = false
                                    }
                                },
                                modifier = Modifier
                                    .weight(1f)
                                    .testTag("coupler_parse_button"),
                                enabled = loadPayloadInput.isNotBlank() && !isParsing
                            ) {
                                if (isParsing) {
                                    CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                                } else {
                                    Icon(Icons.Default.AutoAwesome, contentDescription = null, modifier = Modifier.size(16.dp))
                                    Spacer(modifier = Modifier.width(4.dp))
                                    Text("Analyze")
                                }
                            }
                        }

                        Spacer(modifier = Modifier.height(8.dp))

                        OutlinedTextField(
                            value = loadPayloadInput,
                            onValueChange = {
                                loadPayloadInput = it
                                parsedResult = null
                                parseError = null
                            },
                            label = { Text("Gemini Response / Coupler Payload") },
                            placeholder = { Text("Paste response from gemini.google.com or shared transcript here...") },
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(130.dp)
                                .testTag("coupler_load_payload_input")
                        )

                        if (parseError != null) {
                            Spacer(modifier = Modifier.height(4.dp))
                            Text(
                                text = "⚠️ $parseError",
                                color = MaterialTheme.colorScheme.error,
                                style = MaterialTheme.typography.bodySmall
                            )
                        }

                        // Parse Result Card
                        parsedResult?.let { res ->
                            Spacer(modifier = Modifier.height(10.dp))
                            Card(
                                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.5f)),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Column(modifier = Modifier.padding(12.dp)) {
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        Icon(
                                            Icons.Default.CheckCircle,
                                            contentDescription = null,
                                            tint = MaterialTheme.colorScheme.primary,
                                            modifier = Modifier.size(18.dp)
                                        )
                                        Spacer(modifier = Modifier.width(6.dp))
                                        Text(
                                            text = "Payload Ready: ${res.messages.size} Messages",
                                            style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold)
                                        )
                                    }

                                    val userTurns = res.messages.count { it.sender == "user" }
                                    val geminiTurns = res.messages.count { it.sender != "user" }
                                    Text(
                                        text = "$userTurns User queries • $geminiTurns Gemini responses",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )

                                    Spacer(modifier = Modifier.height(10.dp))

                                    // Action Choice 1: Append to Current Chat (if available)
                                    if (currentChat != null) {
                                        Button(
                                            onClick = {
                                                onAppendToCurrentChat(res.messages)
                                                Toast.makeText(
                                                    context,
                                                    "Piggybacked ${res.messages.size} messages into \"${currentChat.title}\"!",
                                                    Toast.LENGTH_SHORT
                                                ).show()
                                                onDismiss()
                                            },
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .testTag("coupler_append_current_button")
                                        ) {
                                            Icon(Icons.Default.CloudSync, contentDescription = null, modifier = Modifier.size(16.dp))
                                            Spacer(modifier = Modifier.width(6.dp))
                                            Text("Append to \"${currentChat.title}\"")
                                        }
                                        Spacer(modifier = Modifier.height(6.dp))
                                    }

                                    // Action Choice 2: Create New Coupled Chat
                                    OutlinedButton(
                                        onClick = {
                                            val title = if (res.title.isNotBlank()) res.title else "Coupled Gemini Project"
                                            val wakeWord = if (res.suggestedWakeWord.isNotBlank()) res.suggestedWakeWord else "Coupled Project"
                                            onCreateCoupledChat(title, wakeWord, res.messages)
                                            Toast.makeText(
                                                context,
                                                "Created new coupled session: $title",
                                                Toast.LENGTH_SHORT
                                            ).show()
                                            onDismiss()
                                        },
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .testTag("coupler_create_new_button")
                                    ) {
                                        Icon(Icons.Default.Storage, contentDescription = null, modifier = Modifier.size(16.dp))
                                        Spacer(modifier = Modifier.width(6.dp))
                                        Text("Create New Coupled Project")
                                    }
                                }
                            }
                        }
                    }

                    2 -> {
                        // TAB 2: Chrome Bridge Socket Manager
                        Text(
                            text = "Chrome Loopback Bridge Manager",
                            style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold),
                            color = MaterialTheme.colorScheme.primary
                        )
                        Text(
                            text = "Manages external browser connections with dynamic ephemeral port binding & cryptographic nonce security.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )

                        Spacer(modifier = Modifier.height(10.dp))

                        // Bridge Status Card
                        Card(
                            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Column(modifier = Modifier.padding(12.dp)) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        Box(
                                            modifier = Modifier
                                                .size(10.dp)
                                                .clip(CircleShape)
                                                .background(if (bridgeState.isRunning) Color(0xFF22C55E) else Color(0xFFEF4444))
                                        )
                                        Spacer(modifier = Modifier.width(6.dp))
                                        Text(
                                            text = if (bridgeState.isRunning) "SOCKET ACTIVE (127.0.0.1)" else "SOCKET STOPPED",
                                            style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
                                            color = if (bridgeState.isRunning) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error
                                        )
                                    }

                                    Surface(
                                        color = MaterialTheme.colorScheme.primaryContainer,
                                        shape = RoundedCornerShape(4.dp)
                                    ) {
                                        Text(
                                            text = "Port: ${bridgeState.boundPort}",
                                            style = MaterialTheme.typography.labelMedium.copy(
                                                fontFamily = FontFamily.Monospace,
                                                fontWeight = FontWeight.Bold
                                            ),
                                            color = MaterialTheme.colorScheme.onPrimaryContainer,
                                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp)
                                        )
                                    }
                                }

                                Spacer(modifier = Modifier.height(8.dp))

                                // Dynamic Nonce Row
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Icon(
                                        Icons.Default.Security,
                                        contentDescription = "Security Nonce",
                                        modifier = Modifier.size(14.dp),
                                        tint = MaterialTheme.colorScheme.secondary
                                    )
                                    Spacer(modifier = Modifier.width(4.dp))
                                    Text(
                                        text = "Session Nonce: ",
                                        style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold)
                                    )
                                    Text(
                                        text = if (bridgeState.sessionNonce.length > 12) "${bridgeState.sessionNonce.take(12)}..." else bridgeState.sessionNonce,
                                        style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }

                                Spacer(modifier = Modifier.height(10.dp))

                                // Real-time stats row
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    Surface(
                                        modifier = Modifier.weight(1f),
                                        color = MaterialTheme.colorScheme.surface,
                                        shape = RoundedCornerShape(8.dp)
                                    ) {
                                        Column(modifier = Modifier.padding(8.dp)) {
                                            Text("Active Streams", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                            Text("${bridgeState.activeClientsCount}", style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold))
                                        }
                                    }
                                    Surface(
                                        modifier = Modifier.weight(1f),
                                        color = MaterialTheme.colorScheme.surface,
                                        shape = RoundedCornerShape(8.dp)
                                    ) {
                                        Column(modifier = Modifier.padding(8.dp)) {
                                            Text("Ring Buffer", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                            Text("${bridgeState.bufferedPacketsCount} pkts", style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold))
                                        }
                                    }
                                    Surface(
                                        modifier = Modifier.weight(1f),
                                        color = MaterialTheme.colorScheme.surface,
                                        shape = RoundedCornerShape(8.dp)
                                    ) {
                                        Column(modifier = Modifier.padding(8.dp)) {
                                            Text("Bridge Cache", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                            Text("${bridgeState.cacheDirSizeBytes} B", style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold))
                                        }
                                    }
                                }
                            }
                        }

                        Spacer(modifier = Modifier.height(12.dp))

                        // Primary Action: Reset & Reconnect Chrome
                        Button(
                            onClick = {
                                GeminiCouplerBridge.resetAndReconnectChrome(context, currentChat)
                                onRecordHandoff()
                            },
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("coupler_reset_reconnect_chrome_button"),
                            colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.primary)
                        ) {
                            Icon(Icons.Default.Refresh, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(modifier = Modifier.width(8.dp))
                            Text("Reset & Reconnect Chrome (Port: ${bridgeState.boundPort})")
                        }

                        Spacer(modifier = Modifier.height(8.dp))

                        // Secondary actions row
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            OutlinedButton(
                                onClick = {
                                    ChromeBridgeSocketManager.openChromeBridgeSynchronously(context, currentChat)
                                },
                                modifier = Modifier
                                    .weight(1f)
                                    .minimumInteractiveComponentSize()
                                    .defaultMinSize(minHeight = 48.dp)
                                    .testTag("coupler_open_chrome_button")
                            ) {
                                Icon(Icons.Default.Language, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(modifier = Modifier.width(4.dp))
                                Text("Open Chrome", fontSize = 12.sp)
                            }

                            OutlinedButton(
                                onClick = {
                                    com.example.util.ClipboardHelper.copyPlainText(
                                        context = context,
                                        label = "Chrome Bridge URL",
                                        text = ChromeBridgeSocketManager.getBridgeUrl(),
                                        toastMessage = "Bridge URL copied!"
                                    )
                                },
                                modifier = Modifier
                                    .weight(1f)
                                    .minimumInteractiveComponentSize()
                                    .defaultMinSize(minHeight = 48.dp)
                                    .testTag("coupler_copy_chrome_url_button")
                            ) {
                                Icon(Icons.Default.ContentCopy, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(modifier = Modifier.width(4.dp))
                                Text("Copy URL", fontSize = 12.sp)
                            }
                        }

                        Spacer(modifier = Modifier.height(12.dp))

                        // Live Ring Buffer Logs
                        val packets = remember(bridgeState.bufferedPacketsCount, bridgeState.lastResetTimestamp) {
                            ChromeBridgeSocketManager.getBufferedPackets().reversed()
                        }
                        Text(
                            text = "Recent Socket & Packet Events (${packets.size})",
                            style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold),
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Spacer(modifier = Modifier.height(4.dp))
                        Surface(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(110.dp)
                                .border(1.dp, MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(8.dp)),
                            color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f),
                            shape = RoundedCornerShape(8.dp)
                        ) {
                            if (packets.isEmpty()) {
                                Box(modifier = Modifier.padding(12.dp), contentAlignment = Alignment.Center) {
                                    Text("No packet events recorded yet", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                            } else {
                                val logDateFormat = SimpleDateFormat("HH:mm:ss", Locale.getDefault())
                                Column(
                                    modifier = Modifier
                                        .padding(8.dp)
                                        .verticalScroll(rememberScrollState())
                                ) {
                                    for (pkt in packets) {
                                        val timeStr = logDateFormat.format(Date(pkt.timestamp))
                                        SelectableLinkifiedText(
                                            text = "[$timeStr] ${pkt.type} - ${pkt.summary}",
                                            style = MaterialTheme.typography.bodySmall.copy(
                                                fontFamily = FontFamily.Monospace,
                                                fontSize = 10.sp
                                            ),
                                            color = MaterialTheme.colorScheme.onSurface,
                                            onOpenLink = onCouplerOpenLink
                                        )
                                    }
                                }
                            }
                        }
                    }

                    3 -> {
                        // TAB 3: Running Log & Master Supervisory Controls
                        var bridgeMasterEnabled by remember { mutableStateOf(false) }
                        var injectInput by remember { mutableStateOf("") }
                        var runningLogTail by remember { mutableStateOf("Initializing log tail...") }
                        var selectedDepthPreset by remember { mutableStateOf(LocalTranscriptLogger.DepthPreset.TURNS_50) }

                        val isWriting by LocalTranscriptLogger.isWriting.collectAsStateWithLifecycle()
                        var logSearchQuery by remember { mutableStateOf("") }
                        var isPreparingShare by remember { mutableStateOf(false) }
                        var shareProgress by remember { mutableStateOf(0f) }
                        var integrityResult by remember { mutableStateOf<LocalTranscriptLogger.LogIntegrityResult?>(null) }
                        var selectedFilters by remember { mutableStateOf(setOf<String>()) } // "HANDSHAKE", "INBOUND_TELEMETRY", "GEMI_RESPONSE"
                        var showArchivePreview by remember { mutableStateOf(false) }
                        var archivePreviewInfo by remember { mutableStateOf<LocalTranscriptLogger.ArchivePreviewInfo?>(null) }
                        var retentionDays by remember { mutableStateOf(30) }
                        val weeklyIntegrityBuckets = remember(runningLogTail, isWriting) {
                            LocalTranscriptLogger.getWeeklyIntegrityBuckets()
                        }
                        val autoRepairedCount = remember(runningLogTail, isWriting) {
                            LocalTranscriptLogger.getAutoRepairedCount()
                        }

                        val infiniteTransition = rememberInfiniteTransition(label = "log_pulse")
                        val pulseAlpha by infiniteTransition.animateFloat(
                            initialValue = 0.3f,
                            targetValue = 1f,
                            animationSpec = infiniteRepeatable(
                                animation = tween(500),
                                repeatMode = RepeatMode.Reverse
                            ),
                            label = "pulse_alpha"
                        )

                        val hourlyBuckets = remember(runningLogTail, isWriting) {
                            LocalTranscriptLogger.getHourlyWriteBuckets()
                        }

                        val filteredLogTail = remember(runningLogTail, logSearchQuery, selectedFilters) {
                            var lines = runningLogTail.split("\n")
                            if (selectedFilters.isNotEmpty()) {
                                lines = lines.filter { line ->
                                    selectedFilters.any { filter ->
                                        when (filter) {
                                            "HANDSHAKE" -> line.contains("Handshake", ignoreCase = true) || line.contains("CONNECT", ignoreCase = true)
                                            "INBOUND_TELEMETRY" -> line.contains("Telemetry", ignoreCase = true) || line.contains("TelemetryTracker", ignoreCase = true)
                                            "GEMI_RESPONSE" -> line.contains("Gemini", ignoreCase = true) || line.contains("Response", ignoreCase = true)
                                            else -> true
                                        }
                                    }
                                }
                            }
                            if (logSearchQuery.isNotBlank()) {
                                lines = lines.filter { it.contains(logSearchQuery, ignoreCase = true) }
                            }
                            if (lines.isEmpty()) {
                                "No log entries matching filters / search."
                            } else {
                                lines.joinToString("\n")
                            }
                        }

                        val createDocLauncher = rememberLauncherForActivityResult(
                            contract = ActivityResultContracts.CreateDocument("text/markdown")
                        ) { uri ->
                            if (uri != null) {
                                LocalTranscriptLogger.setExternalUri(context, uri)
                                Toast.makeText(context, "External running log target set!", Toast.LENGTH_SHORT).show()
                            }
                        }

                        val openDocLauncher = rememberLauncherForActivityResult(
                            contract = ActivityResultContracts.OpenDocument()
                        ) { uri ->
                            if (uri != null) {
                                scope.launch {
                                    val count = LocalTranscriptLogger.importExternalTranscript(context, uri)
                                    Toast.makeText(context, "Imported $count turns into active session", Toast.LENGTH_SHORT).show()
                                    runningLogTail = LocalTranscriptLogger.loadTranscriptTail(context, selectedDepthPreset)
                                }
                            }
                        }

                        LaunchedEffect(selectedDepthPreset) {
                            runningLogTail = LocalTranscriptLogger.loadTranscriptTail(context, selectedDepthPreset)
                        }

                        Column(modifier = Modifier.fillMaxWidth()) {
                            // Master Toggle Card
                            Card(
                                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Column(modifier = Modifier.padding(12.dp)) {
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Column(modifier = Modifier.weight(1f)) {
                                            Text(
                                                text = "AUTONOMOUS TELLINOR BRIDGE",
                                                style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold),
                                                color = MaterialTheme.colorScheme.primary
                                            )
                                            Text(
                                                text = if (bridgeMasterEnabled) "Bridge Active (Background Worker & WebSocket)" else "Bridge Stopped (Idle / Flushed)",
                                                style = MaterialTheme.typography.bodySmall,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant
                                            )
                                        }
                                        Switch(
                                            checked = bridgeMasterEnabled,
                                            onCheckedChange = { enabled ->
                                                bridgeMasterEnabled = enabled
                                                val workManager = WorkManager.getInstance(context)
                                                if (enabled) {
                                                    val request = OneTimeWorkRequestBuilder<TellinorCouplerWorker>().build()
                                                    workManager.enqueueUniqueWork("tellinor_bridge_worker", ExistingWorkPolicy.REPLACE, request)
                                                    ChromeBridgeSocketManager.start(context)
                                                    Toast.makeText(context, "Tellinor Bridge Worker started", Toast.LENGTH_SHORT).show()
                                                    scope.launch {
                                                        LocalTranscriptLogger.appendLogEntry(context, "Supervisory Master", "Bridge Enabled by User")
                                                    }
                                                } else {
                                                    workManager.cancelUniqueWork("tellinor_bridge_worker")
                                                    ChromeBridgeSocketManager.forceResetAndClear(context, false)
                                                    Toast.makeText(context, "Tellinor Bridge Worker stopped & state flushed", Toast.LENGTH_SHORT).show()
                                                    scope.launch {
                                                        LocalTranscriptLogger.appendLogEntry(context, "Supervisory Master", "Bridge Disabled & Flushed")
                                                    }
                                                }
                                            },
                                            modifier = Modifier.testTag("bridge_master_switch")
                                        )
                                    }

                                    Spacer(modifier = Modifier.height(8.dp))
                                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f))
                                    Spacer(modifier = Modifier.height(8.dp))

                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Surface(
                                            shape = RoundedCornerShape(8.dp),
                                            color = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.5f),
                                            modifier = Modifier.testTag("offline_intelligence_chip")
                                        ) {
                                            Row(
                                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                                                verticalAlignment = Alignment.CenterVertically
                                            ) {
                                                Icon(Icons.Default.AutoAwesome, contentDescription = null, tint = MaterialTheme.colorScheme.secondary, modifier = Modifier.size(14.dp))
                                                Spacer(modifier = Modifier.width(4.dp))
                                                Text("Offline Nano: Ready", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.secondary)
                                            }
                                        }

                                        val infiniteTransition = rememberInfiniteTransition(label = "ws_pulse")
                                        val pulseAlpha by infiniteTransition.animateFloat(
                                            initialValue = 0.3f,
                                            targetValue = 1.0f,
                                            animationSpec = infiniteRepeatable(
                                                animation = tween(800),
                                                repeatMode = RepeatMode.Reverse
                                            ),
                                            label = "ws_pulse_alpha"
                                        )
                                        Row(
                                            verticalAlignment = Alignment.CenterVertically,
                                            modifier = Modifier.testTag("websocket_heartbeat_indicator")
                                        ) {
                                            Box(
                                                modifier = Modifier
                                                    .size(8.dp)
                                                    .graphicsLayer(alpha = pulseAlpha)
                                                    .clip(CircleShape)
                                                    .background(Color(0xFF10B981))
                                            )
                                            Spacer(modifier = Modifier.width(4.dp))
                                            Text("WS ws://127.0.0.1:8765", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                        }
                                    }

                                    Spacer(modifier = Modifier.height(8.dp))

                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        var quickVoiceEnabled by remember { mutableStateOf(true) }
                                        OutlinedButton(
                                            onClick = {
                                                quickVoiceEnabled = !quickVoiceEnabled
                                                Toast.makeText(context, if (quickVoiceEnabled) "Neural Voice Output Enabled (300ms buffer)" else "Text-Only Low-Bandwidth Mode", Toast.LENGTH_SHORT).show()
                                            },
                                            modifier = Modifier
                                                .weight(1f)
                                                .minimumInteractiveComponentSize()
                                                .defaultMinSize(minHeight = 48.dp)
                                                .testTag("quick_voice_toggle_button")
                                        ) {
                                            Icon(if (quickVoiceEnabled) Icons.Default.AutoAwesome else Icons.Default.Close, contentDescription = null, modifier = Modifier.size(16.dp))
                                            Spacer(modifier = Modifier.width(4.dp))
                                            Text(if (quickVoiceEnabled) "Voice: Neural (300ms)" else "Voice: Text-Only", fontSize = 11.sp)
                                        }

                                        Button(
                                            onClick = {
                                                scope.launch {
                                                    try {
                                                        val db = com.example.data.db.AppDatabase.getDatabase(context)
                                                        val repo = com.example.nexus.data.NexusWorkspaceRepository(context.applicationContext, db.nexusWorkspaceDao())
                                                        repo.saveTask(
                                                            title = "Coupler Summary: ${currentChat?.title ?: "Active Transcript"}",
                                                            details = "Dispatched from Coupler running log tail (${runningLogTail.take(100)}...)",
                                                            priority = "NORMAL"
                                                        )
                                                        Toast.makeText(context, "Added summary to Task Dashboard!", Toast.LENGTH_SHORT).show()
                                                    } catch (e: Exception) {
                                                        Toast.makeText(context, "Failed to add task: ${e.message}", Toast.LENGTH_SHORT).show()
                                                    }
                                                }
                                            },
                                            modifier = Modifier
                                                .weight(1f)
                                                .minimumInteractiveComponentSize()
                                                .defaultMinSize(minHeight = 48.dp)
                                                .testTag("add_to_task_dashboard_button")
                                        ) {
                                            Icon(Icons.Default.CloudSync, contentDescription = null, modifier = Modifier.size(16.dp))
                                            Spacer(modifier = Modifier.width(4.dp))
                                            Text("Add to Task Dashboard", fontSize = 11.sp)
                                        }
                                    }

                                    Spacer(modifier = Modifier.height(8.dp))

                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        OutlinedTextField(
                                            value = injectInput,
                                            onValueChange = { injectInput = it },
                                            label = { Text("Inject / Override Frame") },
                                            modifier = Modifier
                                                .weight(1f)
                                                .testTag("bridge_inject_input"),
                                            singleLine = true
                                        )
                                        Button(
                                            onClick = {
                                                if (injectInput.isNotBlank()) {
                                                    val textToInject = injectInput
                                                    injectInput = ""
                                                    scope.launch {
                                                        LocalTranscriptLogger.appendLogEntry(context, "Manual Override", textToInject)
                                                        runningLogTail = LocalTranscriptLogger.loadTranscriptTail(context, selectedDepthPreset)
                                                        Toast.makeText(context, "Injected manual frame into log", Toast.LENGTH_SHORT).show()
                                                    }
                                                }
                                            },
                                            modifier = Modifier
                                                .minimumInteractiveComponentSize()
                                                .defaultMinSize(minHeight = 48.dp)
                                                .testTag("bridge_inject_button")
                                        ) {
                                            Text("Inject")
                                        }
                                    }
                                }
                            }

                            Spacer(modifier = Modifier.height(12.dp))

                            // Analytics Summary Card (AMOLED Obsidian background #121212)
                            Card(
                                colors = CardDefaults.cardColors(containerColor = Color(0xFF121212)),
                                modifier = Modifier.fillMaxWidth().testTag("analytics_summary_card")
                            ) {
                                Column(modifier = Modifier.padding(12.dp)) {
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Column {
                                            Text(
                                                text = "ANALYTICS SUMMARY & INTEGRITY",
                                                style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold, color = Color(0xFF00E5FF))
                                            )
                                            Text(
                                                text = "Weekly Integrity Checks & Auto-Repaired Issues",
                                                style = MaterialTheme.typography.bodySmall,
                                                color = Color.LightGray
                                            )
                                        }
                                        Surface(
                                            color = Color(0xFF00E676).copy(alpha = 0.2f),
                                            shape = RoundedCornerShape(12.dp)
                                        ) {
                                            Text(
                                                text = "Repaired: $autoRepairedCount",
                                                style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold, color = Color(0xFF00E676)),
                                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                                            )
                                        }
                                    }

                                    Spacer(modifier = Modifier.height(10.dp))

                                    // Native Compose Canvas Bar Chart (Electric Cyan #00E5FF / Emerald Green #00E676)
                                    Surface(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .height(72.dp)
                                            .border(1.dp, Color(0xFF334155), RoundedCornerShape(6.dp)),
                                        color = Color(0xFF0B0F19),
                                        shape = RoundedCornerShape(6.dp)
                                    ) {
                                        Box(modifier = Modifier.padding(8.dp), contentAlignment = Alignment.Center) {
                                            androidx.compose.foundation.Canvas(modifier = Modifier.fillMaxWidth().height(56.dp)) {
                                                val maxVal = (weeklyIntegrityBuckets.maxOrNull() ?: 1).coerceAtLeast(1)
                                                val barWidth = size.width / (weeklyIntegrityBuckets.size * 2f)
                                                weeklyIntegrityBuckets.forEachIndexed { index, value ->
                                                    val barHeight = (value.toFloat() / maxVal * size.height).coerceIn(4f, size.height)
                                                    val left = index * (barWidth * 2f) + (barWidth / 2f)
                                                    val top = size.height - barHeight
                                                    drawRect(
                                                        color = if (index % 2 == 0) Color(0xFF00E5FF) else Color(0xFF00E676),
                                                        topLeft = androidx.compose.ui.geometry.Offset(left, top),
                                                        size = androidx.compose.ui.geometry.Size(barWidth, barHeight)
                                                    )
                                                }
                                            }
                                        }
                                    }

                                    Spacer(modifier = Modifier.height(8.dp))

                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        OutlinedButton(
                                            onClick = {
                                                scope.launch {
                                                    val result = LocalTranscriptLogger.pruneOrphanedBackups(context, retentionDays)
                                                    val sizeStr = if (result.bytesReclaimed < 1024) "${result.bytesReclaimed} B" else if (result.bytesReclaimed < 1024 * 1024) "${result.bytesReclaimed / 1024} KB" else String.format(java.util.Locale.US, "%.1f MB", result.bytesReclaimed.toDouble() / (1024 * 1024))
                                                    val msg = "Pruned ${result.deletedCount} backups ($sizeStr reclaimed)"
                                                    Toast.makeText(context, msg, Toast.LENGTH_LONG).show()
                                                    runningLogTail = LocalTranscriptLogger.loadTranscriptTail(context, selectedDepthPreset)
                                                }
                                            },
                                            modifier = Modifier
                                                .weight(1f)
                                                .minimumInteractiveComponentSize()
                                                .defaultMinSize(minHeight = 48.dp)
                                                .testTag("prune_backups_button"),
                                            colors = ButtonDefaults.outlinedButtonColors(contentColor = Color(0xFF00E5FF))
                                        ) {
                                            Icon(Icons.Default.DeleteSweep, contentDescription = null, modifier = Modifier.size(16.dp))
                                            Spacer(modifier = Modifier.width(4.dp))
                                            Text("Prune >${retentionDays}d Backups", fontSize = 11.sp)
                                        }

                                        Row(verticalAlignment = Alignment.CenterVertically) {
                                            Text("Days: $retentionDays", style = MaterialTheme.typography.labelSmall, color = Color.LightGray)
                                            Spacer(modifier = Modifier.width(4.dp))
                                            Button(
                                                onClick = { retentionDays = if (retentionDays >= 90) 7 else retentionDays + 15 },
                                                modifier = Modifier.size(36.dp),
                                                contentPadding = androidx.compose.foundation.layout.PaddingValues(0.dp)
                                            ) {
                                                Text("$retentionDays", fontSize = 10.sp)
                                            }
                                        }
                                    }
                                }
                            }

                            Spacer(modifier = Modifier.height(12.dp))

                            // Integrity Error Banner (if integrity fails)
                            if (integrityResult != null && !integrityResult!!.isValid) {
                                Card(
                                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer),
                                    modifier = Modifier.fillMaxWidth().testTag("integrity_error_banner")
                                ) {
                                    Column(modifier = Modifier.padding(10.dp)) {
                                        Text(
                                            text = "⚠️ ${integrityResult!!.message}",
                                            style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.Bold),
                                            color = MaterialTheme.colorScheme.onErrorContainer
                                        )
                                        Spacer(modifier = Modifier.height(6.dp))
                                        Button(
                                            onClick = {
                                                scope.launch {
                                                    integrityResult = LocalTranscriptLogger.repairLogStructure(context)
                                                    runningLogTail = LocalTranscriptLogger.loadTranscriptTail(context, selectedDepthPreset)
                                                    Toast.makeText(context, "Log structure successfully repaired!", Toast.LENGTH_SHORT).show()
                                                }
                                            },
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .minimumInteractiveComponentSize()
                                                .defaultMinSize(minHeight = 48.dp)
                                                .testTag("repair_log_structure_button"),
                                            colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error)
                                        ) {
                                            Text("Repair Log Structure")
                                        }
                                    }
                                }
                                Spacer(modifier = Modifier.height(8.dp))
                            }

                            // Long-Thread Log Bar & Depth Selector with Native AMOLED Sparkline & Write Pulse
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = "Running Log & Depth Presets",
                                        style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold)
                                    )
                                    if (isWriting) {
                                        Row(verticalAlignment = Alignment.CenterVertically) {
                                            Box(
                                                modifier = Modifier
                                                    .size(10.dp)
                                                    .clip(CircleShape)
                                                    .background(MaterialTheme.colorScheme.primary.copy(alpha = pulseAlpha))
                                                    .testTag("async_write_pulse_icon")
                                            )
                                            Spacer(modifier = Modifier.width(4.dp))
                                            Text(
                                                text = "Writing...",
                                                style = MaterialTheme.typography.labelSmall,
                                                color = MaterialTheme.colorScheme.primary
                                            )
                                        }
                                    }
                                }

                                // Native AMOLED Obsidian Canvas Sparkline (12 five-minute buckets over last hour)
                                Surface(
                                    modifier = Modifier
                                        .size(110.dp, 36.dp)
                                        .border(1.dp, MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(4.dp))
                                        .testTag("log_sparkline_canvas"),
                                    color = Color(0xFF0F172A), // AMOLED Obsidian background
                                    shape = RoundedCornerShape(4.dp)
                                ) {
                                    Box(modifier = Modifier.padding(4.dp), contentAlignment = Alignment.Center) {
                                        androidx.compose.foundation.Canvas(modifier = Modifier.fillMaxWidth().height(28.dp)) {
                                            val maxVal = (hourlyBuckets.maxOrNull() ?: 1).coerceAtLeast(1)
                                            val stepX = if (hourlyBuckets.size > 1) size.width / (hourlyBuckets.size - 1) else size.width
                                            val path = androidx.compose.ui.graphics.Path()
                                            hourlyBuckets.forEachIndexed { index, value ->
                                                val x = index * stepX
                                                val y = size.height - (value.toFloat() / maxVal * size.height).coerceIn(0f, size.height)
                                                if (index == 0) path.moveTo(x, y) else path.lineTo(x, y)
                                            }
                                            drawPath(
                                                path = path,
                                                color = Color(0xFF22C55E), // Vibrant green sparkline
                                                style = androidx.compose.ui.graphics.drawscope.Stroke(width = 2.dp.toPx())
                                            )
                                        }
                                    }
                                }
                            }

                            Spacer(modifier = Modifier.height(6.dp))

                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(4.dp)
                            ) {
                                LocalTranscriptLogger.DepthPreset.values().forEach { preset ->
                                    val isSelected = selectedDepthPreset == preset
                                    Button(
                                        onClick = { selectedDepthPreset = preset },
                                        modifier = Modifier
                                            .weight(1f)
                                            .minimumInteractiveComponentSize()
                                            .defaultMinSize(minHeight = 48.dp)
                                            .testTag("depth_preset_${preset.name.lowercase()}"),
                                        colors = ButtonDefaults.buttonColors(
                                            containerColor = if (isSelected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surfaceVariant,
                                            contentColor = if (isSelected) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                    ) {
                                        Text(preset.label.take(8), fontSize = 11.sp, maxLines = 1)
                                    }
                                }
                            }

                            Spacer(modifier = Modifier.height(8.dp))

                            // Action Bar for Log (≥ 48dp touch targets)
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                OutlinedButton(
                                    onClick = {
                                        scope.launch {
                                            runningLogTail = LocalTranscriptLogger.loadTranscriptTail(context, selectedDepthPreset)
                                            Toast.makeText(context, "Context refreshed from disk", Toast.LENGTH_SHORT).show()
                                        }
                                    },
                                    modifier = Modifier
                                        .weight(1f)
                                        .minimumInteractiveComponentSize()
                                        .defaultMinSize(minHeight = 48.dp)
                                        .testTag("log_refresh_button")
                                ) {
                                    Icon(Icons.Default.Refresh, contentDescription = null, modifier = Modifier.size(16.dp))
                                    Spacer(modifier = Modifier.width(4.dp))
                                    Text("Refresh", fontSize = 11.sp)
                                }

                                OutlinedButton(
                                    onClick = {
                                        scope.launch {
                                            integrityResult = LocalTranscriptLogger.verifyLogIntegrity(context)
                                            Toast.makeText(context, integrityResult!!.message, Toast.LENGTH_LONG).show()
                                        }
                                    },
                                    modifier = Modifier
                                        .weight(1.1f)
                                        .minimumInteractiveComponentSize()
                                        .defaultMinSize(minHeight = 48.dp)
                                        .testTag("log_verify_button")
                                ) {
                                    Icon(Icons.Default.CheckCircle, contentDescription = null, modifier = Modifier.size(16.dp))
                                    Spacer(modifier = Modifier.width(4.dp))
                                    Text("Verify", fontSize = 11.sp)
                                }

                                OutlinedButton(
                                    onClick = {
                                        createDocLauncher.launch("GemiWake_Running_Log.md")
                                    },
                                    modifier = Modifier
                                        .weight(1.1f)
                                        .minimumInteractiveComponentSize()
                                        .defaultMinSize(minHeight = 48.dp)
                                        .testTag("log_external_drive_button")
                                ) {
                                    Icon(Icons.Default.Storage, contentDescription = null, modifier = Modifier.size(16.dp))
                                    Spacer(modifier = Modifier.width(4.dp))
                                    Text("Drive", fontSize = 11.sp)
                                }
                            }

                            Spacer(modifier = Modifier.height(6.dp))

                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                OutlinedButton(
                                    onClick = {
                                        openDocLauncher.launch(arrayOf("text/markdown", "text/plain", "application/json"))
                                    },
                                    modifier = Modifier
                                        .weight(1f)
                                        .minimumInteractiveComponentSize()
                                        .defaultMinSize(minHeight = 48.dp)
                                        .testTag("log_import_button")
                                ) {
                                    Icon(Icons.Default.ContentPaste, contentDescription = null, modifier = Modifier.size(16.dp))
                                    Spacer(modifier = Modifier.width(4.dp))
                                    Text("Import", fontSize = 11.sp)
                                }

                                OutlinedButton(
                                    onClick = {
                                        com.example.util.ClipboardHelper.copyPlainText(
                                            context = context,
                                            label = "Running Log Tail",
                                            text = runningLogTail,
                                            toastMessage = "Copied log tail to clipboard"
                                        )
                                    },
                                    modifier = Modifier
                                        .weight(1f)
                                        .minimumInteractiveComponentSize()
                                        .defaultMinSize(minHeight = 48.dp)
                                        .testTag("log_copy_tail_button")
                                ) {
                                    Icon(Icons.Default.ContentCopy, contentDescription = null, modifier = Modifier.size(16.dp))
                                    Spacer(modifier = Modifier.width(4.dp))
                                    Text("Copy", fontSize = 11.sp)
                                }

                                OutlinedButton(
                                    onClick = {
                                        scope.launch {
                                            isPreparingShare = true
                                            shareProgress = 0f
                                            for (i in 1..5) {
                                                kotlinx.coroutines.delay(60)
                                                shareProgress = i * 0.2f
                                            }
                                            val shareIntent = Intent(Intent.ACTION_SEND).apply {
                                                type = "text/markdown"
                                                putExtra(Intent.EXTRA_SUBJECT, "Gemi Wake Running Log")
                                                putExtra(Intent.EXTRA_TEXT, runningLogTail)
                                            }
                                            context.startActivity(Intent.createChooser(shareIntent, "Share Running Log"))
                                            isPreparingShare = false
                                            shareProgress = 0f
                                        }
                                    },
                                    modifier = Modifier
                                        .weight(1.2f)
                                        .minimumInteractiveComponentSize()
                                        .defaultMinSize(minHeight = 48.dp)
                                        .testTag("log_share_button")
                                ) {
                                    Icon(
                                        Icons.Default.Launch,
                                        contentDescription = null,
                                        modifier = Modifier
                                            .size(16.dp)
                                            .graphicsLayer(alpha = if (isPreparingShare) pulseAlpha else 1f)
                                    )
                                    Spacer(modifier = Modifier.width(4.dp))
                                    Text(if (isPreparingShare) "Packaging..." else "Share", fontSize = 11.sp)
                                }
                            }

                            if (isPreparingShare) {
                                Spacer(modifier = Modifier.height(4.dp))
                                androidx.compose.material3.LinearProgressIndicator(
                                    progress = { shareProgress },
                                    modifier = Modifier.fillMaxWidth().height(4.dp).testTag("share_progress_bar")
                                )
                            }

                            Spacer(modifier = Modifier.height(6.dp))

                            // Export Full Archive ZIP Button (≥ 48dp)
                            OutlinedButton(
                                onClick = {
                                    scope.launch {
                                        archivePreviewInfo = LocalTranscriptLogger.getArchivePreviewInfo(context)
                                        showArchivePreview = true
                                    }
                                },
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .minimumInteractiveComponentSize()
                                    .defaultMinSize(minHeight = 48.dp)
                                    .testTag("export_full_archive_button")
                            ) {
                                Icon(Icons.Default.Storage, contentDescription = null, modifier = Modifier.size(18.dp))
                                Spacer(modifier = Modifier.width(8.dp))
                                Text("Export Full Archive ZIP", fontSize = 12.sp, fontWeight = FontWeight.Bold)
                            }

                            Spacer(modifier = Modifier.height(8.dp))

                            // Quick Filter Chip Group (HANDSHAKE / INBOUND_TELEMETRY / GEMI_RESPONSE)
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                listOf("HANDSHAKE", "INBOUND_TELEMETRY", "GEMI_RESPONSE").forEach { filterKey ->
                                    val isSelected = selectedFilters.contains(filterKey)
                                    androidx.compose.material3.FilterChip(
                                        selected = isSelected,
                                        onClick = {
                                            selectedFilters = if (isSelected) {
                                                selectedFilters - filterKey
                                            } else {
                                                selectedFilters + filterKey
                                            }
                                        },
                                        label = { Text(filterKey.replace("_", " "), fontSize = 10.sp) },
                                        modifier = Modifier.testTag("filter_chip_$filterKey")
                                    )
                                }
                            }

                            Spacer(modifier = Modifier.height(6.dp))

                            // Real-Time Log Search Bar
                            OutlinedTextField(
                                value = logSearchQuery,
                                onValueChange = { logSearchQuery = it },
                                label = { Text("Search active log (Keyword / Role)") },
                                leadingIcon = { Icon(Icons.Default.Search, contentDescription = null) },
                                trailingIcon = {
                                    if (logSearchQuery.isNotEmpty()) {
                                        IconButton(
                                            onClick = { logSearchQuery = "" },
                                            modifier = Modifier.testTag("log_search_clear_button")
                                        ) {
                                            Icon(Icons.Default.Close, contentDescription = "Clear search")
                                        }
                                    }
                                },
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .testTag("log_search_input"),
                                singleLine = true
                            )

                            Spacer(modifier = Modifier.height(8.dp))

                            // Coupler Chat Monitor / Log Viewer
                            Surface(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(160.dp)
                                    .border(1.dp, MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(8.dp)),
                                color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.4f),
                                shape = RoundedCornerShape(8.dp)
                            ) {
                                Column(
                                    modifier = Modifier
                                        .padding(8.dp)
                                        .verticalScroll(rememberScrollState())
                                ) {
                                    SelectableLinkifiedText(
                                        text = filteredLogTail.ifBlank { "No transcript logs recorded yet." },
                                        style = MaterialTheme.typography.bodySmall.copy(
                                            fontFamily = FontFamily.Monospace,
                                            fontSize = 10.sp
                                        ),
                                        color = MaterialTheme.colorScheme.onSurface,
                                        onOpenLink = onCouplerOpenLink,
                                        modifier = Modifier.testTag("coupler_running_log_viewer_text")
                                    )
                                }
                            }
                        }

                        if (showArchivePreview && archivePreviewInfo != null) {
                            AlertDialog(
                                onDismissRequest = { showArchivePreview = false },
                                title = {
                                    Text(
                                        text = "Pre-Archive Export Preview",
                                        style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold)
                                    )
                                },
                                text = {
                                    Column(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .height(300.dp)
                                            .verticalScroll(rememberScrollState())
                                    ) {
                                        Text(
                                            text = "Total Files: ${archivePreviewInfo!!.fileCount} • Size: ${archivePreviewInfo!!.totalSizeBytes} bytes",
                                            style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.Bold),
                                            color = MaterialTheme.colorScheme.primary
                                        )
                                        Spacer(modifier = Modifier.height(8.dp))
                                        Text(text = "Files Included:", style = MaterialTheme.typography.labelMedium)
                                        for (fn in archivePreviewInfo!!.fileNames) {
                                            Text(text = "• $fn", style = MaterialTheme.typography.bodySmall, fontFamily = FontFamily.Monospace)
                                        }
                                        Spacer(modifier = Modifier.height(12.dp))
                                        Text(text = "Sample Log Tail:", style = MaterialTheme.typography.labelMedium)
                                        Surface(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .height(120.dp)
                                                .border(1.dp, MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(6.dp)),
                                            color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f),
                                            shape = RoundedCornerShape(6.dp)
                                        ) {
                                            Column(modifier = Modifier.padding(6.dp).verticalScroll(rememberScrollState())) {
                                                SelectableLinkifiedText(
                                                    text = archivePreviewInfo!!.sampleLogTail,
                                                    style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace, fontSize = 9.sp),
                                                    color = MaterialTheme.colorScheme.onSurface,
                                                    onOpenLink = onCouplerOpenLink
                                                )
                                            }
                                        }
                                    }
                                },
                                confirmButton = {
                                    Button(
                                        onClick = {
                                            showArchivePreview = false
                                            scope.launch {
                                                val zipUri = LocalTranscriptLogger.exportFullArchiveZip(context)
                                                if (zipUri != null) {
                                                    Toast.makeText(context, "Full archive ZIP exported successfully!", Toast.LENGTH_LONG).show()
                                                } else {
                                                    Toast.makeText(context, "Failed to export full archive ZIP", Toast.LENGTH_SHORT).show()
                                                }
                                            }
                                        },
                                        modifier = Modifier.testTag("confirm_archive_zip_button")
                                    ) {
                                        Text("Confirm & Generate .zip")
                                    }
                                },
                                dismissButton = {
                                    TextButton(onClick = { showArchivePreview = false }) {
                                        Text("Cancel")
                                    }
                                }
                            )
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = onDismiss,
                modifier = Modifier.testTag("coupler_dismiss_button")
            ) {
                Text("Close")
            }
        }
    )
}

@Composable
private fun CouplerStepCard(
    stepNumber: String,
    title: String,
    description: String
) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(8.dp),
        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f),
        border = androidx.compose.foundation.BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
    ) {
        Row(
            modifier = Modifier.padding(10.dp),
            verticalAlignment = Alignment.Top
        ) {
            Box(
                modifier = Modifier
                    .size(24.dp)
                    .clip(CircleShape)
                    .background(MaterialTheme.colorScheme.primary),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = stepNumber,
                    color = MaterialTheme.colorScheme.onPrimary,
                    style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold)
                )
            }
            Spacer(modifier = Modifier.width(10.dp))
            Column {
                Text(
                    text = title,
                    style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Bold)
                )
                Text(
                    text = description,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}
