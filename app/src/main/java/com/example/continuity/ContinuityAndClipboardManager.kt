package com.example.continuity

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.util.Base64
import android.util.Log
import androidx.annotation.Keep
import com.example.R
import com.example.profile.HardwareProfileOptimizerAndSyncManager
import com.example.profile.HardwareTargetKey
import com.example.security.VaultSessionManager
import com.google.firebase.Timestamp
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.firestore.DocumentId
import com.google.firebase.firestore.DocumentSnapshot
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.FirebaseFirestoreException
import com.google.firebase.firestore.IgnoreExtraProperties
import com.google.firebase.firestore.ListenerRegistration
import com.google.firebase.firestore.Query
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.UUID
import javax.crypto.Cipher
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

private const val TAG = "ContinuityClipboardMgr"

enum class ContinuityClipKind(val wireValue: String, val badgeLabel: String) {
    TEXT("TEXT", "Text"),
    URL("URL", "Link"),
    CODE_SNIPPET("CODE_SNIPPET", "Code"),
    STAGED_CHIP("STAGED_CHIP", "Staged Chip");

    companion object {
        fun fromWire(raw: String?): ContinuityClipKind =
            entries.firstOrNull { it.wireValue.equals(raw?.trim(), ignoreCase = true) } ?: TEXT
    }
}

data class EncryptedEnvelope(
    val ivB64: String,
    val cipherB64: String
)

@Keep
@IgnoreExtraProperties
data class HandoffSessionDoc(
    @DocumentId val docId: String = "",
    val userId: String = "",
    val hardwareKey: String = HardwareTargetKey.GENERAL_ANDROID.name,
    val deviceLabel: String = "Android Workbench",
    val activeChatId: Long = 0L,
    val activeChatTitle: String = "",
    val scrollMessageIndex: Int = 0,
    val activeAcousticSlot: String = "GENERAL",
    val encryptedDraftB64: String = "",
    val draftIvB64: String = "",
    val stagedChipCount: Int = 0,
    val capturedAtMs: Long = 0L,
    val updatedAt: Timestamp? = null
) {
    fun toCreateOrReplaceMap(): Map<String, Any> {
        val safeHw = HardwareTargetKey.fromNameOrNull(hardwareKey)?.name
            ?: HardwareTargetKey.GENERAL_ANDROID.name
        val safeSlot = activeAcousticSlot.trim().uppercase().takeIf {
            it in ALLOWED_ACOUSTIC_SLOTS
        } ?: "GENERAL"
        return mapOf(
            "userId" to userId.trim(),
            "hardwareKey" to safeHw,
            "deviceLabel" to deviceLabel.trim().ifBlank { "Android Workbench" }.take(120),
            "activeChatId" to activeChatId.coerceAtLeast(0L),
            "activeChatTitle" to activeChatTitle.take(240),
            "scrollMessageIndex" to scrollMessageIndex.coerceIn(0, 100_000),
            "activeAcousticSlot" to safeSlot,
            "encryptedDraftB64" to encryptedDraftB64.take(32_768),
            "draftIvB64" to draftIvB64.take(64),
            "stagedChipCount" to stagedChipCount.coerceIn(0, 50),
            "capturedAtMs" to capturedAtMs.coerceAtLeast(0L),
            "updatedAt" to FieldValue.serverTimestamp()
        )
    }

    companion object {
        val ALLOWED_ACOUSTIC_SLOTS = setOf("GENERAL", "AUTO_QUIET", "AUTO_NOISY", "DEVELOPER")
        val FIRESTORE_KEYS = setOf(
            "userId",
            "hardwareKey",
            "deviceLabel",
            "activeChatId",
            "activeChatTitle",
            "scrollMessageIndex",
            "activeAcousticSlot",
            "encryptedDraftB64",
            "draftIvB64",
            "stagedChipCount",
            "capturedAtMs",
            "updatedAt"
        )

        fun fromSnapshot(doc: DocumentSnapshot): HandoffSessionDoc? {
            val data = doc.data ?: return null
            val uid = (data["userId"] as? String)?.trim().orEmpty()
            if (uid.isEmpty()) return null
            return HandoffSessionDoc(
                docId = doc.id,
                userId = uid,
                hardwareKey = (data["hardwareKey"] as? String) ?: doc.id,
                deviceLabel = (data["deviceLabel"] as? String) ?: "Android Workbench",
                activeChatId = (data["activeChatId"] as? Number)?.toLong() ?: 0L,
                activeChatTitle = (data["activeChatTitle"] as? String).orEmpty(),
                scrollMessageIndex = (data["scrollMessageIndex"] as? Number)?.toInt() ?: 0,
                activeAcousticSlot = (data["activeAcousticSlot"] as? String) ?: "GENERAL",
                encryptedDraftB64 = (data["encryptedDraftB64"] as? String).orEmpty(),
                draftIvB64 = (data["draftIvB64"] as? String).orEmpty(),
                stagedChipCount = (data["stagedChipCount"] as? Number)?.toInt() ?: 0,
                capturedAtMs = (data["capturedAtMs"] as? Number)?.toLong() ?: 0L,
                updatedAt = doc.getTimestamp("updatedAt", DocumentSnapshot.ServerTimestampBehavior.ESTIMATE)
            )
        }
    }
}

