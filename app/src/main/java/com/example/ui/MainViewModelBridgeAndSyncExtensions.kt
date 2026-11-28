package com.example.ui

import android.app.Application
import androidx.lifecycle.viewModelScope
import com.example.coupler.ChromeBridgeSocketManager
import com.example.coupler.GeminiCouplerBridge
import com.example.data.model.ChatMessage
import com.example.data.model.ChatSession
import com.example.data.repository.ChatRepository
import com.example.data.repository.MessageRepository
import com.example.data.repository.WakeWordRepository
import com.example.importer.FileProcessingService
import com.example.importer.ImportProgressState
import com.example.voice.WakeWordManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

fun MainViewModel.onAuthStateChanged(user: com.google.firebase.auth.FirebaseUser?) {
    val uid = user?.uid
    val previousUid = _currentUserUid.value
    _currentUserUid.value = uid
    _currentUserEmail.value = user?.email
    _currentUserDisplayName.value = user?.displayName

    com.example.voice.VoicePackCloudSyncManager.onAuthStateChanged(
        context = getApplication(),
        syncProfileId = uid
    )

    if (uid.isNullOrBlank()) {
        cloudSyncJob?.cancel()
        cloudSyncJob = null
        com.example.voice.WakeAndKeywordCloudSyncEngine.stopLiveObservers()
        _cloudBackupChats.value = emptyList()
        _cloudBackupMessages.value = emptyList()
        _cloudBackupWakeWords.value = emptyList()
        _cloudVaultStatusMessage.value = null
        _cloudSyncStatus.value = "Signed out (Local Room cache active)"
        return
    }

    if (previousUid != uid || cloudSyncJob?.isActive != true) {
        startHybridCloudSync(uid)
    }
}

data class VerifiedAuthIdentity(
    val uid: String,
    val email: String? = null,
    val displayName: String? = null
)

fun com.google.firebase.auth.FirebaseUser.toVerifiedAuthIdentity(): VerifiedAuthIdentity =
    VerifiedAuthIdentity(
        uid = uid,
        email = email,
        displayName = displayName
    )

fun MainViewModel.rehydrateAuthIdentityNonDestructively(
    explicitIdentity: VerifiedAuthIdentity? = null
): VerifiedAuthIdentity? {
    val activeIdentity = explicitIdentity
        ?: runCatching { com.google.firebase.auth.FirebaseAuth.getInstance().currentUser?.toVerifiedAuthIdentity() }.getOrNull()
        ?: com.example.ui.auth.GoogleAuthManager.authUiState.value.currentUser?.toVerifiedAuthIdentity()

    if (activeIdentity != null && activeIdentity.uid.isNotBlank()) {
        val previousUid = _currentUserUid.value
        _currentUserUid.value = activeIdentity.uid
        if (!activeIdentity.email.isNullOrBlank() || _currentUserEmail.value.isNullOrBlank()) {
            _currentUserEmail.value = activeIdentity.email ?: _currentUserEmail.value
        }
        if (!activeIdentity.displayName.isNullOrBlank() || _currentUserDisplayName.value.isNullOrBlank()) {
            _currentUserDisplayName.value = activeIdentity.displayName ?: _currentUserDisplayName.value
        }
        com.example.voice.VoicePackCloudSyncManager.onAuthStateChanged(
            context = getApplication(),
            syncProfileId = activeIdentity.uid
        )
        if (previousUid != activeIdentity.uid || cloudSyncJob?.isActive != true) {
            startHybridCloudSync(activeIdentity.uid)
        }
    }
    return activeIdentity
}

/**
 * Non-destructively verifies and re-hydrates `MainViewModel` auth state from `FirebaseAuth.getInstance().currentUser`
 * or `GoogleAuthManager.authUiState.value.currentUser` without EVER calling `signOut()` or wiping
 * credentials on transient UI observer nulls.
 */
fun MainViewModel.rehydrateAuthSessionNonDestructively(
    explicitUser: com.google.firebase.auth.FirebaseUser? = null
): com.google.firebase.auth.FirebaseUser? {
    val activeUser = explicitUser
        ?: runCatching { com.google.firebase.auth.FirebaseAuth.getInstance().currentUser }.getOrNull()
        ?: com.example.ui.auth.GoogleAuthManager.authUiState.value.currentUser

    rehydrateAuthIdentityNonDestructively(activeUser?.toVerifiedAuthIdentity())
    return activeUser
}

/**
 * Canonical entry handler for `"Cloud Backup & Restore Vault"` across the left navigation drawer,
 * Home screen menu, and deep links. Closes blocking drawers, non-destructively verifies/re-hydrates
 * the active Google/Firebase session, and navigates to `Screen.CloudBackupVault` without EVER
 * logging the user out.
 */
fun MainViewModel.openCloudBackupVault(
    activeUserHint: com.google.firebase.auth.FirebaseUser? = null,
    activeIdentityHint: VerifiedAuthIdentity? = null
) {
    com.example.ui.components.GlobalDrawerController.closeLeftNavDrawer()
    com.example.ui.components.GlobalDrawerController.closeRightQuickActionDrawer()
    _isChatOptionsDrawerOpen.value = false
    val hydrated = rehydrateAuthIdentityNonDestructively(
        activeIdentityHint ?: activeUserHint?.toVerifiedAuthIdentity()
    )
    if (hydrated == null && _currentUserUid.value.isNullOrBlank()) {
        _cloudVaultStatusMessage.value =
            "Sign in with Google to sync cloud backups (local Room conversations remain intact)"
    } else {
        _cloudVaultStatusMessage.value = null
    }
    navigateToScreen(com.example.Screen.CloudBackupVault)
}

fun MainViewModel.navigateBackFromCloudBackupVault(): com.example.Screen {
    return popBackStack(com.example.Screen.Home)
}

fun MainViewModel.openTasksWindow() {
    navigateToScreen(com.example.Screen.TasksWindow)
}

fun MainViewModel.navigateBackFromTasksWindow(): com.example.Screen {
    return popBackStack(com.example.Screen.Home)
}

fun MainViewModel.triggerManualCloudSync() {
    val hydrated = rehydrateAuthSessionNonDestructively()
    val uid = hydrated?.uid ?: _currentUserUid.value
    if (uid.isNullOrBlank()) {
        _cloudVaultStatusMessage.value =
            "Sign in with Google to refresh cloud backups (local Room cache preserved)"
        return
    }
    _cloudVaultStatusMessage.value = null
    startHybridCloudSync(uid)
}

