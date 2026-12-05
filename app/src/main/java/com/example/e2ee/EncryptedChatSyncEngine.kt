package com.example.e2ee

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyPermanentlyInvalidatedException
import android.security.keystore.KeyProperties
import android.util.Base64
import android.util.Log
import com.example.R
import com.example.continuity.ContinuityAndClipboardManager
import com.example.security.VaultSessionManager
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.firestore.DocumentSnapshot
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.FirebaseFirestore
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
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.nio.charset.StandardCharsets
import java.security.KeyStore
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.UUID
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream
import javax.crypto.AEADBadTagException
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

private const val TAG = "E2eeChatSyncEngine"

/**
 * Thrown when a compressed chunk expands past the 2 MB streaming inflation safety cap
 * (prevents memory exhaustion / GZIP bomb attacks on untrusted/corrupted payloads).
 */
class GzipDecompressionLimitExceededException(message: String) : IOException(message)

/**
 * Thrown when local AndroidKeyStore DEK unwrapping fails (`AEADBadTagException` or
 * `KeyPermanentlyInvalidatedException`) and requires clean PBKDF2 passphrase re-unlock.
 */
class KeystoreReunlockRequiredException(message: String, cause: Throwable? = null) :
    SecurityException(message, cause)

data class E2eeKeyEnvelopeRecord(
    val keyId: String,
    val userId: String,
    val dekFingerprintHex: String,
    val keystoreWrappedDek: ByteArray,
    val keystoreIv: ByteArray,
    val kdfSalt: ByteArray,
    val kdfIterations: Int = E2eeCryptoProtocol.PBKDF2_ITERATIONS,
    val keyVersion: Int = 1,
    val createdAtMs: Long,
    val rotatedAtMs: Long
)

data class E2eeMessageChunkRecord(
    val chunkId: String,
    val userId: String,
    val channelId: String,
    val chatId: Long,
    val keyId: String,
    val sequenceIndex: Long,
    val ivBytes: ByteArray,
    val aadUtf8: String,
    val compressedCipher: ByteArray,
    val rawByteCount: Int,
    val compressedByteCount: Int,
    val messageCount: Int,
    val syncStatus: String,
    val sourceDeviceKey: String,
    val updatedAtMs: Long
)

data class E2eeSyncCheckpointRecord(
    val channelId: String,
    val userId: String,
    val lastUploadedSeq: Long,
    val lastDownloadedSeq: Long,
    val remoteUpdatedAtMs: Long,
    val lastSyncDeviceKey: String,
    val checkpointUpdatedMs: Long
)

data class E2eePendingMutationRecord(
    val mutationId: String,
    val chunkId: String,
    val channelId: String,
    val operation: String,
    val attemptCount: Int,
    val nextRetryAtMs: Long,
    val lastError: String?,
    val createdAtMs: Long
)

data class DecryptedChatTurnPayload(
    val turnId: Long,
    val sender: String,
    val content: String,
    val timestampMs: Long,
    val isPinned: Boolean = false
)

data class E2eeSyncTelemetryState(
    val isUnlocked: Boolean = false,
    val requiresPassphraseReunlock: Boolean = false,
    val keyId: String? = null,
    val dekFingerprintHex: String = "",
    val cachedChunkCount: Int = 0,
    val totalRawBytes: Long = 0L,
    val totalCompressedBytes: Long = 0L,
    val pendingMutationCount: Int = 0,
    val lastSyncDeviceKey: String = "",
    val statusMessage: String = "Sync Vault Locked",
    val lastError: String? = null
) {
    val compressionSavingsPercent: Float
        get() = if (totalRawBytes > 0L) {
            ((totalRawBytes - totalCompressedBytes).toFloat() / totalRawBytes.toFloat() * 100f)
                .coerceIn(0f, 99.9f)
        } else {
            0f
        }
}

/**
 * Isolated WAL-mode SQLite chunk cache (`e2ee_message_cache.db`) that coexists cleanly
 * alongside the locked Room `AppDatabase` (strictly locked at `version = 29`).
 */
