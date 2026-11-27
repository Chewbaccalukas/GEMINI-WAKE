package com.example.studio.reddit

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

class RedditReplyWatcherWorker(
    appContext: Context,
    workerParams: WorkerParameters
) : CoroutineWorker(appContext, workerParams) {

    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        val pollResult = runCatching {
            RedditReplyWatcherManager.pollAllWatchedPostsNow(applicationContext)
        }.getOrElse {
            return@withContext if (runAttemptCount < 3) Result.retry() else Result.failure()
        }

        if (pollResult.checkedCount > 0 &&
            pollResult.errors.size >= pollResult.checkedCount &&
            runAttemptCount < 3
        ) {
            Result.retry()
        } else {
            Result.success()
        }
    }
}