internal fun MainViewModel.startHybridCloudSync(userId: String) {
    val syncRepo = firebaseSyncRepository ?: return
    cloudSyncJob?.cancel()
    cloudSyncJob = viewModelScope.launch(Dispatchers.IO) {
        try {
            _cloudSyncStatus.value = "Syncing with Cloud Firestore..."
            // Preserve local Room cache and rebind any unowned or switched-account rows to the active Google account
            chatRepository.rebindLocalRecordsForUser(userId)
            messageRepository.rebindLocalRecordsForUser(userId)
            wakeWordRepository.rebindLocalRecordsForUser(userId)

            // 1. Push active local Room chats, wake words, and messages to Firestore as cloud backups.
            // Note: Local deletions NEVER auto-delete from Firestore; cloud deletion is strictly manual via Cloud Backup Vault.
            val localChats = chatRepository.getPendingSyncChats().ifEmpty { chatRepository.getAllChatsSync() }
            for (chat in localChats) {
                if (chat.id > 0L && chat.isPersistent && !chat.isDeleted) {
                    runCatching {
                        val docId = syncRepo.upsertChat(userId, chat)
                        chatRepository.markChatSynced(chat.id, docId, userId)
                    }
                }
            }
            val localWakeWords = wakeWordRepository.getPendingSyncWakeWords().ifEmpty { wakeWordRepository.getAllWakeWordsSync() }
            for (ww in localWakeWords) {
                if (ww.id > 0L && !ww.isDeleted) {
                    runCatching {
                        val docId = syncRepo.upsertWakeWord(userId, ww)
                        wakeWordRepository.markWakeWordSynced(ww.id, docId, userId)
                    }
                }
            }
            val localMessages = messageRepository.getPendingSyncMessages().ifEmpty { allMessages.value }
            for (msg in localMessages) {
                if (msg.id > 0L && msg.content.isNotBlank() && !msg.isDeleted) {
                    runCatching {
                        val docId = syncRepo.upsertMessage(userId, msg)
                        messageRepository.markMessageSynced(msg.id, docId, userId)
                    }
                }
            }
            // Bidirectional timestamp-merge sync for custom wake words and keyword dictionary rules (#8)
            launch {
                runCatching {
                    com.example.voice.WakeAndKeywordCloudSyncEngine.syncAllForUser(
                        context = getApplication(),
                        userId = userId,
                        wakeWordRepository = wakeWordRepository,
                        triggerReason = "sign_in"
                    )
                }
            }
            _cloudSyncStatus.value = "Synced with Cloud Firestore"

            // 2. Observe remote chat backups for the Cloud Backup & Restore Vault and Multi-Sync wake target selector.
            launch {
                runCatching {
                    syncRepo.observeChats(userId).collect { remoteDocs ->
                        _cloudBackupChats.value = remoteDocs
                        _cloudSyncStatus.value = "Synced • ${remoteDocs.size} chat backup${if (remoteDocs.size == 1) "" else "s"} in cloud"
                        val remoteDefaultDoc = remoteDocs.firstOrNull { it.isDefaultWakeChat }
                        if (remoteDefaultDoc != null) {
                            val resolvedSession = remoteDefaultDoc.toChatSession()
                            val targetLocalId = if (remoteDefaultDoc.localChatId > 0L) {
                                remoteDefaultDoc.localChatId
                            } else {
                                resolvedSession.id
                            }
                            if (targetLocalId > 0L) {
                                com.example.util.WakeWordDataStoreManager.saveSelectedWakeTargetChat(
                                    context = getApplication(),
                                    localChatId = targetLocalId,
                                    remoteDocId = remoteDefaultDoc.id.ifBlank {
                                        com.example.data.firebase.FirestoreChatDoc.docIdForChat(targetLocalId)
                                    },
                                    chatTitle = remoteDefaultDoc.title.ifBlank { "Gemini Chat" },
                                    wakePhrase = remoteDefaultDoc.wakeWord.ifBlank { customWakeWordPhrase.value },
                                    sensitivity = _wakeWordSensitivity.value
                                )
                            }
                        }
                    }
                }.onFailure {
                    _cloudSyncStatus.value = "Offline cache active (Cloud sync paused)"
                }
            }

            // 3. Observe remote wake word backups for the Cloud Backup & Restore Vault.
            launch {
                runCatching {
                    syncRepo.observeWakeWords(userId).collect { remoteWakeDocs ->
                        _cloudBackupWakeWords.value = remoteWakeDocs
                    }
                }
            }

            // 4. Observe remote message backups for the Cloud Backup & Restore Vault.
            launch {
                runCatching {
                    syncRepo.observeMessages(userId).collect { remoteMsgDocs ->
                        _cloudBackupMessages.value = remoteMsgDocs
                    }
                }
            }
        } catch (_: Exception) {
            _cloudSyncStatus.value = "Offline cache active (Cloud sync paused)"
        }
    }
}

/**
 * Explicitly restores a backed-up chat and all its messages/wake words from Firestore
 * into the local Room database, preloads the chat buffer, and opens the restored chat.
 */
fun MainViewModel.seedCloudBackupStateForTest(
    chats: List<com.example.data.firebase.FirestoreChatDoc>,
    messages: List<com.example.data.firebase.FirestoreMessageDoc> = emptyList(),
    wakeWords: List<com.example.data.firebase.FirestoreWakeWordDoc> = emptyList()
) {
    _cloudBackupChats.value = chats
    _cloudBackupMessages.value = messages
    _cloudBackupWakeWords.value = wakeWords
}

internal fun MainViewModel.showMainThreadToast(message: String) {
    if (message.isBlank()) return
    viewModelScope.launch(Dispatchers.Main) {
        runCatching {
            android.widget.Toast.makeText(
                getApplication(),
                message,
                android.widget.Toast.LENGTH_SHORT
            ).show()
        }
    }
}

fun MainViewModel.restoreChatFromCloud(
    chatDoc: com.example.data.firebase.FirestoreChatDoc,
    onComplete: ((Long) -> Unit)? = null
) {
    viewModelScope.launch(Dispatchers.IO) {
        var restoredChatId = -1L
        try {
            restoredChatId = restoreChatFromCloudSuspend(chatDoc)
        } catch (ce: kotlinx.coroutines.CancellationException) {
            throw ce
        } catch (e: Throwable) {
            android.util.Log.e("MainViewModel", "Unhandled error in restoreChatFromCloud", e)
            showMainThreadToast("Cloud restore failed: ${e.localizedMessage ?: "Network or data error"}")
        } finally {
            withContext(Dispatchers.Main) {
                _isCloudOperationInProgress.value = false
                onComplete?.invoke(restoredChatId)
            }
        }
    }
}

/**
 * Selects a Gemini chat session fetched from Firestore as the active wake-word target
 * and **multi-syncs** the selection across Cloud Firestore (`/users/{userId}/chats`),
 * local Room (`ChatDao.setDefaultWakeChat`), and Jetpack `DataStore` (`WakeWordDataStoreManager`).
 */
fun MainViewModel.selectFirestoreChatAsWakeTarget(
    chatDoc: com.example.data.firebase.FirestoreChatDoc,
    multiSyncToCloud: Boolean = true,
    onComplete: ((Long) -> Unit)? = null
) {
    viewModelScope.launch(Dispatchers.IO) {
        val resolvedChatId = try {
            selectFirestoreChatAsWakeTargetSuspend(
                chatDoc = chatDoc,
                multiSyncToCloud = multiSyncToCloud
            )
        } catch (ce: kotlinx.coroutines.CancellationException) {
            throw ce
        } catch (e: Throwable) {
            android.util.Log.e("MainViewModel", "Error selecting Firestore wake target", e)
            showMainThreadToast("Could not sync wake target: ${e.localizedMessage ?: "Error"}")
            -1L
        }
        withContext(Dispatchers.Main) {
            onComplete?.invoke(resolvedChatId)
        }
    }
}