@Keep
@IgnoreExtraProperties
data class E2eeClipboardDoc(
    @DocumentId val docId: String = "",
    val userId: String = "",
    val clipId: String = "",
    val sourceHardwareKey: String = HardwareTargetKey.GENERAL_ANDROID.name,
    val clipKind: String = ContinuityClipKind.TEXT.wireValue,
    val previewLabel: String = "",
    val ivB64: String = "",
    val cipherB64: String = "",
    val createdAtMs: Long = 0L,
    val createdAt: Timestamp? = null,
    val updatedAt: Timestamp? = null
) {
    fun toCreateMap(): Map<String, Any> {
        val safeHw = HardwareTargetKey.fromNameOrNull(sourceHardwareKey)?.name
            ?: HardwareTargetKey.GENERAL_ANDROID.name
        val safeKind = ContinuityClipKind.fromWire(clipKind).wireValue
        return mapOf(
            "userId" to userId.trim(),
            "clipId" to clipId.trim(),
            "sourceHardwareKey" to safeHw,
            "clipKind" to safeKind,
            "previewLabel" to previewLabel.trim().ifBlank { "Encrypted Snippet" }.take(160),
            "ivB64" to ivB64.trim().take(64),
            "cipherB64" to cipherB64.trim().take(65_536),
            "createdAtMs" to createdAtMs.coerceAtLeast(0L),
            "createdAt" to FieldValue.serverTimestamp(),
            "updatedAt" to FieldValue.serverTimestamp()
        )
    }

    companion object {
        val FIRESTORE_KEYS = setOf(
            "userId",
            "clipId",
            "sourceHardwareKey",
            "clipKind",
            "previewLabel",
            "ivB64",
            "cipherB64",
            "createdAtMs",
            "createdAt",
            "updatedAt"
        )

        fun fromSnapshot(doc: DocumentSnapshot): E2eeClipboardDoc? {
            val data = doc.data ?: return null
            val uid = (data["userId"] as? String)?.trim().orEmpty()
            val id = (data["clipId"] as? String)?.trim().orEmpty().ifBlank { doc.id }
            if (uid.isEmpty() || id.isEmpty()) return null
            return E2eeClipboardDoc(
                docId = doc.id,
                userId = uid,
                clipId = id,
                sourceHardwareKey = (data["sourceHardwareKey"] as? String)
                    ?: HardwareTargetKey.GENERAL_ANDROID.name,
                clipKind = (data["clipKind"] as? String) ?: ContinuityClipKind.TEXT.wireValue,
                previewLabel = (data["previewLabel"] as? String) ?: "Encrypted Snippet",
                ivB64 = (data["ivB64"] as? String).orEmpty(),
                cipherB64 = (data["cipherB64"] as? String).orEmpty(),
                createdAtMs = (data["createdAtMs"] as? Number)?.toLong() ?: 0L,
                createdAt = doc.getTimestamp("createdAt", DocumentSnapshot.ServerTimestampBehavior.ESTIMATE),
                updatedAt = doc.getTimestamp("updatedAt", DocumentSnapshot.ServerTimestampBehavior.ESTIMATE)
            )
        }
    }
}

