package com.example.mesh

import android.app.Application
import android.content.Intent
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.nio.charset.StandardCharsets

@RunWith(RobolectricTestRunner::class)
class MeshContractsTest {

    @Test
    fun voiceParserRecognizesAllCaptureNodeMeshPrefixes() {
        val fault = MeshVoiceCommandParser.parse("Log fault: AudioRecord underrun on Bluetooth SCO")
        assertNotNull(fault)
        assertEquals("Log fault:", fault?.matchedPrefix)
        assertEquals(MeshCommandType.STAGE_PROPOSAL, fault?.commandType)
        assertEquals(listOf(MeshContracts.PACKAGE_OBSIDIAN_QUILL), fault?.targetPackages)

        val spec = MeshVoiceCommandParser.parse("Spec decision: Lock Room DB at version 29")
        assertNotNull(spec)
        assertEquals("Spec decision:", spec?.matchedPrefix)
        assertEquals(MeshCommandType.STAGE_PROPOSAL, spec?.commandType)

        val proposal = MeshVoiceCommandParser.parse("Stage proposal update workspace architecture block")
        assertNotNull(proposal)
        assertEquals("Stage proposal", proposal?.matchedPrefix)
        assertEquals(MeshCommandType.STAGE_PROPOSAL, proposal?.commandType)

        val dualHandoff = MeshVoiceCommandParser.parse("Send to Tellinor/Quill summarize IdeaTab session")
        assertNotNull(dualHandoff)
        assertEquals("Send to Tellinor/Quill", dualHandoff?.matchedPrefix)
        assertEquals(MeshCommandType.CONTEXT_HANDOFF, dualHandoff?.commandType)
        assertTrue(dualHandoff!!.targetPackages.contains(MeshContracts.PACKAGE_OBSIDIAN_QUILL))
        assertTrue(dualHandoff.targetPackages.contains(MeshContracts.PACKAGE_TELLINOR))

        val enqueue = MeshVoiceCommandParser.parse("Enqueue task: Sync diagnostics report")
        assertNotNull(enqueue)
        assertEquals(MeshCommandType.ENQUEUE_TASK, enqueue?.commandType)

        assertNull(MeshVoiceCommandParser.parse("What is the weather in Seattle today?"))
    }

    @Test
    fun meshEnvelopeRoundTripsJsonAndRespects64KbSpilloverBoundary() {
        val small = MeshEnvelope(
            envelopeId = "env_001",
            correlationId = "corr_001",
            commandType = MeshCommandType.STAGE_PROPOSAL,
            sourceNodeRole = MeshNodeRole.CAPTURE_NODE,
            hardwareKey = "SAMSUNG_SM_N981U",
            workspaceId = "ws_mesh_01",
            title = "Fault Log: BT SCO route",
            body = "Route switched to earpiece unexpectedly",
            commandPrefix = "Log fault:",
            documentId = "doc_1",
            blockId = "blk_2",
            chatId = 42L
        )
        val raw = small.toJsonString()
        assertTrue(raw.toByteArray(StandardCharsets.UTF_8).size < MeshContracts.INLINE_ENVELOPE_MAX_BYTES)
        val decoded = MeshEnvelope.fromJsonString(raw)
        assertNotNull(decoded)
        assertEquals("env_001", decoded?.envelopeId)
        assertEquals(MeshNodeRole.CAPTURE_NODE, decoded?.sourceNodeRole)
        assertEquals("SAMSUNG_SM_N981U", decoded?.hardwareKey)
        assertEquals("ws_mesh_01", decoded?.workspaceId)
        assertEquals(42L, decoded?.chatId)

        val largeBody = "X".repeat(MeshContracts.INLINE_ENVELOPE_MAX_BYTES)
        val largeJson = small.copy(body = largeBody).toJsonString()
        assertTrue(largeJson.toByteArray(StandardCharsets.UTF_8).size >= MeshContracts.INLINE_ENVELOPE_MAX_BYTES)
    }