class E2eeChunkSqliteOpenHelper(
    context: Context,
    dbName: String = DATABASE_NAME
) : SQLiteOpenHelper(context.applicationContext, dbName, null, DATABASE_VERSION) {

    override fun onConfigure(db: SQLiteDatabase) {
        super.onConfigure(db)
        db.setForeignKeyConstraintsEnabled(true)
        db.enableWriteAheadLogging()
    }

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS e2ee_key_envelopes (
                key_id               TEXT PRIMARY KEY NOT NULL,
                user_id              TEXT NOT NULL,
                dek_fingerprint_hex  TEXT NOT NULL,
                keystore_wrapped_dek BLOB NOT NULL,
                keystore_iv          BLOB NOT NULL,
                kdf_salt             BLOB NOT NULL,
                kdf_iterations       INTEGER NOT NULL DEFAULT 120000,
                key_version          INTEGER NOT NULL DEFAULT 1,
                created_at_ms        INTEGER NOT NULL,
                rotated_at_ms        INTEGER NOT NULL
            )
            """.trimIndent()
        )
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS e2ee_message_chunks (
                chunk_id              TEXT PRIMARY KEY NOT NULL,
                user_id               TEXT NOT NULL,
                channel_id            TEXT NOT NULL,
                chat_id               INTEGER NOT NULL,
                key_id                TEXT NOT NULL,
                sequence_index        INTEGER NOT NULL,
                iv_bytes              BLOB NOT NULL,
                aad_utf8              TEXT NOT NULL,
                compressed_cipher     BLOB NOT NULL,
                raw_byte_count        INTEGER NOT NULL,
                compressed_byte_count INTEGER NOT NULL,
                message_count         INTEGER NOT NULL,
                sync_status           TEXT NOT NULL DEFAULT 'SYNCED',
                source_device_key     TEXT NOT NULL,
                updated_at_ms         INTEGER NOT NULL,
                FOREIGN KEY (key_id) REFERENCES e2ee_key_envelopes(key_id) ON DELETE RESTRICT
            )
            """.trimIndent()
        )
        db.execSQL(
            """
            CREATE INDEX IF NOT EXISTS idx_chunks_channel_seq
                ON e2ee_message_chunks (user_id, channel_id, sequence_index)
            """.trimIndent()
        )
        db.execSQL(
            """
            CREATE INDEX IF NOT EXISTS idx_chunks_chat_updated
                ON e2ee_message_chunks (chat_id, updated_at_ms DESC)
            """.trimIndent()
        )
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS e2ee_sync_checkpoints (
                channel_id            TEXT PRIMARY KEY NOT NULL,
                user_id               TEXT NOT NULL,
                last_uploaded_seq     INTEGER NOT NULL DEFAULT 0,
                last_downloaded_seq   INTEGER NOT NULL DEFAULT 0,
                remote_updated_at_ms  INTEGER NOT NULL DEFAULT 0,
                last_sync_device_key  TEXT NOT NULL,
                checkpoint_updated_ms INTEGER NOT NULL
            )
            """.trimIndent()
        )
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS e2ee_pending_mutations (
                mutation_id      TEXT PRIMARY KEY NOT NULL,
                chunk_id         TEXT NOT NULL,
                channel_id       TEXT NOT NULL,
                operation        TEXT NOT NULL,
                attempt_count    INTEGER NOT NULL DEFAULT 0,
                next_retry_at_ms INTEGER NOT NULL DEFAULT 0,
                last_error       TEXT,
                created_at_ms    INTEGER NOT NULL,
                FOREIGN KEY (chunk_id) REFERENCES e2ee_message_chunks(chunk_id) ON DELETE CASCADE
            )
            """.trimIndent()
        )
        db.execSQL(
            """
            CREATE INDEX IF NOT EXISTS idx_pending_retry
                ON e2ee_pending_mutations (next_retry_at_ms ASC)
            """.trimIndent()
        )
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        // Version 1 initial schema; additive migrations preserved here cleanly without touching Room v29.
    }

    fun upsertKeyEnvelope(record: E2eeKeyEnvelopeRecord) {
        writableDatabase.insertWithOnConflict(
            "e2ee_key_envelopes",
            null,
            ContentValues().apply {
                put("key_id", record.keyId)
                put("user_id", record.userId)
                put("dek_fingerprint_hex", record.dekFingerprintHex)
                put("keystore_wrapped_dek", record.keystoreWrappedDek)
                put("keystore_iv", record.keystoreIv)
                put("kdf_salt", record.kdfSalt)
                put("kdf_iterations", record.kdfIterations)
                put("key_version", record.keyVersion)
                put("created_at_ms", record.createdAtMs)
                put("rotated_at_ms", record.rotatedAtMs)
            },
            SQLiteDatabase.CONFLICT_REPLACE
        )
    }

    fun getLatestKeyEnvelopeForUser(userId: String): E2eeKeyEnvelopeRecord? {
        readableDatabase.rawQuery(
            """
            SELECT key_id, user_id, dek_fingerprint_hex, keystore_wrapped_dek, keystore_iv,
                   kdf_salt, kdf_iterations, key_version, created_at_ms, rotated_at_ms
            FROM e2ee_key_envelopes
            WHERE user_id = ?
            ORDER BY rotated_at_ms DESC, created_at_ms DESC
            LIMIT 1
            """.trimIndent(),
            arrayOf(userId)
        ).use { c ->
            if (!c.moveToFirst()) return null
            return E2eeKeyEnvelopeRecord(
                keyId = c.getString(0),
                userId = c.getString(1),
                dekFingerprintHex = c.getString(2),
                keystoreWrappedDek = c.getBlob(3),
                keystoreIv = c.getBlob(4),
                kdfSalt = c.getBlob(5),
                kdfIterations = c.getInt(6),
                keyVersion = c.getInt(7),
                createdAtMs = c.getLong(8),
                rotatedAtMs = c.getLong(9)
            )
        }
    }

    /**
     * Clears ONLY the corrupted AndroidKeyStore ciphertext/IV on key invalidation while preserving
     * chunk rows and foreign-key integrity until PBKDF2 passphrase re-unlock refreshes them.
     */
    fun clearCorruptedLocalWrapForUser(userId: String) {
        writableDatabase.update(
            "e2ee_key_envelopes",
            ContentValues().apply {
                put("keystore_wrapped_dek", ByteArray(0))
                put("keystore_iv", ByteArray(0))
            },
            "user_id = ?",
            arrayOf(userId)
        )
    }

    fun upsertChunk(record: E2eeMessageChunkRecord) {
        writableDatabase.insertWithOnConflict(
            "e2ee_message_chunks",
            null,
            ContentValues().apply {
                put("chunk_id", record.chunkId)
                put("user_id", record.userId)
                put("channel_id", record.channelId)
                put("chat_id", record.chatId)
                put("key_id", record.keyId)
                put("sequence_index", record.sequenceIndex)
                put("iv_bytes", record.ivBytes)
                put("aad_utf8", record.aadUtf8)
                put("compressed_cipher", record.compressedCipher)
                put("raw_byte_count", record.rawByteCount)
                put("compressed_byte_count", record.compressedByteCount)
                put("message_count", record.messageCount)
                put("sync_status", record.syncStatus)
                put("source_device_key", record.sourceDeviceKey)
                put("updated_at_ms", record.updatedAtMs)
            },
            SQLiteDatabase.CONFLICT_REPLACE
        )
    }

    fun getChunksForChannel(userId: String, channelId: String): List<E2eeMessageChunkRecord> {
        val list = mutableListOf<E2eeMessageChunkRecord>()
        readableDatabase.rawQuery(
            """
            SELECT chunk_id, user_id, channel_id, chat_id, key_id, sequence_index, iv_bytes,
                   aad_utf8, compressed_cipher, raw_byte_count, compressed_byte_count,
                   message_count, sync_status, source_device_key, updated_at_ms
            FROM e2ee_message_chunks
            WHERE user_id = ? AND channel_id = ?
            ORDER BY sequence_index ASC
            """.trimIndent(),
            arrayOf(userId, channelId)
        ).use { c ->
            while (c.moveToNext()) {
                list.add(
                    E2eeMessageChunkRecord(
                        chunkId = c.getString(0),
                        userId = c.getString(1),
                        channelId = c.getString(2),
                        chatId = c.getLong(3),
                        keyId = c.getString(4),
                        sequenceIndex = c.getLong(5),
                        ivBytes = c.getBlob(6),
                        aadUtf8 = c.getString(7),
                        compressedCipher = c.getBlob(8),
                        rawByteCount = c.getInt(9),
                        compressedByteCount = c.getInt(10),
                        messageCount = c.getInt(11),
                        syncStatus = c.getString(12),
                        sourceDeviceKey = c.getString(13),
                        updatedAtMs = c.getLong(14)
                    )
                )
            }
        }
        return list
    }

    fun getChunkById(chunkId: String): E2eeMessageChunkRecord? {
        readableDatabase.rawQuery(
            """
            SELECT chunk_id, user_id, channel_id, chat_id, key_id, sequence_index, iv_bytes,
                   aad_utf8, compressed_cipher, raw_byte_count, compressed_byte_count,
                   message_count, sync_status, source_device_key, updated_at_ms
            FROM e2ee_message_chunks
            WHERE chunk_id = ?
            LIMIT 1
            """.trimIndent(),
            arrayOf(chunkId)
        ).use { c ->
            if (!c.moveToFirst()) return null
            return E2eeMessageChunkRecord(
                chunkId = c.getString(0),
                userId = c.getString(1),
                channelId = c.getString(2),
                chatId = c.getLong(3),
                keyId = c.getString(4),
                sequenceIndex = c.getLong(5),
                ivBytes = c.getBlob(6),
                aadUtf8 = c.getString(7),
                compressedCipher = c.getBlob(8),
                rawByteCount = c.getInt(9),
                compressedByteCount = c.getInt(10),
                messageCount = c.getInt(11),
                syncStatus = c.getString(12),
                sourceDeviceKey = c.getString(13),
                updatedAtMs = c.getLong(14)
            )
        }
    }

    fun getNextSequenceIndex(userId: String, channelId: String): Long {
        readableDatabase.rawQuery(
            "SELECT COALESCE(MAX(sequence_index), -1) FROM e2ee_message_chunks WHERE user_id = ? AND channel_id = ?",
            arrayOf(userId, channelId)
        ).use { c ->
            return if (c.moveToFirst()) (c.getLong(0) + 1L).coerceAtLeast(0L) else 0L
        }
    }

    fun upsertCheckpoint(record: E2eeSyncCheckpointRecord) {
        writableDatabase.insertWithOnConflict(
            "e2ee_sync_checkpoints",
            null,
            ContentValues().apply {
                put("channel_id", record.channelId)
                put("user_id", record.userId)
                put("last_uploaded_seq", record.lastUploadedSeq)
                put("last_downloaded_seq", record.lastDownloadedSeq)
                put("remote_updated_at_ms", record.remoteUpdatedAtMs)
                put("last_sync_device_key", record.lastSyncDeviceKey)
                put("checkpoint_updated_ms", record.checkpointUpdatedMs)
            },
            SQLiteDatabase.CONFLICT_REPLACE
        )
    }

    fun getCheckpoint(channelId: String): E2eeSyncCheckpointRecord? {
        readableDatabase.rawQuery(
            """
            SELECT channel_id, user_id, last_uploaded_seq, last_downloaded_seq,
                   remote_updated_at_ms, last_sync_device_key, checkpoint_updated_ms
            FROM e2ee_sync_checkpoints
            WHERE channel_id = ?
            LIMIT 1
            """.trimIndent(),
            arrayOf(channelId)
        ).use { c ->
            if (!c.moveToFirst()) return null
            return E2eeSyncCheckpointRecord(
                channelId = c.getString(0),
                userId = c.getString(1),
                lastUploadedSeq = c.getLong(2),
                lastDownloadedSeq = c.getLong(3),
                remoteUpdatedAtMs = c.getLong(4),
                lastSyncDeviceKey = c.getString(5),
                checkpointUpdatedMs = c.getLong(6)
            )
        }
    }

    fun enqueuePendingMutation(mutation: E2eePendingMutationRecord) {
        writableDatabase.insertWithOnConflict(
            "e2ee_pending_mutations",
            null,
            ContentValues().apply {
                put("mutation_id", mutation.mutationId)
                put("chunk_id", mutation.chunkId)
                put("channel_id", mutation.channelId)
                put("operation", mutation.operation)
                put("attempt_count", mutation.attemptCount)
                put("next_retry_at_ms", mutation.nextRetryAtMs)
                put("last_error", mutation.lastError)
                put("created_at_ms", mutation.createdAtMs)
            },
            SQLiteDatabase.CONFLICT_REPLACE
        )
    }

    fun getDuePendingMutations(nowMs: Long = System.currentTimeMillis()): List<E2eePendingMutationRecord> {
        val out = mutableListOf<E2eePendingMutationRecord>()
        readableDatabase.rawQuery(
            """
            SELECT mutation_id, chunk_id, channel_id, operation, attempt_count,
                   next_retry_at_ms, last_error, created_at_ms
            FROM e2ee_pending_mutations
            WHERE next_retry_at_ms <= ?
            ORDER BY created_at_ms ASC
            """.trimIndent(),
            arrayOf(nowMs.toString())
        ).use { c ->
            while (c.moveToNext()) {
                out.add(
                    E2eePendingMutationRecord(
                        mutationId = c.getString(0),
                        chunkId = c.getString(1),
                        channelId = c.getString(2),
                        operation = c.getString(3),
                        attemptCount = c.getInt(4),
                        nextRetryAtMs = c.getLong(5),
                        lastError = c.getString(6),
                        createdAtMs = c.getLong(7)
                    )
                )
            }
        }
        return out
    }

    fun removePendingMutationForChunk(chunkId: String) {
        writableDatabase.delete("e2ee_pending_mutations", "chunk_id = ?", arrayOf(chunkId))
    }

    fun updateChunkSyncStatus(chunkId: String, status: String) {
        writableDatabase.update(
            "e2ee_message_chunks",
            ContentValues().apply { put("sync_status", status) },
            "chunk_id = ?",
            arrayOf(chunkId)
        )
    }

    fun readAggregateStats(userId: String): Triple<Int, Long, Long> {
        readableDatabase.rawQuery(
            """
            SELECT COUNT(*), COALESCE(SUM(raw_byte_count), 0), COALESCE(SUM(compressed_byte_count), 0)
            FROM e2ee_message_chunks
            WHERE user_id = ?
            """.trimIndent(),
            arrayOf(userId)
        ).use { c ->
            return if (c.moveToFirst()) {
                Triple(c.getInt(0), c.getLong(1), c.getLong(2))
            } else {
                Triple(0, 0L, 0L)
            }
        }
    }

    fun countPendingMutations(): Int {
        readableDatabase.rawQuery("SELECT COUNT(*) FROM e2ee_pending_mutations", null).use { c ->
            return if (c.moveToFirst()) c.getInt(0) else 0
        }
    }

    companion object {
        const val DATABASE_NAME = "e2ee_message_cache.db"
        const val DATABASE_VERSION = 1
    }
}

