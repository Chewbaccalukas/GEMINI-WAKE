package com.example.voxbridge

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.ai.GeminiService
import com.example.data.db.AppDatabase
import com.example.data.model.ChatMessage
import com.example.ui.theme.AppTheme
import com.example.ui.theme.GeminiWakeTheme
import com.example.util.configureAppCheck
import com.example.voxbridge.ai.HybridGeminiRouter
import com.example.voxbridge.bridge.VoxBridgeRelayBus
import com.example.voxbridge.crypto.VoxCryptoVaultManager
import com.example.voxbridge.ui.LiveGeminiRoutePill
import com.example.voxbridge.ui.SessionE2eeLockChip
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Multi-window / split-screen / Samsung DeX pop-out chat window (`resizeableActivity="true"`,
 * `FLAG_ACTIVITY_LAUNCH_ADJACENT | FLAG_ACTIVITY_NEW_TASK`) sharing Room v29 SQLite state,
 * `VXB_E2EE_V1` per-session encryption, and the Live Gemini Route Pill with [com.example.MainActivity].
 */
class ChatWindowActivity : ComponentActivity() {

    companion object {
        const val EXTRA_CHAT_ID = "extra_popout_chat_id"
        const val EXTRA_CHAT_TITLE = "extra_popout_chat_title"
    }

    private val activeChatIdState = mutableLongStateOf(1L)
    private val activeChatTitleState = mutableStateOf("Pop-Out Chat")

