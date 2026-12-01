package com.example.util

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.os.Build
import com.example.BuildConfig
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject
import java.security.MessageDigest
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.roundToInt

enum class WebSocketHealthStatus(
    val shortLabel: String,
    val detailLabel: String
) {
    CONNECTED(
        shortLabel = "WS Connected",
        detailLabel = "Browser WebSocket client connected & verified"
    ),
    STANDBY_LISTENING(
        shortLabel = "WS Standby",
        detailLabel = "Bridge listening for browser WebSocket client"
    ),
    CLIENT_DISCONNECTED(
        shortLabel = "WS Disconnected",
        detailLabel = "Browser WebSocket client disconnected"
    ),
    OFFLINE_ERROR(
        shortLabel = "Bridge Offline",
        detailLabel = "WebSocket bridge stopped or unreachable"
    )
}

enum class PacketFlowDirection {
    BRIDGE_TO_FIRESTORE,
    FIRESTORE_TO_BRIDGE
}

enum class PacketVerificationState {
    IN_TRANSIT,
    VERIFYING_CHECKSUM,
    VERIFIED,
    QUEUED_OFFLINE
}

data class ChromeBridgeLatencySample(
    val timestampMs: Long,
    val latencyMs: Long,
    val endpoint: String,
    val success: Boolean
)

data class WebSocketHealthTransition(
    val timestampMs: Long,
    val status: WebSocketHealthStatus,
    val activeClients: Int,
    val note: String = ""
)

data class FirestoreSyncOpSample(
    val timestampMs: Long,
    val latencyMs: Long,
    val operation: String,
    val success: Boolean,
    val queuedOffline: Boolean = false,
    val docPath: String = ""
)

data class PacketVerificationFlowEvent(
    val id: Long,
    val timestampMs: Long,
    val packetType: String,
    val sizeBytes: Int,
    val checksumHex: String,
    val direction: PacketFlowDirection,
    val verificationState: PacketVerificationState,
    val summary: String
)

data class DiagnosticMinuteBucket(
    val minuteIndex: Int,
    val bucketStartMs: Long,
    val avgBridgeLatencyMs: Float,
    val maxBridgeLatencyMs: Long,
    val wsStabilityPercent: Float,
    val disconnectCount: Int,
    val avgFirestoreLatencyMs: Float,
    val firestoreOpsCount: Int,
    val firestoreSuccessCount: Int,
    val firestoreQueuedOrFailedCount: Int
)

data class SixtyMinuteBridgeDiagnosticsSummary(
    val windowStartMs: Long = 0L,
    val windowEndMs: Long = 0L,
    val buckets: List<DiagnosticMinuteBucket> = emptyList(),
    val avgChromeBridgeLatencyMs: Long = 0L,
    val p95ChromeBridgeLatencyMs: Long = 0L,
    val peakChromeBridgeLatencyMs: Long = 0L,
    val wsStabilityPercent: Float = 100f,
    val wsDisconnectCount: Int = 0,
    val wsConnectCount: Int = 0,
    val avgFirestoreSyncLatencyMs: Long = 0L,
    val p95FirestoreSyncLatencyMs: Long = 0L,
    val firestoreSuccessRatePercent: Float = 100f,
    val totalFirestoreOps: Int = 0,
    val offlineQueuedOps: Int = 0,
    val bridgeSampleCount: Int = 0,
    val firestoreSampleCount: Int = 0
)

data class BridgeAndSyncTelemetrySnapshot(
    val wsHealthStatus: WebSocketHealthStatus = WebSocketHealthStatus.STANDBY_LISTENING,
    val activeBrowserClientsCount: Int = 0,
    val latestBridgeLatencyMs: Long = 0L,
    val lastDisconnectTimestampMs: Long = 0L,
    val lastConnectedTimestampMs: Long = 0L,
    val lastFirestoreSyncMs: Long = 0L,
    val lastFirestoreSyncSuccess: Boolean = true,
    val totalVerifiedPackets: Long = 0L,
    val lastChecksumHex: String = "0000",
    val recentPacketEvents: List<PacketVerificationFlowEvent> = emptyList(),
    val sixtyMinuteSummary: SixtyMinuteBridgeDiagnosticsSummary = SixtyMinuteBridgeDiagnosticsSummary()
)

