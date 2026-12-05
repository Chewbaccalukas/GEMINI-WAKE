package com.example.ui.components

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Bookmark
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.LockOpen
import androidx.compose.material.icons.filled.NotificationsActive
import androidx.compose.material.icons.filled.Psychology
import androidx.compose.material.icons.filled.Security
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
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
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.data.model.ChatSession
import com.example.e2ee.EncryptedChatSyncManager
import com.example.navigation.GemiDeepLinkRouter
import com.example.voice.AiPersonaWakeProfile
import com.example.voice.CommonAppIntentPreset
import com.example.voice.ExternalAppTargetMode
import com.example.voice.PinnedTurnOption
import com.example.voice.SafeTriggerIntentDispatcher
import com.example.voice.ThreeWordGestureValidator
import com.example.voice.TriggerDispatchOutcome
import com.example.voice.VoiceStudioRouteEngine
import com.example.voice.VoiceStudioTargetType
import com.example.voice.VoiceStudioThreeWordRoute
import com.example.voice.WakeToExternalAppRule
import com.google.firebase.auth.FirebaseAuth
import kotlinx.coroutines.launch
import java.util.Locale

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun VoiceStudioThreeWordRoutesCard(
    chats: List<ChatSession>,
    pinnedTurnOptions: List<PinnedTurnOption> = emptyList(),
    activeWakeWords: Collection<String> = emptyList(),
    onTestRouteAction: (VoiceStudioThreeWordRoute) -> Unit,
    onTestDeepLinkUri: (String) -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    LaunchedEffect(context) {
        VoiceStudioRouteEngine.init(context)
    }

    val routes by VoiceStudioRouteEngine.threeWordRoutes.collectAsStateWithLifecycle()
    val lastTriggered by VoiceStudioRouteEngine.lastTriggeredBanner.collectAsStateWithLifecycle()

    var rawThreeWordInput by rememberSaveable { mutableStateOf("") }
    var labelInput by rememberSaveable { mutableStateOf("") }
    var selectedTargetType by rememberSaveable { mutableStateOf(VoiceStudioTargetType.SAVED_CHAT_THREAD) }
    var selectedChatId by rememberSaveable { mutableStateOf(chats.firstOrNull { !it.isDeleted }?.id ?: 0L) }
    var selectedTurnIdInput by rememberSaveable { mutableStateOf("") }
    var personaNameInput by rememberSaveable { mutableStateOf("Code Architect") }
    var personaPromptInput by rememberSaveable {
        mutableStateOf("Concise technical systems partner tuned for hands-free mobile/tablet reviews.")
    }
    var weblinkInput by rememberSaveable { mutableStateOf("https://") }
    var selectedAppMode by rememberSaveable { mutableStateOf(ExternalAppTargetMode.COMMON_INTENT) }
    var selectedCommonPreset by rememberSaveable { mutableStateOf(CommonAppIntentPreset.BROWSER) }
    var manualPackageInput by rememberSaveable { mutableStateOf("") }
    var shortcutUriInput by rememberSaveable { mutableStateOf("") }
    var customSlugInput by rememberSaveable { mutableStateOf("") }
    var dryRunTranscript by rememberSaveable { mutableStateOf("") }
    var feedbackMessage by rememberSaveable { mutableStateOf<String?>(null) }

    val activeChats = remember(chats) { chats.filter { !it.isDeleted } }
    val selectedChat = remember(activeChats, selectedChatId) {
        activeChats.firstOrNull { it.id == selectedChatId } ?: activeChats.firstOrNull()
    }
    val validation = remember(rawThreeWordInput, routes, activeWakeWords) {
        ThreeWordGestureValidator.validate(
            rawPhrase = rawThreeWordInput,
            existingRoutes = routes,
            activeWakeWords = activeWakeWords
        )
    }

    Card(
        modifier = modifier
            .fillMaxWidth()
            .testTag("voice_studio_three_word_routes_card"),
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceContainerLow
        ),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.25f))
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Row(
                    modifier = Modifier.weight(1f),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        imageVector = Icons.Default.GraphicEq,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Column {
                        Text(
                            text = "3-Word Voice Gestures & Deep Links",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold
                        )
                        Text(
                            text = "Map 3-word triggers to chats, pinned turns, personas, https:// links, or apps",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
                Surface(
                    shape = RoundedCornerShape(999.dp),
                    color = MaterialTheme.colorScheme.primaryContainer
                ) {
                    Text(
                        text = "${routes.size} active",
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onPrimaryContainer,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp)
                    )
                }
            }

            if (!lastTriggered.isNullOrBlank()) {
                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = MaterialTheme.colorScheme.tertiaryContainer,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("three_word_last_triggered_banner")
                ) {
                    Text(
                        text = lastTriggered.orEmpty(),
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onTertiaryContainer,
                        modifier = Modifier.padding(10.dp)
                    )
                }
            }

            OutlinedTextField(
                value = rawThreeWordInput,
                onValueChange = { rawThreeWordInput = it },
                label = { Text("Exact 3-Word Gesture (e.g. open deploy notes)") },
                singleLine = true,
                supportingText = {
                    val colorText = if (validation.isValid) {
                        "Valid 3-word trigger: \"${validation.normalizedPhrase}\""
                    } else {
                        "${validation.wordCount}/3 words • ${validation.message.orEmpty()}"
                    }
                    Text(colorText, maxLines = 2)
                },
                isError = rawThreeWordInput.isNotBlank() && !validation.isValid,
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("three_word_phrase_input")
            )

            OutlinedTextField(
                value = labelInput,
                onValueChange = { labelInput = it },
                label = { Text("Route Label (optional)") },
                singleLine = true,
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("three_word_label_input")
            )

            Text(
                text = "Target Action",
                style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.SemiBold
            )
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                VoiceStudioTargetType.entries.forEach { target ->
                    FilterChip(
                        selected = selectedTargetType == target,
                        onClick = { selectedTargetType = target },
                        label = { Text(target.label) },
                        modifier = Modifier
                            .defaultMinSize(minHeight = 48.dp)
                            .testTag("three_word_target_chip_${target.name.lowercase(Locale.US)}")
                    )
                }
            }

            when (selectedTargetType) {
                VoiceStudioTargetType.SAVED_CHAT_THREAD,
                VoiceStudioTargetType.PINNED_CHAT_TURN -> {
                    if (activeChats.isNotEmpty()) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            activeChats.take(8).forEach { chat ->
                                FilterChip(
                                    selected = selectedChat?.id == chat.id,
                                    onClick = { selectedChatId = chat.id },
                                    label = { Text(chat.title, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                                    modifier = Modifier.defaultMinSize(minHeight = 48.dp)
                                )
                            }
                        }
                    }
                    if (selectedTargetType == VoiceStudioTargetType.PINNED_CHAT_TURN) {
                        if (pinnedTurnOptions.isNotEmpty()) {
                            FlowRow(
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                pinnedTurnOptions.take(5).forEach { opt ->
                                    FilterChip(
                                        selected = selectedTurnIdInput == opt.turnId,
                                        onClick = {
                                            selectedChatId = opt.conversationId.toLongOrNull() ?: selectedChatId
                                            selectedTurnIdInput = opt.turnId
                                        },
                                        label = { Text("Turn #${opt.turnId}") },
                                        leadingIcon = {
                                            Icon(Icons.Default.Bookmark, null, Modifier.size(16.dp))
                                        },
                                        modifier = Modifier.defaultMinSize(minHeight = 48.dp)
                                    )
                                }
                            }
                        }
                        OutlinedTextField(
                            value = selectedTurnIdInput,
                            onValueChange = { selectedTurnIdInput = it.filter { ch -> ch.isDigit() } },
                            label = { Text("Pinned Turn ID (numeric)") },
                            singleLine = true,
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("three_word_turn_id_input")
                        )
                    }
                    OutlinedTextField(
                        value = customSlugInput,
                        onValueChange = { customSlugInput = it },
                        label = { Text("Custom Deep-Link Slug (optional)") },
                        singleLine = true,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("three_word_deeplink_slug_input")
                    )
                }

                VoiceStudioTargetType.AI_PERSONA_CHAT -> {
                    OutlinedTextField(
                        value = personaNameInput,
                        onValueChange = { personaNameInput = it },
                        label = { Text("AI Persona Name") },
                        singleLine = true,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("three_word_persona_name_input")
                    )
                    OutlinedTextField(
                        value = personaPromptInput,
                        onValueChange = { personaPromptInput = it },
                        label = { Text("Persona System Prompt") },
                        maxLines = 3,
                        modifier = Modifier.fillMaxWidth()
                    )
                }

                VoiceStudioTargetType.HTTPS_WEBLINK -> {
                    OutlinedTextField(
                        value = weblinkInput,
                        onValueChange = { weblinkInput = it },
                        label = { Text("HTTPS Weblink URL (strictly https://)") },
                        singleLine = true,
                        isError = weblinkInput.isNotBlank() && !GemiDeepLinkRouter.isValidHttpsWeblink(weblinkInput),
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("three_word_weblink_input")
                    )
                }

                VoiceStudioTargetType.EXTERNAL_APP -> {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        ExternalAppTargetMode.entries.forEach { mode ->
                            FilterChip(
                                selected = selectedAppMode == mode,
                                onClick = { selectedAppMode = mode },
                                label = { Text(mode.label) },
                                modifier = Modifier.defaultMinSize(minHeight = 48.dp)
                            )
                        }
                    }
                    when (selectedAppMode) {
                        ExternalAppTargetMode.COMMON_INTENT -> {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .horizontalScroll(rememberScrollState()),
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                CommonAppIntentPreset.entries.forEach { preset ->
                                    FilterChip(
                                        selected = selectedCommonPreset == preset,
                                        onClick = { selectedCommonPreset = preset },
                                        label = { Text(preset.displayLabel) },
                                        modifier = Modifier.defaultMinSize(minHeight = 48.dp)
                                    )
                                }
                            }
                        }
                        ExternalAppTargetMode.APP_SHORTCUT -> {
                            OutlinedTextField(
                                value = shortcutUriInput,
                                onValueChange = { shortcutUriInput = it },
                                label = { Text("App Shortcut / Intent URI") },
                                singleLine = true,
                                modifier = Modifier.fillMaxWidth()
                            )
                        }
                        ExternalAppTargetMode.MANUAL_PACKAGE -> {
                            OutlinedTextField(
                                value = manualPackageInput,
                                onValueChange = { manualPackageInput = it },
                                label = { Text("Android Package Name (e.g. com.spotify.music)") },
                                singleLine = true,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .testTag("three_word_manual_package_input")
                            )
                        }
                    }
                }
            }

            Button(
                onClick = {
                    val chatId = selectedChat?.id ?: 1L
                    val chatTitle = selectedChat?.title ?: "General Assistant"
                    val parsedTurnId = selectedTurnIdInput.toLongOrNull()
                    val candidate = VoiceStudioThreeWordRoute(
                        rawPhrase = rawThreeWordInput,
                        normalizedThreeWordPhrase = validation.normalizedPhrase,
                        label = labelInput.ifBlank {
                            when (selectedTargetType) {
                                VoiceStudioTargetType.SAVED_CHAT_THREAD -> chatTitle
                                VoiceStudioTargetType.PINNED_CHAT_TURN -> "$chatTitle #${parsedTurnId ?: 1L}"
                                VoiceStudioTargetType.AI_PERSONA_CHAT -> personaNameInput.ifBlank { "Persona" }
                                VoiceStudioTargetType.HTTPS_WEBLINK -> weblinkInput
                                VoiceStudioTargetType.EXTERNAL_APP ->
                                    if (selectedAppMode == ExternalAppTargetMode.MANUAL_PACKAGE) manualPackageInput
                                    else selectedCommonPreset.displayLabel
                            }
                        },
                        targetType = selectedTargetType,
                        targetChatId = chatId,
                        targetChatTitle = chatTitle,
                        targetTurnId = parsedTurnId,
                        personaKey = GemiDeepLinkRouter.sanitizeSlug(personaNameInput).orEmpty(),
                        personaName = personaNameInput.trim(),
                        personaSystemPrompt = personaPromptInput.trim(),
                        httpsWeblink = weblinkInput.trim(),
                        appTargetMode = selectedAppMode,
                        appCommonIntent = selectedCommonPreset,
                        appPackageName = manualPackageInput.trim(),
                        appShortcutUri = shortcutUriInput.trim(),
                        customDeepLinkSlug = customSlugInput.trim()
                    )
                    val res = VoiceStudioRouteEngine.upsertThreeWordRoute(
                        context = context,
                        candidate = candidate,
                        activeWakeWords = activeWakeWords
                    )
                    feedbackMessage = res.fold(
                        onSuccess = {
                            rawThreeWordInput = ""
                            labelInput = ""
                            "Saved 3-word route \"${it.normalizedThreeWordPhrase}\""
                        },
                        onFailure = { it.localizedMessage ?: "Validation error" }
                    )
                },
                enabled = validation.isValid,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(48.dp)
                    .testTag("save_three_word_route_button")
            ) {
                Icon(Icons.Default.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(modifier = Modifier.width(6.dp))
                Text("Save 3-Word Gesture Route")
            }

            if (!feedbackMessage.isNullOrBlank()) {
                Text(
                    text = feedbackMessage.orEmpty(),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.testTag("three_word_feedback_text")
                )
            }

            // Live 3-word recognizer simulator / quick test
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                OutlinedTextField(
                    value = dryRunTranscript,
                    onValueChange = { dryRunTranscript = it },
                    label = { Text("Test Spoken 3-Word Transcript") },
                    singleLine = true,
                    modifier = Modifier
                        .weight(1f)
                        .testTag("three_word_dry_run_input")
                )
                OutlinedButton(
                    onClick = {
                        val hit = VoiceStudioRouteEngine.matchThreeWordRoute(
                            rawTranscript = dryRunTranscript,
                            confidenceScore = 0.92f
                        )
                        if (hit != null) {
                            feedbackMessage = "Triggered \"${hit.route.label}\""
                            onTestRouteAction(hit.route)
                        } else {
                            feedbackMessage = "No matching 3-word route (or in 1.5s cooldown)"
                        }
                    },
                    modifier = Modifier
                        .height(48.dp)
                        .testTag("three_word_dry_run_button")
                ) {
                    Text("Detect")
                }
            }

            if (routes.isNotEmpty()) {
                HorizontalDivider()
                routes.forEach { route ->
                    val deepLinkUri = route.buildDeepLinkUri()
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = MaterialTheme.colorScheme.surface,
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f)),
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("three_word_route_item_${route.id}")
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(12.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = "\"${route.normalizedThreeWordPhrase}\"",
                                        style = MaterialTheme.typography.titleSmall,
                                        fontWeight = FontWeight.Bold
                                    )
                                    Text(
                                        text = "${route.targetType.label} • ${route.label}",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                                Switch(
                                    checked = route.isEnabled,
                                    onCheckedChange = {
                                        VoiceStudioRouteEngine.toggleThreeWordRouteEnabled(context, route.id, it)
                                    }
                                )
                            }
                            Text(
                                text = deepLinkUri,
                                style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
                                color = MaterialTheme.colorScheme.primary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .horizontalScroll(rememberScrollState()),
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                TextButton(
                                    onClick = { onTestDeepLinkUri(deepLinkUri) },
                                    modifier = Modifier.defaultMinSize(minHeight = 48.dp)
                                ) {
                                    Icon(Icons.AutoMirrored.Filled.OpenInNew, null, Modifier.size(16.dp))
                                    Spacer(Modifier.width(4.dp))
                                    Text("Open Trigger")
                                }
                                TextButton(
                                    onClick = {
                                        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                                        cm?.setPrimaryClip(ClipData.newPlainText("Gemi Deep Link", deepLinkUri))
                                        Toast.makeText(context, "Copied deep link", Toast.LENGTH_SHORT).show()
                                    },
                                    modifier = Modifier.defaultMinSize(minHeight = 48.dp)
                                ) {
                                    Icon(Icons.Default.ContentCopy, null, Modifier.size(16.dp))
                                    Spacer(Modifier.width(4.dp))
                                    Text("Copy URI")
                                }
                                IconButton(
                                    onClick = { VoiceStudioRouteEngine.deleteThreeWordRoute(context, route.id) },
                                    modifier = Modifier.defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                ) {
                                    Icon(Icons.Default.Delete, contentDescription = "Delete Route")
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun AiPersonaAndExternalAppWakeCard(
    onLaunchPersonaChat: (AiPersonaWakeProfile) -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    LaunchedEffect(context) {
        VoiceStudioRouteEngine.init(context)
    }

    val personas by VoiceStudioRouteEngine.personaWakeRules.collectAsStateWithLifecycle()
    val appRules by VoiceStudioRouteEngine.externalAppWakeRules.collectAsStateWithLifecycle()

    var personaWakeInput by rememberSaveable { mutableStateOf("") }
    var personaTitleInput by rememberSaveable { mutableStateOf("") }
    var personaPromptInput by rememberSaveable { mutableStateOf("") }

    var appWakeInput by rememberSaveable { mutableStateOf("") }
    var appMode by rememberSaveable { mutableStateOf(ExternalAppTargetMode.COMMON_INTENT) }
    var commonPreset by rememberSaveable { mutableStateOf(CommonAppIntentPreset.MUSIC_PLAYER) }
    var packageInput by rememberSaveable { mutableStateOf("") }
    var shortcutInput by rememberSaveable { mutableStateOf("") }
    var statusText by rememberSaveable { mutableStateOf<String?>(null) }

    Card(
        modifier = modifier
            .fillMaxWidth()
            .testTag("ai_persona_and_app_wake_card"),
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceContainerLow
        )
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Default.Psychology, null, tint = MaterialTheme.colorScheme.primary)
                Spacer(Modifier.width(8.dp))
                Column {
                    Text(
                        text = "AI Personas & Background Wake-to-App",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        text = "Map custom wake phrases to persona chats or Play-compliant external app intents",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            if (!statusText.isNullOrBlank()) {
                Text(
                    text = statusText.orEmpty(),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.primary
                )
            }

            // Section A: AI Persona Wake Mapper
            Text(
                text = "AI Persona Wake Mappings (${personas.size})",
                style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.SemiBold
            )
            personas.forEach { persona ->
                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = MaterialTheme.colorScheme.surface,
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f)),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "\"${persona.wakePhrase}\" -> ${persona.personaTitle}",
                                style = MaterialTheme.typography.bodyMedium,
                                fontWeight = FontWeight.Bold
                            )
                            Text(
                                text = "${persona.orionVoicePersona} • ${persona.timbrePreset.displayLabel} (${String.format(Locale.US, "%.2fx", persona.pitch)})",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        TextButton(
                            onClick = { onLaunchPersonaChat(persona) },
                            modifier = Modifier.defaultMinSize(minHeight = 48.dp)
                        ) {
                            Text("Launch")
                        }
                    }
                }
            }

            OutlinedTextField(
                value = personaWakeInput,
                onValueChange = { personaWakeInput = it },
                label = { Text("Persona Wake Phrase (e.g. hey creative director)") },
                singleLine = true,
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("persona_wake_phrase_input")
            )
            OutlinedTextField(
                value = personaTitleInput,
                onValueChange = { personaTitleInput = it },
                label = { Text("Persona Title") },
                singleLine = true,
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("persona_title_input")
            )
            OutlinedTextField(
                value = personaPromptInput,
                onValueChange = { personaPromptInput = it },
                label = { Text("Persona Instructions") },
                maxLines = 2,
                modifier = Modifier.fillMaxWidth()
            )
            Button(
                onClick = {
                    val res = VoiceStudioRouteEngine.upsertPersonaWakeRule(
                        context = context,
                        profile = AiPersonaWakeProfile(
                            wakePhrase = personaWakeInput,
                            personaKey = personaTitleInput,
                            personaTitle = personaTitleInput,
                            systemInstruction = personaPromptInput.ifBlank { "Act as ${personaTitleInput.trim()}." }
                        )
                    )
                    statusText = res.fold(
                        onSuccess = {
                            personaWakeInput = ""
                            personaTitleInput = ""
                            personaPromptInput = ""
                            "Saved AI Persona wake \"${it.wakePhrase}\""
                        },
                        onFailure = { it.localizedMessage ?: "Invalid persona" }
                    )
                },
                modifier = Modifier
                    .fillMaxWidth()
                    .height(48.dp)
                    .testTag("save_persona_wake_button")
            ) {
                Text("Bind Wake Word to AI Persona")
            }

            HorizontalDivider()

            // Section B: Background Wake-to-External-App Trigger
            Text(
                text = "Wake-to-External-App Launchers (${appRules.size})",
                style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.SemiBold
            )
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                ExternalAppTargetMode.entries.forEach { mode ->
                    FilterChip(
                        selected = appMode == mode,
                        onClick = { appMode = mode },
                        label = { Text(mode.label) },
                        modifier = Modifier.defaultMinSize(minHeight = 48.dp)
                    )
                }
            }
            OutlinedTextField(
                value = appWakeInput,
                onValueChange = { appWakeInput = it },
                label = { Text("App Wake Phrase (e.g. hey launch spotify)") },
                singleLine = true,
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("app_wake_phrase_input")
            )
            when (appMode) {
                ExternalAppTargetMode.COMMON_INTENT -> {
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        CommonAppIntentPreset.entries.forEach { preset ->
                            FilterChip(
                                selected = commonPreset == preset,
                                onClick = { commonPreset = preset },
                                label = { Text(preset.displayLabel) },
                                modifier = Modifier.defaultMinSize(minHeight = 48.dp)
                            )
                        }
                    }
                }
                ExternalAppTargetMode.APP_SHORTCUT -> {
                    OutlinedTextField(
                        value = shortcutInput,
                        onValueChange = { shortcutInput = it },
                        label = { Text("App Shortcut / Deep-Link URI") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                }
                ExternalAppTargetMode.MANUAL_PACKAGE -> {
                    OutlinedTextField(
                        value = packageInput,
                        onValueChange = { packageInput = it },
                        label = { Text("Target Package Name") },
                        singleLine = true,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("app_wake_package_input")
                    )
                }
            }

            Button(
                onClick = {
                    val res = VoiceStudioRouteEngine.upsertExternalAppRule(
                        context = context,
                        rule = WakeToExternalAppRule(
                            wakePhrase = appWakeInput,
                            displayLabel = if (appMode == ExternalAppTargetMode.MANUAL_PACKAGE) packageInput else commonPreset.displayLabel,
                            appTargetMode = appMode,
                            commonIntent = commonPreset,
                            packageName = packageInput,
                            shortcutUri = shortcutInput
                        )
                    )
                    statusText = res.fold(
                        onSuccess = {
                            appWakeInput = ""
                            packageInput = ""
                            shortcutInput = ""
                            "Saved wake-to-app launcher \"${it.wakePhrase}\" -> ${it.displayLabel}"
                        },
                        onFailure = { it.localizedMessage ?: "Invalid app launcher" }
                    )
                },
                modifier = Modifier
                    .fillMaxWidth()
                    .height(48.dp)
                    .testTag("save_wake_app_rule_button")
            ) {
                Icon(Icons.AutoMirrored.Filled.OpenInNew, null, Modifier.size(18.dp))
                Spacer(Modifier.width(6.dp))
                Text("Save Wake-to-App Trigger")
            }

            appRules.forEach { rule ->
                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = MaterialTheme.colorScheme.surface,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "\"${rule.wakePhrase}\" -> ${rule.displayLabel}",
                                style = MaterialTheme.typography.bodyMedium,
                                fontWeight = FontWeight.SemiBold
                            )
                            Text(
                                text = rule.appTargetMode.label,
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        Row {
                            TextButton(
                                onClick = {
                                    val built = SafeTriggerIntentDispatcher.buildExternalAppIntent(
                                        context = context,
                                        mode = rule.appTargetMode,
                                        commonPreset = rule.commonIntent,
                                        packageName = rule.packageName,
                                        shortcutUri = rule.shortcutUri
                                    )
                                    val outcome = if (built != null) {
                                        SafeTriggerIntentDispatcher.launchExternalIntentSafely(
                                            context = context,
                                            intent = built,
                                            displayTitle = "Launch ${rule.displayLabel}",
                                            displayBody = "Triggered by \"${rule.wakePhrase}\""
                                        )
                                    } else {
                                        TriggerDispatchOutcome.BlockedOrInvalid("Invalid target configuration")
                                    }
                                    statusText = outcome.toString()
                                },
                                modifier = Modifier.defaultMinSize(minHeight = 48.dp)
                            ) {
                                Text("Test")
                            }
                            IconButton(
                                onClick = { VoiceStudioRouteEngine.deleteExternalAppRule(context, rule.id) },
                                modifier = Modifier.defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                            ) {
                                Icon(Icons.Default.Delete, contentDescription = "Delete App Rule")
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun E2eeCompressedSyncCard(
    activeChatId: Long?,
    activeChatTitle: String,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val telemetry by EncryptedChatSyncManager.telemetry.collectAsStateWithLifecycle()
    val currentUid = remember {
        runCatching { FirebaseAuth.getInstance().currentUser?.uid }.getOrNull().orEmpty()
    }
    val effectiveUid = currentUid.ifBlank { "local_workbench_uid" }

    LaunchedEffect(context, effectiveUid) {
        EncryptedChatSyncManager.tryAutoUnlockFromLocalKeystore(context, effectiveUid)
    }

    var passphraseInput by rememberSaveable { mutableStateOf("") }
    var cardFeedback by rememberSaveable { mutableStateOf<String?>(null) }

    Card(
        modifier = modifier
            .fillMaxWidth()
            .testTag("e2ee_compressed_sync_card"),
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceContainerLow
        )
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(
                        imageVector = if (telemetry.isUnlocked) Icons.Default.LockOpen else Icons.Default.Lock,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary
                    )
                    Spacer(Modifier.width(8.dp))
                    Column {
                        Text(
                            text = "E2EE SQLite Cache & Compressed Sync",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold
                        )
                        Text(
                            text = telemetry.statusMessage,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
                if (telemetry.dekFingerprintHex.isNotBlank()) {
                    Surface(
                        shape = RoundedCornerShape(999.dp),
                        color = MaterialTheme.colorScheme.primaryContainer
                    ) {
                        Text(
                            text = "FP ${telemetry.dekFingerprintHex.take(8)}",
                            style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                        )
                    }
                }
            }

            if (telemetry.requiresPassphraseReunlock) {
                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = MaterialTheme.colorScheme.errorContainer,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("e2ee_keystore_reunlock_banner")
                ) {
                    Text(
                        text = telemetry.lastError ?: "AndroidKeyStore key invalidated — enter Sync Passphrase to recover cross-device key.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onErrorContainer,
                        modifier = Modifier.padding(10.dp)
                    )
                }
            }

            Text(
                text = "Cached Chunks: ${telemetry.cachedChunkCount} • Pending Queue: ${telemetry.pendingMutationCount} • GZIP Savings: ${String.format(Locale.US, "%.1f%%", telemetry.compressionSavingsPercent)}",
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.testTag("e2ee_sync_telemetry_summary")
            )

            OutlinedTextField(
                value = passphraseInput,
                onValueChange = { passphraseInput = it },
                label = { Text("Cross-Device Sync Passphrase (min 4 chars)") },
                visualTransformation = PasswordVisualTransformation(),
                singleLine = true,
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("e2ee_sync_passphrase_input")
            )

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Button(
                    onClick = {
                        scope.launch {
                            val res = EncryptedChatSyncManager.unlockOrInitializeWithPassphrase(
                                context = context,
                                userId = effectiveUid,
                                passphrase = passphraseInput,
                                pushVaultToFirestore = currentUid.isNotBlank()
                            )
                            cardFeedback = res.fold(
                                onSuccess = {
                                    passphraseInput = ""
                                    "Unlocked E2EE key ${it.dekFingerprintHex.take(8)}"
                                },
                                onFailure = { it.localizedMessage ?: "Unlock failed" }
                            )
                        }
                    },
                    enabled = passphraseInput.trim().length >= 4,
                    modifier = Modifier
                        .weight(1f)
                        .height(48.dp)
                        .testTag("e2ee_unlock_vault_button")
                ) {
                    Icon(Icons.Default.Security, null, Modifier.size(16.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Unlock / Provision")
                }

                OutlinedButton(
                    onClick = {
                        scope.launch {
                            EncryptedChatSyncManager.flushPendingMutations(
                                context = context,
                                userId = effectiveUid,
                                fallbackTitle = activeChatTitle.ifBlank { "Gemi Chat" }
                            )
                            cardFeedback = "Flushed offline E2EE queue for ${activeChatId ?: 0L}"
                        }
                    },
                    modifier = Modifier
                        .height(48.dp)
                        .testTag("e2ee_flush_queue_button")
                ) {
                    Text("Flush Sync")
                }
            }

            if (!cardFeedback.isNullOrBlank()) {
                Text(
                    text = cardFeedback.orEmpty(),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.primary
                )
            }
        }
    }
}
