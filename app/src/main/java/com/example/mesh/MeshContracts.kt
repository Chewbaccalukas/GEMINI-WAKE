package com.example.mesh

import com.example.BuildConfig
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import java.util.Locale
import java.util.UUID

object MeshContracts {
    const val PERMISSION_MESH_IPC = "com.aistudio.obsidianquill.permission.MESH_IPC"
    const val ACTION_MESH_ENVELOPE = "com.aistudio.obsidianquill.action.MESH_ENVELOPE"
    const val ACTION_MESH_RESULT = "com.aistudio.obsidianquill.action.MESH_RESULT"

    const val PACKAGE_GEMI_WAKE = "com.aistudio.geminiwake.vztrkq"
    const val PACKAGE_OBSIDIAN_QUILL = "com.aistudio.obsidianquill"
    const val PACKAGE_TELLINOR = "com.aistudio.voxbridge.nqxrvk"

    const val MIME_MESH_BLOCK_JSON = "application/vnd.obsidianquill.block+json"
    const val SCHEME_OBSIDIAN_QUILL = "obsidianquill"
    const val SCHEME_GEMI_WAKE = "gemiwake"
    const val HOST_MESH = "mesh"
    const val MESH_HANDOFF_DIR = "mesh_handoff"

    fun isSupportedMeshDeepLinkScheme(scheme: String?): Boolean {
        return scheme.equals(SCHEME_OBSIDIAN_QUILL, ignoreCase = true) ||
            scheme.equals(SCHEME_GEMI_WAKE, ignoreCase = true)
    }

    const val INLINE_ENVELOPE_MAX_BYTES = 65_536

    const val EXTRA_MESH_ENVELOPE_JSON = "EXTRA_MESH_ENVELOPE_JSON"
    const val EXTRA_ENVELOPE_URI = "EXTRA_ENVELOPE_URI"

    const val EXTRA_RESULT_STATUS = "EXTRA_RESULT_STATUS"
    const val EXTRA_RESULT_TASK_ID = "EXTRA_RESULT_TASK_ID"
    const val EXTRA_RESULT_DOCUMENT_ID = "EXTRA_RESULT_DOCUMENT_ID"
    const val EXTRA_RESULT_BLOCK_ID = "EXTRA_RESULT_BLOCK_ID"
    const val EXTRA_RESULT_CORRELATION_ID = "EXTRA_RESULT_CORRELATION_ID"
    const val EXTRA_RESULT_WORKSPACE_ID = "EXTRA_RESULT_WORKSPACE_ID"
}

enum class MeshCommandType {
    STAGE_PROPOSAL,
    ENQUEUE_TASK,
    CONTEXT_HANDOFF;

    companion object {
        fun fromName(raw: String?): MeshCommandType {
            val clean = raw?.trim()?.uppercase(Locale.US) ?: return STAGE_PROPOSAL
            return entries.firstOrNull { it.name == clean } ?: STAGE_PROPOSAL
        }
    }
}

enum class MeshNodeRole {
    CAPTURE_NODE,
    VOICE_BRIDGE,
    EDITOR_NODE,
    MOBILE_COMPANION;

    companion object {
        fun fromName(raw: String?): MeshNodeRole {
            val clean = raw?.trim()?.uppercase(Locale.US) ?: return CAPTURE_NODE
            return entries.firstOrNull { it.name == clean } ?: CAPTURE_NODE
        }
    }
}

enum class MeshTaskStatus {
    PENDING,
    CLAIMED,
    STAGED,
    APPLIED,
    FAILED,
    REJECTED;

    companion object {
        fun fromName(raw: String?): MeshTaskStatus {
            val clean = raw?.trim()?.uppercase(Locale.US) ?: return PENDING
            return entries.firstOrNull { it.name == clean } ?: PENDING
        }
    }
}