/**
 * Real-time rolling 60-minute telemetry & packet-verification tracker for:
 * 1. Chrome WebSocket Bridge latency & browser client connection/disconnect health
 * 2. Cloud Firestore sync performance (read/write latency, success rate, offline queueing)
 * 3. Live packet verification stream rendered in Settings UI & 60-minute Diagnostics charts
 */
object BridgeAndSyncTelemetryTracker {

    const val WINDOW_MINUTES = 60
    const val MINUTE_MS = 60_000L
    const val WINDOW_MS = WINDOW_MINUTES * MINUTE_MS
    private const val MAX_SAMPLES = 1200
    private const val MAX_PACKET_EVENTS = 28

    private val lock = Any()
    private val packetCounter = AtomicLong(1L)
    private val verifiedPacketsCounter = AtomicLong(0L)

    private val bridgeLatencySamples = ArrayDeque<ChromeBridgeLatencySample>()
    private val wsTransitions = ArrayDeque<WebSocketHealthTransition>()
    private val firestoreSamples = ArrayDeque<FirestoreSyncOpSample>()
    private val packetEvents = ArrayDeque<PacketVerificationFlowEvent>()

    private var currentWsStatus: WebSocketHealthStatus = WebSocketHealthStatus.STANDBY_LISTENING
    private var currentActiveClients: Int = 0
    private var latestBridgeLatencyMs: Long = 0L
    private var lastDisconnectTimestampMs: Long = 0L
    private var lastConnectedTimestampMs: Long = 0L
    private var lastFirestoreSyncMs: Long = 0L
    private var lastFirestoreSyncSuccess: Boolean = true
    private var lastChecksumHex: String = "0000"

    private val _telemetryState = MutableStateFlow(BridgeAndSyncTelemetrySnapshot())
    val telemetryState: StateFlow<BridgeAndSyncTelemetrySnapshot> = _telemetryState.asStateFlow()

    fun recordChromeBridgeLatency(
        latencyMs: Long,
        endpoint: String = "/sync",
        success: Boolean = true,
        timestampMs: Long = System.currentTimeMillis()
    ) {
        val safeLatency = latencyMs.coerceAtLeast(0L)
        synchronized(lock) {
            bridgeLatencySamples.addLast(
                ChromeBridgeLatencySample(
                    timestampMs = timestampMs,
                    latencyMs = safeLatency,
                    endpoint = endpoint,
                    success = success
                )
            )
            latestBridgeLatencyMs = safeLatency
            pruneLocked(timestampMs)
            emitSnapshotLocked(timestampMs)
        }
    }

    fun recordWebSocketHealth(
        status: WebSocketHealthStatus,
        activeClients: Int,
        note: String = "",
        timestampMs: Long = System.currentTimeMillis()
    ) {
        val safeClients = activeClients.coerceAtLeast(0)
        synchronized(lock) {
            currentWsStatus = status
            currentActiveClients = safeClients
            if (status == WebSocketHealthStatus.CONNECTED) {
                lastConnectedTimestampMs = timestampMs
            } else if (status == WebSocketHealthStatus.CLIENT_DISCONNECTED) {
                lastDisconnectTimestampMs = timestampMs
            }
            wsTransitions.addLast(
                WebSocketHealthTransition(
                    timestampMs = timestampMs,
                    status = status,
                    activeClients = safeClients,
                    note = note
                )
            )
            pruneLocked(timestampMs)
            emitSnapshotLocked(timestampMs)
        }
    }

    fun recordFirestoreSyncOp(
        latencyMs: Long,
        operation: String,
        success: Boolean,
        queuedOffline: Boolean = false,
        docPath: String = "",
        timestampMs: Long = System.currentTimeMillis(),
        context: Context? = null,
        summary: String = "",
        errorMessage: String? = null,
        deferredAuth: Boolean = false
    ) {
        val safeLatency = latencyMs.coerceAtLeast(0L)
        synchronized(lock) {
            firestoreSamples.addLast(
                FirestoreSyncOpSample(
                    timestampMs = timestampMs,
                    latencyMs = safeLatency,
                    operation = operation,
                    success = success,
                    queuedOffline = queuedOffline,
                    docPath = docPath
                )
            )
            lastFirestoreSyncMs = safeLatency
            lastFirestoreSyncSuccess = success && !queuedOffline
            pruneLocked(timestampMs)
            emitSnapshotLocked(timestampMs)
        }
        val outcome = when {
            deferredAuth -> RoomFirestoreSyncOutcome.DEFERRED_AUTH
            queuedOffline -> RoomFirestoreSyncOutcome.OFFLINE_QUEUED
            !success -> RoomFirestoreSyncOutcome.FAILED
            else -> RoomFirestoreSyncOutcome.SYNCED
        }
        RoomFirestoreSyncHistoryManager.recordSyncEvent(
            context = context,
            operation = operation,
            docPath = docPath,
            outcome = outcome,
            latencyMs = safeLatency,
            summary = summary,
            errorMessage = errorMessage,
            timestampMs = timestampMs
        )
    }

