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
        }.getOrElse { err ->
            com.example.util.rethrowIfCancellation(err)
            return@withContext if (runAttemptCount < 3) {
                Result.retry()
            } else {
                com.example.sync.BackgroundSyncSnackbarNotifier.notifySyncFailed(
                    workerLabel = "Reddit reply watcher",
                    detail = err.localizedMessage
                )
                Result.failure()
            }
        }

        if (pollResult.checkedCount > 0 && pollResult.errors.size >= pollResult.checkedCount) {
            if (runAttemptCount < 3) {
                Result.retry()
            } else {
                com.example.sync.BackgroundSyncSnackbarNotifier.notifySyncFailed("Reddit reply watcher")
                Result.failure()
            }
        } else {
            Result.success()
        }
    }
}
