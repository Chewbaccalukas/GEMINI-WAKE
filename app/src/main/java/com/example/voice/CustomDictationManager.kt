package com.example.voice

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import android.util.Log
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.security.KeyStore
import java.security.SecureRandom
import java.util.Locale
import java.util.UUID
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec
import kotlin.math.abs
import kotlin.math.log10
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

private const val CUSTOM_DICTATION_TAG = "CustomDictationManager"

/**
 * Single encrypted acoustic audio pattern sample captured for a custom dictation word/phrase.
 * Raw PCM audio is encrypted on disk with AES-256-GCM; only compact non-reversible acoustic
 * feature vectors and metadata are indexed in the encrypted manifest.
 */
data class TrainedDictationPattern(
    val sampleId: String,
    val encryptedFileName: String,
    val encryptedSizeBytes: Long,
    val durationMs: Long,
    val peakRmsDb: Float,
    val zeroCrossingRate: Float,
    val featureVector: List<Float> = emptyList(),
    val recordedAtMs: Long = System.currentTimeMillis()
)

/**
 * Trained custom dictation vocabulary entry combining user-defined spelling, optional spoken
 * aliases (common misrecognitions), and encrypted local acoustic pattern samples.
 */
data class CustomDictationWord(
    val id: String,
    val wordOrPhrase: String,
    val phoneticAliases: List<String> = emptyList(),
    val confidenceThreshold: Float = CustomDictationManager.DEFAULT_CONFIDENCE_THRESHOLD,
    val patterns: List<TrainedDictationPattern> = emptyList(),
    val centroidVector: List<Float> = emptyList(),
    val isTrained: Boolean = false,
    val trainingConsistencyScore: Float = 0f,
    val trainedAtMs: Long = 0L,
    val isEnabled: Boolean = true,
    val recognitionHitCount: Int = 0,
    val createdAtMs: Long = System.currentTimeMillis(),
    val updatedAtMs: Long = System.currentTimeMillis()
)

data class CustomDictationManifest(
    val schemaVersion: Int = 1,
    val words: List<CustomDictationWord> = emptyList(),
    val updatedAtMs: Long = System.currentTimeMillis()
)

data class CustomDictationStorageStats(
    val totalWords: Int = 0,
    val trainedWords: Int = 0,
    val totalEncryptedPatterns: Int = 0,
    val totalEncryptedBytes: Long = 0L,
    val cipherAlgorithm: String = "AES-256-GCM",
    val keyStoreBacked: Boolean = false,
    val vaultDirectoryPath: String = ""
)

data class CustomDictationMatchResult(
    val wordId: String,
    val wordOrPhrase: String,
    val score: Float,
    val matchSource: String,
    val patternCount: Int
)

data class CustomDictationAdaptResult(
    val rawTranscript: String,
    val adaptedTranscript: String,
    val matchedWords: List<String> = emptyList(),
    val acousticMatch: CustomDictationMatchResult? = null
)

/**
 * Local AES-256-GCM encrypted store and acoustic pattern trainer for custom dictation words.
 *
 * Security design:
 * - Master key is provisioned in `AndroidKeyStore` (`AES/GCM/NoPadding`, 256-bit, random 12-byte IV,
 *   128-bit GCM auth tag). In headless Robolectric JVM tests where `AndroidKeyStore` is absent, falls
 *   back to a randomly generated 256-bit AES key in app-private `MODE_PRIVATE` SharedPreferences.
 * - Both recorded PCM audio patterns (`patterns/<sample>.enc`) and the vocabulary manifest
 *   (`custom_dictation_manifest.enc`) are stored encrypted inside `context.filesDir/custom_dictation_vault`.
 * - Decryption for audio auditioning or acoustic scoring happens strictly in memory; plaintext PCM/WAV
 *   is never persisted in the vault directory.
 */
object CustomDictationManager {

    const val SAMPLE_RATE_HZ = 16000
    const val MAX_SAMPLES_PER_WORD = 5
    const val RECOMMENDED_SAMPLES_FOR_TRAINING = 3
    const val MIN_PCM_BYTES = 1600 // ~50ms at 16kHz 16-bit mono
    const val DEFAULT_CONFIDENCE_THRESHOLD = 0.72f
    const val MIN_CONFIDENCE_THRESHOLD = 0.55f
    const val MAX_CONFIDENCE_THRESHOLD = 0.95f

    private const val VAULT_DIR_NAME = "custom_dictation_vault"
    private const val PATTERNS_SUBDIR_NAME = "patterns"
    private const val MANIFEST_FILE_NAME = "custom_dictation_manifest.enc"

    private const val ANDROID_KEYSTORE_PROVIDER = "AndroidKeyStore"
    private const val KEYSTORE_ALIAS = "gemi_custom_dictation_aes256_master"
    private const val FALLBACK_PREFS_NAME = "custom_dictation_keystore_fallback"
    private const val FALLBACK_KEY_PREF = "aes_256_key_b64"
    private const val AES_GCM_TRANSFORMATION = "AES/GCM/NoPadding"
    private const val GCM_IV_LENGTH_BYTES = 12
    private const val GCM_TAG_BITS = 128
    private const val BLOB_FORMAT_VERSION: Byte = 1

    private const val TEMPORAL_FEATURE_BINS = 16
    private const val TOTAL_FEATURE_DIMS = 20

    val QUICK_SUGGESTION_WORDS: List<Pair<String, String>> = listOf(
        "Gemi" to "jimmy, gemmy, jamie",
        "Tellinor" to "tell in or, tele nor, telinor",
        "S-Pen Telemetry" to "espen telemetry, s pen telemetry",
        "IdeaTab" to "idea tab, ideatab",
        "Note 20 Ultra" to "note twenty, no 20"
    )

    private val secureRandom = SecureRandom()
    private val stateLock = Any()

