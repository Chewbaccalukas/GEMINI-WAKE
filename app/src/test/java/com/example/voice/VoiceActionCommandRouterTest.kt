package com.example.voice

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class VoiceActionCommandRouterTest {

    @Test
    fun parseCommand_remindMe_createsWorkspaceTaskWithNormalPriority() {
        val action = VoiceActionCommandRouter.parseCommand("Remind me to buy groceries tomorrow")
        assertTrue(action is VoiceActionCommandAction.CreateWorkspaceTask)
        val task = action as VoiceActionCommandAction.CreateWorkspaceTask
        assertEquals("buy groceries tomorrow", task.title)
        assertEquals("NORMAL", task.priority)
        assertEquals("Workspace Tasks", task.listName)
    }

    @Test
    fun parseCommand_highPriorityTask_infersHighPriority() {
        val action = VoiceActionCommandRouter.parseCommand("Create a task to submit report high priority")
        assertTrue(action is VoiceActionCommandAction.CreateWorkspaceTask)
        val task = action as VoiceActionCommandAction.CreateWorkspaceTask
        assertEquals("HIGH", task.priority)
    }

    @Test
    fun parseCommand_turnOnAutonomousBridge_returnsBridgeControl() {
        val action = VoiceActionCommandRouter.parseCommand("Turn on autonomous bridge")
        assertTrue(action is VoiceActionCommandAction.BridgeControl)
        val bridge = action as VoiceActionCommandAction.BridgeControl
        assertEquals(BridgeCommandType.TURN_ON_AUTONOMOUS_BRIDGE, bridge.commandType)
    }

    @Test
    fun parseCommand_pauseTellinorBridge_returnsBridgeControl() {
        val action = VoiceActionCommandRouter.parseCommand("Pause Tellinor bridge")
        assertTrue(action is VoiceActionCommandAction.BridgeControl)
        val bridge = action as VoiceActionCommandAction.BridgeControl
        assertEquals(BridgeCommandType.PAUSE_TELLINOR_BRIDGE, bridge.commandType)
    }
}