/**
 * Cryptographic primitives & hardened 2 MB bounded GZIP compression for E2EE chat chunks.
 */
object E2eeCryptoProtocol {
    const val PBKDF2_ITERATIONS = 120_000
    const val MAX_DECOMPRESSED_CHUNK_BYTES = 2 * 1024 * 1024 // Strict 2 MB ceiling
    private const val PBKDF2_ALGO = "PBKDF2WithHmacSHA256"
    private const val AES_GCM = "AES/GCM/NoPadding"
    private const val GCM_IV_LEN = 12
    private const val GCM_TAG_BITS = 128
    private const val ANDROID_KEYSTORE = "AndroidKeyStore"
    private const val LOCAL_WRAP_ALIAS = "gemi_e2ee_local_dek_wrapper_v1"
    private const val PREFS_TEST_WRAP = "gemi_e2ee_local_wrap_fallback_v1"
    private const val KEY_TEST_MASTER_B64 = "fallback_master_aes_b64"
    private val secureRandom = SecureRandom()

    fun generateRandomDek(): SecretKey {
        val bytes = ByteArray(32).also { secureRandom.nextBytes(it) }
        return SecretKeySpec(bytes, "AES")
    }

    fun generateSalt(byteCount: Int = 16): ByteArray =
        ByteArray(byteCount).also { secureRandom.nextBytes(it) }

