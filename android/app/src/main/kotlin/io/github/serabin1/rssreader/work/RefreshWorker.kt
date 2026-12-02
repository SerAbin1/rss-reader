package io.github.serabin1.rssreader.work

import android.content.Context
import android.util.Log
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import io.github.serabin1.rssreader.RssApp
import io.github.serabin1.rssreader.data.RefreshSettings
import kotlinx.coroutines.CancellationException
import java.util.concurrent.TimeUnit

// Fetches feeds while the app is closed, so opening it shows what's new
// without waiting on a refresh, and notifies of new posts from the feeds that
// ask for it. A refresh in the app notifies of nothing: the posts are on
// screen.
class RefreshWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val app = applicationContext as RssApp
        val result = app.container.reader.refresh()
        Notifier.postNew(applicationContext, result.arrived)
        // Retry scheduling is best-effort: a failed refresh must still count as
        // one so WorkManager doesn't keep re-running it.
        try { scheduleRetries(result.transientFailures) } catch (e: Exception) {
            Log.w(TAG, "retry scheduling: ${e.message}")
        }
        // Feeds that carried only a link still need a body before their posts
        // can be read offline. Best-effort and bounded; the next run continues.
        try {
            app.container.reader.fillMissingBodies()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "offline bodies: ${e.message}")
        }
        return Result.success()
    }

    // Feeds that failed with a temporary error get their own one-time retry
    // work, rather than waiting for the next scheduled refresh. Each retry
    // waits for connectivity and backs off via WorkManager; the retry worker
    // stops after its attempt limit.
    private suspend fun scheduleRetries(feedUrls: List<String>) {
        if (feedUrls.isEmpty()) return
        val app = applicationContext as RssApp
        val settings = app.container.prefs.refreshSettings()
        for (feedUrl in feedUrls) {
            FeedRetryWorker.enqueue(applicationContext, feedUrl, settings)
        }
    }

    companion object {
        private const val NAME = "refresh"
        const val TAG = "RefreshWorker"

        // UPDATE rather than KEEP, so a changed interval or network rule takes
        // effect now instead of after the old schedule's next run.
        fun apply(context: Context, settings: RefreshSettings) {
            val work = WorkManager.getInstance(context)
            if (!settings.background) {
                work.cancelUniqueWork(NAME)
                return
            }
            val network = if (settings.backgroundUnmeteredOnly) NetworkType.UNMETERED else NetworkType.CONNECTED
            val request = PeriodicWorkRequestBuilder<RefreshWorker>(
                settings.backgroundIntervalMinutes.toLong(),
                TimeUnit.MINUTES,
            )
                .setConstraints(Constraints.Builder().setRequiredNetworkType(network).build())
                .build()
            work.enqueueUniquePeriodicWork(NAME, ExistingPeriodicWorkPolicy.UPDATE, request)
        }
    }
}