/**
 * VoxBridge / Vault-compatible AES-256-GCM cross-device encryption engine.
 * Derives a 256-bit DEK via PBKDF2-HMAC-SHA256 (`210,000` iterations) from the user's
 * cross-device Vault passphrase when configured (or deterministic UID-bound key material
 * within the same authenticated Google account when zero-lockout mode is active).
 */
object VoxBridgeContinuityCrypto {
    private const val PREFS_NAME = "gemi_voxbridge_continuity_crypto_v1"
    private const val KEY_SHARED_PASSPHRASE_B64 = "shared_dek_override_b64"
    private const val AES_GCM = "AES/GCM/NoPadding"
    private const val PBKDF2_ALGO = "PBKDF2WithHmacSHA256"
    const val PBKDF2_ITERATIONS = 210_000
    private const val GCM_IV_BYTES = 12
    private const val GCM_TAG_BITS = 128
    private val secureRandom = SecureRandom()

    fun configureSharedPassphraseKey(context: Context, userId: String, passphrase: String) {
        val cleanUid = userId.trim().ifBlank { "local_workbench_uid" }
        val cleanPass = passphrase.trim()
        require(cleanPass.length >= 4) { "Passphrase must be at least 4 characters." }
        val salt = "gemi.voxbridge.v70.$cleanUid".toByteArray(StandardCharsets.UTF_8)
        val keyBytes = deriveKeyBytes(cleanPass, salt)
        context.applicationContext
            .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putString(
                "${KEY_SHARED_PASSPHRASE_B64}_$cleanUid",
                Base64.encodeToString(keyBytes, Base64.NO_WRAP)
            )
            .apply()
    }

    fun resolveActiveDek(context: Context, userId: String): SecretKeySpec {
        val cleanUid = userId.trim().ifBlank { "local_workbench_uid" }
        val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val storedB64 = prefs.getString("${KEY_SHARED_PASSPHRASE_B64}_$cleanUid", null)
        val raw = if (!storedB64.isNullOrBlank()) {
            Base64.decode(storedB64, Base64.NO_WRAP)
        } else {
            val digest = MessageDigest.getInstance("SHA-256")
            digest.digest("gemi.voxbridge.e2ee.continuity.v70::$cleanUid".toByteArray(StandardCharsets.UTF_8))
        }
        return SecretKeySpec(raw.copyOf(32), "AES")
    }

    fun encryptUtf8(context: Context, userId: String, plainText: String): EncryptedEnvelope {
        if (plainText.isEmpty()) return EncryptedEnvelope("", "")
        val key = resolveActiveDek(context, userId)
        val iv = ByteArray(GCM_IV_BYTES).also { secureRandom.nextBytes(it) }
        val cipher = Cipher.getInstance(AES_GCM)
        cipher.init(Cipher.ENCRYPT_MODE, key, GCMParameterSpec(GCM_TAG_BITS, iv))
        val cipherBytes = cipher.doFinal(plainText.toByteArray(StandardCharsets.UTF_8))
        return EncryptedEnvelope(
            ivB64 = Base64.encodeToString(iv, Base64.NO_WRAP),
            cipherB64 = Base64.encodeToString(cipherBytes, Base64.NO_WRAP)
        )
    }