suspend fun MainViewModel.selectFirestoreChatAsWakeTargetSuspend(
    chatDoc: com.example.data.firebase.FirestoreChatDoc,
    multiSyncToCloud: Boolean = true,
    chatRepoOverride: ChatRepository = repository,
    wakeRepoOverride: WakeWordRepository = wakeWordRepository
): Long {
    val uid = _currentUserUid.value
    val remoteSession = chatDoc.toChatSession().copy(isDefaultWakeChat = true, isDeleted = false)
    val initialLocalId = if (chatDoc.localChatId > 0L) chatDoc.localChatId else remoteSession.id
    val resolvedDocId = chatDoc.id.ifBlank {
        com.example.data.firebase.FirestoreChatDoc.docIdForChat(initialLocalId.coerceAtLeast(1L))
    }

    val finalLocalChatId = withContext(Dispatchers.IO) {
        val upsertedId = chatRepoOverride.upsertRemoteChat(remoteSession)
        val effectiveId = when {
            upsertedId > 0L -> upsertedId
            initialLocalId > 0L -> initialLocalId
            else -> chatRepoOverride.saveChat(remoteSession.copy(id = 0L))
        }
        chatRepoOverride.setDefaultWakeChat(effectiveId)
        wakeRepoOverride.syncChatWakeWordFromSession(
            chatId = effectiveId,
            chatTitle = remoteSession.title,
            wakeWord = remoteSession.wakeWord,
            sensitivity = _wakeWordSensitivity.value
        )

        val promotedDoc = chatDoc.copy(
            id = resolvedDocId,
            localChatId = effectiveId,
            isDefaultWakeChat = true
        )
        if (multiSyncToCloud && !uid.isNullOrBlank()) {
            runCatching {
                firebaseSyncRepository?.setDefaultWakeChatMultiSync(
                    userId = uid,
                    selectedChatDoc = promotedDoc,
                    existingCloudChats = _cloudBackupChats.value
                )
            }
        }
        effectiveId
    }

    // Immediately reflect Multi-Sync selection in _cloudBackupChats state
    _cloudBackupChats.update { existing ->
        val updated = existing.map { doc ->
            val isMatch = (resolvedDocId.isNotBlank() && doc.id == resolvedDocId) ||
                (finalLocalChatId > 0L && doc.localChatId == finalLocalChatId)
            doc.copy(isDefaultWakeChat = isMatch)
        }
        if (updated.any { it.isDefaultWakeChat }) {
            updated
        } else {
            listOf(
                chatDoc.copy(
                    id = resolvedDocId,
                    localChatId = finalLocalChatId,
                    isDefaultWakeChat = true
                )
            ) + updated
        }
    }

    com.example.util.WakeWordDataStoreManager.saveSelectedWakeTargetChat(
        context = getApplication(),
        localChatId = finalLocalChatId,
        remoteDocId = resolvedDocId,
        chatTitle = remoteSession.title,
        wakePhrase = remoteSession.wakeWord.ifBlank { customWakeWordPhrase.value },
        sensitivity = _wakeWordSensitivity.value
    )
    _cloudVaultStatusMessage.value =
        "Multi-synced \"${remoteSession.title}\" as wake-word target across Firestore & Room"
    wakeWordManager.setStatusMessage(
        "Wake-word target chat set to \"${remoteSession.title}\" (Multi-Synced with Firestore)"
    )
    return finalLocalChatId
}

suspend fun MainViewModel.restoreChatFromCloudSuspend(
    chatDoc: com.example.data.firebase.FirestoreChatDoc,
    chatRepoOverride: ChatRepository = repository,
    messageRepoOverride: MessageRepository = messageRepository,
    wakeRepoOverride: WakeWordRepository = wakeWordRepository
): Long = withContext(Dispatchers.IO) {
    val uid = _currentUserUid.value
    _isCloudOperationInProgress.value = true
    _cloudVaultStatusMessage.value = "Restoring \"${chatDoc.title}\" to device..."
    var restoredChatId = -1L
    var restoreErrorMsg: String? = null
    try {
        val bundle = if (!uid.isNullOrBlank()) {
            val syncRepo = firebaseSyncRepository
            if (syncRepo != null) {
                runCatching { syncRepo.fetchChatBackupBundle(uid, chatDoc) }.getOrNull()
            } else {
                null
            }
        } else {
            null
        }
        val effectiveChatDoc = bundle?.chatDoc ?: chatDoc
        val remoteSession = effectiveChatDoc.toChatSession()
        val targetOriginalLocalId = if (effectiveChatDoc.localChatId > 0L) {
            effectiveChatDoc.localChatId
        } else {
            remoteSession.id
        }

        // 1. Explicitly upsert/insert the ChatSession into local Room database first
        val upsertedLocalChatId = chatRepoOverride.upsertRemoteChat(remoteSession)
        val finalLocalChatId = if (upsertedLocalChatId > 0L) {
            upsertedLocalChatId
        } else {
            chatRepoOverride.saveChat(remoteSession.copy(id = 0L, isDeleted = false))
        }

        // Ensure the chat is marked active (not soft-deleted) in Room
        val verifiedLocalChat = chatRepoOverride.getChatByIdSync(finalLocalChatId)
        if (verifiedLocalChat == null) {
            chatRepoOverride.saveChat(remoteSession.copy(id = finalLocalChatId, isDeleted = false))
        }

        // 2. Restore all associated messages (from fetched bundle + cached cloud stream) into local Room DB
        val combinedMessages = (
            bundle?.messages.orEmpty() +
                _cloudBackupMessages.value.filter { it.localChatId == targetOriginalLocalId || it.localChatId == finalLocalChatId }
            ).distinctBy { it.id.ifBlank { "${it.localMessageId}_${it.messageTimestamp}" } }
            .sortedBy { it.messageTimestamp }

        var baseOffsetTs = System.currentTimeMillis()
        for ((idx, msgDoc) in combinedMessages.withIndex()) {
            val rawMsg = msgDoc.toChatMessage()
            val safeTs = if (rawMsg.timestamp > 0L) rawMsg.timestamp else (baseOffsetTs + idx)
            val chatMsg = rawMsg.copy(
                chatId = finalLocalChatId,
                timestamp = safeTs,
                isDeleted = false
            )
            if (chatMsg.content.isNotBlank()) {
                try {
                    messageRepoOverride.upsertRemoteMessage(chatMsg)
                } catch (sqlEx: android.database.sqlite.SQLiteConstraintException) {
                    android.util.Log.w("MainViewModel", "Constraint conflict restoring message; inserting with new ID", sqlEx)
                    runCatching {
                        chatRepoOverride.insertMessage(chatMsg.copy(id = 0L, timestamp = baseOffsetTs + idx + 1000L))
                    }
                }
            }
        }

        // 3. Restore all associated wake words into local Room DB
        val combinedWakeWords = (
            bundle?.wakeWords.orEmpty() +
                _cloudBackupWakeWords.value.filter { it.chatId == targetOriginalLocalId || it.chatId == finalLocalChatId }
            ).distinctBy { it.id.ifBlank { it.phrase.lowercase() } }

        for (wakeDoc in combinedWakeWords) {
            val wakeWord = wakeDoc.toWakeWord().copy(
                chatId = finalLocalChatId,
                isDeleted = false
            )
            if (wakeWord.phrase.isNotBlank()) {
                runCatching { wakeRepoOverride.upsertRemoteWakeWord(wakeWord) }
            }
        }

        // Ensure primary wake word from chat session is also synced locally
        wakeRepoOverride.syncChatWakeWordFromSession(
            chatId = finalLocalChatId,
            chatTitle = remoteSession.title,
            wakeWord = remoteSession.wakeWord,
            sensitivity = _wakeWordSensitivity.value
        )

        if (chatRepoOverride === repository && _currentChatId.value == finalLocalChatId) {
            bufferManager.preloadAndAttachChat(finalLocalChatId)
        }
        restoredChatId = finalLocalChatId
    } catch (ce: kotlinx.coroutines.CancellationException) {
        throw ce
    } catch (sqlEx: android.database.sqlite.SQLiteConstraintException) {
        android.util.Log.e("MainViewModel", "SQLiteConstraintException restoring chat from cloud", sqlEx)
        restoreErrorMsg = "Some duplicate messages were skipped while restoring \"${chatDoc.title}\"."
    } catch (e: Throwable) {
        android.util.Log.e("MainViewModel", "Failed to restore chat from cloud: ${e.message}", e)
        restoreErrorMsg = "Could not restore \"${chatDoc.title}\": ${e.localizedMessage ?: "Cloud sync error"}"
        restoredChatId = -1L
    } finally {
        _isCloudOperationInProgress.value = false
        if (restoredChatId > 0L) {
            val displayTitle = chatDoc.title.ifBlank { "Restored Chat" }
            _cloudVaultStatusMessage.value = "Restored \"$displayTitle\" to device"
            emitRestoredChatSnackbar(restoredChatId, displayTitle)
        } else {
            val errMsg = restoreErrorMsg ?: "Failed to restore \"${chatDoc.title}\""
            _cloudVaultStatusMessage.value = errMsg
            showMainThreadToast(errMsg)
        }
    }
    restoredChatId
}

