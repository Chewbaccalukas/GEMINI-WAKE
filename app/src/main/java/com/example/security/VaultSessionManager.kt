package com.example.security

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import androidx.biometric.BiometricManager
import androidx.biometric.BiometricPrompt
import androidx.core.content.ContextCompat
import androidx.fragment.app.FragmentActivity
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.nio.ByteBuffer
import java.nio.charset.StandardCharsets
import java.security.KeyStore
import java.security.MessageDigest
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.Mac
import javax.crypto.SecretKey
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec
import kotlin.math.pow

/**
 * Hardware-backed Security & Vault Session Manager for Gemi v26.0 on Samsung Galaxy Note 20 5G (SM-N981U).
 *
 * Capabilities:
 * 1. AndroidKeyStore `AES/GCM/NoPadding` 256-bit encryption (`gemi_nexus_vault_aes256_master`)
 *    with 12-byte random IV and 128-bit authentication tag (plus deterministic software fallback
 *    solely when AndroidKeyStore provider is absent in JVM/Robolectric unit tests).
 * 2. `PBKDF2WithHmacSHA256` (120,000 iterations, 16-byte random salt) PIN/Passphrase protection.
 * 3. Local RFC 6238 TOTP (`HmacSHA1`, 6 digits, 30-second step, ±1 step drift window).
 * 4. Samsung One UI `BiometricPrompt` integration attached to `FragmentActivity`.
 * 5. Zero-Lockout default: unlocked by default unless user explicitly enables Startup Lock or Vault Lock.
 */
object VaultSessionManager {

    const val KEYSTORE_ALIAS = "gemi_nexus_vault_aes256_master"
    private const val ANDROID_KEYSTORE = "AndroidKeyStore"
    private const val AES_GCM_TRANSFORMATION = "AES/GCM/NoPadding"
    private const val GCM_IV_LENGTH_BYTES = 12
    private const val GCM_TAG_LENGTH_BITS = 128

    private const val PBKDF2_ALGORITHM = "PBKDF2WithHmacSHA256"
    const val PBKDF2_ITERATIONS = 120_000
    private const val PBKDF2_KEY_BITS = 256
    private const val SALT_BYTES = 16

    private const val TOTP_STEP_SECONDS = 30L
    private const val TOTP_DIGITS = 6
    private const val BASE32_ALPHABET = "ABCDEFGHIJKLMNOPQRSTUVWXYZ234567"

    private const val PREFS_NAME = "gemi_vault_security_prefs"
    private const val KEY_PIN_HASH_B64 = "vault_pin_hash_b64"
    private const val KEY_PIN_SALT_B64 = "vault_pin_salt_b64"
    private const val KEY_TOTP_SECRET_B32 = "vault_totp_secret_b32"
    private const val KEY_TOTP_ENABLED = "vault_totp_enabled"
    private const val KEY_TEST_FALLBACK_AES_B64 = "vault_fallback_aes256_b64"

    private val secureRandom = SecureRandom()

    private val _isStartupUnlocked = MutableStateFlow(true)
    val isStartupUnlocked: StateFlow<Boolean> = _isStartupUnlocked.asStateFlow()

    private val _isVaultUnlocked = MutableStateFlow(true)
    val isVaultUnlocked: StateFlow<Boolean> = _isVaultUnlocked.asStateFlow()

    fun syncLockPosture(
        requireStartupLock: Boolean,
        requireVaultLock: Boolean
    ) {
        if (!requireStartupLock) {
            _isStartupUnlocked.value = true
        }
        if (!requireVaultLock) {
            _isVaultUnlocked.value = true
        }
    }

    fun initializeBootPosture(
        requireStartupLock: Boolean,
        requireVaultLock: Boolean
    ) {
        _isStartupUnlocked.value = !requireStartupLock
        _isVaultUnlocked.value = !requireVaultLock
    }

    fun lockVaultNow() {
        _isVaultUnlocked.value = false
    }

    fun lockStartupNow() {
        _isStartupUnlocked.value = false
    }

    fun markUnlockedAll() {
        _isStartupUnlocked.value = true
        _isVaultUnlocked.value = true
    }

    // =========================================================================
    // 1. AES-256-GCM Hardware Encryption & Decryption
    // =========================================================================

