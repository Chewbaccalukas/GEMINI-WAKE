package com.example.coupler

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE)
class ProjectCouplerCodecTest {

    @Test
    fun handshakeFrame_hasCorrectFormatAndToken() {
        val frame = ProjectCouplerCodec.createHandshakeFrame()
        org.junit.Assert.assertTrue(frame.contains("=== [PROJECT COUPLER: HANDSHAKE] ==="))
        org.junit.Assert.assertTrue(frame.contains("vxb_zWNtMXEvRXGOrOsEHPrr9Gk-"))
        org.junit.Assert.assertTrue(frame.contains("gemi_wake_worker"))
        org.junit.Assert.assertTrue(frame.contains("=== [END COUPLER] ==="))
    }

    @Test
    fun gemiResponseFrame_hasCorrectFormatAndStatus() {
        val frame = ProjectCouplerCodec.createGemiResponseFrame("Test acknowledgement")
        org.junit.Assert.assertTrue(frame.contains("=== [PROJECT COUPLER: GEMI_RESPONSE] ==="))
        org.junit.Assert.assertTrue(frame.contains("ACK"))
        org.junit.Assert.assertTrue(frame.contains("Test acknowledgement"))
        org.junit.Assert.assertTrue(frame.contains("=== [END COUPLER] ==="))
    }

    @Test
    fun parseInboundFrame_validPayload_parsesSuccessfully() {
        val raw = "=== [PROJECT COUPLER: INBOUND_TELEMETRY] ===\n{\"hopCount\":2,\"timestamp\":123456789,\"text\":\"hello\"}\n=== [END COUPLER] ==="
        val parsed = ProjectCouplerCodec.parseInboundFrame(raw)
        assertNotNull(parsed)
        assertEquals("INBOUND_TELEMETRY", parsed?.frameType)
        assertEquals(2, parsed?.hopCount)
    }

    @Test
    fun parseInboundFrame_exceedsMaxHops_returnsNull() {
        val raw = "=== [PROJECT COUPLER: INBOUND_TELEMETRY] ===\n{\"hopCount\":6,\"timestamp\":123456789,\"text\":\"hello\"}\n=== [END COUPLER] ==="
        val parsed = ProjectCouplerCodec.parseInboundFrame(raw)
        assertNull(parsed)
    }
}
