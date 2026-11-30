package io.github.serabin1.rssreader.work

import android.content.Context
import android.util.Log
import androidx.work.BackoffPolicy
import kotlinx.coroutines.CancellationException
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.Data
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequest
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import io.github.serabin1.rssreader.RssApp
import io.github.serabin1.rssreader.data.FeedRetryResult
import io.github.serabin1.rssreader.data.RefreshSettings
import java.util.concurrent.TimeUnit

// Retries a single feed that failed during a scheduled refresh with a
// temporary error (a timeout, a connection failure, a 5xx or 429 response).
//
// Instead of a custom retry loop or connectivity manager, this relies on
// WorkManager: the required-network constraint holds the work until the
// device is online, and the exponential backoff policy spaces the attempts
// out adaptively. The Reader caps the attempt count, so the worker returns
// failure once the limit is reached and WorkManager stops retrying — broken
// feeds are retried only within a reasonable limit.
class FeedRetryWorker(context: Context, val params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val feedUrl = params.inputData.getString(KEY_FEED_URL) ?: return Result.failure()
        return try {
            val reader = (applicationContext as RssApp).container.reader
            when (val outcome = reader.retryFeed(feedUrl)) {
                is FeedRetryResult.Success -> Result.success()
                is FeedRetryResult.TransientFailure -> if (outcome.attempts < MAX_RETRY_ATTEMPTS) {
                    // Let WorkManager retry after the backoff delay, once the
                    // network constraint is satisfied again.
                    Result.retry()
                } else {
                    Result.failure()
                }
                FeedRetryResult.PermanentFailure -> Result.failure()
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "retry $feedUrl: ${e.message}")
            Result.failure()
        }
    }

    companion object {
        private const val TAG = "FeedRetryWorker"
        private const val WORK_NAME_PREFIX = "retry-"
        private const val KEY_FEED_URL = "feedUrl"

        // Up to seven attempts at 1, 2, 4, 8, 16 and 32 minute intervals —
        // about an hour of retries before giving up until the next refresh.
        private const val MAX_RETRY_ATTEMPTS = 7
        private const val BACKOFF_INITIAL_MINUTES = 1L

        fun enqueue(context: Context, feedUrl: String, settings: RefreshSettings) {
            val network = if (settings.backgroundUnmeteredOnly) NetworkType.UNMETERED else NetworkType.CONNECTED
            val constraints = Constraints.Builder().setRequiredNetworkType(network).build()
            val input = Data.Builder().putString(KEY_FEED_URL, feedUrl).build()
            val request = OneTimeWorkRequest.Builder(FeedRetryWorker::class.java)
                .setInputData(input)
                .setConstraints(constraints)
                .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, BACKOFF_INITIAL_MINUTES, TimeUnit.MINUTES)
                .build()
            // REPLACE keeps at most one retry per feed: a new refresh that
            // fails the same feed supersedes a retry still waiting.
            WorkManager.getInstance(context)
                .enqueueUniqueWork("$WORK_NAME_PREFIX$feedUrl", ExistingWorkPolicy.REPLACE, request)
        }
    }
}