/**
 * Permanently deletes a backed-up chat, its messages, and its wake words from Cloud Firestore
 * when the user confirms "Delete from Cloud" in the Cloud Backup Vault.
 */
fun MainViewModel.deleteChatFromCloud(
    chatDoc: com.example.data.firebase.FirestoreChatDoc,
    onComplete: ((Boolean) -> Unit)? = null
) {
    viewModelScope.launch {
        val succeeded = deleteChatFromCloudSuspend(chatDoc)
        onComplete?.invoke(succeeded)
    }
}

suspend fun MainViewModel.deleteChatFromCloudSuspend(
    chatDoc: com.example.data.firebase.FirestoreChatDoc
): Boolean {
    val uid = _currentUserUid.value
    _isCloudOperationInProgress.value = true
    _cloudVaultStatusMessage.value = "Deleting \"${chatDoc.title}\" from Cloud Firestore..."
    val targetLocalId = if (chatDoc.localChatId > 0L) chatDoc.localChatId else chatDoc.toChatSession().id
    val cachedMsgs = _cloudBackupMessages.value.filter { it.localChatId == targetLocalId }
    val cachedWakes = _cloudBackupWakeWords.value.filter { it.chatId == targetLocalId }

    val succeeded = withContext(Dispatchers.IO) {
        try {
            if (!uid.isNullOrBlank()) {
                val syncRepo = firebaseSyncRepository
                if (syncRepo != null) {
                    syncRepo.deleteChatBackupFromCloud(
                        userId = uid,
                        chatDoc = chatDoc,
                        cachedMessagesForChat = cachedMsgs,
                        cachedWakeWordsForChat = cachedWakes
                    )
                }
            }
            true
        } catch (e: Exception) {
            android.util.Log.e("MainViewModel", "Failed to delete chat from cloud: ${e.message}", e)
            false
        }
    }

    // Immediately remove from in-memory cloud backup vault state
    _cloudBackupChats.update { list ->
        list.filterNot {
            (chatDoc.id.isNotBlank() && it.id == chatDoc.id) ||
                (targetLocalId > 0L && it.localChatId == targetLocalId)
        }
    }
    _cloudBackupMessages.update { list ->
        list.filterNot { it.localChatId == targetLocalId }
    }
    _cloudBackupWakeWords.update { list ->
        list.filterNot { it.chatId == targetLocalId }
    }

    _isCloudOperationInProgress.value = false
    _cloudVaultStatusMessage.value = if (succeeded) {
        "Deleted \"${chatDoc.title}\" from Cloud Firestore"
    } else {
        "Removed \"${chatDoc.title}\" from Cloud Backup view"
    }
    return succeeded
}

internal fun MainViewModel.syncChatToCloudIfSignedIn(chatId: Long) {
    val uid = _currentUserUid.value ?: return
    val syncRepo = firebaseSyncRepository ?: return
    viewModelScope.launch(Dispatchers.IO) {
        val chat = repository.getChatByIdSync(chatId) ?: return@launch
        if (chat.isPersistent) {
            runCatching {
                val docId = syncRepo.upsertChat(uid, chat)
                repository.markChatSynced(chat.id, docId, uid)
            }
        }
        val wakeWords = wakeWordRepository.getChatWakeWordsForChatSync(chatId)
        for (ww in wakeWords) {
            runCatching {
                val docId = syncRepo.upsertWakeWord(uid, ww)
                wakeWordRepository.markWakeWordSynced(ww.id, docId, uid)
            }
        }
    }
}

internal fun MainViewModel.syncMessageToCloudIfSignedIn(message: ChatMessage) {
    val uid = _currentUserUid.value ?: return
    val syncRepo = firebaseSyncRepository ?: return
    if (message.id <= 0L || message.content.isBlank()) return
    viewModelScope.launch(Dispatchers.IO) {
        runCatching {
            val docId = syncRepo.upsertMessage(uid, message)
            messageRepository.markMessageSynced(message.id, docId, uid)
        }
    }
}

internal fun MainViewModel.syncWakeWordToCloudIfSignedIn(wakeWordId: Long) {
    val uid = _currentUserUid.value ?: return
    val syncRepo = firebaseSyncRepository ?: return
    if (wakeWordId <= 0L) return
    viewModelScope.launch(Dispatchers.IO) {
        val wakeWord = wakeWordRepository.getAllWakeWordsSync().firstOrNull { it.id == wakeWordId } ?: return@launch
        runCatching {
            val docId = syncRepo.upsertWakeWord(uid, wakeWord)
            wakeWordRepository.markWakeWordSynced(wakeWord.id, docId, uid)
        }
        com.example.voice.WakeAndKeywordCloudSyncEngine.scheduleSyncAfterLocalEdit(
            context = getApplication(),
            wakeWordRepository = wakeWordRepository,
            reason = "wake_word_edit"
        )
    }
}