    private fun encodeManifestJson(manifest: CustomDictationManifest): String {
        val root = JSONObject()
        root.put("schemaVersion", manifest.schemaVersion)
        root.put("updatedAtMs", manifest.updatedAtMs)
        val wordsArray = JSONArray()
        for (word in manifest.words) {
            val wObj = JSONObject()
            wObj.put("id", word.id)
            wObj.put("wordOrPhrase", word.wordOrPhrase)
            wObj.put("phoneticAliases", JSONArray(word.phoneticAliases))
            wObj.put("confidenceThreshold", word.confidenceThreshold.toDouble())
            wObj.put("centroidVector", JSONArray(word.centroidVector.map { it.toDouble() }))
            wObj.put("isTrained", word.isTrained)
            wObj.put("trainingConsistencyScore", word.trainingConsistencyScore.toDouble())
            wObj.put("trainedAtMs", word.trainedAtMs)
            wObj.put("isEnabled", word.isEnabled)
            wObj.put("recognitionHitCount", word.recognitionHitCount)
            wObj.put("createdAtMs", word.createdAtMs)
            wObj.put("updatedAtMs", word.updatedAtMs)
            val patternsArray = JSONArray()
            for (pat in word.patterns) {
                val pObj = JSONObject()
                pObj.put("sampleId", pat.sampleId)
                pObj.put("encryptedFileName", pat.encryptedFileName)
                pObj.put("encryptedSizeBytes", pat.encryptedSizeBytes)
                pObj.put("durationMs", pat.durationMs)
                pObj.put("peakRmsDb", pat.peakRmsDb.toDouble())
                pObj.put("zeroCrossingRate", pat.zeroCrossingRate.toDouble())
                pObj.put("featureVector", JSONArray(pat.featureVector.map { it.toDouble() }))
                pObj.put("recordedAtMs", pat.recordedAtMs)
                patternsArray.put(pObj)
            }
            wObj.put("patterns", patternsArray)
            wordsArray.put(wObj)
        }
        root.put("words", wordsArray)
        return root.toString()
    }

    private fun decodeManifestJson(jsonStr: String): CustomDictationManifest {
        val root = JSONObject(jsonStr)
        val wordsArray = root.optJSONArray("words") ?: JSONArray()
        val words = mutableListOf<CustomDictationWord>()
        for (i in 0 until wordsArray.length()) {
            val wObj = wordsArray.optJSONObject(i) ?: continue
            val aliasesArray = wObj.optJSONArray("phoneticAliases") ?: JSONArray()
            val aliases = buildList {
                for (a in 0 until aliasesArray.length()) {
                    val str = aliasesArray.optString(a).trim()
                    if (str.isNotEmpty()) add(str)
                }
            }
            val centroidArray = wObj.optJSONArray("centroidVector") ?: JSONArray()
            val centroid = buildList {
                for (c in 0 until centroidArray.length()) {
                    add(centroidArray.optDouble(c, 0.0).toFloat())
                }
            }
            val patternsArray = wObj.optJSONArray("patterns") ?: JSONArray()
            val patterns = buildList {
                for (p in 0 until patternsArray.length()) {
                    val pObj = patternsArray.optJSONObject(p) ?: continue
                    val fvArray = pObj.optJSONArray("featureVector") ?: JSONArray()
                    val fv = buildList {
                        for (f in 0 until fvArray.length()) {
                            add(fvArray.optDouble(f, 0.0).toFloat())
                        }
                    }
                    add(
                        TrainedDictationPattern(
                            sampleId = pObj.optString("sampleId"),
                            encryptedFileName = pObj.optString("encryptedFileName"),
                            encryptedSizeBytes = pObj.optLong("encryptedSizeBytes", 0L),
                            durationMs = pObj.optLong("durationMs", 0L),
                            peakRmsDb = pObj.optDouble("peakRmsDb", 0.0).toFloat(),
                            zeroCrossingRate = pObj.optDouble("zeroCrossingRate", 0.0).toFloat(),
                            featureVector = fv,
                            recordedAtMs = pObj.optLong("recordedAtMs", 0L)
                        )
                    )
                }
            }
            words.add(
                CustomDictationWord(
                    id = wObj.optString("id"),
                    wordOrPhrase = wObj.optString("wordOrPhrase"),
                    phoneticAliases = aliases,
                    confidenceThreshold = wObj.optDouble("confidenceThreshold", DEFAULT_CONFIDENCE_THRESHOLD.toDouble()).toFloat(),
                    patterns = patterns,
                    centroidVector = centroid,
                    isTrained = wObj.optBoolean("isTrained", false),
                    trainingConsistencyScore = wObj.optDouble("trainingConsistencyScore", 0.0).toFloat(),
                    trainedAtMs = wObj.optLong("trainedAtMs", 0L),
                    isEnabled = wObj.optBoolean("isEnabled", true),
                    recognitionHitCount = wObj.optInt("recognitionHitCount", 0),
                    createdAtMs = wObj.optLong("createdAtMs", 0L),
                    updatedAtMs = wObj.optLong("updatedAtMs", 0L)
                )
            )
        }
        return CustomDictationManifest(
            schemaVersion = root.optInt("schemaVersion", 1),
            words = words,
            updatedAtMs = root.optLong("updatedAtMs", 0L)
        )
    }

    @Volatile
    private var loadedVaultPath: String? = null

    private val _words = MutableStateFlow<List<CustomDictationWord>>(emptyList())
    val words: StateFlow<List<CustomDictationWord>> = _words.asStateFlow()

    private val _storageStats = MutableStateFlow(CustomDictationStorageStats())
    val storageStats: StateFlow<CustomDictationStorageStats> = _storageStats.asStateFlow()

    private fun vaultDir(context: Context): File {
        val dir = File(context.applicationContext.filesDir, VAULT_DIR_NAME)
        if (!dir.exists()) dir.mkdirs()
        return dir
    }

    private fun patternsDir(context: Context): File {
        val dir = File(vaultDir(context), PATTERNS_SUBDIR_NAME)
        if (!dir.exists()) dir.mkdirs()
        return dir
    }

    private fun manifestFile(context: Context): File = File(vaultDir(context), MANIFEST_FILE_NAME)

