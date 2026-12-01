package com.example.nexus.ai

import android.content.Context
import com.example.data.db.AppDatabase
import com.example.nexus.data.NexusWorkspaceRepository
import com.example.nexus.engine.MultiFormatAndCryptoEngine
import com.example.nexus.sync.BridgeSyncWorker
import com.example.security.VaultSessionManager
import com.example.util.rethrowIfCancellation
import com.google.firebase.ai.type.FunctionDeclaration
import com.google.firebase.ai.type.Schema
import org.json.JSONArray
import org.json.JSONObject

/**
 * In-process Gemini AI Function Calling registry for Gemi v26.0 Nexus Workspace.
 *
 * Exposes 4 offline-resilient tools backed directly by Room (`AppDatabase` v25) and
 * [MultiFormatAndCryptoEngine]:
 * 1. [workspaceFileTool] (`nexus_workspace_file`)
 * 2. [formatConverterTool] (`nexus_format_converter`)
 * 3. [tasksAndVaultTool] (`nexus_tasks_and_vault`)
 * 4. [googleDriveDocsAndSyncTool] (`nexus_drive_docs_sync`)
 */
object NexusAssistantToolRegistry {

    const val TOOL_WORKSPACE_FILE = "nexus_workspace_file"
    const val TOOL_FORMAT_CONVERTER = "nexus_format_converter"
    const val TOOL_TASKS_AND_VAULT = "nexus_tasks_and_vault"
    const val TOOL_GOOGLE_DRIVE_DOCS_SYNC = "nexus_drive_docs_sync"

    val workspaceFileTool: FunctionDeclaration = FunctionDeclaration(
        name = TOOL_WORKSPACE_FILE,
        description = "Lists, searches, reads, creates, or updates local Nexus Workspace files (.md, .txt, .csv, .json, .docx) with automatic version snapshots.",
        parameters = mapOf(
            "action" to Schema.string("One of: 'list', 'search', 'read', 'save'."),
            "name_or_id" to Schema.string("File name (e.g. 'gemi_nexus_brief.md') or file ID, or search query."),
            "content" to Schema.string("File text content when action is 'save'. Optional otherwise."),
            "format" to Schema.string("File format extension ('md', 'txt', 'csv', 'json', 'docx'). Optional.")
        )
    )

    val formatConverterTool: FunctionDeclaration = FunctionDeclaration(
        name = TOOL_FORMAT_CONVERTER,
        description = "Converts text/data payloads between CSV, JSON, Markdown tables, and OOXML .docx in-process via MultiFormatAndCryptoEngine.",
        parameters = mapOf(
            "conversion" to Schema.string("One of: 'csv_to_json', 'json_to_csv', 'csv_to_markdown', 'save_as_docx'."),
            "input_text" to Schema.string("Raw CSV, JSON, or Markdown text to convert (or leave empty to read from source_file_name)."),
            "source_file_name" to Schema.string("Optional workspace file name to load input_text from."),
            "output_file_name" to Schema.string("Optional workspace file name to save the converted result into.")
        )
    )

    val tasksAndVaultTool: FunctionDeclaration = FunctionDeclaration(
        name = TOOL_TASKS_AND_VAULT,
        description = "Lists, creates, or completes workspace tasks and AES-256-GCM hardware-encrypted Vault notes.",
        parameters = mapOf(
            "action" to Schema.string("One of: 'list', 'add_task', 'complete_task', 'save_vault_note'."),
            "title_or_id" to Schema.string("Task/note title (when creating) or itemId (when completing)."),
            "content" to Schema.string("Task details or Vault note plaintext to encrypt at rest.")
        )
    )

    val googleDriveDocsAndSyncTool: FunctionDeclaration = FunctionDeclaration(
        name = TOOL_GOOGLE_DRIVE_DOCS_SYNC,
        description = "Queues or triggers offline-resilient Google Drive v3 multipart backup, Google Docs v1 AST export, or Firestore thread sync via BridgeSyncWorker ([WM-02]).",
        parameters = mapOf(
            "action" to Schema.string("One of: 'queue_drive_backup', 'queue_docs_ast_export', 'trigger_sync_now', 'status'."),
            "file_name_or_id" to Schema.string("Workspace file name or ID when queueing Drive or Docs sync.")
        )
    )

    val allDeclarations: List<FunctionDeclaration> = listOf(
        workspaceFileTool,
        formatConverterTool,
        tasksAndVaultTool,
        googleDriveDocsAndSyncTool
    )