fun MainViewModel.triggerWakeAndKeywordCloudSyncNow() {
    val hydrated = rehydrateAuthSessionNonDestructively()
    val uid = hydrated?.uid ?: _currentUserUid.value
    if (uid.isNullOrBlank()) {
        showMainThreadToast("Sign in with Google to sync wake words & keyword dictionary")
        return
    }
    viewModelScope.launch(Dispatchers.IO) {
        val status = com.example.voice.WakeAndKeywordCloudSyncEngine.syncAllForUser(
            context = getApplication(),
            userId = uid,
            wakeWordRepository = wakeWordRepository,
            triggerReason = "manual_sync"
        )
        showMainThreadToast(status.lastSyncSummary)
    }
}

/**
 * Manual one-tap "Sync Now / Flush to Cloud" trigger.
 * Flushes local buffer + Room state for [chatId] (or active chat) to Cloud Firestore,
 * emitting deterministic status updates & toasts (`"Flushing chat to cloud..."` -> `"Synced to cloud"`).
 */
fun MainViewModel.flushActiveChatToCloud(
    chatId: Long? = _currentChatId.value,
    onComplete: ((Boolean, String) -> Unit)? = null
) {
    if (_isCloudSyncFlushing.value) return
    viewModelScope.launch {
        val flushingMsg = getApplication<Application>().getString(com.example.R.string.sync_now_flushing_toast)
        _isCloudSyncFlushing.value = true
        _lastCloudSyncStatus.value = flushingMsg
        showMainThreadToast(flushingMsg)

        var succeeded = false
        var resultMsg = getApplication<Application>().getString(com.example.R.string.sync_now_synced_toast)
        try {
            val targetChatId = chatId?.takeIf { it > 0L }
                ?: _currentChatId.value?.takeIf { it > 0L }
                ?: allChats.value.firstOrNull { it.isPersistent }?.id

            val resultPair = withContext(Dispatchers.IO) {
                val resolvedChat = if (targetChatId != null && targetChatId > 0L) {
                    repository.getChatByIdSync(targetChatId)
                } else {
                    repository.getAllChatsSync().firstOrNull { !it.isDeleted && it.isPersistent }
                }
                if (resolvedChat != null) {
                    val msgs = messageRepository.getMessagesForChatSync(resolvedChat.id)
                        .filter { !it.isDeleted }
                    stageChatAndUrlPassively(chat = resolvedChat, messages = msgs)
                }

                val uid = _currentUserUid.value?.takeIf { it.isNotBlank() }
                val syncRepo = firebaseSyncRepository
                if (uid == null || syncRepo == null) {
                    return@withContext true to resultMsg
                }

                var hadError = false
                var errorDetail: String? = null
                if (resolvedChat != null && resolvedChat.isPersistent) {
                    runCatching {
                        val chatDocId = syncRepo.upsertChat(uid, resolvedChat)
                        repository.markChatSynced(resolvedChat.id, chatDocId, uid)
                    }.onFailure { err ->
                        hadError = true
                        errorDetail = err.localizedMessage
                    }

                    val chatMessages = messageRepository.getMessagesForChatSync(resolvedChat.id)
                        .filter { !it.isDeleted && it.content.isNotBlank() }
                    for (msg in chatMessages) {
                        if (msg.syncStatus != com.example.data.model.SyncStatus.SYNCED || msg.remoteId.isNullOrBlank()) {
                            runCatching {
                                val msgDocId = syncRepo.upsertMessage(uid, msg)
                                messageRepository.markMessageSynced(msg.id, msgDocId, uid)
                            }.onFailure { err ->
                                hadError = true
                                if (errorDetail == null) errorDetail = err.localizedMessage
                            }
                        }
                    }

                    val wakeWords = wakeWordRepository.getChatWakeWordsForChatSync(resolvedChat.id)
                    for (ww in wakeWords) {
                        runCatching {
                            val wwDocId = syncRepo.upsertWakeWord(uid, ww)
                            wakeWordRepository.markWakeWordSynced(ww.id, wwDocId, uid)
                        }.onFailure { err ->
                            hadError = true
                            if (errorDetail == null) errorDetail = err.localizedMessage
                        }
                    }
                }

                // Also flush any queued pending items across chats
                runCatching {
                    val pendingMsgs = messageRepository.getPendingSyncMessages(50)
                    for (msg in pendingMsgs) {
                        if (!msg.isDeleted && msg.content.isNotBlank()) {
                            val msgDocId = syncRepo.upsertMessage(uid, msg)
                            messageRepository.markMessageSynced(msg.id, msgDocId, uid)
                        }
                    }
                }

                if (hadError) {
                    false to "Cloud flush partial/failed: ${errorDetail ?: "Check connection"}"
                } else {
                    true to getApplication<Application>().getString(com.example.R.string.sync_now_synced_toast)
                }
            }
            succeeded = resultPair.first
            resultMsg = resultPair.second
        } catch (ce: kotlinx.coroutines.CancellationException) {
            throw ce
        } catch (e: Throwable) {
            succeeded = false
            resultMsg = "Cloud flush failed: ${e.localizedMessage ?: "Error"}"
        } finally {
            _isCloudSyncFlushing.value = false
            _lastCloudSyncStatus.value = resultMsg
            showMainThreadToast(resultMsg)
            onComplete?.invoke(succeeded, resultMsg)
        }
    }
}

/**
 * Passively stages chat data, messages, and optional URL payload in both
 * [LocalSyncRelayServer] (`127.0.0.1:8765`) and [ChromeBridgeSocketManager] without
 * ever launching an external browser activity.
 */
fun MainViewModel.stageChatAndUrlPassively(
    chat: ChatSession? = currentChat.value ?: allChats.value.firstOrNull { it.id == _currentChatId.value },
    messages: List<ChatMessage> = rawCurrentMessages.value,
    stagedUrl: String? = null
) {
    localSyncServer.stageChatAndUrlPayload(
        chat = chat,
        messages = messages,
        stagedUrl = stagedUrl
    )
    if (chat != null) {
        chromeBridge.stageChatForChrome(
            chat = chat,
            messages = messages,
            stagedUrl = stagedUrl
        )
    } else {
        ChromeBridgeSocketManager.stageChatAndUrlPayload(
            context = getApplication(),
            chatSession = null,
            messages = messages,
            urlPayload = stagedUrl
        )
    }
}

/**
 * Passively stages a URL or search query in [WebLinkHistoryManager], [LocalSyncRelayServer],
 * and [ChromeBridgeSocketManager] without launching any external browser activity, keeping
 * Hands-Free Radar active in the foreground.
 */