    private data class ResolvedMasterKey(
        val key: SecretKey,
        val keyStoreBacked: Boolean
    )

    private fun getOrCreateMasterKey(context: Context): ResolvedMasterKey {
        try {
            val ks = KeyStore.getInstance(ANDROID_KEYSTORE_PROVIDER)
            ks.load(null)
            val existing = ks.getKey(KEYSTORE_ALIAS, null) as? SecretKey
            if (existing != null) {
                return ResolvedMasterKey(existing, keyStoreBacked = true)
            }
            val keyGenerator = KeyGenerator.getInstance(
                KeyProperties.KEY_ALGORITHM_AES,
                ANDROID_KEYSTORE_PROVIDER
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
            return ResolvedMasterKey(keyGenerator.generateKey(), keyStoreBacked = true)
        } catch (t: Throwable) {
            Log.d(
                CUSTOM_DICTATION_TAG,
                "AndroidKeyStore unavailable (${t.javaClass.simpleName}); using app-private AES-256 key"
            )
        }

        val sp = context.applicationContext.getSharedPreferences(
            FALLBACK_PREFS_NAME,
            Context.MODE_PRIVATE
        )
        val storedB64 = sp.getString(FALLBACK_KEY_PREF, null)
        val rawBytes = if (!storedB64.isNullOrBlank()) {
            Base64.decode(storedB64, Base64.NO_WRAP)
        } else {
            ByteArray(32).also { generated ->
                secureRandom.nextBytes(generated)
                sp.edit().putString(
                    FALLBACK_KEY_PREF,
                    Base64.encodeToString(generated, Base64.NO_WRAP)
                ).apply()
            }
        }
        return ResolvedMasterKey(SecretKeySpec(rawBytes, "AES"), keyStoreBacked = false)
    }

    private fun encryptBytes(context: Context, plaintext: ByteArray): Pair<ByteArray, Boolean> {
        val (masterKey, keyStoreBacked) = getOrCreateMasterKey(context)
        val iv = ByteArray(GCM_IV_LENGTH_BYTES).also { secureRandom.nextBytes(it) }
        val cipher = Cipher.getInstance(AES_GCM_TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, masterKey, GCMParameterSpec(GCM_TAG_BITS, iv))
        val ciphertext = cipher.doFinal(plaintext)
        val envelope = ByteArray(1 + iv.size + ciphertext.size)
        envelope[0] = BLOB_FORMAT_VERSION
        System.arraycopy(iv, 0, envelope, 1, iv.size)
        System.arraycopy(ciphertext, 0, envelope, 1 + iv.size, ciphertext.size)
        return envelope to keyStoreBacked
    }

    private fun decryptBytes(context: Context, envelope: ByteArray): ByteArray {
        require(envelope.size > 1 + GCM_IV_LENGTH_BYTES) { "Encrypted blob is corrupted or truncated" }
        require(envelope[0] == BLOB_FORMAT_VERSION) { "Unsupported encrypted blob version: ${envelope[0]}" }
        val iv = envelope.copyOfRange(1, 1 + GCM_IV_LENGTH_BYTES)
        val ciphertext = envelope.copyOfRange(1 + GCM_IV_LENGTH_BYTES, envelope.size)
        val (masterKey, _) = getOrCreateMasterKey(context)
        val cipher = Cipher.getInstance(AES_GCM_TRANSFORMATION)
        cipher.init(Cipher.DECRYPT_MODE, masterKey, GCMParameterSpec(GCM_TAG_BITS, iv))
        return cipher.doFinal(ciphertext)
    }

    fun ensureLoaded(context: Context, forceReload: Boolean = false): List<CustomDictationWord> {
        val appCtx = context.applicationContext
        val dirPath = vaultDir(appCtx).absolutePath
        synchronized(stateLock) {
            if (!forceReload && loadedVaultPath == dirPath) {
                return _words.value
            }
            val manifestF = manifestFile(appCtx)
            val loadedList = if (manifestF.exists() && manifestF.length() > 0L) {
                runCatching {
                    val decryptedJson = decryptBytes(appCtx, manifestF.readBytes())
                        .toString(Charsets.UTF_8)
                    decodeManifestJson(decryptedJson).words
                }.onFailure { err ->
                    Log.e(CUSTOM_DICTATION_TAG, "Failed to decrypt dictation manifest: ${err.message}", err)
                }.getOrDefault(emptyList())
            } else {
                emptyList()
            }
            loadedVaultPath = dirPath
            _words.value = loadedList
            refreshStorageStatsLocked(appCtx, loadedList)
            return loadedList
        }
    }

    private fun persistManifestLocked(context: Context, updatedWords: List<CustomDictationWord>) {
        val manifest = CustomDictationManifest(
            schemaVersion = 1,
            words = updatedWords,
            updatedAtMs = System.currentTimeMillis()
        )
        val jsonBytes = encodeManifestJson(manifest).toByteArray(Charsets.UTF_8)
        val (encryptedEnvelope, keyStoreBacked) = encryptBytes(context, jsonBytes)
        val file = manifestFile(context)
        val tempFile = File(file.parentFile, "${file.name}.tmp")
        tempFile.writeBytes(encryptedEnvelope)
        if (!tempFile.renameTo(file)) {
            file.writeBytes(encryptedEnvelope)
            tempFile.delete()
        }
        _words.value = updatedWords
        refreshStorageStatsLocked(context, updatedWords, keyStoreBacked)
    }

    private fun refreshStorageStatsLocked(
        context: Context,
        wordList: List<CustomDictationWord>,
        keyStoreBackedOverride: Boolean? = null
    ) {
        val dir = vaultDir(context)
        val patDir = patternsDir(context)
        val patternFilesBytes = patDir.listFiles()?.sumOf { it.length() } ?: 0L
        val manifestBytes = manifestFile(context).takeIf { it.exists() }?.length() ?: 0L
        val keyStoreBacked = keyStoreBackedOverride ?: runCatching {
            val ks = KeyStore.getInstance(ANDROID_KEYSTORE_PROVIDER)
            ks.load(null)
            ks.containsAlias(KEYSTORE_ALIAS)
        }.getOrDefault(false)

        _storageStats.value = CustomDictationStorageStats(
            totalWords = wordList.size,
            trainedWords = wordList.count { it.isTrained },
            totalEncryptedPatterns = wordList.sumOf { it.patterns.size },
            totalEncryptedBytes = patternFilesBytes + manifestBytes,
            cipherAlgorithm = "AES-256-GCM",
            keyStoreBacked = keyStoreBacked,
            vaultDirectoryPath = dir.absolutePath
        )
    }

    fun addOrUpdateWord(
        context: Context,
        wordOrPhrase: String,
        aliasesCsvOrList: String = "",
        confidenceThreshold: Float = DEFAULT_CONFIDENCE_THRESHOLD
    ): Result<CustomDictationWord> {
        val cleanWord = wordOrPhrase.trim().replace(Regex("\\s+"), " ")
        if (cleanWord.isBlank()) {
            return Result.failure(IllegalArgumentException("Enter a custom word or phrase first."))
        }
        val parsedAliases = aliasesCsvOrList
            .split(',', ';', '\n')
            .map { it.trim().replace(Regex("\\s+"), " ") }
            .filter { it.isNotBlank() && !it.equals(cleanWord, ignoreCase = true) }
            .distinctBy { it.lowercase(Locale.US) }

        val appCtx = context.applicationContext
        synchronized(stateLock) {
            val current = ensureLoaded(appCtx).toMutableList()
            val existingIdx = current.indexOfFirst {
                it.wordOrPhrase.equals(cleanWord, ignoreCase = true)
            }
            val now = System.currentTimeMillis()
            val savedWord = if (existingIdx >= 0) {
                val existing = current[existingIdx]
                val mergedAliases = (existing.phoneticAliases + parsedAliases)
                    .distinctBy { it.lowercase(Locale.US) }
                existing.copy(
                    wordOrPhrase = cleanWord,
                    phoneticAliases = mergedAliases,
                    confidenceThreshold = confidenceThreshold.coerceIn(
                        MIN_CONFIDENCE_THRESHOLD,
                        MAX_CONFIDENCE_THRESHOLD
                    ),
                    updatedAtMs = now
                ).also { current[existingIdx] = it }
            } else {
                CustomDictationWord(
                    id = "cdw_${UUID.randomUUID().toString().take(8)}",
                    wordOrPhrase = cleanWord,
                    phoneticAliases = parsedAliases,
                    confidenceThreshold = confidenceThreshold.coerceIn(
                        MIN_CONFIDENCE_THRESHOLD,
                        MAX_CONFIDENCE_THRESHOLD
                    ),
                    createdAtMs = now,
                    updatedAtMs = now
                ).also { current.add(0, it) }
            }
            persistManifestLocked(appCtx, current)
            return Result.success(savedWord)
        }
    }

    fun updateWordSettings(
        context: Context,
        wordId: String,
        aliasesCsv: String? = null,
        confidenceThreshold: Float? = null,
        isEnabled: Boolean? = null
    ): CustomDictationWord? {
        val appCtx = context.applicationContext
        synchronized(stateLock) {
            val current = ensureLoaded(appCtx).toMutableList()
            val idx = current.indexOfFirst { it.id == wordId }
            if (idx < 0) return null
            val existing = current[idx]
            val updatedAliases = aliasesCsv?.let { raw ->
                raw.split(',', ';', '\n')
                    .map { it.trim().replace(Regex("\\s+"), " ") }
                    .filter { it.isNotBlank() && !it.equals(existing.wordOrPhrase, ignoreCase = true) }
                    .distinctBy { it.lowercase(Locale.US) }
            } ?: existing.phoneticAliases
            val updated = existing.copy(
                phoneticAliases = updatedAliases,
                confidenceThreshold = (confidenceThreshold ?: existing.confidenceThreshold)
                    .coerceIn(MIN_CONFIDENCE_THRESHOLD, MAX_CONFIDENCE_THRESHOLD),
                isEnabled = isEnabled ?: existing.isEnabled,
                updatedAtMs = System.currentTimeMillis()
            )
            current[idx] = updated
            persistManifestLocked(appCtx, current)
            return updated
        }
    }

    /**
     * Encrypts [rawAudioBytes] (raw 16kHz 16-bit LE PCM or RIFF/WAV) directly into AES-256-GCM
     * storage for [wordId] and extracts its acoustic feature vector for training and matching.
     */
    fun recordEncryptedPattern(
        context: Context,
        wordId: String,
        rawAudioBytes: ByteArray
    ): Result<TrainedDictationPattern> {
        val rawPcm = WakeWordManager.extractPcmFromWavOrRaw(rawAudioBytes)
        if (rawPcm.size < MIN_PCM_BYTES) {
            return Result.failure(
                IllegalArgumentException("Recording too short — speak clearly for at least 0.3 seconds.")
            )
        }
        val appCtx = context.applicationContext
        synchronized(stateLock) {
            val current = ensureLoaded(appCtx).toMutableList()
            val idx = current.indexOfFirst { it.id == wordId }
            if (idx < 0) {
                return Result.failure(IllegalArgumentException("Custom dictation word not found."))
            }
            val word = current[idx]
            val sampleId = "pat_${System.currentTimeMillis()}_${UUID.randomUUID().toString().take(6)}"
            val encFileName = "pattern_${word.id}_${sampleId}.enc"
            val encFile = File(patternsDir(appCtx), encFileName)
            val (encryptedBlob, keyStoreBacked) = encryptBytes(appCtx, rawPcm)
            encFile.writeBytes(encryptedBlob)

            val featureVector = extractAcousticFeatureVector(rawPcm)
            val durationMs = computeDurationMs(rawPcm, SAMPLE_RATE_HZ)
            val peakRmsDb = computePeakRmsDb(rawPcm)
            val zcr = computeZeroCrossingRate(rawPcm)

            val pattern = TrainedDictationPattern(
                sampleId = sampleId,
                encryptedFileName = encFileName,
                encryptedSizeBytes = encryptedBlob.size.toLong(),
                durationMs = durationMs,
                peakRmsDb = peakRmsDb,
                zeroCrossingRate = zcr,
                featureVector = featureVector,
                recordedAtMs = System.currentTimeMillis()
            )

            val updatedPatterns = (word.patterns + pattern).let { list ->
                if (list.size > MAX_SAMPLES_PER_WORD) {
                    val dropped = list.first()
                    File(patternsDir(appCtx), dropped.encryptedFileName).delete()
                    list.drop(1)
                } else {
                    list
                }
            }
            val newCentroid = computeCentroidVector(updatedPatterns.map { it.featureVector })
            val consistency = computeTrainingConsistency(updatedPatterns.map { it.featureVector }, newCentroid)
            val now = System.currentTimeMillis()
            current[idx] = word.copy(
                patterns = updatedPatterns,
                centroidVector = newCentroid,
                isTrained = updatedPatterns.isNotEmpty(),
                trainingConsistencyScore = consistency,
                trainedAtMs = now,
                updatedAtMs = now
            )
            persistManifestLocked(appCtx, current)
            refreshStorageStatsLocked(appCtx, current, keyStoreBacked)
            return Result.success(pattern)
        }
    }

    /**
     * Verifies AES-GCM integrity across all encrypted audio pattern blobs for [wordId] and calibrates
     * the normalized acoustic centroid template stored in the encrypted manifest.
     */
    fun trainWordModel(context: Context, wordId: String): Result<CustomDictationWord> {
        val appCtx = context.applicationContext
        synchronized(stateLock) {
            val current = ensureLoaded(appCtx).toMutableList()
            val idx = current.indexOfFirst { it.id == wordId }
            if (idx < 0) {
                return Result.failure(IllegalArgumentException("Custom dictation word not found."))
            }
            val word = current[idx]
            if (word.patterns.isEmpty()) {
                return Result.failure(IllegalStateException("Record at least 1 voice sample before training."))
            }
            val verifiedPatterns = mutableListOf<TrainedDictationPattern>()
            for (pattern in word.patterns) {
                val encFile = File(patternsDir(appCtx), pattern.encryptedFileName)
                if (!encFile.exists()) {
                    return Result.failure(IllegalStateException("Encrypted pattern file missing: ${pattern.encryptedFileName}"))
                }
                val decryptedPcm = runCatching { decryptBytes(appCtx, encFile.readBytes()) }.getOrElse { err ->
                    return Result.failure(SecurityException("AES-GCM verification failed for ${pattern.sampleId}: ${err.message}"))
                }
                val refreshedFeatures = extractAcousticFeatureVector(decryptedPcm)
                verifiedPatterns.add(
                    pattern.copy(
                        featureVector = refreshedFeatures,
                        durationMs = computeDurationMs(decryptedPcm, SAMPLE_RATE_HZ),
                        peakRmsDb = computePeakRmsDb(decryptedPcm),
                        zeroCrossingRate = computeZeroCrossingRate(decryptedPcm)
                    )
                )
            }
            val centroid = computeCentroidVector(verifiedPatterns.map { it.featureVector })
            val consistency = computeTrainingConsistency(verifiedPatterns.map { it.featureVector }, centroid)
            val now = System.currentTimeMillis()
            val trainedWord = word.copy(
                patterns = verifiedPatterns,
                centroidVector = centroid,
                isTrained = true,
                trainingConsistencyScore = consistency,
                trainedAtMs = now,
                updatedAtMs = now
            )
            current[idx] = trainedWord
            persistManifestLocked(appCtx, current)
            return Result.success(trainedWord)
        }
    }

    /**
     * Decrypts a recorded pattern strictly in memory for live AudioTrack auditioning.
     * Never writes plaintext audio to disk.
     */
    fun decryptPatternPcmInMemory(
        context: Context,
        pattern: TrainedDictationPattern
    ): Result<ByteArray> {
        val appCtx = context.applicationContext
        val encFile = File(patternsDir(appCtx), pattern.encryptedFileName)
        if (!encFile.exists()) {
            return Result.failure(IllegalStateException("Encrypted audio pattern not found on disk."))
        }
        return runCatching { decryptBytes(appCtx, encFile.readBytes()) }
    }

    fun deletePattern(context: Context, wordId: String, sampleId: String): Boolean {
        val appCtx = context.applicationContext
        synchronized(stateLock) {
            val current = ensureLoaded(appCtx).toMutableList()
            val idx = current.indexOfFirst { it.id == wordId }
            if (idx < 0) return false
            val word = current[idx]
            val target = word.patterns.firstOrNull { it.sampleId == sampleId } ?: return false
            File(patternsDir(appCtx), target.encryptedFileName).delete()
            val remaining = word.patterns.filterNot { it.sampleId == sampleId }
            val centroid = computeCentroidVector(remaining.map { it.featureVector })
            val consistency = computeTrainingConsistency(remaining.map { it.featureVector }, centroid)
            current[idx] = word.copy(
                patterns = remaining,
                centroidVector = centroid,
                isTrained = remaining.isNotEmpty(),
                trainingConsistencyScore = consistency,
                updatedAtMs = System.currentTimeMillis()
            )
            persistManifestLocked(appCtx, current)
            return true
        }
    }

    fun deleteWord(context: Context, wordId: String): Boolean {
        val appCtx = context.applicationContext
        synchronized(stateLock) {
            val current = ensureLoaded(appCtx).toMutableList()
            val target = current.firstOrNull { it.id == wordId } ?: return false
            target.patterns.forEach { pattern ->
                File(patternsDir(appCtx), pattern.encryptedFileName).delete()
            }
            val updated = current.filterNot { it.id == wordId }
            persistManifestLocked(appCtx, updated)
            return true
        }
    }

    fun wipeAllEncryptedPatterns(context: Context) {
        val appCtx = context.applicationContext
        synchronized(stateLock) {
            patternsDir(appCtx).listFiles()?.forEach { it.delete() }
            manifestFile(appCtx).delete()
            loadedVaultPath = vaultDir(appCtx).absolutePath
            _words.value = emptyList()
            refreshStorageStatsLocked(appCtx, emptyList())
        }
    }

    /**
     * Scores raw 16kHz 16-bit mono PCM audio against all enabled trained custom dictation patterns.
     */
    fun recognizeAudioPcm(
        context: Context,
        rawAudioBytes: ByteArray
    ): CustomDictationMatchResult? {
        val rawPcm = WakeWordManager.extractPcmFromWavOrRaw(rawAudioBytes)
        if (rawPcm.size < MIN_PCM_BYTES) return null
        val candidateVector = extractAcousticFeatureVector(rawPcm)
        if (candidateVector.isEmpty()) return null
        val candidateDurationMs = computeDurationMs(rawPcm, SAMPLE_RATE_HZ)

        val candidates = ensureLoaded(context).filter { it.isEnabled && it.isTrained && it.patterns.isNotEmpty() }
        var bestMatch: CustomDictationMatchResult? = null
        for (word in candidates) {
            val centroidScore = if (word.centroidVector.isNotEmpty()) {
                cosineSimilarity(candidateVector, word.centroidVector)
            } else {
                0f
            }
            val bestSampleScore = word.patterns.maxOfOrNull { pat ->
                val sim = cosineSimilarity(candidateVector, pat.featureVector)
                val durRatio = if (pat.durationMs > 0 && candidateDurationMs > 0) {
                    val minD = min(pat.durationMs, candidateDurationMs).toFloat()
                    val maxD = max(pat.durationMs, candidateDurationMs).toFloat()
                    (minD / maxD).coerceIn(0f, 1f)
                } else {
                    1f
                }
                (sim * 0.85f) + (durRatio * 0.15f)
            } ?: 0f

            val combinedScore = maxOf(centroidScore, bestSampleScore)
            if (combinedScore >= word.confidenceThreshold &&
                (bestMatch == null || combinedScore > bestMatch.score)
            ) {
                bestMatch = CustomDictationMatchResult(
                    wordId = word.id,
                    wordOrPhrase = word.wordOrPhrase,
                    score = combinedScore,
                    matchSource = "acoustic_pattern",
                    patternCount = word.patterns.size
                )
            }
        }
        return bestMatch
    }

    /**
     * Applies trained custom dictation words, phonetic aliases, fuzzy phonetic similarity, and
     * optional acoustic pattern matching onto a raw dictation transcript.
     */
    fun adaptDictationTranscript(
        context: Context,
        rawTranscript: String,
        audioPcmOpt: ByteArray? = null,
        incrementHitCounts: Boolean = true
    ): CustomDictationAdaptResult {
        val trimmed = rawTranscript.trim()
        val trainedWords = ensureLoaded(context).filter { it.isEnabled && it.isTrained }
        val acousticMatch = audioPcmOpt?.let { recognizeAudioPcm(context, it) }

        if (trainedWords.isEmpty()) {
            return CustomDictationAdaptResult(
                rawTranscript = rawTranscript,
                adaptedTranscript = trimmed,
                matchedWords = emptyList(),
                acousticMatch = acousticMatch
            )
        }

        if (trimmed.isBlank()) {
            if (acousticMatch != null) {
                if (incrementHitCounts) recordHitCounts(context, setOf(acousticMatch.wordId))
                return CustomDictationAdaptResult(
                    rawTranscript = rawTranscript,
                    adaptedTranscript = acousticMatch.wordOrPhrase,
                    matchedWords = listOf(acousticMatch.wordOrPhrase),
                    acousticMatch = acousticMatch
                )
            }
            return CustomDictationAdaptResult(rawTranscript, "", emptyList(), null)
        }

        var working = trimmed
        val matchedLabels = linkedSetOf<String>()
        val matchedIds = linkedSetOf<String>()

        for (word in trainedWords) {
            val target = word.wordOrPhrase
            var wordMatched = false

            // 1. Replace explicit phonetic aliases (boundary-aware, case-insensitive)
            for (alias in word.phoneticAliases.sortedByDescending { it.length }) {
                val cleanAlias = alias.trim()
                if (cleanAlias.isBlank()) continue
                val regex = Regex("(?i)(?<![\\p{L}\\p{N}])${Regex.escape(cleanAlias)}(?![\\p{L}\\p{N}])")
                if (regex.containsMatchIn(working)) {
                    working = regex.replace(working, Regex.escapeReplacement(target))
                    wordMatched = true
                }
            }

            // 2. Canonical casing check for exact case-insensitive matches of the trained phrase
            val exactRegex = Regex("(?i)(?<![\\p{L}\\p{N}])${Regex.escape(target)}(?![\\p{L}\\p{N}])")
            if (exactRegex.containsMatchIn(working)) {
                working = exactRegex.replace(working, Regex.escapeReplacement(target))
                wordMatched = true
            }

            // 3. Fuzzy token n-gram correction when no exact/alias match triggered
            if (!wordMatched) {
                val targetTokenCount = target.split(Regex("\\s+")).filter { it.isNotBlank() }.size.coerceAtLeast(1)
                val acousticBoost = if (acousticMatch?.wordId == word.id) 0.14f else 0f
                val effectiveThreshold = (word.confidenceThreshold - acousticBoost).coerceAtLeast(0.58f)
                val replaced = replaceBestFuzzyNGram(
                    sentence = working,
                    targetPhrase = target,
                    tokenWindowSize = targetTokenCount,
                    minSimilarity = effectiveThreshold
                )
                if (replaced != null) {
                    working = replaced
                    wordMatched = true
                }
            }

            if (wordMatched) {
                matchedLabels.add(target)
                matchedIds.add(word.id)
            }
        }

        // If acoustic pattern strongly matched a single-utterance dictation word that STT misheard completely
        if (matchedLabels.isEmpty() && acousticMatch != null &&
            working.split(Regex("\\s+")).size <= 3 &&
            acousticMatch.score >= 0.80f
        ) {
            working = acousticMatch.wordOrPhrase
            matchedLabels.add(acousticMatch.wordOrPhrase)
            matchedIds.add(acousticMatch.wordId)
        }

        if (incrementHitCounts && matchedIds.isNotEmpty()) {
            recordHitCounts(context, matchedIds)
        }

        return CustomDictationAdaptResult(
            rawTranscript = rawTranscript,
            adaptedTranscript = working,
            matchedWords = matchedLabels.toList(),
            acousticMatch = acousticMatch
        )
    }

    private fun recordHitCounts(context: Context, wordIds: Set<String>) {
        if (wordIds.isEmpty()) return
        val appCtx = context.applicationContext
        synchronized(stateLock) {
            val current = ensureLoaded(appCtx).toMutableList()
            var changed = false
            for (i in current.indices) {
                if (current[i].id in wordIds) {
                    current[i] = current[i].copy(
                        recognitionHitCount = current[i].recognitionHitCount + 1,
                        updatedAtMs = System.currentTimeMillis()
                    )
                    changed = true
                }
            }
            if (changed) {
                persistManifestLocked(appCtx, current)
            }
        }
    }

    private fun replaceBestFuzzyNGram(
        sentence: String,
        targetPhrase: String,
        tokenWindowSize: Int,
        minSimilarity: Float
    ): String? {
        val wordMatches = Regex("[\\p{L}\\p{N}'-]+").findAll(sentence).toList()
        if (wordMatches.size < tokenWindowSize) return null
        val normalizedTarget = targetPhrase.lowercase(Locale.US).replace(Regex("[^a-z0-9]"), "")
        if (normalizedTarget.length < 3) return null

        var bestStart = -1
        var bestEnd = -1
        var bestSim = 0f

        for (i in 0..(wordMatches.size - tokenWindowSize)) {
            val first = wordMatches[i]
            val last = wordMatches[i + tokenWindowSize - 1]
            val slice = sentence.substring(first.range.first, last.range.last + 1)
            val normalizedSlice = slice.lowercase(Locale.US).replace(Regex("[^a-z0-9]"), "")
            if (normalizedSlice.isBlank()) continue
            val sim = phoneticAndEditSimilarity(normalizedSlice, normalizedTarget)
            if (sim >= minSimilarity && sim > bestSim) {
                bestSim = sim
                bestStart = first.range.first
                bestEnd = last.range.last + 1
            }
        }

        if (bestStart >= 0 && bestEnd > bestStart) {
            return sentence.substring(0, bestStart) + targetPhrase + sentence.substring(bestEnd)
        }
        return null
    }

    fun phoneticAndEditSimilarity(a: String, b: String): Float {
        if (a == b) return 1f
        val maxLen = max(a.length, b.length)
        if (maxLen == 0) return 0f
        val dist = levenshteinDistance(a, b)
        val charSim = (1f - (dist.toFloat() / maxLen.toFloat())).coerceIn(0f, 1f)
        val skA = consonantSkeleton(a)
        val skB = consonantSkeleton(b)
        val skMax = max(skA.length, skB.length)
        val skeletonSim = if (skMax > 0) {
            (1f - (levenshteinDistance(skA, skB).toFloat() / skMax.toFloat())).coerceIn(0f, 1f)
        } else {
            charSim
        }
        return (charSim * 0.6f) + (skeletonSim * 0.4f)
    }

    private fun consonantSkeleton(input: String): String {
        if (input.isEmpty()) return ""
        val folded = input.lowercase(Locale.US)
            .replace("ph", "f")
            .replace("ck", "k")
            .replace("qu", "k")
            .replace('c', 'k')
            .replace('z', 's')
            .replace('j', 'g')
        return buildString {
            var prev = '\u0000'
            folded.forEachIndexed { idx, ch ->
                val keep = idx == 0 || ch !in setOf('a', 'e', 'i', 'o', 'u', 'y', 'h', 'w')
                if (keep && ch != prev) {
                    append(ch)
                    prev = ch
                }
            }
        }
    }

    private fun levenshteinDistance(a: String, b: String): Int {
        val m = a.length
        val n = b.length
        if (m == 0) return n
        if (n == 0) return m
        var prev = IntArray(n + 1) { it }
        var curr = IntArray(n + 1)
        for (i in 1..m) {
            curr[0] = i
            for (j in 1..n) {
                val cost = if (a[i - 1] == b[j - 1]) 0 else 1
                curr[j] = minOf(
                    curr[j - 1] + 1,
                    prev[j] + 1,
                    prev[j - 1] + cost
                )
            }
            val tmp = prev
            prev = curr
            curr = tmp
        }
        return prev[n]
    }

    /**
     * Extracts a compact 20-dimensional L2-normalized acoustic envelope & ZCR feature vector from
     * 16kHz 16-bit Little-Endian mono PCM audio (16 temporal log-RMS bins + 4 spectral/ZCR band ratios).
     */
    fun extractAcousticFeatureVector(pcm16LeBytes: ByteArray): List<Float> {
        val sampleCount = pcm16LeBytes.size / 2
        if (sampleCount <= 0) return List(TOTAL_FEATURE_DIMS) { 0f }

        val samples = FloatArray(sampleCount)
        var peak = 0f
        var i = 0
        var sIdx = 0
        while (i + 1 < pcm16LeBytes.size && sIdx < sampleCount) {
            val low = pcm16LeBytes[i].toInt() and 0xFF
            val high = pcm16LeBytes[i + 1].toInt()
            val sample = ((high shl 8) or low).toShort().toFloat() / 32768f
            samples[sIdx] = sample
            val absVal = abs(sample)
            if (absVal > peak) peak = absVal
            i += 2
            sIdx++
        }

        // Trim leading/trailing near-silence frames to stabilize alignment across takes
        val trimGate = maxOf(peak * 0.08f, 0.004f)
        var startIdx = 0
        while (startIdx < sampleCount - 1 && abs(samples[startIdx]) < trimGate) {
            startIdx++
        }
        var endIdx = sampleCount - 1
        while (endIdx > startIdx + 1 && abs(samples[endIdx]) < trimGate) {
            endIdx--
        }
        val activeLen = (endIdx - startIdx + 1).coerceAtLeast(1)
        val effectiveStart = if (activeLen >= 64) startIdx else 0
        val effectiveLen = if (activeLen >= 64) activeLen else sampleCount

        val features = FloatArray(TOTAL_FEATURE_DIMS)
        val quarterBandZcr = FloatArray(4)
        val quarterSize = (effectiveLen / 4).coerceAtLeast(1)

        for (bin in 0 until TEMPORAL_FEATURE_BINS) {
            val bStart = effectiveStart + (bin * effectiveLen) / TEMPORAL_FEATURE_BINS
            val bEnd = (effectiveStart + ((bin + 1) * effectiveLen) / TEMPORAL_FEATURE_BINS)
                .coerceAtLeast(bStart + 1)
                .coerceAtMost(effectiveStart + effectiveLen)
            var sumSq = 0.0
            var count = 0
            for (k in bStart until bEnd) {
                val v = samples[k].toDouble()
                sumSq += v * v
                count++
            }
            val rms = if (count > 0) sqrt(sumSq / count).toFloat() else 0f
            features[bin] = ln(1f + rms * 24f)
        }

        for (q in 0 until 4) {
            val qStart = effectiveStart + q * quarterSize
            val qEnd = if (q == 3) effectiveStart + effectiveLen else (qStart + quarterSize).coerceAtMost(effectiveStart + effectiveLen)
            var crossings = 0
            var prev = if (qStart < sampleCount) samples[qStart] else 0f
            for (k in (qStart + 1) until qEnd) {
                val cur = samples[k]
                if ((prev >= 0f && cur < 0f) || (prev < 0f && cur >= 0f)) {
                    crossings++
                }
                prev = cur
            }
            val span = (qEnd - qStart - 1).coerceAtLeast(1)
            quarterBandZcr[q] = (crossings.toFloat() / span.toFloat()) * 2.5f
            features[TEMPORAL_FEATURE_BINS + q] = quarterBandZcr[q]
        }

        return l2Normalize(features.toList())
    }

    fun computeDurationMs(pcm16LeBytes: ByteArray, sampleRateHz: Int = SAMPLE_RATE_HZ): Long {
        val bytesPerMs = ((sampleRateHz * 2) / 1000).coerceAtLeast(1)
        return (pcm16LeBytes.size / bytesPerMs).toLong().coerceAtLeast(1L)
    }

    fun computePeakRmsDb(pcm16LeBytes: ByteArray): Float {
        if (pcm16LeBytes.size < 2) return 0f
        var sumSq = 0.0
        var count = 0
        var i = 0
        while (i + 1 < pcm16LeBytes.size) {
            val low = pcm16LeBytes[i].toInt() and 0xFF
            val high = pcm16LeBytes[i + 1].toInt()
            val sample = ((high shl 8) or low).toShort().toDouble()
            sumSq += sample * sample
            count++
            i += 2
        }
        if (count == 0) return 0f
        val rms = sqrt(sumSq / count)
        return if (rms > 1.0) {
            (20.0 * log10(rms / 32768.0) + 90.0).toFloat().coerceIn(0f, 90f)
        } else {
            0f
        }
    }

    fun computeZeroCrossingRate(pcm16LeBytes: ByteArray): Float {
        val sampleCount = pcm16LeBytes.size / 2
        if (sampleCount < 2) return 0f
        var crossings = 0
        var prev = ((pcm16LeBytes[1].toInt() shl 8) or (pcm16LeBytes[0].toInt() and 0xFF)).toShort().toInt()
        var i = 2
        while (i + 1 < pcm16LeBytes.size) {
            val cur = ((pcm16LeBytes[i + 1].toInt() shl 8) or (pcm16LeBytes[i].toInt() and 0xFF)).toShort().toInt()
            if ((prev >= 0 && cur < 0) || (prev < 0 && cur >= 0)) crossings++
            prev = cur
            i += 2
        }
        return crossings.toFloat() / (sampleCount - 1).toFloat()
    }

    fun cosineSimilarity(a: List<Float>, b: List<Float>): Float {
        if (a.isEmpty() || b.isEmpty() || a.size != b.size) return 0f
        var dot = 0.0
        var normA = 0.0
        var normB = 0.0
        for (i in a.indices) {
            val av = a[i].toDouble()
            val bv = b[i].toDouble()
            dot += av * bv
            normA += av * av
            normB += bv * bv
        }
        val denom = sqrt(normA) * sqrt(normB)
        return if (denom > 1e-9) (dot / denom).toFloat().coerceIn(0f, 1f) else 0f
    }

    private fun computeCentroidVector(vectors: List<List<Float>>): List<Float> {
        val valid = vectors.filter { it.size == TOTAL_FEATURE_DIMS }
        if (valid.isEmpty()) return emptyList()
        val sum = FloatArray(TOTAL_FEATURE_DIMS)
        for (vec in valid) {
            for (i in 0 until TOTAL_FEATURE_DIMS) {
                sum[i] += vec[i]
            }
        }
        return l2Normalize(sum.map { it / valid.size.toFloat() })
    }

    private fun computeTrainingConsistency(
        vectors: List<List<Float>>,
        centroid: List<Float>
    ): Float {
        if (vectors.isEmpty() || centroid.isEmpty()) return 0f
        if (vectors.size == 1) return 0.90f
        val avg = vectors.map { cosineSimilarity(it, centroid) }.average().toFloat()
        return avg.coerceIn(0f, 1f)
    }

    private fun l2Normalize(vec: List<Float>): List<Float> {
        var sumSq = 0.0
        for (v in vec) sumSq += v.toDouble() * v.toDouble()
        val norm = sqrt(sumSq)
        if (norm <= 1e-9) return vec
        return vec.map { (it / norm).toFloat() }
    }
}