    fun recordPacketVerification(
        packetType: String,
        sizeBytes: Int,
        direction: PacketFlowDirection,
        verificationState: PacketVerificationState,
        summary: String = "",
        payloadHashInput: String = "",
        timestampMs: Long = System.currentTimeMillis()
    ): PacketVerificationFlowEvent {
        val checksum = computeShortChecksum(
            payloadHashInput.ifBlank { "$packetType|$sizeBytes|$timestampMs|${direction.name}" }
        )
        val event = PacketVerificationFlowEvent(
            id = packetCounter.getAndIncrement(),
            timestampMs = timestampMs,
            packetType = packetType,
            sizeBytes = sizeBytes.coerceAtLeast(0),
            checksumHex = checksum,
            direction = direction,
            verificationState = verificationState,
            summary = summary
        )
        synchronized(lock) {
            if (packetEvents.size >= MAX_PACKET_EVENTS) {
                packetEvents.removeFirst()
            }
            packetEvents.addLast(event)
            lastChecksumHex = checksum
            if (verificationState == PacketVerificationState.VERIFIED) {
                verifiedPacketsCounter.incrementAndGet()
            }
            emitSnapshotLocked(timestampMs)
        }
        return event
    }

    fun refreshSummary(nowMs: Long = System.currentTimeMillis()) {
        synchronized(lock) {
            pruneLocked(nowMs)
            emitSnapshotLocked(nowMs)
        }
    }

    fun clearSyncErrorsForAutoRecovery(nowMs: Long = System.currentTimeMillis()) {
        synchronized(lock) {
            lastFirestoreSyncSuccess = true
            pruneLocked(nowMs)
            emitSnapshotLocked(nowMs)
        }
    }

    fun buildSixtyMinuteSummary(nowMs: Long = System.currentTimeMillis()): SixtyMinuteBridgeDiagnosticsSummary {
        synchronized(lock) {
            return buildSixtyMinuteSummaryLocked(nowMs)
        }
    }

    fun getBridgeLatencySamples(): List<ChromeBridgeLatencySample> = synchronized(lock) {
        bridgeLatencySamples.toList()
    }

    fun getFirestoreSyncSamples(): List<FirestoreSyncOpSample> = synchronized(lock) {
        firestoreSamples.toList()
    }

    fun getWebSocketTransitions(): List<WebSocketHealthTransition> = synchronized(lock) {
        wsTransitions.toList()
    }

    fun formatSixtyMinuteDiagnosticsJson(
        context: Context? = null,
        nowMs: Long = System.currentTimeMillis(),
        summaryOverride: SixtyMinuteBridgeDiagnosticsSummary? = null,
        prettyIndentSpaces: Int = 2
    ): String {
        val isoFormatter = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'", Locale.US).apply {
            timeZone = TimeZone.getTimeZone("UTC")
        }

        val summary: SixtyMinuteBridgeDiagnosticsSummary
        val snapshotWsStatus: WebSocketHealthStatus
        val snapshotActiveClients: Int
        val snapshotLatestBridgeLatencyMs: Long
        val snapshotLastConnectedMs: Long
        val snapshotLastDisconnectMs: Long
        val snapshotLastFirestoreSyncMs: Long
        val snapshotLastFirestoreSyncSuccess: Boolean
        val snapshotTotalVerifiedPackets: Long
        val snapshotLastChecksumHex: String
        val recentBridge: List<ChromeBridgeLatencySample>
        val recentWs: List<WebSocketHealthTransition>
        val recentFirestore: List<FirestoreSyncOpSample>
        val recentPackets: List<PacketVerificationFlowEvent>