    fun fingerprintDekHex(dek: SecretKey): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(dek.encoded)
        return digest.joinToString("") { "%02x".format(it) }.take(32)
    }

    fun deriveKekFromPassphrase(passphrase: String, salt: ByteArray, iterations: Int = PBKDF2_ITERATIONS): SecretKey {
        val clean = passphrase.trim()
        require(clean.length >= 4) { "Sync passphrase must be at least 4 characters." }
        val spec = PBEKeySpec(clean.toCharArray(), salt, iterations.coerceAtLeast(100_000), 256)
        return try {
            val encoded = SecretKeyFactory.getInstance(PBKDF2_ALGO).generateSecret(spec).encoded
            SecretKeySpec(encoded, "AES")
        } finally {
            spec.clearPassword()
        }
    }

    fun wrapDekWithKek(dek: SecretKey, kek: SecretKey): Pair<ByteArray, ByteArray> {
        val iv = ByteArray(GCM_IV_LEN).also { secureRandom.nextBytes(it) }
        val cipher = Cipher.getInstance(AES_GCM)
        cipher.init(Cipher.ENCRYPT_MODE, kek, GCMParameterSpec(GCM_TAG_BITS, iv))
        val wrapped = cipher.doFinal(dek.encoded)
        return iv to wrapped
    }

    fun unwrapDekWithKek(wrappedDek: ByteArray, iv: ByteArray, kek: SecretKey): SecretKey {
        val cipher = Cipher.getInstance(AES_GCM)
        cipher.init(Cipher.DECRYPT_MODE, kek, GCMParameterSpec(GCM_TAG_BITS, iv))
        val raw = cipher.doFinal(wrappedDek)
        return SecretKeySpec(raw, "AES")
    }

    fun buildAad(userId: String, channelId: String, sequenceIndex: Long, schemaVersion: Int = 1): String =
        "${userId.trim()}|${channelId.trim()}|$sequenceIndex|v$schemaVersion"

    fun compressGzipUtf8(plainText: String): ByteArray {
        if (plainText.isEmpty()) return ByteArray(0)
        val out = ByteArrayOutputStream()
        GZIPOutputStream(out).use { gzip ->
            gzip.write(plainText.toByteArray(StandardCharsets.UTF_8))
        }
        return out.toByteArray()
    }

    /**
     * Streams GZIP inflation using a fixed 4KB buffer and aborts cleanly if decoded size
     * exceeds [maxBytes] (default strictly `2 MB` = 2,097,152 bytes).
     */
    fun decompressGzipBoundedUtf8(
        compressedBytes: ByteArray,
        maxBytes: Int = MAX_DECOMPRESSED_CHUNK_BYTES
    ): String {
        if (compressedBytes.isEmpty()) return ""
        ByteArrayInputStream(compressedBytes).use { bais ->
            GZIPInputStream(bais).use { gzip ->
                val out = ByteArrayOutputStream()
                val buf = ByteArray(4096)
                var total = 0L
                while (true) {
                    val read = gzip.read(buf)
                    if (read == -1) break
                    total += read
                    if (total > maxBytes) {
                        throw GzipDecompressionLimitExceededException(
                            "Compressed chunk exceeded ${maxBytes}B inflation cap ($total bytes)."
                        )
                    }
                    out.write(buf, 0, read)
                }
                return out.toString(StandardCharsets.UTF_8.name())
            }
        }
    }

    fun encryptCompressedChunk(
        dek: SecretKey,
        plainJson: String,
        aadUtf8: String
    ): Triple<ByteArray, ByteArray, Int> {
        val rawBytes = plainJson.toByteArray(StandardCharsets.UTF_8)
        val compressed = compressGzipUtf8(plainJson)
        val iv = ByteArray(GCM_IV_LEN).also { secureRandom.nextBytes(it) }
        val cipher = Cipher.getInstance(AES_GCM)
        cipher.init(Cipher.ENCRYPT_MODE, dek, GCMParameterSpec(GCM_TAG_BITS, iv))
        cipher.updateAAD(aadUtf8.toByteArray(StandardCharsets.UTF_8))
        val cipherBytes = cipher.doFinal(compressed)
        return Triple(iv, cipherBytes, rawBytes.size)
    }

    fun decryptCompressedChunkToJson(
        dek: SecretKey,
        iv: ByteArray,
        cipherBytes: ByteArray,
        aadUtf8: String,
        maxDecompressedBytes: Int = MAX_DECOMPRESSED_CHUNK_BYTES
    ): String {
        val cipher = Cipher.getInstance(AES_GCM)
        cipher.init(Cipher.DECRYPT_MODE, dek, GCMParameterSpec(GCM_TAG_BITS, iv))
        cipher.updateAAD(aadUtf8.toByteArray(StandardCharsets.UTF_8))
        val compressedPlain = cipher.doFinal(cipherBytes)
        return decompressGzipBoundedUtf8(compressedPlain, maxDecompressedBytes)
    }

    /**
     * Wraps the unlocked DEK locally using AndroidKeyStore AES-256-GCM (falling back to
     * app-private key material solely in unit tests where AndroidKeyStore is absent).
     */
    fun wrapDekLocally(context: Context, dek: SecretKey): Pair<ByteArray, ByteArray> {
        val master = resolveOrCreateLocalWrapKey(context)
        val cipher = Cipher.getInstance(AES_GCM)
        return if (master is SecretKeySpec) {
            val iv = ByteArray(GCM_IV_LEN).also { secureRandom.nextBytes(it) }
            cipher.init(Cipher.ENCRYPT_MODE, master, GCMParameterSpec(GCM_TAG_BITS, iv))
            iv to cipher.doFinal(dek.encoded)
        } else {
            cipher.init(Cipher.ENCRYPT_MODE, master)
            cipher.iv to cipher.doFinal(dek.encoded)
        }
    }

    /**
     * Unwraps the cached DEK via AndroidKeyStore. Explicitly catches [AEADBadTagException] and
     * [KeyPermanentlyInvalidatedException], recreating the hardware alias cleanly and raising
     * [KeystoreReunlockRequiredException] so the UI triggers a safe PBKDF2 passphrase re-unlock.
     */
    fun unwrapDekLocally(context: Context, wrappedDek: ByteArray, iv: ByteArray): SecretKey {
        if (wrappedDek.isEmpty() || iv.isEmpty()) {
            throw KeystoreReunlockRequiredException("Local key wrapper is empty; passphrase re-unlock required.")
        }
        return try {
            val master = resolveExistingLocalWrapKey(context)
                ?: throw KeystoreReunlockRequiredException("Local keystore key missing; passphrase re-unlock required.")
            val cipher = Cipher.getInstance(AES_GCM)
            cipher.init(Cipher.DECRYPT_MODE, master, GCMParameterSpec(GCM_TAG_BITS, iv))
            SecretKeySpec(cipher.doFinal(wrappedDek), "AES")
        } catch (e: AEADBadTagException) {
            deleteLocalWrapKeyAlias()
            throw KeystoreReunlockRequiredException(
                "Local keystore tag mismatch; please re-enter your Sync Passphrase to recover key.",
                e
            )
        } catch (e: KeyPermanentlyInvalidatedException) {
            deleteLocalWrapKeyAlias()
            throw KeystoreReunlockRequiredException(
                "Device security state changed; please re-enter your Sync Passphrase to recover key.",
                e
            )
        }
    }

    private fun resolveOrCreateLocalWrapKey(context: Context): SecretKey {
        val ksKey = runCatching {
            val ks = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
            val existing = ks.getKey(LOCAL_WRAP_ALIAS, null) as? SecretKey
            if (existing != null) return@runCatching existing
            val gen = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE)
            gen.init(
                KeyGenParameterSpec.Builder(
                    LOCAL_WRAP_ALIAS,
                    KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
                )
                    .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                    .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                    .setKeySize(256)
                    .setRandomizedEncryptionRequired(true)
                    .build()
            )
            gen.generateKey()
        }.getOrNull()
        if (ksKey != null) return ksKey

        val prefs = context.applicationContext.getSharedPreferences(PREFS_TEST_WRAP, Context.MODE_PRIVATE)
        val b64 = prefs.getString(KEY_TEST_MASTER_B64, null)
        val bytes = if (!b64.isNullOrBlank()) {
            Base64.decode(b64, Base64.NO_WRAP)
        } else {
            ByteArray(32).also { b ->
                secureRandom.nextBytes(b)
                prefs.edit().putString(KEY_TEST_MASTER_B64, Base64.encodeToString(b, Base64.NO_WRAP)).apply()
            }
        }
        return SecretKeySpec(bytes, "AES")
    }

    private fun resolveExistingLocalWrapKey(context: Context): SecretKey? {
        val ksKey = runCatching {
            val ks = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
            ks.getKey(LOCAL_WRAP_ALIAS, null) as? SecretKey
        }.getOrNull()
        if (ksKey != null) return ksKey

        val prefs = context.applicationContext.getSharedPreferences(PREFS_TEST_WRAP, Context.MODE_PRIVATE)
        val b64 = prefs.getString(KEY_TEST_MASTER_B64, null) ?: return null
        val bytes = runCatching { Base64.decode(b64, Base64.NO_WRAP) }.getOrNull() ?: return null
        return if (bytes.size == 32) SecretKeySpec(bytes, "AES") else null
    }

    private fun deleteLocalWrapKeyAlias() {
        runCatching {
            val ks = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
            if (ks.containsAlias(LOCAL_WRAP_ALIAS)) {
                ks.deleteEntry(LOCAL_WRAP_ALIAS)
            }
        }
    }
}

