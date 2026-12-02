package io.github.serabin1.rssreader.data

import android.util.Log
import io.github.serabin1.rssreader.core.Feed
import io.github.serabin1.rssreader.core.Opml
import io.github.serabin1.rssreader.core.Post
import io.github.serabin1.rssreader.core.ReadState
import io.github.serabin1.rssreader.core.Reconcile
import io.github.serabin1.rssreader.core.RemoteFeed
import io.github.serabin1.rssreader.core.Subscriptions
import io.github.serabin1.rssreader.core.SyncState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.ConcurrentHashMap

data class RefreshProgress(val settled: Int, val total: Int)

// The outcome of fetching a single feed.
sealed interface FetchOutcome {
    object Success : FetchOutcome
    data class Failure(val message: String, val transient: Boolean) : FetchOutcome
}

data class FeedFetchResult(
    val feedUrl: String,
    val outcome: FetchOutcome,
    val stored: List<ArticleEntity>,
)

data class FetchBatch(val arrived: List<ArticleEntity>, val transientFailures: List<String>)

// The outcome of refreshing every feed: the newly stored posts that should
// notify, plus the feeds that failed with a temporary error and may be
// retried before the next scheduled refresh.
data class RefreshResult(val arrived: List<ArticleEntity>, val transientFailures: List<String> = emptyList())

// The outcome of retrying one feed (manually from the feed list, or
// automatically from a WorkManager retry).
sealed interface FeedRetryResult {
    object Success : FeedRetryResult
    // A transient failure; attempts is the consecutive failure count.
    data class TransientFailure(val attempts: Int) : FeedRetryResult
    object PermanentFailure : FeedRetryResult
}

// "Disable all" wins over everything; otherwise "All notifications" overrides
// each feed's switch, whose value is left untouched so it takes over again as
// soon as the global switch is off.
fun shouldNotify(settings: RefreshSettings, feedNotify: Boolean): Boolean =
    !settings.disableAllNotifications && (settings.notifyAll || feedNotify)