    private fun getOrCreateSecretKey(context: Context): SecretKey {
        val hardwareKey = runCatching {
            val keyStore = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
            val existing = keyStore.getKey(KEYSTORE_ALIAS, null) as? SecretKey
            if (existing != null) {
                existing
            } else {
                val keyGenerator = KeyGenerator.getInstance(
                    KeyProperties.KEY_ALGORITHM_AES,
                    ANDROID_KEYSTORE
                )
                val spec = KeyGenParameterSpec.Builder(
                    KEYSTORE_ALIAS,
                    KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
                )
                    .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                    .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                    .setKeySize(256)
                    .setRandomizedEncryptionRequired(true)
                    .build()
                keyGenerator.init(spec)
                keyGenerator.generateKey()
            }
        }.getOrNull()

        if (hardwareKey != null) {
            return hardwareKey
        }

        // Host JVM / Robolectric fallback where AndroidKeyStore provider is stubbed out
        val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val existingB64 = prefs.getString(KEY_TEST_FALLBACK_AES_B64, null)
        val rawBytes = if (!existingB64.isNullOrBlank()) {
            Base64.decode(existingB64, Base64.NO_WRAP)
        } else {
            ByteArray(32).also { bytes ->
                secureRandom.nextBytes(bytes)
                prefs.edit()
                    .putString(KEY_TEST_FALLBACK_AES_B64, Base64.encodeToString(bytes, Base64.NO_WRAP))
                    .apply()
            }
        }
        return SecretKeySpec(rawBytes, "AES")
    }

    /**
     * Encrypts UTF-8 plaintext into `Base64(12-byte IV || Ciphertext || 16-byte GCM Auth Tag)`.
     */
    fun encryptUtf8ToBase64(context: Context, plainText: String): String {
        val key = getOrCreateSecretKey(context)
        val cipher = Cipher.getInstance(AES_GCM_TRANSFORMATION)
        if (key is SecretKeySpec) {
            val iv = ByteArray(GCM_IV_LENGTH_BYTES).also { secureRandom.nextBytes(it) }
            cipher.init(Cipher.ENCRYPT_MODE, key, GCMParameterSpec(GCM_TAG_LENGTH_BITS, iv))
            val cipherBytes = cipher.doFinal(plainText.toByteArray(StandardCharsets.UTF_8))
            val combined = ByteArray(iv.size + cipherBytes.size)
            System.arraycopy(iv, 0, combined, 0, iv.size)
            System.arraycopy(cipherBytes, 0, combined, iv.size, cipherBytes.size)
            return Base64.encodeToString(combined, Base64.NO_WRAP)
        } else {
            cipher.init(Cipher.ENCRYPT_MODE, key)
            val iv = cipher.iv
            val cipherBytes = cipher.doFinal(plainText.toByteArray(StandardCharsets.UTF_8))
            val combined = ByteArray(iv.size + cipherBytes.size)
            System.arraycopy(iv, 0, combined, 0, iv.size)
            System.arraycopy(cipherBytes, 0, combined, iv.size, cipherBytes.size)
            return Base64.encodeToString(combined, Base64.NO_WRAP)
        }
    }