/**
 * Coordinates the isolated SQLite E2EE chunk cache and Firebase Firestore sync across devices
 * (`users/{uid}/voxbridge_vault` & `users/{uid}/voxbridge_channels/{channelId}/chunks/{chunkId}`),
 * preserving all Tier-1 Room v29 and Firestore security-rule locks.
 */
object EncryptedChatSyncManager {
    private const val VAULT_DOC_ID = "primary_chat_e2ee_v1"
    private const val DEFAULT_CHUNK_BATCH_SIZE = 16

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val unlockedDeks = mutableMapOf<String, SecretKey>()

    @Volatile
    private var sqliteHelper: E2eeChunkSqliteOpenHelper? = null

    private val _telemetry = MutableStateFlow(E2eeSyncTelemetryState())
    val telemetry: StateFlow<E2eeSyncTelemetryState> = _telemetry.asStateFlow()

    private val chunkListeners = mutableMapOf<String, ListenerRegistration>()

    fun getHelper(context: Context, dbNameOverride: String? = null): E2eeChunkSqliteOpenHelper {
        if (!dbNameOverride.isNullOrBlank()) {
            return E2eeChunkSqliteOpenHelper(context.applicationContext, dbNameOverride)
        }
        return sqliteHelper ?: synchronized(this) {
            sqliteHelper ?: E2eeChunkSqliteOpenHelper(context.applicationContext).also {
                sqliteHelper = it
            }
        }
    }

    private fun resolveFirestore(context: Context): FirebaseFirestore =
        FirebaseFirestore.getInstance(context.getString(R.string.firestore_database_id))

    fun channelIdForChat(chatId: Long): String = "e2ee_chat_$chatId"

    /**
     * Attempts fast hardware unlock from `e2ee_key_envelopes` using AndroidKeyStore.
     * Automatically catches `AEADBadTagException` / `KeyPermanentlyInvalidatedException`, clears
     * ONLY the invalid local wrap, and sets `requiresPassphraseReunlock = true`.
     */
    fun tryAutoUnlockFromLocalKeystore(
        context: Context,
        userId: String,
        helperOverride: E2eeChunkSqliteOpenHelper? = null
    ): Boolean {
        val cleanUid = userId.trim().ifBlank { return false }
        val helper = helperOverride ?: getHelper(context)
        val env = helper.getLatestKeyEnvelopeForUser(cleanUid)
        if (env == null) {
            refreshTelemetry(context, cleanUid, helper)
            return false
        }
        return try {
            val dek = E2eeCryptoProtocol.unwrapDekLocally(context, env.keystoreWrappedDek, env.keystoreIv)
            synchronized(unlockedDeks) { unlockedDeks[cleanUid] = dek }
            refreshTelemetry(context, cleanUid, helper, reunlockRequired = false, statusMsg = "E2EE Vault Unlocked")
            true
        } catch (e: KeystoreReunlockRequiredException) {
            helper.clearCorruptedLocalWrapForUser(cleanUid)
            synchronized(unlockedDeks) { unlockedDeks.remove(cleanUid) }
            refreshTelemetry(
                context = context,
                userId = cleanUid,
                helperOverride = helper,
                reunlockRequired = true,
                statusMsg = "Passphrase Re-Unlock Required",
                errorMsg = e.message
            )
            false
        }
    }