    fun decryptUtf8(context: Context, userId: String, ivB64: String, cipherB64: String): String {
        if (ivB64.isBlank() || cipherB64.isBlank()) return ""
        check(VaultSessionManager.isVaultUnlocked.value) {
            "Gemi Vault is locked. Unlock Vault to decrypt cross-device continuity data."
        }
        val key = resolveActiveDek(context, userId)
        val iv = Base64.decode(ivB64.trim(), Base64.NO_WRAP)
        val cipherBytes = Base64.decode(cipherB64.trim(), Base64.NO_WRAP)
        val cipher = Cipher.getInstance(AES_GCM)
        cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(GCM_TAG_BITS, iv))
        return String(cipher.doFinal(cipherBytes), StandardCharsets.UTF_8)
    }

    private fun deriveKeyBytes(secret: String, salt: ByteArray): ByteArray {
        val spec = PBEKeySpec(secret.toCharArray(), salt, PBKDF2_ITERATIONS, 256)
        return try {
            SecretKeyFactory.getInstance(PBKDF2_ALGO).generateSecret(spec).encoded
        } finally {
            spec.clearPassword()
        }
    }
}

/**
 * Pillar 1: Cross-Device Session Continuity & E2EE Universal Clipboard Manager
 * between Samsung Galaxy Note 20 5G (`SAMSUNG_SM_N981U`) and Lenovo IdeaTab Gen 2 (`LENOVO_TB336FU`).
 */
object ContinuityAndClipboardManager {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val _remoteHandoffSession = MutableStateFlow<HandoffSessionDoc?>(null)
    val remoteHandoffSession: StateFlow<HandoffSessionDoc?> = _remoteHandoffSession.asStateFlow()

    private val _clipboardItems = MutableStateFlow<List<E2eeClipboardDoc>>(emptyList())
    val clipboardItems: StateFlow<List<E2eeClipboardDoc>> = _clipboardItems.asStateFlow()

    private val _continuityError = MutableStateFlow<String?>(null)
    val continuityError: StateFlow<String?> = _continuityError.asStateFlow()

    private val _statusMessage = MutableStateFlow<String?>(null)
    val statusMessage: StateFlow<String?> = _statusMessage.asStateFlow()

    private var dismissedRemoteStampMs: Long = 0L
    private var handoffListener: ListenerRegistration? = null
    private var clipboardListener: ListenerRegistration? = null
    private var listeningUid: String? = null

    private fun resolveNamedFirestore(context: Context): FirebaseFirestore =
        FirebaseFirestore.getInstance(context.getString(R.string.firestore_database_id))

    fun resolveLocalHardwareKey(context: Context): HardwareTargetKey {
        val smallestDp = context.resources.configuration.smallestScreenWidthDp
        val envelopeKey = HardwareProfileOptimizerAndSyncManager.activeEnvelope.value.let {
            it.manualHardwareOverride ?: it.hardwareKey
        }
        return if (envelopeKey != HardwareTargetKey.GENERAL_ANDROID) {
            envelopeKey
        } else {
            HardwareTargetKey.detectFromBuild(smallestScreenWidthDp = smallestDp)
        }
    }

    fun startRealtimeObservers(context: Context, userId: String?) {
        val cleanUid = userId?.trim().orEmpty()
        if (cleanUid.isEmpty()) {
            stopRealtimeObservers()
            return
        }
        if (listeningUid == cleanUid && handoffListener != null && clipboardListener != null) {
            return
        }
        stopRealtimeObservers()
        listeningUid = cleanUid
        val appCtx = context.applicationContext
        val db = resolveNamedFirestore(appCtx)
        val localHw = resolveLocalHardwareKey(appCtx).name

        handoffListener = db.collection("users")
            .document(cleanUid)
            .collection("handoff_sessions")
            .orderBy("updatedAt", Query.Direction.DESCENDING)
            .addSnapshotListener { snap, err ->
                if (err != null) {
                    logFirestoreError(err, "listen", "users/$cleanUid/handoff_sessions")
                    return@addSnapshotListener
                }
                val peerDoc = snap?.documents
                    ?.mapNotNull { HandoffSessionDoc.fromSnapshot(it) }
                    ?.firstOrNull { doc ->
                        doc.hardwareKey != localHw &&
                            doc.activeChatId > 0L &&
                            doc.capturedAtMs > dismissedRemoteStampMs
                    }
                _remoteHandoffSession.value = peerDoc
            }

        clipboardListener = db.collection("users")
            .document(cleanUid)
            .collection("e2ee_clipboard")
            .orderBy("createdAtMs", Query.Direction.DESCENDING)
            .limit(25)
            .addSnapshotListener { snap, err ->
                if (err != null) {
                    logFirestoreError(err, "listen", "users/$cleanUid/e2ee_clipboard")
                    return@addSnapshotListener
                }
                _clipboardItems.value = snap?.documents
                    ?.mapNotNull { E2eeClipboardDoc.fromSnapshot(it) }
                    .orEmpty()
            }
    }

