package com.example.voxbridge.crypto

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.nio.charset.StandardCharsets
import java.security.KeyStore
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

data class WrappedDekBundle(
    val docId: String = "master_dek_wrap",
    val saltB64: String,
    val ivB64: String,
    val wrappedDekB64: String,
    val dekFingerprintHex: String,
    val iterations: Int = VoxCryptoVaultManager.PBKDF2_ITERATIONS,
    val chatId: Long = 0L
)

data class E2eeProbeResult(
    val passed: Boolean,
    val chatId: Long,
    val dekFingerprintHex: String,
    val aadBinding: String,
    val envelopePreview: String,
    val envelopeLength: Int,
    val roundTripMicros: Long,
    val detailMessage: String
)

data class EncryptedCompressedChunk(
    val ivB64: String,
    val compressedCipherB64: String,
    val rawByteCount: Int,
    val compressedByteCount: Int
)

/**
 * Hardware-backed AndroidKeyStore + AES-256-GCM per-session E2EE (`VXB_E2EE_V1`),
 * PBKDF2-HMAC-SHA256 (`210,000` iterations) cross-device DEK wrapping, and
 * GZIP + AES-256-GCM voice/transcript chunk compression pipeline.
 */
object VoxCryptoVaultManager {
    const val E2EE_PREFIX = "VXB_E2EE_V1|"
    const val MAX_ENVELOPE_CHARS = 65_536
    const val PBKDF2_ITERATIONS = 210_000
    private const val PREFS_NAME = "voxbridge_crypto_vault_prefs"
    private const val KEY_WRAPPED_LOCAL_DEK = "wrapped_local_dek_v1"
    private const val KEY_ENCRYPTED_CHAT_IDS = "encrypted_chat_ids_csv"
    private const val KEYSTORE_PROVIDER = "AndroidKeyStore"
    private const val KEYSTORE_ALIAS = "voxbridge_master_kek_v1"
    private const val AES_GCM_TRANSFORMATION = "AES/GCM/NoPadding"
    private const val GCM_IV_BYTES = 12
    private const val GCM_TAG_BITS = 128
    private const val SALT_BYTES = 16

    private val secureRandom = SecureRandom()

    @Volatile
    private var cachedDekBytes: ByteArray? = null

    @Volatile
    private var jvmFallbackKek: SecretKey? = null

    private val _encryptedChatIds = MutableStateFlow<Set<Long>>(emptySet())
    val encryptedChatIds: StateFlow<Set<Long>> = _encryptedChatIds.asStateFlow()

    private val _lockedChatIds = MutableStateFlow<Set<Long>>(emptySet())
    val lockedChatIds: StateFlow<Set<Long>> = _lockedChatIds.asStateFlow()

    private val _vaultRevision = MutableStateFlow(0L)
    val vaultRevision: StateFlow<Long> = _vaultRevision.asStateFlow()

    @Synchronized
    fun ensureInitialized(context: Context?) {
        if (context == null) {
            if (cachedDekBytes == null) {
                val fresh = ByteArray(32).also { secureRandom.nextBytes(it) }
                cachedDekBytes = fresh
            }
            return
        }
        val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        if (_encryptedChatIds.value.isEmpty()) {
            val csv = prefs.getString(KEY_ENCRYPTED_CHAT_IDS, "").orEmpty()
            val parsed = csv.split(",")
                .mapNotNull { it.trim().toLongOrNull() }
                .filter { it > 0L }
                .toSet()
            if (parsed.isNotEmpty()) {
                _encryptedChatIds.value = parsed
            }
        }
        if (cachedDekBytes != null) return

        val storedWrapped = prefs.getString(KEY_WRAPPED_LOCAL_DEK, null)
        val kek = getOrCreateHardwareKek()
        if (!storedWrapped.isNullOrBlank()) {
            val unwrapped = runCatching { unwrapBytesWithKek(storedWrapped, kek) }.getOrNull()
            if (unwrapped != null && unwrapped.size == 32) {
                cachedDekBytes = unwrapped
                return
            }
        }
        val freshDek = ByteArray(32).also { secureRandom.nextBytes(it) }
        cachedDekBytes = freshDek
        runCatching {
            val wrapped = wrapBytesWithKek(freshDek, kek)
            prefs.edit().putString(KEY_WRAPPED_LOCAL_DEK, wrapped).apply()
        }
    }