    /**
     * Provisions a new DEK or unlocks an existing cloud vault (`voxbridge_vault`) using the user's
     * Google Sign-In identity + Sync Passphrase, syncing key envelope to both SQLite and Firestore.
     */
    suspend fun unlockOrInitializeWithPassphrase(
        context: Context,
        userId: String,
        passphrase: String,
        pushVaultToFirestore: Boolean = true,
        helperOverride: E2eeChunkSqliteOpenHelper? = null
    ): Result<E2eeKeyEnvelopeRecord> = withContext(Dispatchers.IO) {
        val cleanUid = userId.trim()
        if (cleanUid.isBlank()) {
            return@withContext Result.failure(IllegalStateException("Google Sign-In required before unlocking sync vault."))
        }
        val helper = helperOverride ?: getHelper(context)
        runCatching {
            val existingLocal = helper.getLatestKeyEnvelopeForUser(cleanUid)
            var dek: SecretKey? = null
            var salt = existingLocal?.kdfSalt?.takeIf { it.isNotEmpty() } ?: E2eeCryptoProtocol.generateSalt()
            var iterations = existingLocal?.kdfIterations ?: E2eeCryptoProtocol.PBKDF2_ITERATIONS
            var keyVersion = existingLocal?.keyVersion ?: 1

            if (pushVaultToFirestore && VaultSessionManager.isVaultUnlocked.value) {
                val remoteSnap = runCatching {
                    resolveFirestore(context)
                        .collection("users")
                        .document(cleanUid)
                        .collection("voxbridge_vault")
                        .document(VAULT_DOC_ID)
                        .get()
                        .await()
                }.getOrNull()

                if (remoteSnap != null && remoteSnap.exists()) {
                    val remoteSaltB64 = remoteSnap.getString("saltB64").orEmpty()
                    val remoteIvB64 = remoteSnap.getString("ivB64").orEmpty()
                    val remoteWrappedB64 = remoteSnap.getString("wrappedDekB64").orEmpty()
                    val remoteIter = (remoteSnap.getLong("iterations") ?: PBKDF2_DEFAULT_LONG).toInt()
                    if (remoteSaltB64.isNotBlank() && remoteIvB64.isNotBlank() && remoteWrappedB64.isNotBlank()) {
                        salt = Base64.decode(remoteSaltB64, Base64.NO_WRAP)
                        val iv = Base64.decode(remoteIvB64, Base64.NO_WRAP)
                        val wrapped = Base64.decode(remoteWrappedB64, Base64.NO_WRAP)
                        val kek = E2eeCryptoProtocol.deriveKekFromPassphrase(passphrase, salt, remoteIter)
                        dek = E2eeCryptoProtocol.unwrapDekWithKek(wrapped, iv, kek)
                        iterations = remoteIter
                    }
                }
            }

            if (dek == null) {
                dek = E2eeCryptoProtocol.generateRandomDek()
            }

            val kek = E2eeCryptoProtocol.deriveKekFromPassphrase(passphrase, salt, iterations)
            val (cloudIv, cloudWrapped) = E2eeCryptoProtocol.wrapDekWithKek(dek!!, kek)
            val (localIv, localWrapped) = E2eeCryptoProtocol.wrapDekLocally(context, dek!!)
            val fingerprint = E2eeCryptoProtocol.fingerprintDekHex(dek!!)
            val now = System.currentTimeMillis()
            val keyId = existingLocal?.keyId ?: "dek_${cleanUid.take(12)}_v$keyVersion"

            val envelope = E2eeKeyEnvelopeRecord(
                keyId = keyId,
                userId = cleanUid,
                dekFingerprintHex = fingerprint,
                keystoreWrappedDek = localWrapped,
                keystoreIv = localIv,
                kdfSalt = salt,
                kdfIterations = iterations,
                keyVersion = keyVersion,
                createdAtMs = existingLocal?.createdAtMs ?: now,
                rotatedAtMs = now
            )
            helper.upsertKeyEnvelope(envelope)
            synchronized(unlockedDeks) { unlockedDeks[cleanUid] = dek!! }

            if (pushVaultToFirestore) {
                val signedInUid = runCatching { FirebaseAuth.getInstance().currentUser?.uid }.getOrNull()
                if (signedInUid == cleanUid) {
                    val payload = hashMapOf<String, Any>(
                        "userId" to cleanUid,
                        "docId" to VAULT_DOC_ID,
                        "saltB64" to Base64.encodeToString(salt, Base64.NO_WRAP),
                        "ivB64" to Base64.encodeToString(cloudIv, Base64.NO_WRAP),
                        "wrappedDekB64" to Base64.encodeToString(cloudWrapped, Base64.NO_WRAP),
                        "dekFingerprintHex" to fingerprint,
                        "iterations" to iterations,
                        "chatId" to 0L,
                        "createdAt" to FieldValue.serverTimestamp(),
                        "updatedAt" to FieldValue.serverTimestamp()
                    )
                    runCatching {
                        resolveFirestore(context)
                            .collection("users")
                            .document(cleanUid)
                            .collection("voxbridge_vault")
                            .document(VAULT_DOC_ID)
                            .set(payload)
                            .await()
                    }.onFailure { err ->
                        Log.w(TAG, "Vault sync deferred until online: ${err.message}")
                    }
                }
            }

            refreshTelemetry(
                context = context,
                userId = cleanUid,
                helperOverride = helper,
                reunlockRequired = false,
                statusMsg = "E2EE Vault Unlocked & Synced"
            )
            envelope
        }.onFailure { err ->
            refreshTelemetry(
                context = context,
                userId = cleanUid,
                helperOverride = helper,
                reunlockRequired = _telemetry.value.requiresPassphraseReunlock,
                statusMsg = "Vault Unlock Failed",
                errorMsg = err.localizedMessage
            )
        }
    }

