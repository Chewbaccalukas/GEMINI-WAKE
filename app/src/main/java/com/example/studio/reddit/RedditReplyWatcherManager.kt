package com.example.studio.reddit

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import androidx.work.Constraints
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import com.example.BuildConfig
import com.example.MainActivity
import com.example.util.AppSettingsManager
import com.example.util.NotificationDeliveryMode
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import org.json.JSONTokener
import java.io.File
import java.io.IOException
import java.util.Locale
import java.util.UUID
import java.util.concurrent.TimeUnit

fun interface RedditPostSnapshotFetcher {
    suspend fun fetch(jsonUrl: String, userAgent: String): RedditPostSnapshot
}

object RedditReplyWatcherManager {

    val USER_AGENT: String = "android:${BuildConfig.APPLICATION_ID}:v${BuildConfig.VERSION_NAME}"
    const val WATCHED_FILE_NAME = "watched_reddit_posts.json"
    const val MAX_WATCHED_POSTS = 25
    const val UNIQUE_WORK_NAME = "reddit_reply_watcher_periodic_poll"
    const val NOTIFICATION_CHANNEL_ID = "reddit_reply_watcher_channel"
    const val SILENT_GATED_NOTIFICATION_CHANNEL_ID = "reddit_reply_watcher_visual_channel"
    private const val NOTIFICATION_CHANNEL_NAME = "Reddit Reply Watcher"
    private const val SILENT_GATED_CHANNEL_NAME = "Reddit Reply Watcher (Visual)"
    private const val BASE_NOTIFICATION_ID = 46000
    const val EXTRA_OPEN_REDDIT_WATCHER = "com.example.extra.OPEN_REDDIT_WATCHER"
    const val EXTRA_WATCHED_POST_ID = "com.example.extra.WATCHED_REDDIT_POST_ID"

    private val storageLock = Any()

    private val _watchedPosts = MutableStateFlow<List<WatchedRedditPost>>(emptyList())
    val watchedPosts: StateFlow<List<WatchedRedditPost>> = _watchedPosts.asStateFlow()