        synchronized(lock) {
            pruneLocked(nowMs)
            summary = summaryOverride ?: buildSixtyMinuteSummaryLocked(nowMs)
            val winStart = summary.windowStartMs.takeIf { it > 0L } ?: (nowMs - WINDOW_MS)
            val winEnd = summary.windowEndMs.takeIf { it > 0L } ?: nowMs

            snapshotWsStatus = currentWsStatus
            snapshotActiveClients = currentActiveClients
            snapshotLatestBridgeLatencyMs = latestBridgeLatencyMs
            snapshotLastConnectedMs = lastConnectedTimestampMs
            snapshotLastDisconnectMs = lastDisconnectTimestampMs
            snapshotLastFirestoreSyncMs = lastFirestoreSyncMs
            snapshotLastFirestoreSyncSuccess = lastFirestoreSyncSuccess
            snapshotTotalVerifiedPackets = verifiedPacketsCounter.get()
            snapshotLastChecksumHex = lastChecksumHex

            recentBridge = bridgeLatencySamples.filter { it.timestampMs in winStart..winEnd }
            recentWs = wsTransitions.filter { it.timestampMs in winStart..winEnd }
            recentFirestore = firestoreSamples.filter { it.timestampMs in winStart..winEnd }
            recentPackets = packetEvents.filter { it.timestampMs in winStart..winEnd }
        }

        val winStart = summary.windowStartMs.takeIf { it > 0L } ?: (nowMs - WINDOW_MS)
        val winEnd = summary.windowEndMs.takeIf { it > 0L } ?: nowMs