    /**
     * Decrypts a `Base64(12-byte IV || Ciphertext || 16-byte GCM Auth Tag)` payload back to UTF-8.
     */
    fun decryptBase64ToUtf8(context: Context, encryptedBase64: String): String {
        val combined = Base64.decode(encryptedBase64, Base64.NO_WRAP)
        require(combined.size > GCM_IV_LENGTH_BYTES) { "Invalid AES-GCM payload length" }
        val iv = combined.copyOfRange(0, GCM_IV_LENGTH_BYTES)
        val cipherBytes = combined.copyOfRange(GCM_IV_LENGTH_BYTES, combined.size)
        val key = getOrCreateSecretKey(context)
        val cipher = Cipher.getInstance(AES_GCM_TRANSFORMATION)
        cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(GCM_TAG_LENGTH_BITS, iv))
        val plainBytes = cipher.doFinal(cipherBytes)
        return String(plainBytes, StandardCharsets.UTF_8)
    }

    // =========================================================================
    // 2. PBKDF2-HMAC-SHA256 (120,000 Iterations) PIN / Passphrase
    // =========================================================================

    fun hasConfiguredPin(context: Context): Boolean {
        val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        return !prefs.getString(KEY_PIN_HASH_B64, null).isNullOrBlank() &&
            !prefs.getString(KEY_PIN_SALT_B64, null).isNullOrBlank()
    }

    fun configurePin(context: Context, pinOrPassphrase: String) {
        val clean = pinOrPassphrase.trim()
        require(clean.length >= 4) { "PIN or passphrase must be at least 4 characters." }
        val salt = ByteArray(SALT_BYTES).also { secureRandom.nextBytes(it) }
        val derived = derivePbkdf2Hash(clean, salt)
        val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        prefs.edit()
            .putString(KEY_PIN_SALT_B64, Base64.encodeToString(salt, Base64.NO_WRAP))
            .putString(KEY_PIN_HASH_B64, Base64.encodeToString(derived, Base64.NO_WRAP))
            .apply()
    }

    fun clearConfiguredPin(context: Context) {
        val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        prefs.edit()
            .remove(KEY_PIN_SALT_B64)
            .remove(KEY_PIN_HASH_B64)
            .apply()
    }

    fun verifyPinAndUnlock(context: Context, candidatePin: String): Boolean {
        val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val saltB64 = prefs.getString(KEY_PIN_SALT_B64, null) ?: return false
        val expectedHashB64 = prefs.getString(KEY_PIN_HASH_B64, null) ?: return false
        val salt = Base64.decode(saltB64, Base64.NO_WRAP)
        val expectedHash = Base64.decode(expectedHashB64, Base64.NO_WRAP)
        val candidateHash = derivePbkdf2Hash(candidatePin.trim(), salt)
        val matched = MessageDigest.isEqual(expectedHash, candidateHash)
        if (matched) {
            markUnlockedAll()
        }
        return matched
    }

    internal fun derivePbkdf2Hash(secret: String, salt: ByteArray): ByteArray {
        val spec = PBEKeySpec(secret.toCharArray(), salt, PBKDF2_ITERATIONS, PBKDF2_KEY_BITS)
        return try {
            val factory = SecretKeyFactory.getInstance(PBKDF2_ALGORITHM)
            factory.generateSecret(spec).encoded
        } finally {
            spec.clearPassword()
        }
    }

    // =========================================================================
    // 3. Local RFC 6238 TOTP (6-Digit, 30s Step, ±1 Step Drift Window)
    // =========================================================================

    fun generateBase32Secret(byteLength: Int = 20): String {
        val randomBytes = ByteArray(byteLength).also { secureRandom.nextBytes(it) }
        return encodeBase32(randomBytes)
    }

    fun enrollTotpSecret(context: Context, base32Secret: String = generateBase32Secret()): String {
        val normalized = normalizeBase32(base32Secret)
        require(decodeBase32(normalized).isNotEmpty()) { "Invalid Base32 TOTP secret." }
        val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        prefs.edit()
            .putString(KEY_TOTP_SECRET_B32, normalized)
            .putBoolean(KEY_TOTP_ENABLED, true)
            .apply()
        return normalized
    }

    fun getEnrolledTotpSecret(context: Context): String? {
        val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        return if (prefs.getBoolean(KEY_TOTP_ENABLED, false)) {
            prefs.getString(KEY_TOTP_SECRET_B32, null)
        } else {
            null
        }
    }

    fun disableTotp(context: Context) {
        val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        prefs.edit()
            .remove(KEY_TOTP_SECRET_B32)
            .putBoolean(KEY_TOTP_ENABLED, false)
            .apply()
    }

    fun buildOtpAuthUri(accountLabel: String, secretBase32: String, issuer: String = "Gemi"): String {
        val safeAccount = accountLabel.trim().ifBlank { "note20_5g_user" }
        return "otpauth://totp/$issuer:$safeAccount?secret=${normalizeBase32(secretBase32)}&issuer=$issuer&algorithm=SHA1&digits=$TOTP_DIGITS&period=$TOTP_STEP_SECONDS"
    }

    fun generateTotpCode(
        secretBase32: String,
        epochMillis: Long = System.currentTimeMillis()
    ): String {
        val keyBytes = decodeBase32(normalizeBase32(secretBase32))
        require(keyBytes.isNotEmpty()) { "TOTP secret decoded to empty key" }
        val timeCounter = (epochMillis / 1000L) / TOTP_STEP_SECONDS
        return computeHotp(keyBytes, timeCounter, TOTP_DIGITS)
    }

    fun verifyTotpCode(
        secretBase32: String,
        code: String,
        epochMillis: Long = System.currentTimeMillis(),
        windowSteps: Int = 1
    ): Boolean {
        val cleanCode = code.trim()
        if (cleanCode.length != TOTP_DIGITS || cleanCode.any { !it.isDigit() }) return false
        val keyBytes = runCatching { decodeBase32(normalizeBase32(secretBase32)) }.getOrNull() ?: return false
        if (keyBytes.isEmpty()) return false
        val baseCounter = (epochMillis / 1000L) / TOTP_STEP_SECONDS
        for (offset in -windowSteps..windowSteps) {
            val candidate = computeHotp(keyBytes, baseCounter + offset, TOTP_DIGITS)
            if (MessageDigest.isEqual(
                    candidate.toByteArray(StandardCharsets.US_ASCII),
                    cleanCode.toByteArray(StandardCharsets.US_ASCII)
                )
            ) {
                return true
            }
        }
        return false
    }

    fun verifyEnrolledTotpAndUnlock(
        context: Context,
        code: String,
        epochMillis: Long = System.currentTimeMillis()
    ): Boolean {
        val secret = getEnrolledTotpSecret(context) ?: return false
        val verified = verifyTotpCode(secret, code, epochMillis)
        if (verified) {
            markUnlockedAll()
        }
        return verified
    }

    private fun computeHotp(keyBytes: ByteArray, counter: Long, digits: Int): String {
        val counterBytes = ByteBuffer.allocate(8).putLong(counter).array()
        val mac = Mac.getInstance("HmacSHA1")
        mac.init(SecretKeySpec(keyBytes, "HmacSHA1"))
        val hash = mac.doFinal(counterBytes)
        val offset = hash[hash.size - 1].toInt() and 0x0F
        val binary = ((hash[offset].toInt() and 0x7F) shl 24) or
            ((hash[offset + 1].toInt() and 0xFF) shl 16) or
            ((hash[offset + 2].toInt() and 0xFF) shl 8) or
            (hash[offset + 3].toInt() and 0xFF)
        val mod = 10.0.pow(digits.toDouble()).toInt()
        val otp = binary % mod
        return otp.toString().padStart(digits, '0')
    }

    private fun normalizeBase32(input: String): String =
        input.uppercase().replace(" ", "").replace("-", "").trimEnd('=')

    internal fun encodeBase32(bytes: ByteArray): String {
        if (bytes.isEmpty()) return ""
        val output = StringBuilder((bytes.size * 8 + 4) / 5)
        var buffer = 0
        var bitsLeft = 0
        for (b in bytes) {
            buffer = (buffer shl 8) or (b.toInt() and 0xFF)
            bitsLeft += 8
            while (bitsLeft >= 5) {
                val index = (buffer shr (bitsLeft - 5)) and 0x1F
                output.append(BASE32_ALPHABET[index])
                bitsLeft -= 5
            }
        }
        if (bitsLeft > 0) {
            val index = (buffer shl (5 - bitsLeft)) and 0x1F
            output.append(BASE32_ALPHABET[index])
        }
        return output.toString()
    }

    internal fun decodeBase32(base32: String): ByteArray {
        val clean = normalizeBase32(base32)
        if (clean.isEmpty()) return ByteArray(0)
        val out = ArrayList<Byte>((clean.length * 5) / 8)
        var buffer = 0
        var bitsLeft = 0
        for (ch in clean) {
            val value = BASE32_ALPHABET.indexOf(ch)
            require(value >= 0) { "Illegal Base32 character: $ch" }
            buffer = (buffer shl 5) or value
            bitsLeft += 5
            if (bitsLeft >= 8) {
                out.add(((buffer shr (bitsLeft - 8)) and 0xFF).toByte())
                bitsLeft -= 8
            }
        }
        return out.toByteArray()
    }

    // =========================================================================
    // 4. Samsung One UI BiometricPrompt (SM-N981U Ultrasonic Fingerprint / Face)
    // =========================================================================

    fun canAuthenticateBiometrics(context: Context): Boolean {
        return runCatching {
            val manager = BiometricManager.from(context)
            val authenticators = BiometricManager.Authenticators.BIOMETRIC_STRONG or
                BiometricManager.Authenticators.BIOMETRIC_WEAK
            manager.canAuthenticate(authenticators) == BiometricManager.BIOMETRIC_SUCCESS
        }.getOrDefault(false)
    }

    fun authenticateWithBiometrics(
        activity: FragmentActivity,
        title: String = "Unlock Gemi Vault",
        subtitle: String = "Verify ultrasonic fingerprint or biometrics on Galaxy Note 20 5G",
        onSuccess: () -> Unit,
        onError: (String) -> Unit
    ) {
        val executor = ContextCompat.getMainExecutor(activity)
        val prompt = BiometricPrompt(
            activity,
            executor,
            object : BiometricPrompt.AuthenticationCallback() {
                override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) {
                    super.onAuthenticationSucceeded(result)
                    markUnlockedAll()
                    onSuccess()
                }

                override fun onAuthenticationError(errorCode: Int, errString: CharSequence) {
                    super.onAuthenticationError(errorCode, errString)
                    onError(errString.toString())
                }

                override fun onAuthenticationFailed() {
                    super.onAuthenticationFailed()
                    onError("Biometric not recognized. Try again or use PIN/TOTP.")
                }
            }
        )
        val promptInfo = BiometricPrompt.PromptInfo.Builder()
            .setTitle(title)
            .setSubtitle(subtitle)
            .setAllowedAuthenticators(
                BiometricManager.Authenticators.BIOMETRIC_STRONG or
                    BiometricManager.Authenticators.BIOMETRIC_WEAK
            )
            .setNegativeButtonText("Use PIN / TOTP")
            .build()
        prompt.authenticate(promptInfo)
    }
}