    fun isNexusTool(functionName: String): Boolean = functionName in setOf(
        TOOL_WORKSPACE_FILE,
        TOOL_FORMAT_CONVERTER,
        TOOL_TASKS_AND_VAULT,
        TOOL_GOOGLE_DRIVE_DOCS_SYNC
    )

    suspend fun executeToolCall(
        functionName: String,
        args: Map<String, String>,
        context: Context?,
        repositoryOverride: NexusWorkspaceRepository? = null
    ): JSONObject {
        val repo = repositoryOverride ?: if (context != null) {
            val db = AppDatabase.getInstance(context)
            NexusWorkspaceRepository(context.applicationContext, db.nexusWorkspaceDao())
        } else {
            null
        }

        if (functionName == TOOL_FORMAT_CONVERTER && repo == null) {
            return executePureFormatConversion(args, null)
        }

        if (repo == null) {
            return JSONObject()
                .put("status", "error")
                .put("error", "Android Context unavailable for local Nexus Room execution.")
        }

        return try {
            when (functionName) {
                TOOL_WORKSPACE_FILE -> executeWorkspaceFileAction(args, repo)
                TOOL_FORMAT_CONVERTER -> executePureFormatConversion(args, repo)
                TOOL_TASKS_AND_VAULT -> executeTasksAndVaultAction(args, repo)
                TOOL_GOOGLE_DRIVE_DOCS_SYNC -> executeDriveDocsSyncAction(args, repo, context)
                else -> JSONObject().put("status", "error").put("error", "Unknown Nexus tool: $functionName")
            }
        } catch (e: Exception) {
            rethrowIfCancellation(e)
            JSONObject()
                .put("status", "error")
                .put("tool", functionName)
                .put("error", e.localizedMessage ?: "Tool execution failed")
        }
    }

    private suspend fun executeWorkspaceFileAction(
        args: Map<String, String>,
        repo: NexusWorkspaceRepository
    ): JSONObject {
        val action = args["action"].orEmpty().trim().lowercase().ifBlank { "list" }
        val target = args["name_or_id"].orEmpty().trim()
        return when (action) {
            "list", "search" -> {
                val files = if (action == "search" && target.isNotBlank()) {
                    repo.searchFiles(target)
                } else {
                    repo.getAllFilesSync()
                }
                val arr = JSONArray()
                for (f in files) {
                    arr.put(
                        JSONObject()
                            .put("id", f.id)
                            .put("name", f.name)
                            .put("format", f.format)
                            .put("isPinned", f.isPinned)
                            .put("syncStatus", f.syncStatus)
                            .put("length", f.content.length)
                    )
                }
                JSONObject().put("status", "ok").put("count", arr.length()).put("files", arr)
            }
            "read" -> {
                val file = repo.getFileById(target) ?: repo.getFileByName(target)
                if (file == null) {
                    JSONObject().put("status", "not_found").put("target", target)
                } else {
                    JSONObject()
                        .put("status", "ok")
                        .put("id", file.id)
                        .put("name", file.name)
                        .put("format", file.format)
                        .put("content", file.content)
                }
            }
            "save", "create", "update" -> {
                val content = args["content"].orEmpty()
                val format = args["format"].orEmpty()
                val saved = repo.saveWorkspaceFile(
                    name = target.ifBlank { "nexus_note.md" },
                    format = format,
                    content = content,
                    versionSummary = "Saved via Gemi AI tool"
                )
                JSONObject()
                    .put("status", "ok")
                    .put("id", saved.id)
                    .put("name", saved.name)
                    .put("format", saved.format)
            }
            else -> JSONObject().put("status", "error").put("error", "Unsupported file action: $action")
        }
    }

    private suspend fun executePureFormatConversion(
        args: Map<String, String>,
        repo: NexusWorkspaceRepository?
    ): JSONObject {
        val conversion = args["conversion"].orEmpty().trim().lowercase()
        val sourceFileName = args["source_file_name"].orEmpty().trim()
        val rawInput = args["input_text"].orEmpty().ifBlank {
            if (repo != null && sourceFileName.isNotBlank()) {
                (repo.getFileByName(sourceFileName) ?: repo.getFileById(sourceFileName))?.content.orEmpty()
            } else {
                ""
            }
        }
        val converted = when (conversion) {
            "csv_to_json" -> MultiFormatAndCryptoEngine.csvToJson(rawInput)
            "json_to_csv" -> MultiFormatAndCryptoEngine.jsonToCsv(rawInput)
            "csv_to_markdown" -> MultiFormatAndCryptoEngine.csvToMarkdownTable(rawInput)
            "save_as_docx" -> {
                val docxBytes = MultiFormatAndCryptoEngine.writeMarkdownOrTextToDocxBytes(rawInput)
                MultiFormatAndCryptoEngine.extractTextFromDocxBytes(docxBytes)
            }
            else -> return JSONObject().put("status", "error").put("error", "Unsupported conversion: $conversion")
        }

        val outName = args["output_file_name"].orEmpty().trim()
        if (repo != null && outName.isNotBlank()) {
            repo.saveWorkspaceFile(
                name = outName,
                content = converted,
                versionSummary = "Converted via $conversion"
            )
        }
        return JSONObject()
            .put("status", "ok")
            .put("conversion", conversion)
            .put("output", converted)
            .put("savedFile", outName)
    }