// What the app does, minus how it looks: the Android counterpart of the web
// app's src/scripts/app.ts. Local state is authoritative and saved first;
// sync is best-effort on top, with the same rules — server-owned feed
// membership, a max()-merged watermark, and no push from a degraded load
// without asking.
//
// One difference: the web app keeps no posts, while this app keeps a list of
// the unread ones (title and link only), so what a background refresh found
// is on screen at launch. Read posts stay listed (greyed) until the next
// refresh or launch drops them.
@OptIn(ExperimentalCoroutinesApi::class)
class Reader(
    db: AppDatabase,
    private val prefs: Prefs,
    private val fetcher: FeedFetcher,
    private val articleBodies: ArticleBodySource,
    private val sync: SyncApi,
    private val curated: CuratedFeeds,
    private val scope: CoroutineScope,
) {
    private val feeds = db.feedDao()
    private val articles = db.articleDao()

    private val refreshMutex = Mutex()
    private val _progress = MutableStateFlow<RefreshProgress?>(null)
    val progress: StateFlow<RefreshProgress?> = _progress.asStateFlow()

    // Set once this process has reconciled feeds with the group; until then a
    // watermark push could be based on a feed list the group has moved past.
    @Volatile private var feedsReconciled = false

    // The last watermark the server is known to hold, so a degraded load only
    // asks about pushing when there's actually something unsent.
    @Volatile private var remoteWatermark: Long? = null

    // Asked at most once per refresh, as on the web: every later read in the
    // same degraded state would pose the identical question.
    @Volatile private var degradedPrompted = false
    @Volatile private var readWhileDegraded = false
    private val _degradedPush = MutableStateFlow<Int?>(null)

    /** Failed-feed count while the "sync anyway?" question is open, else null. */
    val degradedPush: StateFlow<Int?> = _degradedPush.asStateFlow()

    private val _syncProblem = MutableStateFlow<String?>(null)
    val syncProblem: StateFlow<String?> = _syncProblem.asStateFlow()

    val lastReadAt: Flow<Long?> = prefs.lastReadAt
    val lastRefreshAt: Flow<Long?> = prefs.lastRefreshAt
    val deviceToken: Flow<String?> = prefs.deviceToken
    // Room re-runs a query on any write to its tables, so a refresh would
    // re-emit these once per feed even when nothing they return changed.
    val allFeeds: Flow<List<FeedEntity>> = feeds.observeAll().distinctUntilChanged()
    // The unread posts plus any read since the last prune.
    val listed: Flow<List<ArticleRow>> = prefs.listedAfter.flatMapLatest { articles.observeListed(after(it)) }.distinctUntilChanged()
    val favourites: Flow<List<ArticleRow>> = articles.observeFavourites().distinctUntilChanged()
    val unreadOverrides: Flow<List<ArticleRow>> = articles.observeUnreadOverrides().distinctUntilChanged()
    val favouriteCount: Flow<Int> = articles.observeFavouriteCount().distinctUntilChanged()

    // A read post seen on a feed's page has no row, so it gets one first.
    suspend fun setFavourite(article: ArticleRow, favourite: Boolean) {
        articles.insertNew(
            listOf(ArticleEntity(article.feedUrl, article.guid, article.feedTitle, article.title, article.link, article.publishedAt, content = article.content)),
        )
        articles.setFavourite(article.feedUrl, article.guid, favourite)
    }

    // "Mark unread": a local-only flag that overrides the watermark in the UI.
    // The row is kept (prune exempts it) so the flag has somewhere to live;
    // inserting first covers the case where the row was already pruned.
    suspend fun setUnread(article: ArticleRow, unread: Boolean) {
        articles.insertNew(
            listOf(ArticleEntity(article.feedUrl, article.guid, article.feedTitle, article.title, article.link, article.publishedAt, article.favourite, content = article.content)),
        )
        articles.setUnread(article.feedUrl, article.guid, unread)
    }

    // Each feed's posts as last fetched, read ones included, for the feed's
    // own page. store() drops the read ones, so this is the only place they
    // live. shortcut: memory only, so after a process restart the first open
    // refetches; persist them if that wait shows up.
    private val fetched = ConcurrentHashMap<String, List<Post>>()

    suspend fun feedPosts(feedUrl: String): List<Post> =
        fetched[feedUrl] ?: fetcher.fetch(feedUrl).posts.also { fetched[feedUrl] = it }
    val unreadCounts: Flow<List<FeedCount>> = lastReadAt.flatMapLatest { articles.observeUnreadCounts(after(it)) }.distinctUntilChanged()
    val refreshSettings: Flow<RefreshSettings> = prefs.refreshSettings

    suspend fun setRefreshSettings(value: RefreshSettings) = prefs.setRefreshSettings(value)

    val startScreen: Flow<StartScreen> = prefs.startScreen
    suspend fun setStartScreen(value: StartScreen) = prefs.setStartScreen(value)

    private fun after(watermark: Long?) = watermark ?: Long.MIN_VALUE

    // ---- Refresh -----------------------------------------------------------

    suspend fun setNotify(feedUrl: String, notify: Boolean) = feeds.setNotify(feedUrl, notify)

    /**
     * Fetches every feed and syncs. A refresh already running is not doubled up.
     * Returns the posts it stored for the first time that should notify —
     * empty if it didn't run — plus the feeds that failed with a temporary
     * error and may be retried before the next scheduled refresh.
     */
    suspend fun refresh(): RefreshResult {
        if (!refreshMutex.tryLock()) return RefreshResult(emptyList())
        try {
            return doRefresh()
        } finally {
            _progress.value = null
            refreshMutex.unlock()
        }
    }

    private suspend fun doRefresh(): RefreshResult = coroutineScope {
        val token = prefs.deviceToken()
        val settings = prefs.refreshSettings()
        feedsReconciled = false
        degradedPrompted = false
        readWhileDegraded = false
        _degradedPush.value = null

        prune()
        applyCurated(curated.load())

        // Both sync calls race the fetch, as on the web. Posts are fetched
        // alongside the watermark pull but stored only once it's in, so posts
        // read on another device are never stored here, nor notified as new.
        // Pulling is safe before the load is known to be complete — max()
        // only moves it forward; only the push waits for the end.
        val watermark = async {
            if (token != null) pullWatermarkWithin(token)
            prefs.lastReadAt()
        }
        val reconciling = token?.let { async { syncing { reconcileFeeds(it) } } }

        val first = fetchAll(feeds.all(), watermark, settings)
        var arrived = first.arrived.toMutableList()
        val transientFailures = first.transientFailures.toMutableList()

        // Feeds the reconcile turned up get a second pass, like the web's
        // loadInto(arrived).
        reconciling?.await()?.onSuccess { added ->
            feedsReconciled = true
            val second = fetchAll(added, watermark, settings)
            arrived += second.arrived
            transientFailures += second.transientFailures
        }

        if (token != null) maybePushWatermark(token)
        // Again, so posts read on another device expire in the same pass.
        prune()
        prefs.setLastRefreshAt(System.currentTimeMillis())
        // A feed the reconcile removed may have been fetched before it went.
        val live = feeds.all().map { it.feedUrl }.toSet()
        RefreshResult(arrived.filter { it.feedUrl in live }, transientFailures)
    }

    // Long enough for a normal round trip, short enough that a dead server
    // doesn't hold up storing posts — they're then filtered by the local
    // watermark. A late answer is dropped, as on the web.
    private suspend fun pullWatermarkWithin(token: String) {
        withTimeoutOrNull(WATERMARK_PULL_TIMEOUT_MS) { syncing { sync.pullWatermark(token) } }
            ?.onSuccess { remote ->
                remoteWatermark = remote
                remote?.let { prefs.advanceLastReadAt(it) }
            }
    }

    // Drops read posts. Runs at the start and end of every refresh, and on a
    // cold launch — never on backgrounding, since opening a post in the
    // browser backgrounds the app and the post would vanish behind it.
    suspend fun prune() {
        val watermark = prefs.lastReadAt() ?: return
        articles.pruneRead(watermark)
        prefs.setListedAfter(watermark)
    }

    // Upserts the curated list and drops feeds it no longer names. A personal
    // feed that has since become curated simply turns into the curated row —
    // the web app's "shadowed" case — and reconcileFeeds retracts it from the
    // group. An empty list means every source failed, not that the list was
    // emptied, so nothing is removed then.
    private suspend fun applyCurated(list: List<Feed>) {
        if (list.isEmpty()) return
        val existing = feeds.all().associateBy { it.feedUrl }
        val urls = list.map { it.feedUrl }.toSet()
        feeds.upsert(
            list.map { feed ->
                existing[feed.feedUrl]?.copy(title = feed.title, curated = true)
                    ?: FeedEntity(feed.feedUrl, feed.title, siteUrl = null, curated = true, lastError = null)
            },
        )
        val dropped = existing.values.filter { it.curated && it.feedUrl !in urls }.map { it.feedUrl }
        removeLocally(dropped)
    }

    // Port of app.ts's reconcileFeeds; the decisions live in core/Reconcile.
    // Returns the feeds it added, which have yet to be fetched.
    private suspend fun reconcileFeeds(token: String): List<FeedEntity> {
        val all = feeds.all()
        val curatedUrls = all.filter { it.curated }.map { it.feedUrl }.toSet()
        val personal = all.filter { !it.curated }.map { Feed(it.feedUrl, it.title) }
        val remote = sync.pullFeeds(token)

        val push = Reconcile.planPush(personal, curatedUrls, remote.map(SyncedFeed::toRemote))
        val group = if (push.isEmpty) remote else sync.pushFeedChanges(token, push.additions, push.retractions)

        val result = Reconcile.applyGroup(group.map(SyncedFeed::toRemote), curatedUrls)
        val rows = result.live.map { FeedEntity(it.feedUrl, it.title, siteUrl = null, curated = false, lastError = null) }
        val ids = feeds.insertNew(rows)
        removeLocally(result.removed)
        return rows.filterIndexed { i, _ -> ids[i] != -1L }
    }

    // Fetches every feed and stores its unread posts; returns only the newly
    // stored ones that should notify, per the Settings switches and each
    // feed's own switch, plus the feeds that failed with a temporary error.
    private suspend fun fetchAll(
        list: List<FeedEntity>,
        watermark: Deferred<Long?>,
        settings: RefreshSettings,
    ): FetchBatch = coroutineScope {
        if (list.isEmpty()) return@coroutineScope FetchBatch(emptyList(), emptyList())
        val permits = Semaphore(FETCH_CONCURRENCY)
        _progress.update { RefreshProgress(settled = it?.settled ?: 0, total = (it?.total ?: 0) + list.size) }
        list.map { feed ->
            async {
                val result = permits.withPermit { fetchOne(feed, watermark) }
                _progress.update { it?.copy(settled = it.settled + 1) }
                FeedFetchResult(
                    feed.feedUrl,
                    result.outcome,
                    if (result.outcome is FetchOutcome.Success && shouldNotify(settings, feed.notify)) result.stored
                    else emptyList(),
                )
            }
        }.awaitAll().let { results ->
            FetchBatch(
                results.flatMap { it.stored },
                results.filter { it.outcome is FetchOutcome.Failure && it.outcome.transient }.map { it.feedUrl },
            )
        }
    }

    // Returns the posts stored for the first time; empty on failure. The
    // failure reason is kept on the row so the feed list can say why, and so
    // a later push knows the load was degraded. The watermark is awaited only
    // once the feed is in, so a pull in flight doesn't hold up the fetch.
    private suspend fun fetchOne(feed: FeedEntity, watermark: Deferred<Long?>): FeedFetchResult = try {
        val parsed = fetcher.fetch(feed.feedUrl)
        fetched[feed.feedUrl] = parsed.posts
        val stored = store(feed.title, parsed.posts, watermark.await()).also { feeds.markFetched(feed.feedUrl, parsed.siteUrl) }
        FeedFetchResult(feed.feedUrl, FetchOutcome.Success, stored)
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Log.w(TAG, "${feed.title}: ${e.message}")
        val transient = e is FeedFetchException && e.transient
        feeds.markFailed(feed.feedUrl, e.message ?: "Failed to fetch feed.")
        FeedFetchResult(feed.feedUrl, FetchOutcome.Failure(e.message ?: "Failed to fetch feed.", transient), emptyList())
    }

    // Records a failed fetch and returns the new consecutive-failure count.
    private suspend fun recordFailure(feed: FeedEntity, error: String): Int {
        feeds.markFailed(feed.feedUrl, error)
        return feed.attempts + 1
    }

    // Retries one feed: fetches it, keeps the result, and counts the failure
    // if there is one. Returns whether it succeeded or failed, and whether the
    // failure is transient (worth retrying) or permanent (a bad feed).
    suspend fun retryFeed(feedUrl: String): FeedRetryResult {
        val feed = feeds.get(feedUrl) ?: return FeedRetryResult.PermanentFailure
        return when (val outcome = fetchOne(feed, CompletableDeferred(prefs.lastReadAt())).outcome) {
            is FetchOutcome.Success -> FeedRetryResult.Success
            is FetchOutcome.Failure -> {
                val attempts = recordFailure(feed, outcome.message)
                if (outcome.transient) FeedRetryResult.TransientFailure(attempts) else FeedRetryResult.PermanentFailure
            }
        }
    }

    // Read posts are never stored: they'd only be pruned on the next pass.
    // An existing row is left alone, which is what keeps a favourite a favourite.
    // Returns the rows that weren't already there.
    private suspend fun store(feedTitle: String, posts: List<Post>, watermark: Long?): List<ArticleEntity> {
        val rows = posts.filter { !ReadState.isRead(it.publishedAt, watermark) }
            .map { ArticleEntity(it.feedUrl, it.guid, feedTitle, it.title, it.link, it.publishedAt, content = it.content) }
        val ids = articles.insertNew(rows)
        return rows.filterIndexed { i, _ -> ids[i] != -1L }
    }

    private suspend fun removeLocally(feedUrls: List<String>) {
        if (feedUrls.isEmpty()) return
        feeds.delete(feedUrls)
        articles.deleteForFeeds(feedUrls)
        fetched.keys.removeAll(feedUrls.toSet())
    }

    // ---- Reading -----------------------------------------------------------

    // Feeds commonly carry only a link. The background refresh calls this
    // after a normal refresh to fill those bodies in a few at a time, so an
    // offline open isn't empty. Capping each pass keeps a first run (hundreds
    // of new posts) from turning into a crawl; the next pass continues.
    suspend fun fillMissingBodies() {
        val pending = articles.pendingContent(CONTENT_BACKFILL_LIMIT)
        if (pending.isEmpty()) return
        val permits = Semaphore(CONTENT_CONCURRENCY)
        coroutineScope {
            pending.map { row ->
                async { permits.withPermit { downloadContent(row) } }
            }.awaitAll()
        }
    }

    // The reader asks for this when a body is still missing: either the
    // background pass hasn't reached it yet, or the extraction failed once.
    // Returns whether the row now has a body.
    suspend fun downloadContent(feedUrl: String, guid: String): Boolean {
        val row = articles.get(feedUrl, guid) ?: return false
        if (!row.content.isNullOrBlank()) return true
        return downloadContent(row)
    }

    private suspend fun downloadContent(row: ArticleEntity): Boolean {
        if (row.link.isBlank()) return false
        val body =
            try {
                articleBodies.fetch(row.link)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "article ${row.link}: ${e.message}")
                null
            } ?: return false
        articles.setContent(row.feedUrl, row.guid, body)
        return true
    }

    // The feed page works from the live fetch, so a post opened from there may
    // not have a row yet. The offline reader needs one (body included); an
    // existing row is left alone, so its favourite/unread flags survive.
    suspend fun remember(article: ArticleRow) {
        articles.insertNew(
            listOf(
                ArticleEntity(
                    article.feedUrl,
                    article.guid,
                    article.feedTitle,
                    article.title,
                    article.link,
                    article.publishedAt,
                    article.favourite,
                    article.unread,
                    content = article.content?.takeUnless { it.isBlank() },
                ),
            ),
        )
    }

    // The stored article for the reader to show: body included, so an open
    // offline reads the same content the list did. Null when the row is gone
    // (pruned as read) or the feed never stored a body.
    suspend fun article(feedUrl: String, guid: String): ArticleRow? {
        val entity = articles.get(feedUrl, guid) ?: return null
        return ArticleRow(
            entity.feedUrl,
            entity.guid,
            entity.feedTitle,
            entity.title,
            entity.link,
            entity.publishedAt,
            entity.favourite,
            entity.unread,
            entity.content,
        )
    }

    private suspend fun firstUnread(): ArticleRow? = articles.firstUnread(after(prefs.lastReadAt()))

    // Opening a post (in the browser) advances the watermark only when it's
    // the very next unread one; opening further ahead reads just that post.
    // A post that was swiped back to unread always becomes read again on open:
    // the watermark can't move back (sync merges with max()), so clearing the
    // local flag is the only way to "re-read" it.
    suspend fun open(feedUrl: String, guid: String) {
        articles.setUnread(feedUrl, guid, false)
        val first = firstUnread() ?: return
        if (first.feedUrl == feedUrl && first.guid == guid) markRead(first.publishedAt)
    }

    /** How many unread posts "mark read up to here" would mark, to decide whether to ask. */
    suspend fun countUnreadUpTo(publishedAt: Long): Int =
        articles.countUnreadUpTo(after(prefs.lastReadAt()), publishedAt)

    suspend fun lastUnreadPublishedAt(): Long? = articles.lastUnreadPublishedAt(after(prefs.lastReadAt()))

    suspend fun markReadUpTo(publishedAt: Long) {
        // "Mark read up to here" is absolute: it also takes back any swipe-back
        // overrides in that range, so a post the user marked unread by hand
        // doesn't survive an explicit "read up to here". The flag clear is
        // unconditional (it's purely local) even when the watermark can't move.
        articles.clearUnreadUpTo(publishedAt)
        ReadState.watermarkAfterMarkUpTo(prefs.lastReadAt(), publishedAt)?.let { markRead(it) }
    }

    private suspend fun markRead(publishedAt: Long) {
        if (feeds.failedCount() > 0) readWhileDegraded = true
        prefs.advanceLastReadAt(publishedAt)
        scope.launch { pushWatermarkIfAllowed() }
    }

    // ---- Watermark sync ----------------------------------------------------

    private suspend fun pushWatermarkIfAllowed() {
        // A refresh in flight pushes at its own end, with complete knowledge
        // of which feeds failed — pushing now could precede a failure.
        if (refreshMutex.isLocked) return
        prefs.deviceToken()?.let { maybePushWatermark(it) }
    }

    private suspend fun maybePushWatermark(token: String) {
        val local = prefs.lastReadAt() ?: return
        if (!feedsReconciled) return
        if (local == remoteWatermark) return
        // A failed feed only misleads this device — until sync. Pushing would
        // make its watermark authoritative where those feeds load fine,
        // marking posts read that were never shown anywhere. So ask.
        val failures = feeds.failedCount()
        if (failures > 0) {
            if (!degradedPrompted) {
                degradedPrompted = true
                _degradedPush.value = failures
            }
            return
        }
        pushWatermarkNow(token)
    }

    private suspend fun pushWatermarkNow(token: String) {
        val local = prefs.lastReadAt() ?: return
        syncing { sync.pushWatermark(token, local) }.onSuccess { winner ->
            remoteWatermark = winner
            SyncState.mergeWatermark(local, winner)?.let { prefs.advanceLastReadAt(it) }
        }
    }

    fun pushAnyway() {
        _degradedPush.value = null
        scope.launch { prefs.deviceToken()?.let { pushWatermarkNow(it) } }
    }

    fun keepLocal() {
        _degradedPush.value = null
    }

    // Runs a sync call, recording the failure for Settings instead of
    // throwing: sync is never allowed to break reading.
    private suspend fun <T> syncing(block: suspend () -> T): Result<T> = try {
        Result.success(block()).also { _syncProblem.value = null }
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Log.w(TAG, "sync: ${e.message}")
        _syncProblem.value = if (e is SyncException && e.status == 401) {
            "This device's sync token was rejected. Unpair it and pair again."
        } else {
            e.message ?: "Sync failed."
        }
        Result.failure(e)
    }

    // ---- Subscriptions -----------------------------------------------------

    data class Outcome(val message: String, val ok: Boolean)

    // Fetched before it's saved, so a URL that isn't a feed is reported now
    // instead of joining the list and failing on every refresh — and the row
    // is written complete, with the feed's own title and homepage.
    suspend fun addFeed(rawUrl: String): Outcome {
        val feedUrl = Subscriptions.normalizeFeedUrl(rawUrl)
            ?: return Outcome("Enter a full feed URL, starting with http:// or https://.", ok = false)
        val existing = feeds.all().map { Feed(it.feedUrl, it.title) }
        if (Subscriptions.planAdditions(listOf(Feed(feedUrl, feedUrl)), existing).added.isEmpty()) {
            return Outcome("You're already subscribed to that feed.", ok = false)
        }
        val parsed = try {
            fetcher.fetch(feedUrl)
        } catch (e: FeedFetchException) {
            Log.w(TAG, "add $feedUrl: ${e.message}")
            return Outcome(
                "Couldn't read that as a feed. Check the URL points at the feed itself, not the site's homepage.",
                ok = false,
            )
        }
        val title = parsed.title ?: feedUrl
        feeds.upsert(listOf(FeedEntity(feedUrl, title, parsed.siteUrl, curated = false, lastError = null)))
        store(title, parsed.posts, prefs.lastReadAt())
        scope.launch { reconcileAfterAdd() }
        return Outcome("Added $title.", ok = true)
    }

    // Purely additive, like the web app's import: feeds already here (curated
    // or personal) are left exactly as they are.
    suspend fun importOpml(text: String): Outcome {
        val candidates = try {
            Opml.parse(text)
        } catch (e: Exception) {
            return Outcome(e.message ?: "Failed to import OPML file.", ok = false)
        }
        val existing = feeds.all().map { Feed(it.feedUrl, it.title) }
        val additions = Subscriptions.planAdditions(candidates, existing)
        val summary = Subscriptions.describeImport(additions)
        if (additions.added.isEmpty()) return Outcome(summary, ok = true)

        val rows = additions.added.map { FeedEntity(it.feedUrl, it.title, siteUrl = null, curated = false, lastError = null) }
        feeds.insertNew(rows)
        scope.launch {
            fetchAll(rows, CompletableDeferred(prefs.lastReadAt()), prefs.refreshSettings())
            _progress.value = null
            reconcileAfterAdd()
        }
        return Outcome(summary, ok = true)
    }

    suspend fun exportOpml(): String =
        Opml.write(feeds.all().map { Feed(it.feedUrl, it.title, it.siteUrl) }, "Reader subscriptions")

    // A new feed goes to the group now rather than on the next refresh, so
    // other devices see it without waiting.
    private suspend fun reconcileAfterAdd() {
        val token = prefs.deviceToken() ?: return
        if (syncing { reconcileFeeds(token) }.isSuccess) feedsReconciled = true
    }

    suspend fun retry(feedUrl: String) {
        val feed = feeds.get(feedUrl) ?: return
        retryFeed(feed.feedUrl)
        // Clearing the last failure makes the load whole again, so the push it
        // held back can go — unless you read while it was degraded, which
        // stays the banner's question.
        if (feeds.failedCount() == 0 && !readWhileDegraded) {
            _degradedPush.value = null
            pushWatermarkIfAllowed()
        }
    }

    // On a synced device the removal goes to the group first; the local delete
    // follows only once the group has it, or the next reconcile would restore
    // the feed. Returns an error message, or null on success.
    suspend fun removeFeed(feedUrl: String): String? {
        val feed = feeds.get(feedUrl) ?: return null
        if (feed.curated) return "${feed.title} ships with the app's curated list and can't be removed here."
        prefs.deviceToken()?.let { token ->
            try {
                sync.pushFeedChanges(token, emptyList(), listOf(feedUrl))
            } catch (e: SyncException) {
                return "Couldn't remove ${feed.title} from your synced devices. Try again when you're online."
            }
        }
        removeLocally(listOf(feedUrl))
        return null
    }

    // ---- Pairing -----------------------------------------------------------

    // With no token this device becomes the group's first member and gets one
    // back; with one, it gets a fresh code for its existing group.
    suspend fun startPairing(replace: Boolean = false): PairResponse {
        val result = sync.startPairing(prefs.deviceToken(), prefs.lastReadAt(), replace)
        result.deviceToken?.let {
            prefs.setDeviceToken(it)
            remoteWatermark = null
            scope.launch { refresh() }
        }
        return result
    }

    suspend fun claim(code: String) {
        prefs.setDeviceToken(sync.claim(code))
        remoteWatermark = null
        scope.launch { refresh() }
    }

    // Leaves on the server first, so the group's place is actually freed, and
    // only then forgets the token. A 401 means the server already let this
    // device go (replaced from the other one): nothing left to free.
    suspend fun unpair() {
        prefs.deviceToken()?.let { token ->
            try {
                sync.leave(token)
            } catch (e: SyncException) {
                if (e.status != 401) throw e
            }
        }
        prefs.setDeviceToken(null)
        feedsReconciled = false
        remoteWatermark = null
        _syncProblem.value = null
        _degradedPush.value = null
    }

    private companion object {
        const val TAG = "Reader"
        // Feeds are on different hosts, so this only caps parsing memory and
        // the burst; a dead feed holds its slot for up to the 45s call timeout.
        const val FETCH_CONCURRENCY = 50
        const val WATERMARK_PULL_TIMEOUT_MS = 2500L
        // Article downloads are heavier than a feed; a few at a time and a
        // bounded number per refresh keeps the pass from hogging the network.
        const val CONTENT_CONCURRENCY = 3
        const val CONTENT_BACKFILL_LIMIT = 20
    }
}

private fun SyncedFeed.toRemote() = RemoteFeed(feedUrl, title, deleted = deletedAt != null)