fun MainViewModel.openExternalUrlWithTransientGuard(
    context: android.content.Context = getApplication(),
    rawUrlOrQuery: String
): Boolean {
    val trimmed = rawUrlOrQuery.trim()
    if (trimmed.isBlank()) return false
    speechRecognitionCoordinator.pauseForCommandDispatch("passive_url_stage")
    return try {
        val entry = submitWebSearchOrUrl(trimmed)
        val staged = com.example.util.WebLinkHistoryManager.openUrlInDefaultBrowser(
            context = context,
            rawUrlOrQuery = trimmed
        )
        stageChatAndUrlPassively(stagedUrl = entry?.url ?: com.example.util.WebLinkHistoryManager.normalizeInputToUrl(trimmed))
        staged
    } finally {
        completeVoiceCommandAndRearm("passive_url_stage_completed")
    }
}

/**
 * Resets `isProcessingCommand = false` and re-arms continuous hands-free listening without
 * requiring a manual radar toggle.
 */
fun MainViewModel.completeVoiceCommandAndRearm(reason: String = "voice_command_completed") {
    wakeWordManager.setUserVoiceTurn(false)
    com.example.voice.WakeWordVoiceService.resumeMicrophoneAfterCommandNavigation(getApplication())
    speechRecognitionCoordinator.completeCommandProcessingAndRearm(
        delayMs = com.example.voice.SpeechRecognitionCoordinator.AUDIOFOCUS_GAIN_REARM_DEBOUNCE_MS,
        reason = reason
    )
}

internal fun MainViewModel.resolveFirestorePathForMessage(message: ChatMessage): String? {
    val uid = _currentUserUid.value?.takeIf { it.isNotBlank() } ?: return null
    val docId = message.remoteId?.takeIf { it.isNotBlank() }
        ?: com.example.data.firebase.FirestoreMessageDoc.docIdForMessage(message.id)
    return "users/$uid/messages/$docId"
}

internal fun MainViewModel.pushTurnToNexusBridge(message: ChatMessage, audioUri: android.net.Uri? = null) {
    val resolvedAudioUri = audioUri ?: message.audioTrackUri
        ?.takeIf { it.startsWith("content://") }
        ?.let { runCatching { android.net.Uri.parse(it) }.getOrNull() }
    nexusBridgeClient.pushChatMessageTurn(
        message = message,
        firestorePath = resolveFirestorePathForMessage(message),
        audioUri = resolvedAudioUri
    )
}

fun MainViewModel.reconnectAndSyncNexusBridge() {
    nexusBridgeClient.bind()
    nexusBridgeClient.syncWindowSnapshot(
        messages = bufferManager.hotMessages.value,
        firestorePathResolver = { resolveFirestorePathForMessage(it) }
    )
}

fun MainViewModel.buildOutgoingTellinorCouplerPayload(activePrompt: String = ""): String {
    val chat = currentChat.value
        ?: allChats.value.firstOrNull { it.id == _currentChatId.value }
        ?: ChatSession(
            id = _currentChatId.value ?: 0L,
            title = "Gemini Project Session",
            wakeWord = "Hey Gemini",
            systemInstruction = "You are Gemini, an intelligent and helpful AI assistant."
        )
    val messages = rawCurrentMessages.value
    val activeWake = configuredWakeWords.value
        .firstOrNull { it.chatId == chat.id && it.isEnabled }?.phrase
        ?: chat.wakeWord
    return GeminiCouplerBridge.formatTellinorCouplerPayload(
        chat = chat.copy(wakeWord = activeWake),
        messages = messages,
        activeTaskPrompt = activePrompt.ifBlank { _currentDraftText.value },
        isHandsFreeActive = _isHandsFreeActive.value,
        isSleepMode = _isSleepMode.value
    )
}

/**
 * Ingests an incoming `=== [PROJECT COUPLER: TELLINOR] ===` payload from Tellinor
 * (`com.aistudio.voxbridge.nqxrvk`), opens or creates the linked [ChatSession] in Room,
 * appends any new context turns, and prefills the chat composer without truncation.
 */
fun MainViewModel.ingestIncomingTellinorCouplerPayload(
    rawPayload: String,
    onComplete: ((Long) -> Unit)? = null
) {
    val parsed = GeminiCouplerBridge.parseTellinorCouplerPayload(rawPayload)
    if (parsed == null) {
        onComplete?.invoke(-1L)
        return
    }
    viewModelScope.launch {
        val resolvedChatId = withContext(Dispatchers.IO) {
            val allExisting = runCatching { repository.getAllChatsSync() }.getOrDefault(allChats.value)
                .filter { !it.isDeleted }
            val matchedExisting = (parsed.linkedChatId?.let { linkedId ->
                allExisting.firstOrNull { it.id == linkedId }
            }) ?: allExisting.firstOrNull {
                it.title.equals(parsed.chatTitle, ignoreCase = true)
            } ?: allExisting.firstOrNull {
                parsed.wakeWord.isNotBlank() && it.wakeWord.equals(parsed.wakeWord, ignoreCase = true)
            }

            val targetId = if (matchedExisting != null) {
                if (parsed.systemInstruction.isNotBlank() &&
                    matchedExisting.systemInstruction != parsed.systemInstruction
                ) {
                    runCatching {
                        repository.saveChat(
                            matchedExisting.copy(systemInstruction = parsed.systemInstruction)
                        )
                    }
                }
                matchedExisting.id
            } else {
                val createdSession = ChatSession(
                    title = parsed.chatTitle.ifBlank { "Tellinor Project Bridge" },
                    wakeWord = parsed.wakeWord.ifBlank { "hey gemi" },
                    systemInstruction = parsed.systemInstruction.ifBlank {
                        "You are Gemini, continuing a bridged Tellinor project session."
                    },
                    themeColorHex = "#4285F4",
                    isPersistent = true
                )
                val newId = repository.saveChat(createdSession)
                runCatching {
                    wakeWordRepository.syncChatWakeWordFromSession(
                        chatId = newId,
                        chatTitle = createdSession.title,
                        wakeWord = createdSession.wakeWord,
                        sensitivity = _wakeWordSensitivity.value
                    )
                }
                newId
            }

            if (targetId > 0L && parsed.historyMessages.isNotEmpty()) {
                val existingMsgs = messageRepository.getMessagesForChatSync(targetId)
                    .filter { !it.isDeleted }
                val fingerprints = existingMsgs.map { "${it.sender}:${it.content.trim()}" }.toSet()
                var ts = System.currentTimeMillis()
                for ((idx, msg) in parsed.historyMessages.withIndex()) {
                    val fp = "${msg.sender}:${msg.content.trim()}"
                    if (!fingerprints.contains(fp) && msg.content.isNotBlank()) {
                        runCatching {
                            repository.insertMessage(
                                msg.copy(
                                    id = 0L,
                                    chatId = targetId,
                                    timestamp = ts + idx
                                )
                            )
                        }
                    }
                }
            }
            targetId
        }

        if (resolvedChatId > 0L) {
            val promptToPrefill = parsed.promptText.ifBlank { "" }
            _currentDraftText.value = promptToPrefill
            _pendingComposerPrefillText.value = promptToPrefill
            selectChat(resolvedChatId)
            recordCouplerHandoff()
            showMainThreadToast("Loaded Tellinor Coupler session: ${parsed.chatTitle}")
        }
        onComplete?.invoke(resolvedChatId)
    }
}