    private val httpClient: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(12, TimeUnit.SECONDS)
            .readTimeout(15, TimeUnit.SECONDS)
            .followRedirects(true)
            .build()
    }

    val defaultFetcher = RedditPostSnapshotFetcher { jsonUrl, userAgent ->
        withContext(Dispatchers.IO) {
            val request = Request.Builder()
                .url(jsonUrl)
                .header("User-Agent", userAgent)
                .header("Accept", "application/json")
                .get()
                .build()
            httpClient.newCall(request).execute().use { response ->
                if (!response.isSuccessful) {
                    throw IOException("Reddit returned HTTP ${response.code}")
                }
                val body = response.body?.string().orEmpty()
                if (body.isBlank()) {
                    throw IOException("Empty response body from Reddit")
                }
                parseRedditListingJson(body)
            }
        }
    }

    fun watchedPostsFile(context: Context): File = File(context.filesDir, WATCHED_FILE_NAME)

    fun loadWatchedPosts(context: Context): List<WatchedRedditPost> {
        synchronized(storageLock) {
            val file = watchedPostsFile(context)
            val parsed = if (!file.exists()) {
                emptyList()
            } else {
                runCatching {
                    val text = file.readText(Charsets.UTF_8)
                    if (text.isBlank()) emptyList() else parseWatchedPostsJson(text)
                }.getOrDefault(emptyList())
            }
            _watchedPosts.value = parsed
            return parsed
        }
    }

    internal fun resetInMemoryCacheForTests() {
        synchronized(storageLock) {
            _watchedPosts.value = emptyList()
        }
    }

    fun clearAllWatchedPosts(context: Context) {
        synchronized(storageLock) {
            val file = watchedPostsFile(context)
            if (file.exists()) {
                runCatching { file.delete() }
            }
            _watchedPosts.value = emptyList()
        }
        scheduleOrCancelPeriodicWatcher(context)
    }

    private fun writeWatchedPostsLocked(context: Context, posts: List<WatchedRedditPost>) {
        val array = JSONArray()
        posts.take(MAX_WATCHED_POSTS).forEach { post ->
            array.put(
                JSONObject().apply {
                    put("id", post.id)
                    put("postUrl", post.postUrl)
                    put("jsonUrl", post.jsonUrl)
                    put("title", post.title)
                    put("subreddit", post.subreddit)
                    put("lastKnownCommentCount", post.lastKnownCommentCount)
                    put("isActive", post.isActive)
                    put("lastCheckedAtMs", post.lastCheckedAtMs)
                    put("lastReplyDetectedAtMs", post.lastReplyDetectedAtMs)
                    put("lastNewRepliesDelta", post.lastNewRepliesDelta)
                    if (post.lastError != null) {
                        put("lastError", post.lastError)
                    }
                    put("createdAtMs", post.createdAtMs)
                }
            )
        }
        val root = JSONObject().apply {
            put("version", 1)
            put("posts", array)
        }
        val file = watchedPostsFile(context)
        file.parentFile?.mkdirs()
        file.writeText(root.toString(2), Charsets.UTF_8)
    }

    internal fun parseWatchedPostsJson(rawJson: String): List<WatchedRedditPost> {
        val root = JSONObject(rawJson)
        val array = root.optJSONArray("posts") ?: return emptyList()
        val list = ArrayList<WatchedRedditPost>(array.length())
        for (i in 0 until array.length()) {
            val obj = array.optJSONObject(i) ?: continue
            val postUrl = obj.optString("postUrl").trim()
            if (postUrl.isBlank()) continue
            val jsonUrl = obj.optString("jsonUrl").ifBlank { toPublicJsonUrl(postUrl) ?: continue }
            list.add(
                WatchedRedditPost(
                    id = obj.optString("id").ifBlank { UUID.randomUUID().toString() },
                    postUrl = postUrl,
                    jsonUrl = jsonUrl,
                    title = obj.optString("title"),
                    subreddit = obj.optString("subreddit"),
                    lastKnownCommentCount = obj.optInt("lastKnownCommentCount", 0).coerceAtLeast(0),
                    isActive = obj.optBoolean("isActive", true),
                    lastCheckedAtMs = obj.optLong("lastCheckedAtMs", 0L),
                    lastReplyDetectedAtMs = obj.optLong("lastReplyDetectedAtMs", 0L),
                    lastNewRepliesDelta = obj.optInt("lastNewRepliesDelta", 0).coerceAtLeast(0),
                    lastError = obj.optString("lastError").takeIf { it.isNotBlank() },
                    createdAtMs = obj.optLong("createdAtMs", System.currentTimeMillis())
                )
            )
        }
        return list.sortedByDescending { it.createdAtMs }.take(MAX_WATCHED_POSTS)
    }

    /**
     * Normalizes Reddit post URLs (`reddit.com`, `www.reddit.com`, `old.reddit.com`, `np.reddit.com`,
     * `m.reddit.com`, `redd.it/<id>`) into a canonical `https://www.reddit.com/.../` URL.
     */
    fun normalizePostUrl(rawUrl: String): String? {
        val trimmed = rawUrl.trim()
        if (trimmed.isBlank()) return null
        val withScheme = if (trimmed.startsWith("http://", ignoreCase = true) ||
            trimmed.startsWith("https://", ignoreCase = true)
        ) {
            trimmed
        } else {
            "https://$trimmed"
        }

        val parsed = runCatching { Uri.parse(withScheme) }.getOrNull() ?: return null
        val host = parsed.host?.lowercase(Locale.US)?.trim() ?: return null
        val segments = parsed.pathSegments
            ?.map { it.removeSuffix(".json") }
            ?.filter { it.isNotBlank() }
            .orEmpty()

        return when {
            host == "redd.it" || host == "www.redd.it" -> {
                val postId = segments.firstOrNull() ?: return null
                "https://www.reddit.com/comments/$postId/"
            }
            host == "reddit.com" || host.endsWith(".reddit.com") -> {
                val commentsIndex = segments.indexOf("comments")
                if (commentsIndex == -1 || commentsIndex + 1 >= segments.size) {
                    return null
                }
                val pathJoined = segments.joinToString("/")
                "https://www.reddit.com/$pathJoined/"
            }
            else -> null
        }
    }

    fun toPublicJsonUrl(rawUrl: String): String? {
        val canonical = normalizePostUrl(rawUrl) ?: return null
        return "${canonical.trimEnd('/')}.json"
    }

    fun extractSubredditFromPostUrl(postUrl: String): String {
        val segments = runCatching { Uri.parse(postUrl).pathSegments }.getOrNull().orEmpty()
        val rIndex = segments.indexOfFirst { it.equals("r", ignoreCase = true) }
        return if (rIndex != -1 && rIndex + 1 < segments.size) {
            segments[rIndex + 1]
        } else {
            ""
        }
    }

    fun parseRedditListingJson(jsonString: String): RedditPostSnapshot {
        val tokener = JSONTokener(jsonString.trim()).nextValue()
        val rootListing = when (tokener) {
            is JSONArray -> tokener.optJSONObject(0)
            is JSONObject -> tokener
            else -> null
        } ?: throw IOException("Unexpected Reddit JSON root type")

        val children = rootListing.optJSONObject("data")?.optJSONArray("children")
            ?: throw IOException("Missing data.children in Reddit response")
        val postData = children.optJSONObject(0)?.optJSONObject("data")
            ?: throw IOException("Missing post payload in Reddit listing")

        val title = postData.optString("title").trim()
        val subreddit = postData.optString("subreddit").trim()
        val numComments = postData.optInt("num_comments", -1)
        if (numComments < 0) {
            throw IOException("Missing num_comments field in Reddit post data")
        }
        val permalink = postData.optString("permalink").takeIf { it.isNotBlank() }
        return RedditPostSnapshot(
            title = title,
            subreddit = subreddit,
            numComments = numComments,
            permalink = permalink
        )
    }

    suspend fun addWatchedPost(
        context: Context,
        rawUrl: String,
        fallbackTitle: String = "",
        fetcher: RedditPostSnapshotFetcher? = defaultFetcher
    ): Result<WatchedRedditPost> {
        val canonicalUrl = normalizePostUrl(rawUrl)
            ?: return Result.failure(IllegalArgumentException("Enter a valid Reddit post URL (e.g. reddit.com/r/.../comments/...)"))
        val jsonUrl = "${canonicalUrl.trimEnd('/')}.json"
        val urlSubreddit = extractSubredditFromPostUrl(canonicalUrl)

        var snapshot: RedditPostSnapshot? = null
        var initialError: String? = null
        if (fetcher != null) {
            runCatching {
                fetcher.fetch(jsonUrl, USER_AGENT)
            }.onSuccess {
                snapshot = it
            }.onFailure { err ->
                initialError = err.message ?: "Saved offline (will sync when online)"
            }
        }

        val now = System.currentTimeMillis()
        val newItem = WatchedRedditPost(
            id = UUID.randomUUID().toString(),
            postUrl = canonicalUrl,
            jsonUrl = jsonUrl,
            title = snapshot?.title?.ifBlank { null }
                ?: fallbackTitle.trim().ifBlank { "Watched post in r/${urlSubreddit.ifBlank { "reddit" }}" },
            subreddit = snapshot?.subreddit?.ifBlank { null } ?: urlSubreddit,
            lastKnownCommentCount = snapshot?.numComments ?: 0,
            isActive = true,
            lastCheckedAtMs = if (snapshot != null) now else 0L,
            lastReplyDetectedAtMs = 0L,
            lastNewRepliesDelta = 0,
            lastError = initialError,
            createdAtMs = now
        )

        val savedPost = synchronized(storageLock) {
            val current = if (_watchedPosts.value.isNotEmpty() || !watchedPostsFile(context).exists()) {
                _watchedPosts.value
            } else {
                loadWatchedPosts(context)
            }
            val existing = current.firstOrNull { it.postUrl.equals(canonicalUrl, ignoreCase = true) }
            val resolved = if (existing != null) {
                existing.copy(
                    title = snapshot?.title?.ifBlank { null } ?: existing.title,
                    subreddit = snapshot?.subreddit?.ifBlank { null } ?: existing.subreddit,
                    lastKnownCommentCount = snapshot?.numComments ?: existing.lastKnownCommentCount,
                    isActive = true,
                    lastCheckedAtMs = if (snapshot != null) now else existing.lastCheckedAtMs,
                    lastError = initialError
                )
            } else {
                newItem
            }
            val merged = (listOf(resolved) + current.filterNot {
                it.id == resolved.id || it.postUrl.equals(canonicalUrl, ignoreCase = true)
            }).take(MAX_WATCHED_POSTS)
            writeWatchedPostsLocked(context, merged)
            _watchedPosts.value = merged
            resolved
        }

        scheduleOrCancelPeriodicWatcher(context)
        return Result.success(savedPost)
    }

    fun toggleWatchedPostActive(context: Context, postId: String): List<WatchedRedditPost> {
        val updated = synchronized(storageLock) {
            val current = if (_watchedPosts.value.isNotEmpty() || !watchedPostsFile(context).exists()) {
                _watchedPosts.value
            } else {
                loadWatchedPosts(context)
            }
            val next = current.map { post ->
                if (post.id == postId) post.copy(isActive = !post.isActive) else post
            }
            writeWatchedPostsLocked(context, next)
            _watchedPosts.value = next
            next
        }
        scheduleOrCancelPeriodicWatcher(context)
        return updated
    }

    fun deleteWatchedPost(context: Context, postId: String): List<WatchedRedditPost> {
        val updated = synchronized(storageLock) {
            val current = if (_watchedPosts.value.isNotEmpty() || !watchedPostsFile(context).exists()) {
                _watchedPosts.value
            } else {
                loadWatchedPosts(context)
            }
            val next = current.filterNot { it.id == postId }
            writeWatchedPostsLocked(context, next)
            _watchedPosts.value = next
            next
        }
        scheduleOrCancelPeriodicWatcher(context)
        return updated
    }

    suspend fun pollAllWatchedPostsNow(
        context: Context,
        fetcher: RedditPostSnapshotFetcher = defaultFetcher,
        nowMs: Long = System.currentTimeMillis()
    ): RedditWatcherPollResult {
        val snapshotList = loadWatchedPosts(context)
        val activePosts = snapshotList.filter { it.isActive }
        if (activePosts.isEmpty()) {
            return RedditWatcherPollResult(checkedCount = 0, notifiedPostsCount = 0, totalNewComments = 0)
        }

        var checked = 0
        var notifiedPosts = 0
        var totalDelta = 0
        val errors = mutableListOf<String>()
        val updatedById = LinkedHashMap<String, WatchedRedditPost>()

        for (post in activePosts) {
            checked++
            runCatching {
                fetcher.fetch(post.jsonUrl, USER_AGENT)
            }.onSuccess { remote ->
                val delta = (remote.numComments - post.lastKnownCommentCount).coerceAtLeast(0)
                val updated = post.copy(
                    title = remote.title.ifBlank { post.title },
                    subreddit = remote.subreddit.ifBlank { post.subreddit },
                    lastKnownCommentCount = remote.numComments,
                    lastCheckedAtMs = nowMs,
                    lastReplyDetectedAtMs = if (delta > 0) nowMs else post.lastReplyDetectedAtMs,
                    lastNewRepliesDelta = if (delta > 0) delta else post.lastNewRepliesDelta,
                    lastError = null
                )
                updatedById[post.id] = updated
                if (delta > 0) {
                    notifiedPosts++
                    totalDelta += delta
                    notifyNewReplies(context, updated, delta)
                }
            }.onFailure { err ->
                val msg = err.message ?: "Failed to check post"
                errors.add("${post.title.take(36)}: $msg")
                updatedById[post.id] = post.copy(
                    lastCheckedAtMs = nowMs,
                    lastError = msg
                )
            }
        }

        synchronized(storageLock) {
            val latest = if (_watchedPosts.value.isNotEmpty() || !watchedPostsFile(context).exists()) {
                _watchedPosts.value
            } else {
                loadWatchedPosts(context)
            }
            val merged = latest.map { item -> updatedById[item.id] ?: item }
            writeWatchedPostsLocked(context, merged)
            _watchedPosts.value = merged
        }

        return RedditWatcherPollResult(
            checkedCount = checked,
            notifiedPostsCount = notifiedPosts,
            totalNewComments = totalDelta,
            errors = errors
        )
    }

    fun scheduleOrCancelPeriodicWatcher(context: Context) {
        val hasActive = loadWatchedPosts(context).any { it.isActive }
        runCatching {
            val workManager = WorkManager.getInstance(context)
            if (hasActive) {
                val constraints = Constraints.Builder()
                    .setRequiredNetworkType(NetworkType.CONNECTED)
                    .build()
                val request = PeriodicWorkRequestBuilder<RedditReplyWatcherWorker>(15, TimeUnit.MINUTES)
                    .setConstraints(constraints)
                    .build()
                workManager.enqueueUniquePeriodicWork(
                    UNIQUE_WORK_NAME,
                    ExistingPeriodicWorkPolicy.KEEP,
                    request
                )
            } else {
                workManager.cancelUniqueWork(UNIQUE_WORK_NAME)
            }
        }
    }

    fun notifyNewReplies(
        context: Context,
        post: WatchedRedditPost,
        newRepliesDelta: Int
    ): Boolean {
        if (newRepliesDelta <= 0) return false
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val granted = ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.POST_NOTIFICATIONS
            ) == PackageManager.PERMISSION_GRANTED
            if (!granted) return false
        }

        ensureNotificationChannel(context)

        val launchIntent = Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
            putExtra(EXTRA_OPEN_REDDIT_WATCHER, true)
            putExtra(EXTRA_WATCHED_POST_ID, post.id)
        }
        val notifId = BASE_NOTIFICATION_ID + (post.id.hashCode() and 0x0FFF)
        val pendingIntent = PendingIntent.getActivity(
            context,
            notifId,
            launchIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val subPrefix = post.subreddit.takeIf { it.isNotBlank() }?.let { "r/$it • " } ?: ""
        val replyWord = if (newRepliesDelta == 1) "reply" else "replies"
        val titleText = "$newRepliesDelta new Reddit $replyWord"
        val bodyText = "$subPrefix${post.title} (${post.lastKnownCommentCount} total comments)"

        val configuredMode = runCatching {
            AppSettingsManager.getNotificationDeliveryMode(context)
        }.getOrDefault(NotificationDeliveryMode.AUDIBLE)
        val audioGated = com.example.voice.AudioStateMediator.shouldSuppressAudibleFeedback()
        val effectiveMode = com.example.voice.AudioStateMediator.resolveEffectiveNotificationDeliveryMode(configuredMode)
        val targetChannelId = if (audioGated) SILENT_GATED_NOTIFICATION_CHANNEL_ID else NOTIFICATION_CHANNEL_ID

        val builder = NotificationCompat.Builder(context, targetChannelId)
            .setSmallIcon(android.R.drawable.ic_dialog_email)
            .setContentTitle(titleText)
            .setContentText(bodyText)
            .setStyle(NotificationCompat.BigTextStyle().bigText(bodyText))
            .setAutoCancel(true)
            .setContentIntent(pendingIntent)

        if (audioGated) {
            builder.setPriority(NotificationCompat.PRIORITY_LOW)
                .setSound(null)
                .setVibrate(longArrayOf(0L))
                .setSilent(true)
            com.example.voice.AudioStateMediator.dispatchSystemCue(
                context = context,
                category = "REDDIT_REPLY_WATCHER",
                summary = titleText,
                hapticPattern = if (configuredMode != NotificationDeliveryMode.SILENT) {
                    com.example.voice.HapticPatternType.VOICE_COMMAND_TRIGGERED
                } else {
                    null
                },
                emitVisualBanner = false,
                audibleAction = {}
            )
        } else {
            when (effectiveMode) {
                NotificationDeliveryMode.AUDIBLE -> {
                    builder.setPriority(NotificationCompat.PRIORITY_HIGH)
                        .setDefaults(NotificationCompat.DEFAULT_ALL)
                        .setSilent(false)
                }
                NotificationDeliveryMode.VIBRATION -> {
                    builder.setPriority(NotificationCompat.PRIORITY_DEFAULT)
                        .setSound(null)
                        .setVibrate(longArrayOf(0L, 180L, 90L, 180L))
                        .setSilent(false)
                }
                NotificationDeliveryMode.SILENT -> {
                    builder.setPriority(NotificationCompat.PRIORITY_LOW)
                        .setSound(null)
                        .setVibrate(longArrayOf(0L))
                        .setSilent(true)
                }
            }
        }

        return try {
            NotificationManagerCompat.from(context).notify(notifId, builder.build())
            true
        } catch (_: SecurityException) {
            false
        }
    }

    private fun ensureNotificationChannel(context: Context) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
                ?: return
            if (manager.getNotificationChannel(NOTIFICATION_CHANNEL_ID) == null) {
                val channel = NotificationChannel(
                    NOTIFICATION_CHANNEL_ID,
                    NOTIFICATION_CHANNEL_NAME,
                    NotificationManager.IMPORTANCE_HIGH
                ).apply {
                    description = "Notifies you when new comments arrive on Reddit posts you are watching."
                }
                manager.createNotificationChannel(channel)
            }
            if (manager.getNotificationChannel(SILENT_GATED_NOTIFICATION_CHANNEL_ID) == null) {
                val silentChannel = NotificationChannel(
                    SILENT_GATED_NOTIFICATION_CHANNEL_ID,
                    SILENT_GATED_CHANNEL_NAME,
                    NotificationManager.IMPORTANCE_LOW
                ).apply {
                    description = "Visual-only Reddit watcher alerts used while voice listening or processing is active."
                    setSound(null, null)
                    enableVibration(false)
                }
                manager.createNotificationChannel(silentChannel)
            }
        }
    }
}