    fun stopRealtimeObservers() {
        handoffListener?.remove()
        clipboardListener?.remove()
        handoffListener = null
        clipboardListener = null
        listeningUid = null
        _remoteHandoffSession.value = null
        _clipboardItems.value = emptyList()
    }

    fun dismissRemoteHandoffBanner() {
        val current = _remoteHandoffSession.value
        if (current != null) {
            dismissedRemoteStampMs = maxOf(dismissedRemoteStampMs, current.capturedAtMs)
        }
        _remoteHandoffSession.value = null
    }

    suspend fun publishLocalHandoff(
        context: Context,
        activeChatId: Long,
        activeChatTitle: String,
        scrollMessageIndex: Int = 0,
        draftPlainText: String = "",
        stagedChipCount: Int = 0
    ): Result<Unit> = withContext(Dispatchers.IO) {
        val uid = runCatching { FirebaseAuth.getInstance().currentUser?.uid }.getOrNull()?.trim().orEmpty()
        if (uid.isEmpty() || activeChatId <= 0L) {
            return@withContext Result.failure(IllegalStateException("Sign in with Google and open a chat to publish handoff."))
        }
        val appCtx = context.applicationContext
        val localHw = resolveLocalHardwareKey(appCtx)
        val activeSlot = HardwareProfileOptimizerAndSyncManager.activeEnvelope.value.activeAcousticSlot
        val encrypted = VoxBridgeContinuityCrypto.encryptUtf8(appCtx, uid, draftPlainText.take(16_000))
        val doc = HandoffSessionDoc(
            userId = uid,
            hardwareKey = localHw.name,
            deviceLabel = localHw.displayName,
            activeChatId = activeChatId,
            activeChatTitle = activeChatTitle,
            scrollMessageIndex = scrollMessageIndex,
            activeAcousticSlot = activeSlot,
            encryptedDraftB64 = encrypted.cipherB64,
            draftIvB64 = encrypted.ivB64,
            stagedChipCount = stagedChipCount,
            capturedAtMs = System.currentTimeMillis()
        )
        val path = "users/$uid/handoff_sessions/${localHw.name}"
        try {
            resolveNamedFirestore(appCtx)
                .collection("users")
                .document(uid)
                .collection("handoff_sessions")
                .document(localHw.name)
                .set(doc.toCreateOrReplaceMap())
                .await()
            _statusMessage.value = "Published E2EE handoff from ${localHw.displayName}"
            _continuityError.value = null
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            logFirestoreError(e, "write", path)
            _continuityError.value = e.localizedMessage ?: "Failed to publish handoff session."
            Result.failure(e)
        }
    }

    fun decryptHandoffDraft(context: Context, doc: HandoffSessionDoc): String {
        if (doc.encryptedDraftB64.isBlank() || doc.draftIvB64.isBlank()) return ""
        return runCatching {
            VoxBridgeContinuityCrypto.decryptUtf8(context, doc.userId, doc.draftIvB64, doc.encryptedDraftB64)
        }.getOrDefault("")
    }