    override fun onCreate(savedInstanceState: Bundle?) {
        configureAppCheck(this, intent)
        super.onCreate(savedInstanceState)
        extractWindowTarget(intent)
        enableEdgeToEdge()

        setContent {
            GeminiWakeTheme(appTheme = AppTheme.SYSTEM) {
                PopOutChatWindowContent(
                    chatId = activeChatIdState.longValue,
                    fallbackTitle = activeChatTitleState.value,
                    onCloseWindow = { finish() }
                )
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        extractWindowTarget(intent)
    }

    private fun extractWindowTarget(intent: Intent?) {
        val id = intent?.getLongExtra(EXTRA_CHAT_ID, 1L)?.coerceAtLeast(1L) ?: 1L
        val title = intent?.getStringExtra(EXTRA_CHAT_TITLE)?.takeIf { it.isNotBlank() } ?: "Pop-Out Chat"
        activeChatIdState.longValue = id
        activeChatTitleState.value = title
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PopOutChatWindowContent(
    chatId: Long,
    fallbackTitle: String,
    onCloseWindow: () -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val db = remember(context) { AppDatabase.getInstance(context) }
    val geminiService = remember { GeminiService() }
    val vaultRevision by VoxCryptoVaultManager.vaultRevision.collectAsStateWithLifecycle()

    val messagesFlow = remember(db, chatId) {
        if (chatId > 0L) db.messageDao().getMessagesForChat(chatId) else flowOf(emptyList())
    }
    val messages by messagesFlow.collectAsStateWithLifecycle(initialValue = emptyList())
    var resolvedTitle by remember(chatId, fallbackTitle) { mutableStateOf(fallbackTitle) }
    var draftText by remember(chatId) { mutableStateOf("") }
    var streamingReply by remember(chatId) { mutableStateOf<String?>(null) }
    var isSending by remember(chatId) { mutableStateOf(false) }

    LaunchedEffect(chatId) {
        VoxCryptoVaultManager.ensureInitialized(context)
        withContext(Dispatchers.IO) {
            db.chatDao().getChatByIdSync(chatId)?.title?.takeIf { it.isNotBlank() }?.let {
                resolvedTitle = it
            }
        }
    }

    Surface(
        modifier = Modifier
            .fillMaxSize()
            .safeDrawingPadding()
            .imePadding()
            .testTag("popout_chat_window_root"),
        color = MaterialTheme.colorScheme.background
    ) {
        Column(modifier = Modifier.fillMaxSize()) {
            TopAppBar(
                title = {
                    Column {
                        Text(
                            text = resolvedTitle,
                            style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.ExtraBold),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.testTag("popout_chat_window_title")
                        )
                        Text(
                            text = "Multi-Window Sync • Room v29",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.primary
                        )
                    }
                },
                actions = {
                    LiveGeminiRoutePill(
                        compact = true,
                        testTag = "popout_window_route_pill"
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    SessionE2eeLockChip(
                        chatId = chatId,
                        testTag = "popout_window_e2ee_chip"
                    )
                    IconButton(
                        onClick = onCloseWindow,
                        modifier = Modifier
                            .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                            .minimumInteractiveComponentSize()
                            .testTag("popout_window_close_button")
                    ) {
                        Icon(Icons.Default.Close, contentDescription = "Close Separate Window")
                    }
                }
            )
            HorizontalDivider()

            LazyColumn(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .testTag("popout_chat_messages_list"),
                contentPadding = PaddingValues(12.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                items(messages.filter { !it.isDeleted }, key = { it.id }) { msg ->
                    val isUser = msg.sender == "user"
                    val displayBody = remember(msg.content, msg.chatId, vaultRevision) {
                        VoxCryptoVaultManager.resolveDisplayText(context, msg.chatId, msg.content)
                    }
                    Box(
                        modifier = Modifier.fillMaxWidth(),
                        contentAlignment = if (isUser) Alignment.CenterEnd else Alignment.CenterStart
                    ) {
                        Surface(
                            shape = RoundedCornerShape(14.dp),
                            color = if (isUser) {
                                MaterialTheme.colorScheme.primaryContainer
                            } else {
                                MaterialTheme.colorScheme.surfaceContainerHigh
                            },
                            modifier = Modifier.fillMaxWidth(0.9f)
                        ) {
                            Column(modifier = Modifier.padding(10.dp)) {
                                Text(
                                    text = if (isUser) "You" else "Gemi",
                                    style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
                                    color = MaterialTheme.colorScheme.primary
                                )
                                Text(
                                    text = displayBody,
                                    style = MaterialTheme.typography.bodyMedium
                                )
                            }
                        }
                    }
                }

                streamingReply?.let { live ->
                    item(key = "popout_live_stream") {
                        Surface(
                            shape = RoundedCornerShape(14.dp),
                            color = MaterialTheme.colorScheme.surfaceContainerHigh,
                            modifier = Modifier.fillMaxWidth(0.92f)
                        ) {
                            Column(modifier = Modifier.padding(10.dp)) {
                                Text(
                                    text = "Gemi (Streaming…)",
                                    style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
                                    color = MaterialTheme.colorScheme.primary
                                )
                                Text(text = live, style = MaterialTheme.typography.bodyMedium)
                            }
                        }
                    }
                }
            }

            HorizontalDivider()
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(MaterialTheme.colorScheme.surface)
                    .padding(horizontal = 10.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                OutlinedTextField(
                    value = draftText,
                    onValueChange = { draftText = it },
                    placeholder = { Text("Message in split window…") },
                    enabled = !isSending,
                    maxLines = 3,
                    shape = RoundedCornerShape(22.dp),
                    modifier = Modifier
                        .weight(1f)
                        .testTag("popout_window_input_field")
                )
                Spacer(modifier = Modifier.width(6.dp))
                IconButton(
                    enabled = draftText.isNotBlank() && !isSending,
                    onClick = {
                        val plainPrompt = draftText.trim()
                        if (plainPrompt.isEmpty()) return@IconButton
                        draftText = ""
                        isSending = true
                        scope.launch {
                            try {
                                val now = System.currentTimeMillis()
                                val storedUserText = if (VoxCryptoVaultManager.isSessionEncrypted(chatId)) {
                                    VoxCryptoVaultManager.encryptForSession(context, chatId, plainPrompt)
                                } else {
                                    plainPrompt
                                }
                                val userMsg = ChatMessage(
                                    chatId = chatId,
                                    sender = "user",
                                    content = storedUserText,
                                    timestamp = now
                                )
                                val insertedUserId = withContext(Dispatchers.IO) {
                                    db.messageDao().insertMessage(userMsg)
                                }
                                val savedUser = userMsg.copy(id = insertedUserId)
                                VoxBridgeRelayBus.attachedServer?.publishOutgoingTurnToSse(savedUser)

                                val chat = withContext(Dispatchers.IO) { db.chatDao().getChatByIdSync(chatId) }
                                val sysPrompt = chat?.systemInstruction
                                    ?: "You are Gemini, a helpful and concise AI companion."
                                val historyPlain = messages.takeLast(20).map { m ->
                                    val dec = VoxCryptoVaultManager.decryptForSession(context, chatId, m.content)
                                        ?: m.sanitizedTextContent
                                    m.copy(content = dec)
                                }

                                val acc = StringBuilder()
                                HybridGeminiRouter.wrapStreamWithFailover(
                                    context = context,
                                    userPrompt = plainPrompt
                                ) {
                                    geminiService.streamChatResponse(
                                        context = context,
                                        systemInstruction = sysPrompt,
                                        history = historyPlain,
                                        userPrompt = plainPrompt
                                    )
                                }.collect { chunk ->
                                    acc.append(chunk)
                                    streamingReply = acc.toString()
                                }

                                val finalPlain = acc.toString().trim()
                                if (finalPlain.isNotEmpty()) {
                                    val storedAi = if (VoxCryptoVaultManager.isSessionEncrypted(chatId)) {
                                        VoxCryptoVaultManager.encryptForSession(context, chatId, finalPlain)
                                    } else {
                                        finalPlain
                                    }
                                    val aiMsg = ChatMessage(
                                        chatId = chatId,
                                        sender = "gemini",
                                        content = storedAi,
                                        timestamp = System.currentTimeMillis()
                                    )
                                    val aiId = withContext(Dispatchers.IO) {
                                        db.messageDao().insertMessage(aiMsg)
                                    }
                                    VoxBridgeRelayBus.attachedServer?.publishOutgoingTurnToSse(aiMsg.copy(id = aiId))
                                }
                            } finally {
                                streamingReply = null
                                isSending = false
                            }
                        }
                    },
                    modifier = Modifier
                        .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                        .minimumInteractiveComponentSize()
                        .testTag("popout_window_send_button")
                ) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Filled.Send,
                        contentDescription = "Send Message",
                        tint = MaterialTheme.colorScheme.primary
                    )
                }
            }
        }
    }
}