    private suspend fun executeTasksAndVaultAction(
        args: Map<String, String>,
        repo: NexusWorkspaceRepository
    ): JSONObject {
        val action = args["action"].orEmpty().trim().lowercase().ifBlank { "list" }
        val titleOrId = args["title_or_id"].orEmpty().trim()
        val content = args["content"].orEmpty()
        return when (action) {
            "list" -> {
                val unlocked = VaultSessionManager.isVaultUnlocked.value
                val items = repo.getAllTasksAndNotesSync()
                val arr = JSONArray()
                for (item in items) {
                    val bodyPreview = if (item.isEncrypted && !unlocked) {
                        "[Locked Vault Note]"
                    } else {
                        repo.readVaultNotePlaintext(item)
                    }
                    arr.put(
                        JSONObject()
                            .put("itemId", item.itemId)
                            .put("itemType", item.itemType)
                            .put("title", item.title)
                            .put("isCompleted", item.isCompleted)
                            .put("isEncrypted", item.isEncrypted)
                            .put("content", bodyPreview)
                    )
                }
                JSONObject().put("status", "ok").put("count", arr.length()).put("items", arr)
            }
            "add_task" -> {
                val task = repo.saveTask(title = titleOrId.ifBlank { "Untitled Task" }, details = content)
                JSONObject().put("status", "ok").put("itemId", task.itemId).put("title", task.title)
            }
            "complete_task" -> {
                val toggled = repo.toggleTaskCompleted(titleOrId)
                if (toggled == null) {
                    JSONObject().put("status", "not_found").put("itemId", titleOrId)
                } else {
                    JSONObject().put("status", "ok").put("itemId", toggled.itemId).put("isCompleted", toggled.isCompleted)
                }
            }
            "save_vault_note" -> {
                val note = repo.saveVaultNote(
                    title = titleOrId.ifBlank { "Encrypted Vault Note" },
                    plainText = content,
                    encryptAtRest = true
                )
                JSONObject()
                    .put("status", "ok")
                    .put("itemId", note.itemId)
                    .put("title", note.title)
                    .put("isEncrypted", note.isEncrypted)
            }
            else -> JSONObject().put("status", "error").put("error", "Unsupported task/vault action: $action")
        }
    }

    private suspend fun executeDriveDocsSyncAction(
        args: Map<String, String>,
        repo: NexusWorkspaceRepository,
        context: Context?
    ): JSONObject {
        val action = args["action"].orEmpty().trim().lowercase().ifBlank { "status" }
        val target = args["file_name_or_id"].orEmpty().trim()
        return when (action) {
            "queue_drive_backup" -> {
                val file = repo.getFileById(target) ?: repo.getFileByName(target)
                    ?: return JSONObject().put("status", "not_found").put("target", target)
                val opId = repo.enqueueDriveMultipartBackup(file.id)
                if (context != null) BridgeSyncWorker.enqueueOneTimeSync(context)
                JSONObject().put("status", "queued").put("opId", opId).put("fileName", file.name)
            }
            "queue_docs_ast_export" -> {
                val file = repo.getFileById(target) ?: repo.getFileByName(target)
                    ?: return JSONObject().put("status", "not_found").put("target", target)
                val opId = repo.enqueueGoogleDocsAstExport(file.id)
                if (context != null) BridgeSyncWorker.enqueueOneTimeSync(context)
                JSONObject().put("status", "queued").put("opId", opId).put("fileName", file.name)
            }
            "trigger_sync_now" -> {
                if (context != null) BridgeSyncWorker.enqueueOneTimeSync(context)
                JSONObject().put("status", "dispatched").put("workerTag", BridgeSyncWorker.WM02_TAG)
            }
            else -> {
                val files = repo.getAllFilesSync()
                JSONObject()
                    .put("status", "ok")
                    .put("workspaceFileCount", files.size)
                    .put("workerTag", BridgeSyncWorker.WM02_TAG)
            }
        }
    }
}
