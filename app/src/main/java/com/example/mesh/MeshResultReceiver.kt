package com.example.mesh

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/**
 * Signature-protected receiver listening for `com.aistudio.obsidianquill.action.MESH_RESULT`
 * ACK replies sent by Obsidian Quill (`EDITOR_NODE`) or Tellinor (`VOICE_BRIDGE`).
 */
class MeshResultReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context?, intent: Intent?) {
        val appCtx = context?.applicationContext ?: return
        if (intent?.action != MeshContracts.ACTION_MESH_RESULT) return

        val status = intent.getStringExtra(MeshContracts.EXTRA_RESULT_STATUS)
            ?.trim()
            ?.takeIf { it.isNotBlank() }
            ?: "ACK"
        val taskId = intent.getStringExtra(MeshContracts.EXTRA_RESULT_TASK_ID)?.trim().orEmpty()
        val documentId = intent.getStringExtra(MeshContracts.EXTRA_RESULT_DOCUMENT_ID)?.trim().orEmpty()
        val blockId = intent.getStringExtra(MeshContracts.EXTRA_RESULT_BLOCK_ID)?.trim().orEmpty()
        val correlationId = intent.getStringExtra(MeshContracts.EXTRA_RESULT_CORRELATION_ID)?.trim().orEmpty()
        val workspaceId = intent.getStringExtra(MeshContracts.EXTRA_RESULT_WORKSPACE_ID)?.trim().orEmpty()

        MeshCommandDispatcher.onMeshResultReceived(
            context = appCtx,
            ack = MeshResultAck(
                status = status,
                taskId = taskId,
                documentId = documentId,
                blockId = blockId,
                correlationId = correlationId,
                workspaceId = workspaceId
            )
        )
    }
}