    @Test
    fun deepLinksAcceptBothGemiwakeAndObsidianquillAndRejectAbsentPeerSelfLaunch() {
        assertTrue(MeshContracts.isSupportedMeshDeepLinkScheme("gemiwake"))
        assertTrue(MeshContracts.isSupportedMeshDeepLinkScheme("obsidianquill"))
        assertFalse(MeshContracts.isSupportedMeshDeepLinkScheme("https"))

        val app = ApplicationProvider.getApplicationContext<Application>()

        val inviteIntent = Intent(
            Intent.ACTION_VIEW,
            Uri.parse("gemiwake://mesh?workspaceId=ws_team_alpha&documentId=doc_9&blockId=blk_3")
        )
        val inviteEnv = MeshCommandDispatcher.handleIncomingMeshDeepLinkIntent(app, inviteIntent)
        assertNotNull(inviteEnv)
        assertEquals("ws_team_alpha", inviteEnv?.workspaceId)
        assertEquals("doc_9", inviteEnv?.documentId)
        assertEquals("blk_3", inviteEnv?.blockId)

        val quillIntent = Intent(
            Intent.ACTION_VIEW,
            Uri.parse("obsidianquill://mesh?documentId=doc_2&blockId=blk_8")
        )
        val quillEnv = MeshCommandDispatcher.handleIncomingMeshDeepLinkIntent(app, quillIntent)
        assertNotNull(quillEnv)
        assertEquals("doc_2", quillEnv?.documentId)

        // When Obsidian Quill is absent, launcher must NOT fall back to setPackage(null) self-launch
        val launched = MeshCommandDispatcher.launchObsidianQuillDeepLink(
            app,
            MeshEnvelope(
                envelopeId = "env_absent_01",
                workspaceId = "ws_team_alpha",
                title = "Missing peer test",
                body = "Should route to cloud/broadcast instead of self-launch"
            )
        )
        assertFalse(launched)
    }

    @Test
    fun meshAckCorrelatesStrictlyWithoutBlindFallbackAndExtractsCorrelationAndWorkspace() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val targetEnv = MeshEnvelope(
            envelopeId = "env_corr_target_1",
            correlationId = "corr_exact_999",
            workspaceId = "ws_shared_xyz",
            title = "Exact ACK test",
            body = "Verify strict correlation"
        )
        MeshCommandDispatcher.dispatchEnvelope(app, targetEnv)

        // Unmatched ACK without matching correlationId or taskId must not overwrite targetEnv's ackResult
        MeshCommandDispatcher.onMeshResultReceived(
            app,
            MeshResultAck(
                status = "STAGED",
                taskId = "unrelated_task_000",
                correlationId = "corr_other_111"
            )
        )
        val beforeExactMatch = MeshCommandDispatcher.dispatchHistory.value.first { it.envelopeId == "env_corr_target_1" }
        assertNull(beforeExactMatch.ackResult)

        // Deliver matching ACK through MeshResultReceiver with correlationId & workspaceId extras
        val receiver = MeshResultReceiver()
        val resultIntent = Intent(MeshContracts.ACTION_MESH_RESULT).apply {
            putExtra(MeshContracts.EXTRA_RESULT_STATUS, "APPLIED")
            putExtra(MeshContracts.EXTRA_RESULT_CORRELATION_ID, "corr_exact_999")
            putExtra(MeshContracts.EXTRA_RESULT_WORKSPACE_ID, "ws_shared_xyz")
            putExtra(MeshContracts.EXTRA_RESULT_DOCUMENT_ID, "doc_42")
            putExtra(MeshContracts.EXTRA_RESULT_BLOCK_ID, "blk_7")
        }
        receiver.onReceive(app, resultIntent)

        val afterExactMatch = MeshCommandDispatcher.dispatchHistory.value.first { it.envelopeId == "env_corr_target_1" }
        assertNotNull(afterExactMatch.ackResult)
        assertEquals("APPLIED", afterExactMatch.ackResult?.status)
        assertEquals("ws_shared_xyz", afterExactMatch.ackResult?.workspaceId)
        assertEquals("doc_42", afterExactMatch.ackResult?.documentId)
    }
}