data class MeshEnvelope(
    val envelopeId: String = "env_${UUID.randomUUID().toString().take(12)}",
    val correlationId: String = "corr_${UUID.randomUUID().toString().take(12)}",
    val commandType: MeshCommandType = MeshCommandType.STAGE_PROPOSAL,
    val sourcePackage: String = BuildConfig.APPLICATION_ID,
    val sourceNodeRole: MeshNodeRole = MeshNodeRole.CAPTURE_NODE,
    val targetPackage: String = MeshContracts.PACKAGE_OBSIDIAN_QUILL,
    val hardwareKey: String = "GENERAL_ANDROID",
    val workspaceId: String = "",
    val title: String = "",
    val body: String = "",
    val commandPrefix: String = "",
    val documentId: String? = null,
    val blockId: String? = null,
    val chatId: Long? = null,
    val createdAtMs: Long = System.currentTimeMillis(),
    val payloadJson: String = "{}"
) {
    fun toJsonString(): String {
        val root = buildJsonObject {
            put("schemaVersion", 1)
            put("envelopeId", envelopeId)
            put("correlationId", correlationId)
            put("commandType", commandType.name)
            put("sourcePackage", sourcePackage)
            put("sourceNodeRole", sourceNodeRole.name)
            put("targetPackage", targetPackage)
            put("hardwareKey", hardwareKey)
            put("workspaceId", workspaceId)
            put("title", title)
            put("body", body)
            put("commandPrefix", commandPrefix)
            if (!documentId.isNullOrBlank()) put("documentId", documentId)
            if (!blockId.isNullOrBlank()) put("blockId", blockId)
            if (chatId != null && chatId > 0L) put("chatId", chatId)
            put("createdAtMs", createdAtMs)
            put("payloadJson", payloadJson)
        }
        return root.toString()
    }

    companion object {
        private val jsonParser = Json { ignoreUnknownKeys = true }

        fun fromJsonString(raw: String?): MeshEnvelope? {
            if (raw.isNullOrBlank()) return null
            return runCatching {
                val obj = jsonParser.parseToJsonElement(raw).jsonObject
                fun str(key: String): String? = obj[key]?.jsonPrimitive?.contentOrNull
                val chatVal = obj["chatId"]?.jsonPrimitive?.longOrNull
                val createdVal = obj["createdAtMs"]?.jsonPrimitive?.longOrNull ?: System.currentTimeMillis()
                MeshEnvelope(
                    envelopeId = str("envelopeId")?.takeIf { it.isNotBlank() }
                        ?: "env_${UUID.randomUUID().toString().take(12)}",
                    correlationId = str("correlationId")?.takeIf { it.isNotBlank() }
                        ?: "corr_${UUID.randomUUID().toString().take(12)}",
                    commandType = MeshCommandType.fromName(str("commandType")),
                    sourcePackage = str("sourcePackage")?.takeIf { it.isNotBlank() }
                        ?: MeshContracts.PACKAGE_GEMI_WAKE,
                    sourceNodeRole = MeshNodeRole.fromName(str("sourceNodeRole")),
                    targetPackage = str("targetPackage")?.takeIf { it.isNotBlank() }
                        ?: MeshContracts.PACKAGE_OBSIDIAN_QUILL,
                    hardwareKey = str("hardwareKey")?.takeIf { it.isNotBlank() } ?: "GENERAL_ANDROID",
                    workspaceId = str("workspaceId").orEmpty(),
                    title = str("title").orEmpty(),
                    body = str("body").orEmpty(),
                    commandPrefix = str("commandPrefix").orEmpty(),
                    documentId = str("documentId")?.takeIf { it.isNotBlank() },
                    blockId = str("blockId")?.takeIf { it.isNotBlank() },
                    chatId = chatVal?.takeIf { it > 0L },
                    createdAtMs = createdVal,
                    payloadJson = str("payloadJson")?.takeIf { it.isNotBlank() } ?: "{}"
                )
            }.getOrNull()
        }
    }
}

data class MeshCommandMatch(
    val matchedPrefix: String,
    val commandType: MeshCommandType,
    val targetPackages: List<String>,
    val title: String,
    val body: String,
    val rawTranscript: String
)

enum class CloudEnqueueState {
    NONE,
    PENDING,
    ENQUEUED,
    FAILED
}

data class MeshResultAck(
    val status: String,
    val taskId: String = "",
    val documentId: String = "",
    val blockId: String = "",
    val senderPackage: String = "",
    val correlationId: String = "",
    val workspaceId: String = "",
    val receivedAtMs: Long = System.currentTimeMillis()
)

data class MeshDispatchRecord(
    val envelopeId: String,
    val correlationId: String,
    val commandType: MeshCommandType,
    val commandPrefix: String,
    val title: String,
    val targetPackages: List<String>,
    val transportMode: String,
    val payloadBytes: Int,
    val enqueuedToCloud: Boolean,
    val workspaceId: String = "",
    val cloudEnqueueState: CloudEnqueueState = if (enqueuedToCloud) CloudEnqueueState.PENDING else CloudEnqueueState.NONE,
    val cloudTaskId: String? = null,
    val ackResult: MeshResultAck? = null,
    val dispatchedAtMs: Long = System.currentTimeMillis()
)