fun MainViewModel.openCurrentChatInChrome() {
    val chat = currentChat.value ?: allChats.value.firstOrNull { it.id == _currentChatId.value } ?: return
    val messages = rawCurrentMessages.value
    stageChatAndUrlPassively(chat = chat, messages = messages)
}

fun MainViewModel.getChromeBridgePayload(): String {
    val chat = currentChat.value ?: return "{}"
    val messages = rawCurrentMessages.value
    return chromeBridge.createBridgePayload(chat, messages)
}

fun MainViewModel.importFromChrome(payload: String, onComplete: ((Boolean) -> Unit)? = null) {
    viewModelScope.launch(Dispatchers.IO) {
        var success = false
        try {
            val parsed = chromeBridge.parseBridgePayload(payload)
            val chatId = _currentChatId.value
            if (parsed == null || chatId == null || chatId <= 0L) {
                return@launch
            }
            val existing = rawCurrentMessages.value
            val existingTimestamps = existing.map { it.timestamp }.toSet()
            var baseOffsetTs = System.currentTimeMillis()

            for ((idx, newMsg) in parsed.messages.withIndex()) {
                val resolvedTs = WakeWordManager.resolvePresentationTimestamp(newMsg.timestamp)
                if (!existingTimestamps.contains(resolvedTs)) {
                    val candidate = ChatMessage(
                        id = 0L,
                        chatId = chatId,
                        sender = newMsg.sender,
                        content = newMsg.content,
                        timestamp = if (resolvedTs > 0L) resolvedTs else (baseOffsetTs + idx),
                        triggeredByWakeWord = newMsg.triggeredByWakeWord
                    )
                    try {
                        repository.insertMessage(candidate)
                    } catch (sqlEx: android.database.sqlite.SQLiteConstraintException) {
                        runCatching {
                            repository.insertMessage(candidate.copy(id = 0L, timestamp = baseOffsetTs + idx + 1000L))
                        }
                    }
                }
            }
            success = true
        } catch (ce: kotlinx.coroutines.CancellationException) {
            throw ce
        } catch (sqlEx: android.database.sqlite.SQLiteConstraintException) {
            android.util.Log.e("MainViewModel", "SQLiteConstraintException in importFromChrome", sqlEx)
            showMainThreadToast("Some duplicate messages were skipped during Chrome import.")
        } catch (e: Throwable) {
            android.util.Log.e("MainViewModel", "Failed to import from Chrome", e)
            showMainThreadToast("Chrome import failed: ${e.localizedMessage ?: "Invalid payload"}")
        } finally {
            withContext(Dispatchers.Main) {
                onComplete?.invoke(success)
            }
        }
    }
}

fun MainViewModel.importParsedChat(
    session: ChatSession,
    messages: List<ChatMessage>,
    emitRestoredSnackbar: Boolean = true,
    onComplete: ((Long) -> Unit)? = null
) {
    viewModelScope.launch(Dispatchers.IO) {
        var newChatId = -1L
        _importProgressState.value = ImportProgressState(
            isImporting = true,
            fileName = session.title.ifBlank { "Imported Chat" },
            totalCount = messages.size,
            percentage = 0.1f,
            statusMessage = "Importing \"${session.title}\"..."
        )
        try {
            newChatId = repository.saveChat(session.copy(id = 0L))
            val baseTs = System.currentTimeMillis()
            for ((idx, msg) in messages.withIndex()) {
                val safeTs = if (msg.timestamp > 0L) msg.timestamp + idx else (baseTs + idx)
                val candidate = msg.copy(
                    id = 0L,
                    chatId = newChatId,
                    timestamp = safeTs,
                    updatedAt = safeTs
                )
                try {
                    repository.insertMessage(candidate)
                } catch (sqlEx: android.database.sqlite.SQLiteConstraintException) {
                    runCatching {
                        repository.insertMessage(candidate.copy(id = 0L, timestamp = baseTs + idx + 1000L))
                    }
                }
            }
            if (messages.size >= 2) {
                maybeGenerateAutoSummaryForChat(newChatId, messages)
            }
        } catch (ce: kotlinx.coroutines.CancellationException) {
            throw ce
        } catch (sqlEx: android.database.sqlite.SQLiteConstraintException) {
            android.util.Log.e("MainViewModel", "SQLiteConstraintException in importParsedChat", sqlEx)
            showMainThreadToast("Some duplicate messages were skipped during import.")
        } catch (e: Throwable) {
            android.util.Log.e("MainViewModel", "Failed to import parsed chat", e)
            showMainThreadToast("Import failed: ${e.localizedMessage ?: "Corrupt chat data"}")
        } finally {
            _importProgressState.value = ImportProgressState(
                isImporting = false,
                fileName = session.title,
                importedCount = messages.size,
                totalCount = messages.size,
                percentage = 1f,
                completedChatId = newChatId.takeIf { it > 0L },
                statusMessage = if (newChatId > 0L) "Imported ${messages.size} messages" else "Import finished"
            )
            withContext(Dispatchers.Main) {
                if (newChatId > 0L && emitRestoredSnackbar) {
                    emitRestoredChatSnackbar(newChatId, session.title.ifBlank { "Restored Chat" })
                }
                onComplete?.invoke(newChatId)
            }
        }
    }
}

fun MainViewModel.recordCouplerHandoff() {
    _lastCouplerHandoffTime.value = System.currentTimeMillis()
}

/**
 * Piggyback load: Appends incoming Gemini response turns to the currently active chat
 * without duplicating existing messages. Runs all DB inserts on [Dispatchers.IO].
 */
fun MainViewModel.appendPiggybackMessages(
    chatId: Long,
    incomingMessages: List<ChatMessage>,
    onComplete: ((Int) -> Unit)? = null
) {
    viewModelScope.launch(Dispatchers.IO) {
        var insertedCount = 0
        try {
            val existing = rawCurrentMessages.value
            val existingFingerprints = existing.map { "${it.sender}:${it.content.trim()}" }.toSet()
            var baseTimestamp = System.currentTimeMillis()

            for ((idx, msg) in incomingMessages.withIndex()) {
                val fingerprint = "${msg.sender}:${msg.content.trim()}"
                if (!existingFingerprints.contains(fingerprint)) {
                    val ts = if (msg.timestamp > 0) msg.timestamp + idx else baseTimestamp++
                    val newMsg = ChatMessage(
                        id = 0L,
                        chatId = chatId,
                        sender = msg.sender,
                        content = msg.content,
                        timestamp = ts,
                        triggeredByWakeWord = false
                    )
                    try {
                        repository.insertMessage(newMsg)
                        bufferManager.appendMessage(newMsg)
                        insertedCount++
                    } catch (sqlEx: android.database.sqlite.SQLiteConstraintException) {
                        runCatching {
                            val fallbackMsg = newMsg.copy(id = 0L, timestamp = System.currentTimeMillis() + idx + 1000L)
                            repository.insertMessage(fallbackMsg)
                            bufferManager.appendMessage(fallbackMsg)
                            insertedCount++
                        }
                    }
                }
            }
        } catch (ce: kotlinx.coroutines.CancellationException) {
            throw ce
        } catch (sqlEx: android.database.sqlite.SQLiteConstraintException) {
            android.util.Log.e("MainViewModel", "Constraint conflict in appendPiggybackMessages", sqlEx)
            showMainThreadToast("Duplicate messages skipped during piggyback sync.")
        } catch (e: Throwable) {
            android.util.Log.e("MainViewModel", "Error in appendPiggybackMessages", e)
            showMainThreadToast("Could not append messages: ${e.localizedMessage ?: "Error"}")
        } finally {
            withContext(Dispatchers.Main) {
                onComplete?.invoke(insertedCount)
            }
        }
    }
}