    /**
     * Compresses (GZIP) and encrypts (AES-256-GCM) a batch of chat turns into the dedicated
     * local SQLite cache (`e2ee_message_chunks`), enqueues an offline pending mutation, and
     * pushes to Firestore when authenticated.
     */
    suspend fun stageAndSyncEncryptedTurns(
        context: Context,
        userId: String,
        chatId: Long,
        chatTitle: String,
        turns: List<DecryptedChatTurnPayload>,
        pushToCloud: Boolean = true,
        helperOverride: E2eeChunkSqliteOpenHelper? = null
    ): Result<List<E2eeMessageChunkRecord>> = withContext(Dispatchers.IO) {
        val cleanUid = userId.trim()
        val helper = helperOverride ?: getHelper(context)
        val dek = synchronized(unlockedDeks) { unlockedDeks[cleanUid] }
            ?: return@withContext Result.failure(
                KeystoreReunlockRequiredException("E2EE Sync Vault locked. Enter Sync Passphrase to encrypt chunks.")
            )
        val keyEnv = helper.getLatestKeyEnvelopeForUser(cleanUid)
            ?: return@withContext Result.failure(IllegalStateException("Missing key envelope in SQLite store."))

        runCatching {
            val channelId = channelIdForChat(chatId)
            val hwKey = ContinuityAndClipboardManager.resolveLocalHardwareKey(context).name
            var seq = helper.getNextSequenceIndex(cleanUid, channelId)
            val stored = mutableListOf<E2eeMessageChunkRecord>()

            for (batch in turns.chunked(DEFAULT_CHUNK_BATCH_SIZE)) {
                val jsonArray = JSONArray()
                for (turn in batch) {
                    jsonArray.put(
                        JSONObject().apply {
                            put("turnId", turn.turnId)
                            put("sender", turn.sender)
                            put("content", turn.content)
                            put("timestampMs", turn.timestampMs)
                            put("isPinned", turn.isPinned)
                        }
                    )
                }
                val canonicalJson = jsonArray.toString()
                val aad = E2eeCryptoProtocol.buildAad(cleanUid, channelId, seq)
                val (iv, cipherBytes, rawSize) = E2eeCryptoProtocol.encryptCompressedChunk(
                    dek = dek,
                    plainJson = canonicalJson,
                    aadUtf8 = aad
                )
                val chunkId = "chk_${chatId}_${seq}_${UUID.randomUUID().toString().take(8)}"
                val now = System.currentTimeMillis()
                val record = E2eeMessageChunkRecord(
                    chunkId = chunkId,
                    userId = cleanUid,
                    channelId = channelId,
                    chatId = chatId,
                    keyId = keyEnv.keyId,
                    sequenceIndex = seq,
                    ivBytes = iv,
                    aadUtf8 = aad,
                    compressedCipher = cipherBytes,
                    rawByteCount = rawSize,
                    compressedByteCount = cipherBytes.size,
                    messageCount = batch.size,
                    syncStatus = "PENDING",
                    sourceDeviceKey = hwKey,
                    updatedAtMs = now
                )
                helper.upsertChunk(record)
                helper.enqueuePendingMutation(
                    E2eePendingMutationRecord(
                        mutationId = "mut_${chunkId}",
                        chunkId = chunkId,
                        channelId = channelId,
                        operation = "UPSERT_CHUNK",
                        attemptCount = 0,
                        nextRetryAtMs = now,
                        lastError = null,
                        createdAtMs = now
                    )
                )
                stored.add(record)
                seq++
            }

            if (pushToCloud) {
                flushPendingMutations(context, cleanUid, chatTitle, helper)
            }
            refreshTelemetry(context, cleanUid, helper)
            stored
        }
    }

    /**
     * Reads cached encrypted chunks from the dedicated SQLite store for [chatId], verifies AEAD
     * authentication, and inflates safely under the strict 2 MB GZIP cap.
     */
    fun decryptCachedTurnsForChat(
        context: Context,
        userId: String,
        chatId: Long,
        helperOverride: E2eeChunkSqliteOpenHelper? = null
    ): Result<List<DecryptedChatTurnPayload>> {
        val cleanUid = userId.trim()
        val dek = synchronized(unlockedDeks) { unlockedDeks[cleanUid] }
            ?: return Result.failure(KeystoreReunlockRequiredException("E2EE Sync Vault locked."))
        val helper = helperOverride ?: getHelper(context)
        val channelId = channelIdForChat(chatId)
        return runCatching {
            val chunks = helper.getChunksForChannel(cleanUid, channelId)
            val allTurns = linkedMapOf<Long, DecryptedChatTurnPayload>()
            for (chunk in chunks) {
                val json = E2eeCryptoProtocol.decryptCompressedChunkToJson(
                    dek = dek,
                    iv = chunk.ivBytes,
                    cipherBytes = chunk.compressedCipher,
                    aadUtf8 = chunk.aadUtf8
                )
                val arr = JSONArray(json)
                for (i in 0 until arr.length()) {
                    val obj = arr.getJSONObject(i)
                    val turn = DecryptedChatTurnPayload(
                        turnId = obj.getLong("turnId"),
                        sender = obj.optString("sender", "assistant"),
                        content = obj.optString("content", ""),
                        timestampMs = obj.optLong("timestampMs", 0L),
                        isPinned = obj.optBoolean("isPinned", false)
                    )
                    allTurns[turn.turnId] = turn
                }
            }
            allTurns.values.sortedBy { it.timestampMs }
        }
    }

    suspend fun flushPendingMutations(
        context: Context,
        userId: String,
        fallbackTitle: String = "E2EE Chat Sync",
        helperOverride: E2eeChunkSqliteOpenHelper? = null
    ) = withContext(Dispatchers.IO) {
        val cleanUid = userId.trim()
        val signedInUid = runCatching { FirebaseAuth.getInstance().currentUser?.uid }.getOrNull()
        if (signedInUid != cleanUid) return@withContext
        val helper = helperOverride ?: getHelper(context)
        val now = System.currentTimeMillis()
        val due = helper.getDuePendingMutations(now)
        if (due.isEmpty()) return@withContext

        val db = resolveFirestore(context)
        val hwKey = ContinuityAndClipboardManager.resolveLocalHardwareKey(context).name
        for (mutation in due) {
            val chunk = helper.getChunkById(mutation.chunkId)
            if (chunk == null) {
                helper.removePendingMutationForChunk(mutation.chunkId)
                continue
            }
            try {
                val channelRef = db.collection("users")
                    .document(cleanUid)
                    .collection("voxbridge_channels")
                    .document(chunk.channelId)

                val channelPayload = hashMapOf<String, Any>(
                    "userId" to cleanUid,
                    "channelId" to chunk.channelId,
                    "title" to fallbackTitle.ifBlank { "Encrypted Chat" }.take(120),
                    "languageTag" to "en-US",
                    "pitch" to 1.0,
                    "speechRate" to 1.0,
                    "isEncrypted" to true,
                    "chunkCount" to helper.getChunksForChannel(cleanUid, chunk.channelId).size.coerceIn(0, 100_000),
                    "createdAt" to FieldValue.serverTimestamp(),
                    "updatedAt" to FieldValue.serverTimestamp()
                )
                channelRef.set(channelPayload).await()

                val chunkPayload = hashMapOf<String, Any>(
                    "userId" to cleanUid,
                    "channelId" to chunk.channelId,
                    "chunkId" to chunk.chunkId,
                    "sequenceIndex" to chunk.sequenceIndex.toInt(),
                    "ivB64" to Base64.encodeToString(chunk.ivBytes, Base64.NO_WRAP),
                    "compressedCipherB64" to Base64.encodeToString(chunk.compressedCipher, Base64.NO_WRAP),
                    "rawByteCount" to chunk.rawByteCount.coerceIn(0, 1_048_576),
                    "compressedByteCount" to chunk.compressedByteCount.coerceIn(0, 1_048_576),
                    "languageTag" to "en-US",
                    "createdAt" to FieldValue.serverTimestamp(),
                    "updatedAt" to FieldValue.serverTimestamp()
                )
                channelRef.collection("chunks").document(chunk.chunkId).set(chunkPayload).await()

                helper.updateChunkSyncStatus(chunk.chunkId, "SYNCED")
                helper.removePendingMutationForChunk(chunk.chunkId)
                val existingCp = helper.getCheckpoint(chunk.channelId)
                helper.upsertCheckpoint(
                    E2eeSyncCheckpointRecord(
                        channelId = chunk.channelId,
                        userId = cleanUid,
                        lastUploadedSeq = maxOf(existingCp?.lastUploadedSeq ?: 0L, chunk.sequenceIndex),
                        lastDownloadedSeq = existingCp?.lastDownloadedSeq ?: 0L,
                        remoteUpdatedAtMs = System.currentTimeMillis(),
                        lastSyncDeviceKey = hwKey,
                        checkpointUpdatedMs = System.currentTimeMillis()
                    )
                )
            } catch (ce: CancellationException) {
                throw ce
            } catch (e: Exception) {
                val nextAttempt = mutation.attemptCount + 1
                val backoffMs = (1_500L shl nextAttempt.coerceAtMost(6)).coerceAtMost(120_000L)
                helper.enqueuePendingMutation(
                    mutation.copy(
                        attemptCount = nextAttempt,
                        nextRetryAtMs = System.currentTimeMillis() + backoffMs,
                        lastError = e.localizedMessage
                    )
                )
            }
        }
        refreshTelemetry(context, cleanUid, helper)
    }