        val root = JSONObject().apply {
            put("schemaVersion", "1.0")
            put("generatedAtEpochMs", nowMs)
            put("generatedAtIso", isoFormatter.format(Date(nowMs)))

            put(
                "app",
                JSONObject().apply {
                    put("applicationId", BuildConfig.APPLICATION_ID)
                    put("versionName", BuildConfig.VERSION_NAME)
                    put("versionCode", BuildConfig.VERSION_CODE)
                    put("buildType", BuildConfig.BUILD_TYPE)
                    put("packageName", context?.packageName ?: BuildConfig.APPLICATION_ID)
                }
            )

            put(
                "device",
                JSONObject().apply {
                    put("manufacturer", Build.MANUFACTURER ?: "unknown")
                    put("model", Build.MODEL ?: "unknown")
                    put("device", Build.DEVICE ?: "unknown")
                    put("sdkInt", Build.VERSION.SDK_INT)
                }
            )

            put(
                "window",
                JSONObject().apply {
                    put("windowMinutes", WINDOW_MINUTES)
                    put("windowStartMs", winStart)
                    put("windowEndMs", winEnd)
                    put("windowStartIso", isoFormatter.format(Date(winStart)))
                    put("windowEndIso", isoFormatter.format(Date(winEnd)))
                }
            )

            put(
                "currentState",
                JSONObject().apply {
                    put("wsHealthStatus", snapshotWsStatus.name)
                    put("wsHealthLabel", snapshotWsStatus.shortLabel)
                    put("activeBrowserClientsCount", snapshotActiveClients)
                    put("latestBridgeLatencyMs", snapshotLatestBridgeLatencyMs)
                    put("lastConnectedTimestampMs", snapshotLastConnectedMs)
                    put("lastDisconnectTimestampMs", snapshotLastDisconnectMs)
                    put("lastFirestoreSyncMs", snapshotLastFirestoreSyncMs)
                    put("lastFirestoreSyncSuccess", snapshotLastFirestoreSyncSuccess)
                    put("totalVerifiedPackets", snapshotTotalVerifiedPackets)
                    put("lastChecksumHex", snapshotLastChecksumHex)
                }
            )

            put(
                "summary",
                JSONObject().apply {
                    put("avgChromeBridgeLatencyMs", summary.avgChromeBridgeLatencyMs)
                    put("p95ChromeBridgeLatencyMs", summary.p95ChromeBridgeLatencyMs)
                    put("peakChromeBridgeLatencyMs", summary.peakChromeBridgeLatencyMs)
                    put("wsStabilityPercent", summary.wsStabilityPercent.toDouble())
                    put("wsConnectCount", summary.wsConnectCount)
                    put("wsDisconnectCount", summary.wsDisconnectCount)
                    put("avgFirestoreSyncLatencyMs", summary.avgFirestoreSyncLatencyMs)
                    put("p95FirestoreSyncLatencyMs", summary.p95FirestoreSyncLatencyMs)
                    put("firestoreSuccessRatePercent", summary.firestoreSuccessRatePercent.toDouble())
                    put("totalFirestoreOps", summary.totalFirestoreOps)
                    put("offlineQueuedOps", summary.offlineQueuedOps)
                    put("bridgeSampleCount", summary.bridgeSampleCount)
                    put("firestoreSampleCount", summary.firestoreSampleCount)
                }
            )

            put(
                "minuteBuckets",
                JSONArray().apply {
                    summary.buckets.forEach { bucket ->
                        put(
                            JSONObject().apply {
                                put("minuteIndex", bucket.minuteIndex)
                                put("bucketStartMs", bucket.bucketStartMs)
                                put("bucketStartIso", isoFormatter.format(Date(bucket.bucketStartMs)))
                                put("avgBridgeLatencyMs", bucket.avgBridgeLatencyMs.toDouble())
                                put("maxBridgeLatencyMs", bucket.maxBridgeLatencyMs)
                                put("wsStabilityPercent", bucket.wsStabilityPercent.toDouble())
                                put("disconnectCount", bucket.disconnectCount)
                                put("avgFirestoreLatencyMs", bucket.avgFirestoreLatencyMs.toDouble())
                                put("firestoreOpsCount", bucket.firestoreOpsCount)
                                put("firestoreSuccessCount", bucket.firestoreSuccessCount)
                                put("firestoreQueuedOrFailedCount", bucket.firestoreQueuedOrFailedCount)
                            }
                        )
                    }
                }
            )

            put(
                "bridgeLatencySamples",
                JSONArray().apply {
                    recentBridge.forEach { sample ->
                        put(
                            JSONObject().apply {
                                put("timestampMs", sample.timestampMs)
                                put("timestampIso", isoFormatter.format(Date(sample.timestampMs)))
                                put("latencyMs", sample.latencyMs)
                                put("endpoint", sample.endpoint)
                                put("success", sample.success)
                            }
                        )
                    }
                }
            )

            put(
                "websocketTransitions",
                JSONArray().apply {
                    recentWs.forEach { transition ->
                        put(
                            JSONObject().apply {
                                put("timestampMs", transition.timestampMs)
                                put("timestampIso", isoFormatter.format(Date(transition.timestampMs)))
                                put("status", transition.status.name)
                                put("activeClients", transition.activeClients)
                                put("note", transition.note)
                            }
                        )
                    }
                }
            )

            put(
                "firestoreSyncSamples",
                JSONArray().apply {
                    recentFirestore.forEach { sample ->
                        put(
                            JSONObject().apply {
                                put("timestampMs", sample.timestampMs)
                                put("timestampIso", isoFormatter.format(Date(sample.timestampMs)))
                                put("latencyMs", sample.latencyMs)
                                put("operation", sample.operation)
                                put("success", sample.success)
                                put("queuedOffline", sample.queuedOffline)
                                put("docPath", sample.docPath)
                            }
                        )
                    }
                }
            )

            put(
                "recentPacketEvents",
                JSONArray().apply {
                    recentPackets.forEach { pkt ->
                        put(
                            JSONObject().apply {
                                put("id", pkt.id)
                                put("timestampMs", pkt.timestampMs)
                                put("timestampIso", isoFormatter.format(Date(pkt.timestampMs)))
                                put("packetType", pkt.packetType)
                                put("sizeBytes", pkt.sizeBytes)
                                put("checksumHex", pkt.checksumHex)
                                put("direction", pkt.direction.name)
                                put("verificationState", pkt.verificationState.name)
                                put("summary", pkt.summary)
                            }
                        )
                    }
                }
            )
        }