    private fun getOrCreateHardwareKek(): SecretKey {
        return try {
            val ks = KeyStore.getInstance(KEYSTORE_PROVIDER).apply { load(null) }
            val existing = (ks.getEntry(KEYSTORE_ALIAS, null) as? KeyStore.SecretKeyEntry)?.secretKey
            if (existing != null) return existing

            val keyGenerator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, KEYSTORE_PROVIDER)
            val spec = KeyGenParameterSpec.Builder(
                KEYSTORE_ALIAS,
                KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
            )
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build()
            keyGenerator.init(spec)
            keyGenerator.generateKey()
        } catch (_: Throwable) {
            // Deterministic in-process fallback when running inside local JVM / Robolectric unit tests
            jvmFallbackKek ?: KeyGenerator.getInstance("AES").apply { init(256) }.generateKey().also {
                jvmFallbackKek = it
            }
        }
    }

    private fun wrapBytesWithKek(plain: ByteArray, kek: SecretKey): String {
        val cipher = Cipher.getInstance(AES_GCM_TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, kek)
        val iv = cipher.iv
        val cipherBytes = cipher.doFinal(plain)
        return "${b64Encode(iv)}:${b64Encode(cipherBytes)}"
    }

    private fun unwrapBytesWithKek(serialized: String, kek: SecretKey): ByteArray {
        val parts = serialized.split(":", limit = 2)
        require(parts.size == 2) { "Malformed KEK envelope" }
        val iv = b64Decode(parts[0])
        val cipherBytes = b64Decode(parts[1])
        val cipher = Cipher.getInstance(AES_GCM_TRANSFORMATION)
        cipher.init(Cipher.DECRYPT_MODE, kek, GCMParameterSpec(GCM_TAG_BITS, iv))
        return cipher.doFinal(cipherBytes)
    }

    private fun getActiveDekSecretKey(context: Context?): SecretKeySpec {
        ensureInitialized(context)
        val bytes = cachedDekBytes ?: ByteArray(32).also {
            secureRandom.nextBytes(it)
            cachedDekBytes = it
        }
        return SecretKeySpec(bytes, "AES")
    }

    fun getDekFingerprintHex(context: Context? = null): String {
        ensureInitialized(context)
        val dek = cachedDekBytes ?: return "uninitialized"
        val digest = MessageDigest.getInstance("SHA-256").digest(dek)
        return digest.joinToString("") { "%02x".format(it) }
    }

    fun isSessionEncrypted(chatId: Long): Boolean {
        return chatId > 0L && _encryptedChatIds.value.contains(chatId)
    }

    fun isSessionLocked(chatId: Long): Boolean {
        return chatId > 0L && _lockedChatIds.value.contains(chatId)
    }

    fun setSessionEncrypted(context: Context?, chatId: Long, enabled: Boolean) {
        if (chatId <= 0L) return
        ensureInitialized(context)
        _encryptedChatIds.update { current ->
            if (enabled) current + chatId else current - chatId
        }
        if (!enabled) {
            _lockedChatIds.update { it - chatId }
        }
        if (context != null) {
            val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            prefs.edit()
                .putString(KEY_ENCRYPTED_CHAT_IDS, _encryptedChatIds.value.joinToString(","))
                .apply()
        }
        _vaultRevision.update { it + 1L }
    }

    fun setSessionLocked(chatId: Long, locked: Boolean) {
        if (chatId <= 0L) return
        _lockedChatIds.update { current ->
            if (locked) current + chatId else current - chatId
        }
        _vaultRevision.update { it + 1L }
    }

    fun isEncryptedEnvelope(text: String?): Boolean {
        return text != null && text.startsWith(E2EE_PREFIX)
    }

    /**
     * Encrypts plaintext into `VXB_E2EE_V1|<ivB64>|<cipherB64>` bound to `session:<chatId>` AAD.
     * Guarantees resulting string is `<= 65,536` characters for Room v29 & Firestore compatibility.
     */
    fun encryptForSession(context: Context?, chatId: Long, plaintext: String): String {
        if (plaintext.isEmpty()) return plaintext
        if (isEncryptedEnvelope(plaintext)) return plaintext.take(MAX_ENVELOPE_CHARS)
        val secretKey = getActiveDekSecretKey(context)
        // Bound raw UTF-8 input so Base64 expansion + prefix + IV + 16-byte GCM tag stays <= 65,536 chars
        val maxPlainBytes = 48_800
        val rawUtf8 = plaintext.toByteArray(StandardCharsets.UTF_8)
        val boundedBytes = if (rawUtf8.size <= maxPlainBytes) {
            rawUtf8
        } else {
            plaintext.take(maxPlainBytes / 2).toByteArray(StandardCharsets.UTF_8)
        }
        val iv = ByteArray(GCM_IV_BYTES).also { secureRandom.nextBytes(it) }
        val cipher = Cipher.getInstance(AES_GCM_TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, secretKey, GCMParameterSpec(GCM_TAG_BITS, iv))
        cipher.updateAAD("session:$chatId".toByteArray(StandardCharsets.UTF_8))
        val cipherBytes = cipher.doFinal(boundedBytes)
        val envelope = "$E2EE_PREFIX${b64Encode(iv)}|${b64Encode(cipherBytes)}"
        check(envelope.length <= MAX_ENVELOPE_CHARS) {
            "VXB_E2EE_V1 envelope exceeded 65,536 character ceiling (${envelope.length})"
        }
        return envelope
    }

    fun decryptForSession(context: Context?, chatId: Long, content: String): String? {
        if (!isEncryptedEnvelope(content)) return content
        val payload = content.removePrefix(E2EE_PREFIX)
        val parts = payload.split("|", limit = 2)
        if (parts.size != 2) return null
        return try {
            val iv = b64Decode(parts[0])
            val cipherBytes = b64Decode(parts[1])
            val secretKey = getActiveDekSecretKey(context)
            val cipher = Cipher.getInstance(AES_GCM_TRANSFORMATION)
            cipher.init(Cipher.DECRYPT_MODE, secretKey, GCMParameterSpec(GCM_TAG_BITS, iv))
            cipher.updateAAD("session:$chatId".toByteArray(StandardCharsets.UTF_8))
            val plainBytes = cipher.doFinal(cipherBytes)
            String(plainBytes, StandardCharsets.UTF_8)
        } catch (_: Exception) {
            null
        }
    }

    fun resolveDisplayText(context: Context?, chatId: Long, content: String): String {
        if (!isEncryptedEnvelope(content)) return content
        if (isSessionLocked(chatId)) {
            return "[Encrypted Session — Tap Lock Chip to Unlock]"
        }
        return decryptForSession(context, chatId, content)
            ?: "[Encrypted Envelope — Sync Passphrase Required]"
    }

    /**
     * Resolves outgoing relay text for WebSocket / SSE clients:
     * - Plaintext messages return `(content, false)`.
     * - Unlocked E2EE messages decrypt cleanly and return `(plaintext, true)`.
     * - Locked or undecryptable E2EE messages mask content as `("[Encrypted Session]", true)`.
     */
    fun resolveRelayText(context: Context?, chatId: Long, content: String): Pair<String, Boolean> {
        if (!isEncryptedEnvelope(content)) return content to false
        if (isSessionLocked(chatId)) return "[Encrypted Session]" to true
        val decrypted = decryptForSession(context, chatId, content)
        return if (decrypted != null) {
            decrypted to true
        } else {
            "[Encrypted Session]" to true
        }
    }

    /**
     * Wraps the 256-bit master DEK using PBKDF2-HMAC-SHA256 (`210,000` iterations, 128-bit random salt)
     * so Samsung Galaxy Note 20 5G and Lenovo Idea Tab Gen 2 can share the exact same DEK via Firestore.
     */
    fun sealMasterDekWithPassphrase(
        context: Context?,
        passphrase: String,
        docId: String = "master_dek_wrap",
        chatId: Long = 0L
    ): WrappedDekBundle {
        require(passphrase.length >= 6) { "Passphrase must be at least 6 characters." }
        ensureInitialized(context)
        val dek = cachedDekBytes ?: error("DEK unavailable")
        val salt = ByteArray(SALT_BYTES).also { secureRandom.nextBytes(it) }
        val iv = ByteArray(GCM_IV_BYTES).also { secureRandom.nextBytes(it) }
        val derivedKey = deriveAesKeyFromPassphrase(passphrase, salt, PBKDF2_ITERATIONS)
        val cipher = Cipher.getInstance(AES_GCM_TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, derivedKey, GCMParameterSpec(GCM_TAG_BITS, iv))
        cipher.updateAAD("vault:$docId:$chatId".toByteArray(StandardCharsets.UTF_8))
        val wrapped = cipher.doFinal(dek)
        return WrappedDekBundle(
            docId = docId,
            saltB64 = b64Encode(salt),
            ivB64 = b64Encode(iv),
            wrappedDekB64 = b64Encode(wrapped),
            dekFingerprintHex = getDekFingerprintHex(context),
            iterations = PBKDF2_ITERATIONS,
            chatId = chatId
        )
    }

    @Synchronized
    fun unsealMasterDekWithPassphrase(
        context: Context?,
        passphrase: String,
        bundle: WrappedDekBundle
    ): Boolean {
        return try {
            val salt = b64Decode(bundle.saltB64)
            val iv = b64Decode(bundle.ivB64)
            val wrapped = b64Decode(bundle.wrappedDekB64)
            val derivedKey = deriveAesKeyFromPassphrase(
                passphrase = passphrase,
                salt = salt,
                iterations = bundle.iterations.coerceIn(100_000, 1_000_000)
            )
            val cipher = Cipher.getInstance(AES_GCM_TRANSFORMATION)
            cipher.init(Cipher.DECRYPT_MODE, derivedKey, GCMParameterSpec(GCM_TAG_BITS, iv))
            cipher.updateAAD("vault:${bundle.docId}:${bundle.chatId}".toByteArray(StandardCharsets.UTF_8))
            val unwrappedDek = cipher.doFinal(wrapped)
            if (unwrappedDek.size != 32) return false
            cachedDekBytes = unwrappedDek
            if (context != null) {
                val kek = getOrCreateHardwareKek()
                val localWrapped = wrapBytesWithKek(unwrappedDek, kek)
                context.applicationContext
                    .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                    .edit()
                    .putString(KEY_WRAPPED_LOCAL_DEK, localWrapped)
                    .apply()
            }
            _vaultRevision.update { it + 1L }
            true
        } catch (_: Exception) {
            false
        }
    }

    fun runLiveVerificationProbe(context: Context?, chatId: Long): E2eeProbeResult {
        val safeChatId = chatId.coerceAtLeast(1L)
        val probeInput = "VoxBridge-E2EE-Probe::chat=$safeChatId::ts=${System.nanoTime()}"
        val startNs = System.nanoTime()
        return try {
            val envelope = encryptForSession(context, safeChatId, probeInput)
            val roundTrip = decryptForSession(context, safeChatId, envelope)
            val elapsedMicros = ((System.nanoTime() - startNs) / 1_000L).coerceAtLeast(1L)
            val matched = roundTrip == probeInput && envelope.startsWith(E2EE_PREFIX)
            E2eeProbeResult(
                passed = matched,
                chatId = safeChatId,
                dekFingerprintHex = getDekFingerprintHex(context),
                aadBinding = "session:$safeChatId",
                envelopePreview = envelope.take(56) + "…",
                envelopeLength = envelope.length,
                roundTripMicros = elapsedMicros,
                detailMessage = if (matched) {
                    "AES-256-GCM 128-bit tag + AAD verified in ${elapsedMicros}µs"
                } else {
                    "Round-trip mismatch"
                }
            )
        } catch (e: Exception) {
            E2eeProbeResult(
                passed = false,
                chatId = safeChatId,
                dekFingerprintHex = getDekFingerprintHex(context),
                aadBinding = "session:$safeChatId",
                envelopePreview = "",
                envelopeLength = 0,
                roundTripMicros = 0L,
                detailMessage = e.localizedMessage ?: "Probe error"
            )
        }
    }

    fun compressAndEncryptChunk(
        context: Context?,
        channelId: String,
        rawBytes: ByteArray
    ): EncryptedCompressedChunk {
        val gzipped = ByteArrayOutputStream().use { bos ->
            GZIPOutputStream(bos).use { gzip -> gzip.write(rawBytes) }
            bos.toByteArray()
        }
        val iv = ByteArray(GCM_IV_BYTES).also { secureRandom.nextBytes(it) }
        val secretKey = getActiveDekSecretKey(context)
        val cipher = Cipher.getInstance(AES_GCM_TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, secretKey, GCMParameterSpec(GCM_TAG_BITS, iv))
        cipher.updateAAD("channel:$channelId".toByteArray(StandardCharsets.UTF_8))
        val cipherBytes = cipher.doFinal(gzipped)
        return EncryptedCompressedChunk(
            ivB64 = b64Encode(iv),
            compressedCipherB64 = b64Encode(cipherBytes),
            rawByteCount = rawBytes.size,
            compressedByteCount = gzipped.size
        )
    }

    fun decryptAndDecompressChunk(
        context: Context?,
        channelId: String,
        ivB64: String,
        compressedCipherB64: String
    ): ByteArray {
        val iv = b64Decode(ivB64)
        val cipherBytes = b64Decode(compressedCipherB64)
        val secretKey = getActiveDekSecretKey(context)
        val cipher = Cipher.getInstance(AES_GCM_TRANSFORMATION)
        cipher.init(Cipher.DECRYPT_MODE, secretKey, GCMParameterSpec(GCM_TAG_BITS, iv))
        cipher.updateAAD("channel:$channelId".toByteArray(StandardCharsets.UTF_8))
        val gzipped = cipher.doFinal(cipherBytes)
        return GZIPInputStream(ByteArrayInputStream(gzipped)).use { it.readBytes() }
    }

    private fun deriveAesKeyFromPassphrase(
        passphrase: String,
        salt: ByteArray,
        iterations: Int
    ): SecretKeySpec {
        val spec = PBEKeySpec(passphrase.toCharArray(), salt, iterations, 256)
        return try {
            val factory = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256")
            SecretKeySpec(factory.generateSecret(spec).encoded, "AES")
        } finally {
            spec.clearPassword()
        }
    }

    internal fun resetForTesting() {
        cachedDekBytes = null
        _encryptedChatIds.value = emptySet()
        _lockedChatIds.value = emptySet()
        _vaultRevision.value = 0L
    }

    private fun b64Encode(bytes: ByteArray): String = Base64.getEncoder().encodeToString(bytes)
    private fun b64Decode(text: String): ByteArray = Base64.getDecoder().decode(text.trim())
}