    suspend fun pushEncryptedClip(
        context: Context,
        plainText: String,
        kind: ContinuityClipKind = inferClipKind(plainText),
        customLabel: String? = null
    ): Result<E2eeClipboardDoc> = withContext(Dispatchers.IO) {
        val cleanText = plainText.trim()
        if (cleanText.isEmpty()) {
            return@withContext Result.failure(IllegalArgumentException("Clipboard snippet cannot be blank."))
        }
        val uid = runCatching { FirebaseAuth.getInstance().currentUser?.uid }.getOrNull()?.trim().orEmpty()
        if (uid.isEmpty()) {
            return@withContext Result.failure(IllegalStateException("Sign in with Google to sync E2EE clipboard."))
        }
        val appCtx = context.applicationContext
        val localHw = resolveLocalHardwareKey(appCtx)
        val encrypted = VoxBridgeContinuityCrypto.encryptUtf8(appCtx, uid, cleanText.take(32_000))
        val clipId = "clip_${UUID.randomUUID().toString().replace("-", "").take(16)}"
        val label = customLabel?.trim()?.takeIf { it.isNotEmpty() }
            ?: "${kind.badgeLabel} from ${localHw.displayName} • ${cleanText.length} chars"
        val doc = E2eeClipboardDoc(
            userId = uid,
            clipId = clipId,
            sourceHardwareKey = localHw.name,
            clipKind = kind.wireValue,
            previewLabel = label.take(160),
            ivB64 = encrypted.ivB64,
            cipherB64 = encrypted.cipherB64,
            createdAtMs = System.currentTimeMillis()
        )
        val path = "users/$uid/e2ee_clipboard/$clipId"
        try {
            resolveNamedFirestore(appCtx)
                .collection("users")
                .document(uid)
                .collection("e2ee_clipboard")
                .document(clipId)
                .set(doc.toCreateMap())
                .await()
            _statusMessage.value = "Synced E2EE clip (${cleanText.length} chars)"
            _continuityError.value = null
            Result.success(doc)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            logFirestoreError(e, "write", path)
            _continuityError.value = e.localizedMessage ?: "Failed to push E2EE clipboard item."
            Result.failure(e)
        }
    }

    fun copyDecryptedClipToSystemClipboard(context: Context, doc: E2eeClipboardDoc): Result<String> {
        return runCatching {
            val plain = VoxBridgeContinuityCrypto.decryptUtf8(context, doc.userId, doc.ivB64, doc.cipherB64)
            val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
            cm?.setPrimaryClip(ClipData.newPlainText("Gemi E2EE Clip", plain))
            _statusMessage.value = "Decrypted & copied to device clipboard"
            plain
        }.onFailure { err ->
            _continuityError.value = err.localizedMessage ?: "Unable to decrypt clip."
        }
    }

    fun deleteClipAsync(context: Context, clipId: String) {
        val uid = runCatching { FirebaseAuth.getInstance().currentUser?.uid }.getOrNull()?.trim().orEmpty()
        if (uid.isEmpty() || clipId.isBlank()) return
        val appCtx = context.applicationContext
        scope.launch {
            val path = "users/$uid/e2ee_clipboard/$clipId"
            try {
                resolveNamedFirestore(appCtx)
                    .collection("users")
                    .document(uid)
                    .collection("e2ee_clipboard")
                    .document(clipId)
                    .delete()
                    .await()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                logFirestoreError(e, "delete", path)
            }
        }
    }

    fun inferClipKind(text: String): ContinuityClipKind {
        val trimmed = text.trim()
        return when {
            trimmed.startsWith("http://", ignoreCase = true) ||
                trimmed.startsWith("https://", ignoreCase = true) -> ContinuityClipKind.URL
            trimmed.contains("fun ") || trimmed.contains("class ") ||
                trimmed.contains("```") || trimmed.contains("{") -> ContinuityClipKind.CODE_SNIPPET
            else -> ContinuityClipKind.TEXT
        }
    }

    private fun logFirestoreError(error: Exception, operation: String, path: String) {
        val uid = runCatching { FirebaseAuth.getInstance().currentUser?.uid }.getOrNull().orEmpty()
        val payload = JSONObject().apply {
            put("error", error.message ?: "Unknown Firestore error")
            put("code", (error as? FirebaseFirestoreException)?.code?.name ?: "UNKNOWN")
            put("operationType", operation)
            put("path", path)
            put("userId", uid)
        }
        Log.e(TAG, "Firestore Continuity Error: $payload", error)
    }
}