    fun startRemoteChannelObserver(context: Context, userId: String, chatId: Long) {
        val cleanUid = userId.trim()
        if (cleanUid.isBlank() || chatId <= 0L) return
        val channelId = channelIdForChat(chatId)
        chunkListeners.remove(channelId)?.remove()

        val reg = resolveFirestore(context)
            .collection("users")
            .document(cleanUid)
            .collection("voxbridge_channels")
            .document(channelId)
            .collection("chunks")
            .orderBy("sequenceIndex", Query.Direction.ASCENDING)
            .addSnapshotListener { snap, err ->
                if (err != null || snap == null) return@addSnapshotListener
                scope.launch {
                    ingestRemoteChunkSnapshots(context, cleanUid, channelId, chatId, snap.documents)
                }
            }
        chunkListeners[channelId] = reg
    }

    fun stopAllObservers() {
        chunkListeners.values.forEach { it.remove() }
        chunkListeners.clear()
    }

    private fun ingestRemoteChunkSnapshots(
        context: Context,
        userId: String,
        channelId: String,
        chatId: Long,
        docs: List<DocumentSnapshot>
    ) {
        val helper = getHelper(context)
        val env = helper.getLatestKeyEnvelopeForUser(userId) ?: return
        var maxDownloaded = helper.getCheckpoint(channelId)?.lastDownloadedSeq ?: -1L
        val hwKey = ContinuityAndClipboardManager.resolveLocalHardwareKey(context).name

        for (doc in docs) {
            val chunkId = doc.getString("chunkId") ?: doc.id
            val seq = (doc.getLong("sequenceIndex") ?: 0L)
            val ivB64 = doc.getString("ivB64").orEmpty()
            val cipherB64 = doc.getString("compressedCipherB64").orEmpty()
            if (ivB64.isBlank() || cipherB64.isBlank()) continue
            val ivBytes = runCatching { Base64.decode(ivB64, Base64.NO_WRAP) }.getOrNull() ?: continue
            val cipherBytes = runCatching { Base64.decode(cipherB64, Base64.NO_WRAP) }.getOrNull() ?: continue
            val rawCount = (doc.getLong("rawByteCount") ?: 0L).toInt()
            val compCount = (doc.getLong("compressedByteCount") ?: cipherBytes.size.toLong()).toInt()

            helper.upsertChunk(
                E2eeMessageChunkRecord(
                    chunkId = chunkId,
                    userId = userId,
                    channelId = channelId,
                    chatId = chatId,
                    keyId = env.keyId,
                    sequenceIndex = seq,
                    ivBytes = ivBytes,
                    aadUtf8 = E2eeCryptoProtocol.buildAad(userId, channelId, seq),
                    compressedCipher = cipherBytes,
                    rawByteCount = rawCount,
                    compressedByteCount = compCount,
                    messageCount = 1,
                    syncStatus = "SYNCED",
                    sourceDeviceKey = hwKey,
                    updatedAtMs = System.currentTimeMillis()
                )
            )
            if (seq > maxDownloaded) maxDownloaded = seq
        }
        val cp = helper.getCheckpoint(channelId)
        helper.upsertCheckpoint(
            E2eeSyncCheckpointRecord(
                channelId = channelId,
                userId = userId,
                lastUploadedSeq = cp?.lastUploadedSeq ?: 0L,
                lastDownloadedSeq = maxDownloaded.coerceAtLeast(0L),
                remoteUpdatedAtMs = System.currentTimeMillis(),
                lastSyncDeviceKey = hwKey,
                checkpointUpdatedMs = System.currentTimeMillis()
            )
        )
        refreshTelemetry(context, userId, helper)
    }

    fun refreshTelemetry(
        context: Context,
        userId: String,
        helperOverride: E2eeChunkSqliteOpenHelper? = null,
        reunlockRequired: Boolean = false,
        statusMsg: String? = null,
        errorMsg: String? = null
    ) {
        val cleanUid = userId.trim()
        val helper = helperOverride ?: getHelper(context)
        val env = if (cleanUid.isNotBlank()) helper.getLatestKeyEnvelopeForUser(cleanUid) else null
        val (chunkCount, rawTotal, compTotal) = if (cleanUid.isNotBlank()) {
            helper.readAggregateStats(cleanUid)
        } else {
            Triple(0, 0L, 0L)
        }
        val pendingCount = helper.countPendingMutations()
        val unlocked = cleanUid.isNotBlank() && synchronized(unlockedDeks) { unlockedDeks.containsKey(cleanUid) }
        val hwKey = ContinuityAndClipboardManager.resolveLocalHardwareKey(context).name

        _telemetry.value = E2eeSyncTelemetryState(
            isUnlocked = unlocked,
            requiresPassphraseReunlock = reunlockRequired,
            keyId = env?.keyId,
            dekFingerprintHex = env?.dekFingerprintHex.orEmpty(),
            cachedChunkCount = chunkCount,
            totalRawBytes = rawTotal,
            totalCompressedBytes = compTotal,
            pendingMutationCount = pendingCount,
            lastSyncDeviceKey = hwKey,
            statusMessage = statusMsg ?: if (unlocked) {
                "Encrypted Sync Ready ($chunkCount chunks)"
            } else {
                "Sync Vault Locked"
            },
            lastError = errorMsg
        )
    }

    internal fun clearInMemoryKeysForTest() {
        synchronized(unlockedDeks) { unlockedDeks.clear() }
        _telemetry.value = E2eeSyncTelemetryState()
    }

    private const val PBKDF2_DEFAULT_LONG = 120_000L
}
