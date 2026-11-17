package com.example.ui.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Chat
import androidx.compose.material.icons.filled.Contacts
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.PersonAdd
import androidx.compose.material.icons.filled.PushPin
import androidx.compose.material.icons.outlined.PushPin
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.data.model.ChatMessage
import com.example.data.model.ChatSession
import com.example.util.ContactChatManager
import com.example.util.ContactChatProfile

/**
 * HomeScreen card enabling users to select contacts from the device's contact list
 * (via the zero-permission Android system Contact Picker) or in-app saved contacts list,
 * initiate contact-specific Gemini chats with custom wake words, view chat history, and
 * organize pinned contact conversations.
 */
@Composable
fun ContactChatsManagementCard(
    savedContacts: List<ContactChatProfile>,
    chats: List<ChatSession>,
    allMessages: List<ChatMessage>,
    pinnedChatIds: Set<Long>,
    onLaunchSystemContactPicker: () -> Unit,
    onOpenOrInitiateContactChat: (ContactChatProfile) -> Unit,
    onAddManualContactChat: (displayName: String, customWakeWord: String, pinChat: Boolean) -> Unit,
    onTogglePinContactChat: (ContactChatProfile) -> Unit,
    onDeleteContactProfile: (ContactChatProfile) -> Unit,
    onNavigateToHistory: () -> Unit,
    modifier: Modifier = Modifier
) {
    var showDirectoryDialog by rememberSaveable { mutableStateOf(false) }
    var historyPreviewContact by remember { mutableStateOf<ContactChatProfile?>(null) }

    val sortedContacts = remember(savedContacts, pinnedChatIds, chats) {
        savedContacts.map { profile ->
            val linkedChat = chats.firstOrNull { it.id == profile.chatId && profile.chatId > 0L }
            val effectivePinned = profile.isPinned ||
                linkedChat?.isPinned == true ||
                (profile.chatId > 0L && pinnedChatIds.contains(profile.chatId))
            profile.copy(isPinned = effectivePinned)
        }.let { ContactChatManager.sortProfilesWithPinnedFirst(it) }
    }

    val pinnedContactsCount = sortedContacts.count { it.isPinned }

    Card(
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceContainerLow
        ),
        modifier = modifier
            .fillMaxWidth()
            .border(
                width = 1.dp,
                color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.55f),
                shape = RoundedCornerShape(16.dp)
            )
            .testTag("contact_chats_management_card")
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    modifier = Modifier.weight(1f)
                ) {
                    Box(
                        modifier = Modifier
                            .size(36.dp)
                            .clip(CircleShape)
                            .background(
                                Brush.linearGradient(
                                    listOf(Color(0xFF0EA5E9), Color(0xFF6366F1))
                                )
                            ),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = Icons.Default.Contacts,
                            contentDescription = "Contact Chats",
                            tint = Color.White,
                            modifier = Modifier.size(18.dp)
                        )
                    }
                    Column {
                        Text(
                            text = "Contact Conversations",
                            style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold)
                        )
                        Text(
                            text = if (sortedContacts.isEmpty()) {
                                "Pick a device contact to start a dedicated Gemini chat"
                            } else {
                                "${sortedContacts.size} saved • $pinnedContactsCount pinned"
                            },
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }

                Row(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    FilledTonalButton(
                        onClick = onLaunchSystemContactPicker,
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                        modifier = Modifier
                            .semantics { contentDescription = "Pick Device Contact" }
                            .testTag("pick_device_contact_button")
                    ) {
                        Icon(
                            imageVector = Icons.Default.PersonAdd,
                            contentDescription = null,
                            modifier = Modifier.size(15.dp)
                        )
                        Spacer(modifier = Modifier.width(5.dp))
                        Text("Pick Contact", style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold))
                    }

                    OutlinedButton(
                        onClick = { showDirectoryDialog = true },
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                        modifier = Modifier
                            .semantics { contentDescription = "Manage Contact Chats" }
                            .testTag("manage_contact_chats_button")
                    ) {
                        Text("Manage", style = MaterialTheme.typography.labelSmall)
                    }
                }
            }

            if (sortedContacts.isNotEmpty()) {
                LazyRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("saved_contacts_horizontal_row")
                ) {
                    items(sortedContacts, key = { "contact_chip_${it.id}" }) { contact ->
                        val linkedChat = chats.firstOrNull { it.id == contact.chatId && contact.chatId > 0L }
                        val messageCount = remember(allMessages, contact.chatId) {
                            if (contact.chatId > 0L) {
                                allMessages.count { it.chatId == contact.chatId && !it.isDeleted }
                            } else {
                                0
                            }
                        }
                        Surface(
                            shape = RoundedCornerShape(12.dp),
                            color = if (contact.isPinned) {
                                MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.55f)
                            } else {
                                MaterialTheme.colorScheme.surfaceContainerHigh
                            },
                            modifier = Modifier
                                .clip(RoundedCornerShape(12.dp))
                                .clickable { onOpenOrInitiateContactChat(contact) }
                                .testTag("contact_chat_chip_${contact.id}")
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp)
                            ) {
                                Box(
                                    modifier = Modifier
                                        .size(28.dp)
                                        .clip(CircleShape)
                                        .background(MaterialTheme.colorScheme.primary),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Text(
                                        text = contact.displayName.trim().take(1).uppercase().ifBlank { "C" },
                                        color = MaterialTheme.colorScheme.onPrimary,
                                        style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold)
                                    )
                                }

                                Column {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(4.dp)
                                    ) {
                                        Text(
                                            text = contact.displayName,
                                            style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                        if (contact.isPinned) {
                                            Icon(
                                                imageVector = Icons.Default.PushPin,
                                                contentDescription = "Pinned Contact Chat",
                                                tint = MaterialTheme.colorScheme.primary,
                                                modifier = Modifier.size(12.dp)
                                            )
                                        }
                                    }
                                    Text(
                                        text = "\"${linkedChat?.wakeWord ?: contact.customWakeWord}\" • $messageCount msgs",
                                        style = MaterialTheme.typography.labelSmall.copy(fontSize = 10.sp),
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }

                                IconButton(
                                    onClick = { onTogglePinContactChat(contact) },
                                    modifier = Modifier
                                        .size(28.dp)
                                        .testTag("pin_contact_chat_button_${contact.id}")
                                ) {
                                    Icon(
                                        imageVector = if (contact.isPinned) Icons.Default.PushPin else Icons.Outlined.PushPin,
                                        contentDescription = if (contact.isPinned) {
                                            "Unpin ${contact.displayName}"
                                        } else {
                                            "Pin ${contact.displayName}"
                                        },
                                        tint = if (contact.isPinned) {
                                            MaterialTheme.colorScheme.primary
                                        } else {
                                            MaterialTheme.colorScheme.onSurfaceVariant
                                        },
                                        modifier = Modifier.size(14.dp)
                                    )
                                }

                                IconButton(
                                    onClick = { historyPreviewContact = contact },
                                    modifier = Modifier
                                        .size(28.dp)
                                        .testTag("history_contact_chat_button_${contact.id}")
                                ) {
                                    Icon(
                                        imageVector = Icons.Default.History,
                                        contentDescription = "View History for ${contact.displayName}",
                                        tint = MaterialTheme.colorScheme.secondary,
                                        modifier = Modifier.size(14.dp)
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    if (showDirectoryDialog) {
        ContactDirectoryDialog(
            savedContacts = sortedContacts,
            chats = chats,
            allMessages = allMessages,
            onDismiss = { showDirectoryDialog = false },
            onLaunchSystemContactPicker = {
                showDirectoryDialog = false
                onLaunchSystemContactPicker()
            },
            onOpenContactChat = { contact ->
                showDirectoryDialog = false
                onOpenOrInitiateContactChat(contact)
            },
            onViewContactHistory = { contact ->
                historyPreviewContact = contact
            },
            onAddManualContactChat = { name, wakeWord, pin ->
                onAddManualContactChat(name, wakeWord, pin)
            },
            onTogglePinContactChat = onTogglePinContactChat,
            onDeleteContactProfile = onDeleteContactProfile
        )
    }

    historyPreviewContact?.let { selectedContact ->
        val contactMessages = remember(allMessages, selectedContact.chatId) {
            if (selectedContact.chatId > 0L) {
                allMessages.filter { it.chatId == selectedContact.chatId && !it.isDeleted }
                    .sortedByDescending { it.timestamp }
            } else {
                emptyList()
            }
        }
        AlertDialog(
            onDismissRequest = { historyPreviewContact = null },
            modifier = Modifier.testTag("contact_chat_history_dialog"),
            title = {
                Text(
                    text = "${selectedContact.displayName} • Chat History",
                    style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold)
                )
            },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        text = "Wake Word: \"${selectedContact.customWakeWord}\" • ${contactMessages.size} message(s)",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.primary
                    )
                    if (contactMessages.isEmpty()) {
                        Text(
                            text = "No messages recorded with ${selectedContact.displayName} yet. Tap 'Open Chat' to start talking.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    } else {
                        LazyColumn(
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(max = 260.dp)
                                .testTag("contact_history_messages_list")
                        ) {
                            items(contactMessages, key = { "contact_msg_${it.id}" }) { msg ->
                                Surface(
                                    shape = RoundedCornerShape(10.dp),
                                    color = if (msg.sender == "user") {
                                        MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.5f)
                                    } else {
                                        MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.65f)
                                    },
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    Column(modifier = Modifier.padding(8.dp)) {
                                        Text(
                                            text = if (msg.sender == "user") "You" else selectedContact.displayName,
                                            style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
                                            color = MaterialTheme.colorScheme.primary
                                        )
                                        Text(
                                            text = msg.content,
                                            style = MaterialTheme.typography.bodySmall,
                                            maxLines = 3,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        val target = selectedContact
                        historyPreviewContact = null
                        onOpenOrInitiateContactChat(target)
                    },
                    modifier = Modifier.testTag("contact_history_open_chat_button")
                ) {
                    Icon(Icons.Default.Chat, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("Open Chat")
                }
            },
            dismissButton = {
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    TextButton(
                        onClick = {
                            historyPreviewContact = null
                            onNavigateToHistory()
                        },
                        modifier = Modifier.testTag("contact_history_full_log_button")
                    ) {
                        Text("Full History")
                    }
                    TextButton(
                        onClick = { historyPreviewContact = null },
                        modifier = Modifier.testTag("contact_history_close_button")
                    ) {
                        Text("Close")
                    }
                }
            }
        )
    }
}

@Composable
fun ContactDirectoryDialog(
    savedContacts: List<ContactChatProfile>,
    chats: List<ChatSession>,
    allMessages: List<ChatMessage>,
    onDismiss: () -> Unit,
    onLaunchSystemContactPicker: () -> Unit,
    onOpenContactChat: (ContactChatProfile) -> Unit,
    onViewContactHistory: (ContactChatProfile) -> Unit,
    onAddManualContactChat: (displayName: String, customWakeWord: String, pinChat: Boolean) -> Unit,
    onTogglePinContactChat: (ContactChatProfile) -> Unit,
    onDeleteContactProfile: (ContactChatProfile) -> Unit
) {
    var newContactName by rememberSaveable { mutableStateOf("") }
    var newContactWakeWord by rememberSaveable { mutableStateOf("") }
    var pinOnCreate by rememberSaveable { mutableStateOf(true) }
    var showQuickAddForm by rememberSaveable { mutableStateOf(savedContacts.isEmpty()) }

    AlertDialog(
        onDismissRequest = onDismiss,
        modifier = Modifier.testTag("contact_directory_dialog"),
        title = {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "Contacts & Pinned Chats",
                    style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold)
                )
                FilledTonalButton(
                    onClick = onLaunchSystemContactPicker,
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                    modifier = Modifier.testTag("dialog_pick_system_contact_button")
                ) {
                    Icon(Icons.Default.Contacts, contentDescription = null, modifier = Modifier.size(14.dp))
                    Spacer(modifier = Modifier.width(4.dp))
                    Text("Device Contacts", style = MaterialTheme.typography.labelSmall)
                }
            }
        },
        text = {
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "Saved Contact Conversations (${savedContacts.size})",
                        style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold)
                    )
                    TextButton(
                        onClick = { showQuickAddForm = !showQuickAddForm },
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                        modifier = Modifier.testTag("toggle_quick_add_contact_button")
                    ) {
                        Icon(Icons.Default.Add, contentDescription = null, modifier = Modifier.size(14.dp))
                        Spacer(modifier = Modifier.width(4.dp))
                        Text(
                            text = if (showQuickAddForm) "Hide Add Form" else "New Contact Chat",
                            style = MaterialTheme.typography.labelSmall
                        )
                    }
                }

                AnimatedVisibility(
                    visible = showQuickAddForm,
                    enter = expandVertically() + fadeIn(),
                    exit = shrinkVertically() + fadeOut()
                ) {
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f),
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("quick_add_contact_form")
                    ) {
                        Column(
                            modifier = Modifier.padding(10.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            OutlinedTextField(
                                value = newContactName,
                                onValueChange = {
                                    newContactName = it
                                    if (newContactWakeWord.isBlank() ||
                                        newContactWakeWord.startsWith("Hey ")
                                    ) {
                                        newContactWakeWord = ContactChatManager.buildDefaultWakeWordForContact(it)
                                    }
                                },
                                label = { Text("Contact Name") },
                                singleLine = true,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .testTag("new_contact_name_input")
                            )
                            OutlinedTextField(
                                value = newContactWakeWord,
                                onValueChange = { newContactWakeWord = it },
                                label = { Text("Custom Wake Word") },
                                singleLine = true,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .testTag("new_contact_wake_word_input")
                            )
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    modifier = Modifier.clickable { pinOnCreate = !pinOnCreate }
                                ) {
                                    Icon(
                                        imageVector = if (pinOnCreate) Icons.Default.PushPin else Icons.Outlined.PushPin,
                                        contentDescription = null,
                                        tint = if (pinOnCreate) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                                        modifier = Modifier.size(16.dp)
                                    )
                                    Spacer(modifier = Modifier.width(4.dp))
                                    Text(
                                        text = "Pin conversation",
                                        style = MaterialTheme.typography.labelSmall
                                    )
                                }
                                Button(
                                    onClick = {
                                        val cleanName = newContactName.trim()
                                        if (cleanName.isNotBlank()) {
                                            val resolvedWake = newContactWakeWord.trim().ifBlank {
                                                ContactChatManager.buildDefaultWakeWordForContact(cleanName)
                                            }
                                            onAddManualContactChat(cleanName, resolvedWake, pinOnCreate)
                                            newContactName = ""
                                            newContactWakeWord = ""
                                            showQuickAddForm = false
                                        }
                                    },
                                    enabled = newContactName.trim().isNotBlank(),
                                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                                    modifier = Modifier.testTag("confirm_add_contact_chat_button")
                                ) {
                                    Text("Start Chat", style = MaterialTheme.typography.labelSmall)
                                }
                            }
                        }
                    }
                }

                if (savedContacts.isEmpty()) {
                    Text(
                        text = "No contact chats yet. Use 'Device Contacts' to pick from your phone's contact list or add one above.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                } else {
                    LazyColumn(
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(max = 280.dp)
                            .testTag("contact_directory_list")
                    ) {
                        items(savedContacts, key = { "dir_contact_${it.id}" }) { contact ->
                            val linkedChat = chats.firstOrNull { it.id == contact.chatId && contact.chatId > 0L }
                            val msgCount = if (contact.chatId > 0L) {
                                allMessages.count { it.chatId == contact.chatId && !it.isDeleted }
                            } else {
                                0
                            }
                            Surface(
                                shape = RoundedCornerShape(12.dp),
                                color = if (contact.isPinned) {
                                    MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.45f)
                                } else {
                                    MaterialTheme.colorScheme.surfaceContainerHigh
                                },
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(12.dp))
                                    .clickable { onOpenContactChat(contact) }
                                    .testTag("directory_contact_row_${contact.id}")
                            ) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = 10.dp, vertical = 8.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.SpaceBetween
                                ) {
                                    Column(modifier = Modifier.weight(1f)) {
                                        Row(
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                                        ) {
                                            Text(
                                                text = contact.displayName,
                                                style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold),
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis
                                            )
                                            if (contact.isPinned) {
                                                Text(
                                                    text = "PINNED",
                                                    style = MaterialTheme.typography.labelSmall.copy(
                                                        fontSize = 9.sp,
                                                        fontWeight = FontWeight.Bold
                                                    ),
                                                    color = MaterialTheme.colorScheme.primary
                                                )
                                            }
                                        }
                                        Text(
                                            text = "Wake: \"${linkedChat?.wakeWord ?: contact.customWakeWord}\" • $msgCount message(s)",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                    }

                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        IconButton(
                                            onClick = { onViewContactHistory(contact) },
                                            modifier = Modifier
                                                .size(32.dp)
                                                .testTag("directory_history_button_${contact.id}")
                                        ) {
                                            Icon(
                                                imageVector = Icons.Default.History,
                                                contentDescription = "View History for ${contact.displayName}",
                                                tint = MaterialTheme.colorScheme.secondary,
                                                modifier = Modifier.size(16.dp)
                                            )
                                        }
                                        IconButton(
                                            onClick = { onTogglePinContactChat(contact) },
                                            modifier = Modifier
                                                .size(32.dp)
                                                .testTag("directory_pin_button_${contact.id}")
                                        ) {
                                            Icon(
                                                imageVector = if (contact.isPinned) Icons.Default.PushPin else Icons.Outlined.PushPin,
                                                contentDescription = if (contact.isPinned) "Unpin" else "Pin",
                                                tint = if (contact.isPinned) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                                                modifier = Modifier.size(16.dp)
                                            )
                                        }
                                        IconButton(
                                            onClick = { onDeleteContactProfile(contact) },
                                            modifier = Modifier
                                                .size(32.dp)
                                                .testTag("directory_delete_button_${contact.id}")
                                        ) {
                                            Icon(
                                                imageVector = Icons.Default.Delete,
                                                contentDescription = "Remove ${contact.displayName}",
                                                tint = MaterialTheme.colorScheme.error,
                                                modifier = Modifier.size(16.dp)
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = onDismiss,
                modifier = Modifier.testTag("contact_directory_close_button")
            ) {
                Text("Done")
            }
        }
    )
}
