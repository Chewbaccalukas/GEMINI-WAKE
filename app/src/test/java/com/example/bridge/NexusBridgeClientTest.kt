package com.example.bridge

import android.content.ComponentName
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.ServiceConnection
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.os.Message
import android.os.Messenger
import com.example.data.model.ChatMessage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class NexusBridgeClientTest {

    private class RecordingBridgeContext(base: Context) : ContextWrapper(base) {
        val grantedPermissions = mutableListOf<Triple<String, Uri, Int>>()
        val boundIntents = mutableListOf<Intent>()
        var bindShouldSucceed = true
        var unbindCalled = false

        override fun grantUriPermission(toPackage: String?, uri: Uri?, modeFlags: Int) {
            if (toPackage != null && uri != null) {
                grantedPermissions.add(Triple(toPackage, uri, modeFlags))
            }
        }

        override fun bindService(service: Intent, conn: ServiceConnection, flags: Int): Boolean {
            boundIntents.add(service)
            return bindShouldSucceed
        }

        override fun unbindService(conn: ServiceConnection) {
            unbindCalled = true
        }
    }

    @Test
    fun bind_targetsNexusBridgePackageAndAction_andQueuesColdStartTurnsUntilConnected() {
        val recordingContext = RecordingBridgeContext(RuntimeEnvironment.getApplication())
        val receivedMessages = mutableListOf<Message>()
        val hostMessenger = Messenger(object : Handler(Looper.getMainLooper()) {
            override fun handleMessage(msg: Message) {
                receivedMessages.add(Message.obtain(msg).apply { data = msg.data?.deepCopy() })
            }
        })

        val client = NexusBridgeClient(recordingContext, isTestMode = true)
        client.bind()

        assertEquals(1, recordingContext.boundIntents.size)
        assertEquals(NexusBridgeClient.BIND_ACTION, recordingContext.boundIntents.first().action)
        assertEquals(NexusBridgeClient.BRIDGE_PACKAGE, recordingContext.boundIntents.first().`package`)
        assertTrue(client.bridgeState.value.isBinding)

        // Cold-start turn arrives before onServiceConnected fires -> queued, not dropped
        val queuedResult = client.sendWakeSync(
            messageId = "msg_1_10",
            role = "user",
            content = "Hey Gemini summarize my notes",
            timestampMs = 1700000001000L,
            firestorePath = "users/uid1/messages/msg_10"
        )
        assertFalse(queuedResult)
        assertEquals(1, client.bridgeState.value.queuedCount)
        assertEquals(0, receivedMessages.size)

        // Simulate OS service connection callback
        client.serviceConnection.onServiceConnected(
            ComponentName(NexusBridgeClient.BRIDGE_PACKAGE, "HostChatBridgeService"),
            hostMessenger.binder
        )
        org.robolectric.Shadows.shadowOf(Looper.getMainLooper()).idle()

        assertTrue(client.bridgeState.value.isBound)
        assertEquals(0, client.bridgeState.value.queuedCount)
        assertEquals(1, client.bridgeState.value.syncedCount)
        assertEquals(1, receivedMessages.size)

        val delivered = receivedMessages.first()
        assertEquals(NexusBridgeClient.MSG_WAKE_SYNC, delivered.what)
        assertEquals("#multi-gemini-sync", delivered.data.getString("channel"))
        assertEquals("msg_1_10", delivered.data.getString("message_id"))
        assertEquals("user", delivered.data.getString("role"))
        assertEquals("Hey Gemini summarize my notes", delivered.data.getString("content"))
        assertEquals("users/uid1/messages/msg_10", delivered.data.getString("firestore_path"))
    }

    @Test
    fun sendWakeSync_withAudioUri_grantsReadPermissionBeforeSendingAndRoutesToAudioChannel() {
        val recordingContext = RecordingBridgeContext(RuntimeEnvironment.getApplication())
        val receivedMessages = mutableListOf<Message>()
        val hostMessenger = Messenger(object : Handler(Looper.getMainLooper()) {
            override fun handleMessage(msg: Message) {
                receivedMessages.add(Message.obtain(msg).apply { data = msg.data?.deepCopy() })
            }
        })

        val client = NexusBridgeClient(recordingContext, isTestMode = true)
        client.bind()
        client.serviceConnection.onServiceConnected(
            ComponentName(NexusBridgeClient.BRIDGE_PACKAGE, "HostChatBridgeService"),
            hostMessenger.binder
        )

        val audioUri = Uri.parse("content://com.aistudio.geminiwake.vztrkq.fileprovider/cache/tts_42.mp3")
        val sent = client.sendWakeSync(
            messageId = "msg_7_42",
            role = "assistant",
            content = "Here is your spoken response",
            timestampMs = 1700000002000L,
            fileId = "tts_42.mp3",
            audioUri = audioUri
        )
        org.robolectric.Shadows.shadowOf(Looper.getMainLooper()).idle()

        assertTrue(sent)
        assertEquals(1, recordingContext.grantedPermissions.size)
        val (pkg, grantedUri, flags) = recordingContext.grantedPermissions.first()
        assertEquals(NexusBridgeClient.BRIDGE_PACKAGE, pkg)
        assertEquals(audioUri, grantedUri)
        assertEquals(Intent.FLAG_GRANT_READ_URI_PERMISSION, flags)

        assertEquals(1, receivedMessages.size)
        val bundle = receivedMessages.first().data
        assertEquals(NexusBridgeClient.AUDIO_CHANNEL, bundle.getString("channel"))
        assertEquals(audioUri.toString(), bundle.getString("audio_stream_uri"))
        assertEquals("tts_42.mp3", bundle.getString("file_id"))
    }

    @Test
    fun syncWindowSnapshot_deduplicatesAlreadySentTurns() {
        val recordingContext = RecordingBridgeContext(RuntimeEnvironment.getApplication())
        val receivedMessages = mutableListOf<Message>()
        val hostMessenger = Messenger(object : Handler(Looper.getMainLooper()) {
            override fun handleMessage(msg: Message) {
                receivedMessages.add(Message.obtain(msg).apply { data = msg.data?.deepCopy() })
            }
        })

        val client = NexusBridgeClient(recordingContext, isTestMode = true)
        client.bind()
        client.serviceConnection.onServiceConnected(
            ComponentName(NexusBridgeClient.BRIDGE_PACKAGE, "HostChatBridgeService"),
            hostMessenger.binder
        )

        val msg1 = ChatMessage(id = 11L, chatId = 3L, sender = "user", content = "Turn one", timestamp = 100L)
        val msg2 = ChatMessage(id = 12L, chatId = 3L, sender = "gemini", content = "Turn two", timestamp = 200L)

        val firstPass = client.syncWindowSnapshot(listOf(msg1, msg2))
        val secondPass = client.syncWindowSnapshot(listOf(msg1, msg2))
        org.robolectric.Shadows.shadowOf(Looper.getMainLooper()).idle()

        assertEquals(2, firstPass)
        assertEquals(0, secondPass)
        assertEquals(2, receivedMessages.size)

        client.unbind()
        assertTrue(recordingContext.unbindCalled)
        assertFalse(client.bridgeState.value.isBound)
    }

    @Test
    fun bind_whenHostNotInstalled_entersStandbyWithoutCallingBindService() {
        val recordingContext = RecordingBridgeContext(RuntimeEnvironment.getApplication())
        val client = NexusBridgeClient(recordingContext, isTestMode = false)

        client.bind()

        assertTrue(recordingContext.boundIntents.isEmpty())
        assertFalse(client.bridgeState.value.isBound)
        assertFalse(client.bridgeState.value.isBinding)
        assertFalse(client.bridgeState.value.isHostInstalled)
        assertTrue(client.bridgeState.value.statusText.contains("Standby"))
    }
}