        return root.toString(prettyIndentSpaces)
    }

    fun copySixtyMinuteDiagnosticsJsonToClipboard(
        context: Context,
        nowMs: Long = System.currentTimeMillis(),
        summaryOverride: SixtyMinuteBridgeDiagnosticsSummary? = null
    ): String? {
        val json = formatSixtyMinuteDiagnosticsJson(
            context = context,
            nowMs = nowMs,
            summaryOverride = summaryOverride
        )
        return if (ClipboardHelper.copyPlainText(
                context = context,
                label = "Gemi 60-Minute Connection & Sync Diagnostics (JSON)",
                text = json
            )
        ) {
            json
        } else {
            null
        }
    }

    fun resetForTest() {
        synchronized(lock) {
            bridgeLatencySamples.clear()
            wsTransitions.clear()
            firestoreSamples.clear()
            packetEvents.clear()
            packetCounter.set(1L)
            verifiedPacketsCounter.set(0L)
            currentWsStatus = WebSocketHealthStatus.STANDBY_LISTENING
            currentActiveClients = 0
            latestBridgeLatencyMs = 0L
            lastDisconnectTimestampMs = 0L
            lastConnectedTimestampMs = 0L
            lastFirestoreSyncMs = 0L
            lastFirestoreSyncSuccess = true
            lastChecksumHex = "0000"
            _telemetryState.value = BridgeAndSyncTelemetrySnapshot()
        }
    }

    private fun pruneLocked(nowMs: Long) {
        val cutoff = nowMs - WINDOW_MS
        while (bridgeLatencySamples.isNotEmpty() && (bridgeLatencySamples.first().timestampMs < cutoff || bridgeLatencySamples.size > MAX_SAMPLES)) {
            bridgeLatencySamples.removeFirst()
        }
        while (wsTransitions.isNotEmpty() && (wsTransitions.first().timestampMs < cutoff || wsTransitions.size > MAX_SAMPLES)) {
            wsTransitions.removeFirst()
        }
        while (firestoreSamples.isNotEmpty() && (firestoreSamples.first().timestampMs < cutoff || firestoreSamples.size > MAX_SAMPLES)) {
            firestoreSamples.removeFirst()
        }
    }

    private fun emitSnapshotLocked(nowMs: Long) {
        _telemetryState.value = BridgeAndSyncTelemetrySnapshot(
            wsHealthStatus = currentWsStatus,
            activeBrowserClientsCount = currentActiveClients,
            latestBridgeLatencyMs = latestBridgeLatencyMs,
            lastDisconnectTimestampMs = lastDisconnectTimestampMs,
            lastConnectedTimestampMs = lastConnectedTimestampMs,
            lastFirestoreSyncMs = lastFirestoreSyncMs,
            lastFirestoreSyncSuccess = lastFirestoreSyncSuccess,
            totalVerifiedPackets = verifiedPacketsCounter.get(),
            lastChecksumHex = lastChecksumHex,
            recentPacketEvents = packetEvents.toList(),
            sixtyMinuteSummary = buildSixtyMinuteSummaryLocked(nowMs)
        )
    }

    private fun buildSixtyMinuteSummaryLocked(nowMs: Long): SixtyMinuteBridgeDiagnosticsSummary {
        val windowEndMs = nowMs
        val windowStartMs = nowMs - WINDOW_MS

        val recentBridge = bridgeLatencySamples.filter { it.timestampMs in windowStartMs..windowEndMs }
        val recentFirestore = firestoreSamples.filter { it.timestampMs in windowStartMs..windowEndMs }
        val recentWs = wsTransitions.filter { it.timestampMs in windowStartMs..windowEndMs }

        val buckets = (0 until WINDOW_MINUTES).map { idx ->
            val bStart = windowStartMs + idx * MINUTE_MS
            val bEnd = if (idx == WINDOW_MINUTES - 1) windowEndMs + 1 else bStart + MINUTE_MS

            val bBridge = recentBridge.filter { it.timestampMs in bStart until bEnd }
            val bFirestore = recentFirestore.filter { it.timestampMs in bStart until bEnd }
            val bWs = recentWs.filter { it.timestampMs in bStart until bEnd }

            val avgBridge = if (bBridge.isEmpty()) 0f else bBridge.map { it.latencyMs }.average().toFloat()
            val maxBridge = bBridge.maxOfOrNull { it.latencyMs } ?: 0L

            val avgFs = if (bFirestore.isEmpty()) 0f else bFirestore.map { it.latencyMs }.average().toFloat()
            val fsSuccess = bFirestore.count { it.success && !it.queuedOffline }
            val fsQueuedOrFail = bFirestore.count { !it.success || it.queuedOffline }

            val disconnects = bWs.count { it.status == WebSocketHealthStatus.CLIENT_DISCONNECTED }
            val offlineErrors = bWs.count { it.status == WebSocketHealthStatus.OFFLINE_ERROR }
            val hasConnected = bWs.any { it.status == WebSocketHealthStatus.CONNECTED }

            val minuteStability = when {
                offlineErrors > 0 && !hasConnected -> (100f - offlineErrors * 35f).coerceIn(10f, 100f)
                disconnects > 0 -> (100f - disconnects * 20f).coerceIn(25f, 100f)
                else -> 100f
            }

            DiagnosticMinuteBucket(
                minuteIndex = idx,
                bucketStartMs = bStart,
                avgBridgeLatencyMs = avgBridge,
                maxBridgeLatencyMs = maxBridge,
                wsStabilityPercent = minuteStability,
                disconnectCount = disconnects,
                avgFirestoreLatencyMs = avgFs,
                firestoreOpsCount = bFirestore.size,
                firestoreSuccessCount = fsSuccess,
                firestoreQueuedOrFailedCount = fsQueuedOrFail
            )
        }

        val sortedBridgeLatencies = recentBridge.map { it.latencyMs }.sorted()
        val avgBridgeMs = if (sortedBridgeLatencies.isEmpty()) 0L else sortedBridgeLatencies.average().roundToInt().toLong()
        val p95BridgeMs = percentile95(sortedBridgeLatencies)
        val peakBridgeMs = sortedBridgeLatencies.lastOrNull() ?: 0L

        val sortedFsLatencies = recentFirestore.map { it.latencyMs }.sorted()
        val avgFsMs = if (sortedFsLatencies.isEmpty()) 0L else sortedFsLatencies.average().roundToInt().toLong()
        val p95FsMs = percentile95(sortedFsLatencies)

        val totalFsOps = recentFirestore.size
        val fsSuccessCount = recentFirestore.count { it.success && !it.queuedOffline }
        val fsQueuedCount = recentFirestore.count { it.queuedOffline }
        val fsSuccessRate = if (totalFsOps == 0) {
            100f
        } else {
            ((fsSuccessCount.toFloat() / totalFsOps.toFloat()) * 100f).coerceIn(0f, 100f)
        }

        val totalDisconnects = recentWs.count { it.status == WebSocketHealthStatus.CLIENT_DISCONNECTED }
        val totalConnects = recentWs.count { it.status == WebSocketHealthStatus.CONNECTED }
        val totalOfflineDrops = recentWs.count { it.status == WebSocketHealthStatus.OFFLINE_ERROR }
        val wsStability = if (recentWs.isEmpty()) {
            if (currentWsStatus == WebSocketHealthStatus.OFFLINE_ERROR) 65f else 100f
        } else {
            val avgBucketStability = buckets.map { it.wsStabilityPercent }.average().toFloat()
            val penalty = (totalDisconnects * 2.5f + totalOfflineDrops * 4.0f)
            (avgBucketStability - penalty * 0.25f).coerceIn(0f, 100f)
        }

        return SixtyMinuteBridgeDiagnosticsSummary(
            windowStartMs = windowStartMs,
            windowEndMs = windowEndMs,
            buckets = buckets,
            avgChromeBridgeLatencyMs = avgBridgeMs,
            p95ChromeBridgeLatencyMs = p95BridgeMs,
            peakChromeBridgeLatencyMs = peakBridgeMs,
            wsStabilityPercent = wsStability,
            wsDisconnectCount = totalDisconnects,
            wsConnectCount = totalConnects,
            avgFirestoreSyncLatencyMs = avgFsMs,
            p95FirestoreSyncLatencyMs = p95FsMs,
            firestoreSuccessRatePercent = fsSuccessRate,
            totalFirestoreOps = totalFsOps,
            offlineQueuedOps = fsQueuedCount,
            bridgeSampleCount = recentBridge.size,
            firestoreSampleCount = recentFirestore.size
        )
    }

    private fun percentile95(sortedValues: List<Long>): Long {
        if (sortedValues.isEmpty()) return 0L
        val idx = ((sortedValues.size - 1) * 0.95).roundToInt().coerceIn(0, sortedValues.lastIndex)
        return sortedValues[idx]
    }

    private fun computeShortChecksum(input: String): String {
        return try {
            val digest = MessageDigest.getInstance("SHA-256")
                .digest(input.toByteArray(Charsets.UTF_8))
            String.format("%02X%02X", digest[0].toInt() and 0xFF, digest[1].toInt() and 0xFF)
        } catch (_: Throwable) {
            Integer.toHexString(input.hashCode()).uppercase().takeLast(4).padStart(4, '0')
        }
    }
}
