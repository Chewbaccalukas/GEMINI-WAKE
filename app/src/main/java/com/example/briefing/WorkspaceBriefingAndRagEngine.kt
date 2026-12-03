package com.example.briefing

import android.content.Context
import android.util.Base64
import android.util.Log
import com.example.data.db.AppDatabase
import com.example.nexus.data.NexusWorkspaceRepository
import com.example.ui.auth.GoogleAuthManager
import com.example.voice.TextToSpeechManager
import com.google.firebase.Firebase
import com.google.firebase.ai.ai
import com.google.firebase.ai.type.Schema
import com.google.firebase.ai.type.generationConfig
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.concurrent.TimeUnit
import kotlin.math.ln
import kotlin.math.sqrt

private const val TAG = "WorkspaceBriefingRag"

data class HttpResponsePayload(
    val code: Int,
    val body: String
) {
    val isSuccessful: Boolean get() = code in 200..299
}

fun interface BriefingHttpTransport {
    suspend fun execute(
        method: String,
        url: String,
        bearerToken: String,
        jsonBody: String?
    ): HttpResponsePayload
}

class OkHttpBriefingTransport(
    private val client: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(60, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
        .build()
) : BriefingHttpTransport {
    override suspend fun execute(
        method: String,
        url: String,
        bearerToken: String,
        jsonBody: String?
    ): HttpResponsePayload = withContext(Dispatchers.IO) {
        val reqBuilder = Request.Builder()
            .url(url)
            .header("Authorization", "Bearer $bearerToken")
            .header("Accept", "application/json")
        if (method.equals("POST", ignoreCase = true)) {
            val mediaType = "application/json; charset=utf-8".toMediaType()
            reqBuilder.post((jsonBody ?: "{}").toRequestBody(mediaType))
        } else {
            reqBuilder.get()
        }
        client.newCall(reqBuilder.build()).execute().use { resp ->
            HttpResponsePayload(resp.code, resp.body?.string().orEmpty())
        }
    }
}

data class CalendarAgendaItem(
    val id: String,
    val summary: String,
    val startIso: String,
    val endIso: String,
    val location: String = ""
)

data class GmailUnreadDigestItem(
    val messageId: String,
    val threadId: String,
    val fromHeader: String,
    val subject: String,
    val snippet: String
)

sealed interface BriefingUiState {
    data object Idle : BriefingUiState
    data object Loading : BriefingUiState
    data class Ready(
        val events: List<CalendarAgendaItem>,
        val unreadEmails: List<GmailUnreadDigestItem>,
        val spokenDigest: String,
        val lastActionBanner: String? = null
    ) : BriefingUiState
    data class Error(val message: String, val requiresOAuthConsent: Boolean = false) : BriefingUiState
}

/**
 * Pillar 4A: Google Calendar & Gmail Spoken Workbench Briefing Service.
 * Uses real Google Calendar v3 + Gmail v1 REST endpoints authorized via OAuth 2.0 scopes
 * (`calendar.readonly`, `calendar.events`, `gmail.readonly`, `gmail.compose`) and `Firebase.ai`
 * (`gemini-3.8-flash`) spoken synthesis.
 */
object WorkspaceBriefingService {
    var transport: BriefingHttpTransport = OkHttpBriefingTransport()

    private val briefingModel by lazy {
        Firebase.ai.generativeModel("gemini-3.8-flash")
    }

    private val _uiState = MutableStateFlow<BriefingUiState>(BriefingUiState.Idle)
    val uiState: StateFlow<BriefingUiState> = _uiState.asStateFlow()

    suspend fun resolveAccessToken(context: Context): String? {
        val cached = GoogleAuthManager.briefingAccessToken.value?.trim()
        if (!cached.isNullOrBlank()) return cached
        return GoogleAuthManager.refreshBriefingAccessTokenSilently(context)
    }

    suspend fun fetchUpcomingCalendarEvents(
        accessToken: String,
        nowMs: Long = System.currentTimeMillis()
    ): Result<List<CalendarAgendaItem>> = withContext(Dispatchers.IO) {
        try {
            val isoFmt = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.US).apply {
                timeZone = TimeZone.getTimeZone("UTC")
            }
            val timeMin = URLEncoder.encode(isoFmt.format(Date(nowMs)), "UTF-8")
            val timeMax = URLEncoder.encode(isoFmt.format(Date(nowMs + 36L * 3600_000L)), "UTF-8")
            val url = "https://www.googleapis.com/calendar/v3/calendars/primary/events" +
                "?timeMin=$timeMin&timeMax=$timeMax&singleEvents=true&orderBy=startTime&maxResults=8"
            val resp = transport.execute("GET", url, accessToken, null)
            if (!resp.isSuccessful) {
                return@withContext Result.failure(
                    IllegalStateException("Calendar API HTTP ${resp.code}: ${resp.body.take(180)}")
                )
            }
            val root = JSONObject(resp.body)
            val items = root.optJSONArray("items") ?: JSONArray()
            val parsed = buildList {
                for (i in 0 until items.length()) {
                    val obj = items.optJSONObject(i) ?: continue
                    val startObj = obj.optJSONObject("start")
                    val endObj = obj.optJSONObject("end")
                    add(
                        CalendarAgendaItem(
                            id = obj.optString("id", "evt_$i"),
                            summary = obj.optString("summary", "(Untitled Event)"),
                            startIso = startObj?.optString("dateTime")
                                ?.takeIf { it.isNotBlank() }
                                ?: startObj?.optString("date").orEmpty(),
                            endIso = endObj?.optString("dateTime")
                                ?.takeIf { it.isNotBlank() }
                                ?: endObj?.optString("date").orEmpty(),
                            location = obj.optString("location", "")
                        )
                    )
                }
            }
            Result.success(parsed)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    suspend fun fetchPriorityUnreadEmails(
        accessToken: String,
        maxResults: Int = 5
    ): Result<List<GmailUnreadDigestItem>> = withContext(Dispatchers.IO) {
        try {
            val listUrl = "https://www.googleapis.com/gmail/v1/users/me/messages?q=is%3Aunread&maxResults=${maxResults.coerceIn(1, 10)}"
            val listResp = transport.execute("GET", listUrl, accessToken, null)
            if (!listResp.isSuccessful) {
                return@withContext Result.failure(
                    IllegalStateException("Gmail API HTTP ${listResp.code}: ${listResp.body.take(180)}")
                )
            }
            val root = JSONObject(listResp.body)
            val messages = root.optJSONArray("messages") ?: JSONArray()
            val out = mutableListOf<GmailUnreadDigestItem>()
            for (i in 0 until messages.length()) {
                val msgRef = messages.optJSONObject(i) ?: continue
                val msgId = msgRef.optString("id").trim()
                if (msgId.isEmpty()) continue
                val detailUrl = "https://www.googleapis.com/gmail/v1/users/me/messages/$msgId" +
                    "?format=metadata&metadataHeaders=From&metadataHeaders=Subject"
                val detailResp = transport.execute("GET", detailUrl, accessToken, null)
                if (!detailResp.isSuccessful) continue
                val detail = JSONObject(detailResp.body)
                val headers = detail.optJSONObject("payload")?.optJSONArray("headers") ?: JSONArray()
                var fromVal = ""
                var subjVal = "(No Subject)"
                for (h in 0 until headers.length()) {
                    val hObj = headers.optJSONObject(h) ?: continue
                    when (hObj.optString("name").lowercase(Locale.US)) {
                        "from" -> fromVal = hObj.optString("value")
                        "subject" -> subjVal = hObj.optString("value").ifBlank { "(No Subject)" }
                    }
                }
                out.add(
                    GmailUnreadDigestItem(
                        messageId = msgId,
                        threadId = detail.optString("threadId", ""),
                        fromHeader = fromVal.ifBlank { "Unknown Sender" },
                        subject = subjVal,
                        snippet = detail.optString("snippet", "").trim()
                    )
                )
            }
            Result.success(out)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    suspend fun generateAndSpeakBriefing(
        context: Context,
        speakAloud: Boolean = true,
        synthesizerOverride: (suspend (List<CalendarAgendaItem>, List<GmailUnreadDigestItem>) -> String)? = null
    ): BriefingUiState = withContext(Dispatchers.IO) {
        _uiState.value = BriefingUiState.Loading
        val token = resolveAccessToken(context)
        if (token.isNullOrBlank()) {
            val state = BriefingUiState.Error(
                message = "Connect Google Calendar & Gmail OAuth to generate your live spoken briefing.",
                requiresOAuthConsent = true
            )
            _uiState.value = state
            return@withContext state
        }
        val calRes = fetchUpcomingCalendarEvents(token)
        val mailRes = fetchPriorityUnreadEmails(token)
        if (calRes.isFailure && mailRes.isFailure) {
            val errMsg = calRes.exceptionOrNull()?.localizedMessage
                ?: mailRes.exceptionOrNull()?.localizedMessage
                ?: "Workspace API call failed."
            val state = BriefingUiState.Error(
                message = errMsg,
                requiresOAuthConsent = errMsg.contains("401") || errMsg.contains("403")
            )
            _uiState.value = state
            return@withContext state
        }
        val events = calRes.getOrDefault(emptyList())
        val emails = mailRes.getOrDefault(emptyList())
        try {
            val spoken = if (synthesizerOverride != null) {
                synthesizerOverride(events, emails)
            } else {
                val prompt = buildString {
                    append("You are Gemi delivering a concise, natural spoken workbench briefing (4-6 sentences).\n")
                    append("Upcoming Calendar Events (${events.size}):\n")
                    if (events.isEmpty()) append("- Clear schedule for the next 36 hours.\n")
                    events.forEach { e ->
                        append("- ${e.summary} at ${e.startIso}")
                        if (e.location.isNotBlank()) append(" (${e.location})")
                        append('\n')
                    }
                    append("\nPriority Unread Gmail (${emails.size}):\n")
                    if (emails.isEmpty()) append("- Inbox zero for unread priority messages.\n")
                    emails.forEach { m ->
                        append("- From ${m.fromHeader}: \"${m.subject}\" — ${m.snippet.take(120)}\n")
                    }
                    append("\nSummarize schedule priorities, highlight urgent emails, and offer to draft a reply or schedule a follow-up.")
                }
                val response = withTimeout(60_000L) {
                    briefingModel.generateContent(prompt)
                }
                response.text?.trim()?.takeIf { it.isNotBlank() }
                    ?: throw IllegalStateException("Gemini returned an empty briefing.")
            }
            val ready = BriefingUiState.Ready(
                events = events,
                unreadEmails = emails,
                spokenDigest = spoken
            )
            _uiState.value = ready
            if (speakAloud) {
                withContext(Dispatchers.Main) {
                    TextToSpeechManager.getActiveInstance()?.speak(spoken)
                }
            }
            ready
        } catch (e: TimeoutCancellationException) {
            Log.e(TAG, "Briefing synthesis timed out", e)
            val err = BriefingUiState.Error("Briefing synthesis timed out after 60s.")
            _uiState.value = err
            err
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.e(TAG, "Briefing synthesis failed", e)
            val err = BriefingUiState.Error(e.localizedMessage ?: "Briefing synthesis failed.")
            _uiState.value = err
            err
        }
    }

    suspend fun createGmailReplyDraft(
        accessToken: String,
        toAddressOrHeader: String,
        subject: String,
        bodyText: String,
        threadId: String? = null
    ): Result<String> = withContext(Dispatchers.IO) {
        try {
            val cleanSubject = if (subject.startsWith("Re:", ignoreCase = true)) subject else "Re: $subject"
            val rfc2822 = buildString {
                append("To: ").append(toAddressOrHeader.trim()).append("\r\n")
                append("Subject: ").append(cleanSubject.trim()).append("\r\n")
                append("Content-Type: text/plain; charset=\"UTF-8\"\r\n\r\n")
                append(bodyText.trim())
            }
            val rawB64Url = Base64.encodeToString(
                rfc2822.toByteArray(StandardCharsets.UTF_8),
                Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING
            )
            val msgJson = JSONObject().apply {
                put("raw", rawB64Url)
                if (!threadId.isNullOrBlank()) put("threadId", threadId)
            }
            val payload = JSONObject().put("message", msgJson).toString()
            val resp = transport.execute(
                method = "POST",
                url = "https://www.googleapis.com/gmail/v1/users/me/drafts",
                bearerToken = accessToken,
                jsonBody = payload
            )
            if (!resp.isSuccessful) {
                return@withContext Result.failure(
                    IllegalStateException("Gmail Draft HTTP ${resp.code}: ${resp.body.take(180)}")
                )
            }
            val draftId = JSONObject(resp.body).optString("id", "draft_created")
            val cur = _uiState.value
            if (cur is BriefingUiState.Ready) {
                _uiState.value = cur.copy(lastActionBanner = "Saved Gmail draft ($cleanSubject)")
            }
            Result.success(draftId)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    suspend fun scheduleCalendarFollowUp(
        accessToken: String,
        title: String,
        description: String,
        startEpochMs: Long = System.currentTimeMillis() + 3600_000L,
        durationMinutes: Int = 30
    ): Result<String> = withContext(Dispatchers.IO) {
        try {
            val isoFmt = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.US).apply {
                timeZone = TimeZone.getTimeZone("UTC")
            }
            val startIso = isoFmt.format(Date(startEpochMs))
            val endIso = isoFmt.format(Date(startEpochMs + durationMinutes.coerceIn(10, 240) * 60_000L))
            val body = JSONObject().apply {
                put("summary", title.trim().ifBlank { "Gemi Workbench Follow-Up" })
                put("description", description.trim())
                put("start", JSONObject().put("dateTime", startIso))
                put("end", JSONObject().put("dateTime", endIso))
            }.toString()
            val resp = transport.execute(
                method = "POST",
                url = "https://www.googleapis.com/calendar/v3/calendars/primary/events",
                bearerToken = accessToken,
                jsonBody = body
            )
            if (!resp.isSuccessful) {
                return@withContext Result.failure(
                    IllegalStateException("Calendar Create HTTP ${resp.code}: ${resp.body.take(180)}")
                )
            }
            val eventId = JSONObject(resp.body).optString("id", "event_created")
            val cur = _uiState.value
            if (cur is BriefingUiState.Ready) {
                _uiState.value = cur.copy(lastActionBanner = "Scheduled Calendar event: $title")
            }
            Result.success(eventId)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.failure(e)
        }
    }
}

enum class RagSourceKind(val badge: String) {
    CHAT_TURN("Chat Turn"),
    NEXUS_NOTE("Nexus Note")
}

data class RagDocumentInput(
    val docKey: String,
    val sourceKind: RagSourceKind,
    val title: String,
    val bodyText: String,
    val chatId: Long? = null,
    val messageId: Long? = null,
    val nexusFileId: String? = null,
    val timestampMs: Long = 0L
)

data class RagCitationHit(
    val docKey: String,
    val sourceKind: RagSourceKind,
    val title: String,
    val snippet: String,
    val hybridScore: Float,
    val chatId: Long? = null,
    val messageId: Long? = null,
    val nexusFileId: String? = null
)

/**
 * Pillar 4B: Hybrid Semantic Vector (256-dim L2 character 3-gram + token hashing) + Okapi BM25
 * Local Workbench Memory Engine.
 * Persists index metadata in `filesDir/workbench_hybrid_rag_index.json` — zero Room v29 schema changes.
 */
object HybridSemanticRagEngine {
    private const val VECTOR_DIM = 256
    private const val INDEX_FILENAME = "workbench_hybrid_rag_index.json"

    fun embedText256(text: String): FloatArray {
        val vec = FloatArray(VECTOR_DIM)
        val clean = text.lowercase(Locale.US).trim()
        if (clean.isEmpty()) return vec
        val tokens = tokenize(clean)
        for (tok in tokens) {
            val h = (tok.hashCode() and 0x7FFFFFFF) % VECTOR_DIM
            vec[h] += 1.6f
            if (tok.length >= 3) {
                for (i in 0..tok.length - 3) {
                    val tri = tok.substring(i, i + 3)
                    val th = (tri.hashCode() and 0x7FFFFFFF) % VECTOR_DIM
                    vec[th] += 0.65f
                }
            }
        }
        var normSq = 0f
        for (v in vec) normSq += v * v
        val norm = sqrt(normSq)
        if (norm > 1e-6f) {
            for (i in vec.indices) vec[i] /= norm
        }
        return vec
    }

    fun rankDocuments(
        query: String,
        documents: List<RagDocumentInput>,
        topK: Int = 12
    ): List<RagCitationHit> {
        val cleanQuery = query.trim()
        if (cleanQuery.isEmpty() || documents.isEmpty()) return emptyList()
        val queryVec = embedText256(cleanQuery)
        val queryTokens = tokenize(cleanQuery.lowercase(Locale.US)).distinct()

        val docTokenLists = documents.map { doc ->
            tokenize("${doc.title} ${doc.bodyText}".lowercase(Locale.US))
        }
        val avgDocLen = docTokenLists.map { it.size }.average().toFloat().coerceAtLeast(1f)
        val nDocs = documents.size
        val docFreq = HashMap<String, Int>()
        for (qTok in queryTokens) {
            docFreq[qTok] = docTokenLists.count { it.contains(qTok) }
        }

        val k1 = 1.4f
        val b = 0.75f

        return documents.mapIndexedNotNull { idx, doc ->
            val combinedText = "${doc.title}\n${doc.bodyText}"
            val docVec = embedText256(combinedText)
            var cosine = 0f
            for (d in 0 until VECTOR_DIM) {
                cosine += queryVec[d] * docVec[d]
            }

            val toks = docTokenLists[idx]
            var bm25 = 0f
            if (toks.isNotEmpty() && queryTokens.isNotEmpty()) {
                val counts = HashMap<String, Int>()
                toks.forEach { counts[it] = (counts[it] ?: 0) + 1 }
                for (qTok in queryTokens) {
                    val tf = (counts[qTok] ?: 0).toFloat()
                    if (tf <= 0f) continue
                    val df = (docFreq[qTok] ?: 0).toFloat()
                    val idf = ln(1f + (nDocs - df + 0.5f) / (df + 0.5f))
                    val denom = tf + k1 * (1f - b + b * (toks.size / avgDocLen))
                    bm25 += idf * ((tf * (k1 + 1f)) / denom)
                }
            }

            val normalizedBm25 = (bm25 / (bm25 + 2.5f)).coerceIn(0f, 1f)
            val hybrid = (0.55f * cosine.coerceAtLeast(0f)) + (0.45f * normalizedBm25)
            if (hybrid < 0.08f) return@mapIndexedNotNull null

            RagCitationHit(
                docKey = doc.docKey,
                sourceKind = doc.sourceKind,
                title = doc.title,
                snippet = extractBestSnippet(doc.bodyText, queryTokens),
                hybridScore = hybrid,
                chatId = doc.chatId,
                messageId = doc.messageId,
                nexusFileId = doc.nexusFileId
            )
        }
            .sortedByDescending { it.hybridScore }
            .take(topK)
    }

    suspend fun searchLiveWorkbenchMemory(
        context: Context,
        query: String,
        topK: Int = 12
    ): List<RagCitationHit> = withContext(Dispatchers.IO) {
        val appCtx = context.applicationContext
        val db = AppDatabase.getInstance(appCtx)
        val nexusRepo = NexusWorkspaceRepository(appCtx, db.nexusWorkspaceDao())
        val chats = runCatching { db.chatDao().getAllChatsSync() }.getOrDefault(emptyList())
        val chatTitleById = chats.associate { it.id to it.title }
        val recentMsgs = runCatching { db.messageDao().getRecentMessages(250).first() }.getOrDefault(emptyList())
        val nexusFiles = runCatching { nexusRepo.getAllFilesSync() }.getOrDefault(emptyList())

        val corpus = buildList {
            for (msg in recentMsgs) {
                val text = msg.content.trim()
                if (text.length < 4) continue
                val chatTitle = chatTitleById[msg.chatId] ?: "Chat #${msg.chatId}"
                add(
                    RagDocumentInput(
                        docKey = "msg_${msg.id}",
                        sourceKind = RagSourceKind.CHAT_TURN,
                        title = "$chatTitle • ${msg.sender}",
                        bodyText = text,
                        chatId = msg.chatId,
                        messageId = msg.id,
                        timestampMs = msg.timestamp
                    )
                )
            }
            for (file in nexusFiles) {
                add(
                    RagDocumentInput(
                        docKey = "nexus_${file.id}",
                        sourceKind = RagSourceKind.NEXUS_NOTE,
                        title = file.name,
                        bodyText = file.content,
                        nexusFileId = file.id,
                        timestampMs = file.updatedAt
                    )
                )
            }
        }
        persistLightweightSnapshotCount(appCtx, corpus.size)
        rankDocuments(query, corpus, topK)
    }

    private fun persistLightweightSnapshotCount(context: Context, indexedDocs: Int) {
        runCatching {
            val file = File(context.filesDir, INDEX_FILENAME)
            val meta = JSONObject()
                .put("indexedDocCount", indexedDocs)
                .put("vectorDim", VECTOR_DIM)
                .put("updatedAtMs", System.currentTimeMillis())
            file.writeText(meta.toString())
        }
    }

    private fun extractBestSnippet(body: String, queryTokens: List<String>): String {
        val clean = body.replace(Regex("\\s+"), " ").trim()
        if (clean.length <= 180) return clean
        val lower = clean.lowercase(Locale.US)
        val firstHitIdx = queryTokens
            .map { lower.indexOf(it) }
            .filter { it >= 0 }
            .minOrNull() ?: 0
        val start = (firstHitIdx - 40).coerceAtLeast(0)
        val end = (start + 180).coerceAtMost(clean.length)
        val prefix = if (start > 0) "…" else ""
        val suffix = if (end < clean.length) "…" else ""
        return "$prefix${clean.substring(start, end).trim()}$suffix"
    }

    private fun tokenize(lowerText: String): List<String> =
        lowerText.split(Regex("[^a-z0-9_]+")).filter { it.length >= 2 }
}