object MeshVoiceCommandParser {

    private data class PrefixPattern(
        val regex: Regex,
        val canonicalPrefix: String,
        val commandType: MeshCommandType,
        val targets: List<String>,
        val titleHeader: String
    )

    private val patterns = listOf(
        PrefixPattern(
            regex = Regex("^log\\s+fault\\b[:\\-\\s]*(.*)$", RegexOption.IGNORE_CASE),
            canonicalPrefix = "Log fault:",
            commandType = MeshCommandType.STAGE_PROPOSAL,
            targets = listOf(MeshContracts.PACKAGE_OBSIDIAN_QUILL),
            titleHeader = "Fault Log"
        ),
        PrefixPattern(
            regex = Regex("^spec\\s+decision\\b[:\\-\\s]*(.*)$", RegexOption.IGNORE_CASE),
            canonicalPrefix = "Spec decision:",
            commandType = MeshCommandType.STAGE_PROPOSAL,
            targets = listOf(MeshContracts.PACKAGE_OBSIDIAN_QUILL),
            titleHeader = "Spec Decision"
        ),
        PrefixPattern(
            regex = Regex("^stage\\s+proposal\\b[:\\-\\s]*(.*)$", RegexOption.IGNORE_CASE),
            canonicalPrefix = "Stage proposal",
            commandType = MeshCommandType.STAGE_PROPOSAL,
            targets = listOf(MeshContracts.PACKAGE_OBSIDIAN_QUILL),
            titleHeader = "Staged Proposal"
        ),
        PrefixPattern(
            regex = Regex("^enqueue\\s+(?:mesh\\s+)?task\\b[:\\-\\s]*(.*)$", RegexOption.IGNORE_CASE),
            canonicalPrefix = "Enqueue task:",
            commandType = MeshCommandType.ENQUEUE_TASK,
            targets = listOf(MeshContracts.PACKAGE_OBSIDIAN_QUILL, MeshContracts.PACKAGE_TELLINOR),
            titleHeader = "Queued Mesh Task"
        ),
        PrefixPattern(
            regex = Regex("^send\\s+to\\s+tellinor\\s*(?:/|and|&)\\s*(?:obsidian\\s+)?quill\\b[:\\-\\s]*(.*)$", RegexOption.IGNORE_CASE),
            canonicalPrefix = "Send to Tellinor/Quill",
            commandType = MeshCommandType.CONTEXT_HANDOFF,
            targets = listOf(MeshContracts.PACKAGE_OBSIDIAN_QUILL, MeshContracts.PACKAGE_TELLINOR),
            titleHeader = "Mesh Context Handoff"
        ),
        PrefixPattern(
            regex = Regex("^send\\s+to\\s+(?:obsidian\\s+)?quill\\b[:\\-\\s]*(.*)$", RegexOption.IGNORE_CASE),
            canonicalPrefix = "Send to Quill",
            commandType = MeshCommandType.CONTEXT_HANDOFF,
            targets = listOf(MeshContracts.PACKAGE_OBSIDIAN_QUILL),
            titleHeader = "Quill Context Handoff"
        ),
        PrefixPattern(
            regex = Regex("^send\\s+to\\s+tellinor\\b[:\\-\\s]*(.*)$", RegexOption.IGNORE_CASE),
            canonicalPrefix = "Send to Tellinor",
            commandType = MeshCommandType.CONTEXT_HANDOFF,
            targets = listOf(MeshContracts.PACKAGE_TELLINOR),
            titleHeader = "Tellinor Context Handoff"
        )
    )

    fun parse(rawTranscript: String?): MeshCommandMatch? {
        val clean = rawTranscript?.trim().orEmpty()
        if (clean.isBlank()) return null

        for (pattern in patterns) {
            val match = pattern.regex.find(clean) ?: continue
            val remainder = match.groupValues.getOrNull(1)?.trim().orEmpty()
            val resolvedBody = if (remainder.isNotBlank()) remainder else pattern.canonicalPrefix
            val summaryTail = remainder.take(96).let {
                if (remainder.length > 96) "$it…" else it
            }
            val resolvedTitle = if (summaryTail.isNotBlank()) {
                "${pattern.titleHeader}: $summaryTail"
            } else {
                pattern.titleHeader
            }.take(200)

            return MeshCommandMatch(
                matchedPrefix = pattern.canonicalPrefix,
                commandType = pattern.commandType,
                targetPackages = pattern.targets,
                title = resolvedTitle,
                body = resolvedBody,
                rawTranscript = clean
            )
        }
        return null
    }
}