/**
 * Creates a new chat session from a Coupler payload or shared transcript.
 */
fun MainViewModel.createCoupledChat(
    title: String,
    wakeWord: String,
    messages: List<ChatMessage>,
    onComplete: ((Long) -> Unit)? = null
) {
    val session = ChatSession(
        title = title,
        wakeWord = wakeWord,
        systemInstruction = "You are Gemini, continuing this coupled project session.",
        themeColorHex = "#4285F4",
        isPersistent = true
    )
    importParsedChat(
        session = session,
        messages = messages,
        emitRestoredSnackbar = false,
        onComplete = onComplete
    )
}

/**
 * Paced chunked import to prevent choking on long threads (100+ turns).
 * Runs all Room inserts on [Dispatchers.IO] and guarantees state reset in `finally`.
 */
fun MainViewModel.importParsedChatChunked(
    session: ChatSession,
    messages: List<ChatMessage>,
    pacing: com.example.importer.ImportPacing = com.example.importer.ImportPacing.SAFE_SLOW,
    onProgress: (com.example.importer.ImportProgress) -> Unit,
    onComplete: (Long) -> Unit
) {
    viewModelScope.launch(Dispatchers.IO) {
        var newChatId = -1L
        var importedCount = 0
        try {
            newChatId = repository.saveChat(session.copy(id = 0L))
            val baseTs = System.currentTimeMillis()
            chunkedImporter.importInChunks(messages, pacing) { chunk ->
                for ((idx, msg) in chunk.withIndex()) {
                    val safeTs = if (msg.timestamp > 0L) msg.timestamp + importedCount + idx else (baseTs + importedCount + idx)
                    val candidate = msg.copy(
                        id = 0L,
                        chatId = newChatId,
                        timestamp = safeTs,
                        updatedAt = safeTs
                    )
                    try {
                        repository.insertMessage(candidate)
                    } catch (sqlEx: android.database.sqlite.SQLiteConstraintException) {
                        runCatching {
                            repository.insertMessage(candidate.copy(id = 0L, timestamp = baseTs + importedCount + idx + 1000L))
                        }
                    }
                }
                importedCount += chunk.size
            }.collect { progress ->
                withContext(Dispatchers.Main) {
                    onProgress(progress)
                }
            }
            if (messages.size >= 2 && newChatId > 0L) {
                maybeGenerateAutoSummaryForChat(newChatId, messages)
            }
        } catch (ce: kotlinx.coroutines.CancellationException) {
            throw ce
        } catch (sqlEx: android.database.sqlite.SQLiteConstraintException) {
            android.util.Log.e("MainViewModel", "Constraint conflict in importParsedChatChunked", sqlEx)
            showMainThreadToast("Duplicate messages skipped during chunked import.")
        } catch (e: Throwable) {
            android.util.Log.e("MainViewModel", "Error in importParsedChatChunked", e)
            showMainThreadToast("Import error: ${e.localizedMessage ?: "Failed to import chat"}")
        } finally {
            _importProgressState.value = ImportProgressState(
                isImporting = false,
                fileName = session.title,
                importedCount = importedCount,
                totalCount = messages.size,
                percentage = 1f,
                completedChatId = newChatId.takeIf { it > 0L },
                statusMessage = "Import complete"
            )
            withContext(Dispatchers.Main) {
                onProgress(
                    com.example.importer.ImportProgress(
                        currentChunkIndex = 0,
                        totalChunks = 0,
                        importedMessageCount = importedCount,
                        totalMessageCount = messages.size,
                        percentage = 1f,
                        currentPreviewText = "Import complete",
                        isComplete = true
                    )
                )
                if (newChatId > 0L) {
                    emitRestoredChatSnackbar(newChatId, session.title.ifBlank { "Restored Chat" })
                }
                onComplete(newChatId)
            }
        }
    }
}

fun MainViewModel.importChatArchive(uri: android.net.Uri, targetChatId: Long? = null) {
    viewModelScope.launch(Dispatchers.IO) {
        try {
            FileProcessingService.startServiceForUri(
                context = getApplication(),
                uri = uri,
                targetChatId = targetChatId,
                action = FileProcessingService.ACTION_PROCESS_FILE_IMPORT
            )
        } catch (e: Throwable) {
            var createdChatId: Long? = null
            try {
                createdChatId = chatImportWorker.importChatArchive(uri, targetChatId)
            } catch (ce: kotlinx.coroutines.CancellationException) {
                throw ce
            } catch (sqlEx: android.database.sqlite.SQLiteConstraintException) {
                showMainThreadToast("Duplicate messages skipped during file import.")
            } catch (inner: Throwable) {
                showMainThreadToast("File import failed: ${inner.localizedMessage ?: "Unreadable file"}")
            } finally {
                val workerState = chatImportWorker.progressState.value
                _importProgressState.value = workerState.copy(
                    isImporting = false,
                    percentage = 1f,
                    completedChatId = createdChatId ?: workerState.completedChatId
                )
                val finalId = createdChatId ?: workerState.completedChatId
                if (finalId != null && finalId > 0L) {
                    val resolvedTitle = repository.getChatByIdSync(finalId)?.title
                        ?: workerState.fileName.ifBlank { "Restored Chat" }
                    withContext(Dispatchers.Main) {
                        if (finalId == _currentChatId.value) {
                            viewModelScope.launch(Dispatchers.IO) {
                                bufferManager.preloadAndAttachChat(finalId)
                            }
                        } else {
                            emitRestoredChatSnackbar(finalId, resolvedTitle)
                        }
                        if (workerState.importedCount > 0) {
                            showMainThreadToast("Imported ${workerState.importedCount} messages successfully")
                        }
                    }
                }
            }
        }
    }
}

fun MainViewModel.cancelChatImport() {
    chatImportWorker.cancelImport()
    try {
        val app = getApplication<Application>()
        app.stopService(android.content.Intent(app, FileProcessingService::class.java))
    } catch (_: Exception) {}
}

fun MainViewModel.toggleRelayServer(enabled: Boolean) {
    if (enabled) {
        localSyncServer.start(com.example.bridge.LocalSyncRelayServer.DEFAULT_PORT)
    } else {
        localSyncServer.stop()
    }
}

fun MainViewModel.rotateRelaySessionToken(): String {
    return localSyncServer.regenerateSessionToken()
}
