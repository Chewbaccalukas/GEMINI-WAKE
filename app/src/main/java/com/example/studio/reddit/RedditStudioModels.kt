package com.example.studio.reddit

import java.util.UUID

enum class RedditRefinementStyle(
    val label: String,
    val chipTestTag: String
) {
    TIGHTEN("Tighten", "reddit_refine_tighten_chip"),
    BULLETIZE("Bulletize", "reddit_refine_bulletize_chip"),
    CASUAL_TONE("Casual Tone", "reddit_refine_casual_chip")
}

data class RedditPostDraft(
    val id: String = UUID.randomUUID().toString(),
    val subreddit: String = "",
    val title: String = "",
    val bodyMarkdown: String = "",
    val flair: String = "",
    val updatedAtMs: Long = System.currentTimeMillis(),
    val createdAtMs: Long = updatedAtMs
)

data class WatchedRedditPost(
    val id: String = UUID.randomUUID().toString(),
    val postUrl: String,
    val jsonUrl: String,
    val title: String,
    val subreddit: String,
    val lastKnownCommentCount: Int = 0,
    val isActive: Boolean = true,
    val lastCheckedAtMs: Long = 0L,
    val lastReplyDetectedAtMs: Long = 0L,
    val lastNewRepliesDelta: Int = 0,
    val lastError: String? = null,
    val createdAtMs: Long = System.currentTimeMillis()
)

data class RedditPostSnapshot(
    val title: String,
    val subreddit: String,
    val numComments: Int,
    val permalink: String? = null
)

data class RedditWatcherPollResult(
    val checkedCount: Int,
    val notifiedPostsCount: Int,
    val totalNewComments: Int,
    val errors: List<String> = emptyList()
)
