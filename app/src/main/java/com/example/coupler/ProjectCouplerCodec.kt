package com.example.coupler

import android.util.Log
import org.json.JSONObject
import java.util.Locale
import java.util.concurrent.atomic.AtomicLong

data class InboundCouplerFrame(
    val frameType: String,
    val payloadJson: String,
    val hopCount: Int,
    val timestamp: Long
)

data class OutboundCouplerFrame(
    val status: String,
    val timestamp: Long,
    val payload: String
)

object ProjectCouplerCodec {
    private const val TAG = "ProjectCouplerCodec"
    const val MAX_HOPS_ALLOWED = 5
    const val SETTLE_GUARD_MS = 300L
    const val TURN_COOLDOWN_MS = 1500L

    private val lastTurnEpochMs = AtomicLong(0L)

    fun createHandshakeFrame(): String {
        val json = JSONObject().apply {
            put("type", "HANDSHAKE")
            put("token", "vxb_zWNtMXEvRXGOrOsEHPrr9Gk-")
            put("clientId", "gemi_wake_worker")
            put("protocolVersion", "1.8")
        }
        return buildString {
            append("=== [PROJECT COUPLER: HANDSHAKE] ===\n")
            append(json.toString()).append("\n")
            append("=== [END COUPLER] ===")
        }
    }

    fun createGemiResponseFrame(responseText: String): String {
        val now = System.currentTimeMillis()
        val json = JSONObject().apply {
            put("status", "ACK")
            put("timestamp", now)
            put("payload", responseText)
        }
        return buildString {
            append("=== [PROJECT COUPLER: GEMI_RESPONSE] ===\n")
            append(json.toString()).append("\n")
            append("=== [END COUPLER] ===")
        }
    }

    fun parseInboundFrame(rawMessage: String): InboundCouplerFrame? {
        try {
            if (!rawMessage.contains("=== [PROJECT COUPLER:") || !rawMessage.contains("=== [END COUPLER] ===")) {
                return null
            }
            val headerLine = rawMessage.substringAfter("=== [PROJECT COUPLER:").substringBefore("]").trim()
            val afterHeader = rawMessage.substringAfter("]")
            val jsonStr = afterHeader.substringAfter("\n").substringBefore("\n=== [END COUPLER]").trim()
            
            val jsonObj = JSONObject(jsonStr)
            val hopCount = jsonObj.optInt("hopCount", 0)
            val timestamp = jsonObj.optLong("timestamp", System.currentTimeMillis())

            // Enforce Max-Hops Loop Guard
            if (hopCount > MAX_HOPS_ALLOWED) {
                Log.w(TAG, "Max hops exceeded ($hopCount > $MAX_HOPS_ALLOWED). Discarding frame to prevent feedback loop.")
                return null
            }

            return InboundCouplerFrame(
                frameType = headerLine,
                payloadJson = jsonStr,
                hopCount = hopCount,
                timestamp = timestamp
            )
        } catch (e: Exception) {
            Log.e(TAG, "Failed to parse inbound coupler frame: ${e.message}", e)
            return null
        }
    }

    fun canProcessNewTurn(): Boolean {
        val now = System.currentTimeMillis()
        val last = lastTurnEpochMs.get()
        if (now - last < (SETTLE_GUARD_MS + TURN_COOLDOWN_MS)) {
            return false
        }
        return lastTurnEpochMs.compareAndSet(last, now)
    }
}
