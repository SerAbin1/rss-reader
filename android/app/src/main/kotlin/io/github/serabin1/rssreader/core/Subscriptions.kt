package io.github.serabin1.rssreader.core

import io.github.serabin1.rssreader.core.rust.FeedAdditions as RustFeedAdditions
import io.github.serabin1.rssreader.core.rust.describeImport as rustDescribeImport
import io.github.serabin1.rssreader.core.rust.normalizeFeedUrl as rustNormalizeFeedUrl
import io.github.serabin1.rssreader.core.rust.planAdditions as rustPlanAdditions

// Port of the web app's subscription planning — backed by the shared Rust
// crate through UniFFI. The normalised URL is also the sync key, so every
// device agrees on what "the same feed" means byte-for-byte.
object Subscriptions {
    fun normalizeFeedUrl(raw: String): String? = rustNormalizeFeedUrl(raw)

    // Purely additive by construction: an already-subscribed candidate is
    // never returned in `added`, so callers save exactly the new feeds and no
    // existing record is rewritten.
    fun planAdditions(
        candidates: List<Feed>,
        existing: List<Feed>,
    ): FeedAdditions {
        val additions = rustPlanAdditions(candidates.map { it.toRust() }, existing.map { it.toRust() })
        return FeedAdditions(
            added = additions.added.map { it.toApp() },
            alreadySubscribed = additions.alreadySubscribed,
            invalid = additions.invalid,
        )
    }

    // The single line of feedback an import produces, with the counts of what
    // it skipped — a re-import of a file the device already has has to say
    // whether "0 feeds" was correct or broken.
    fun describeImport(additions: FeedAdditions): String =
        rustDescribeImport(
            RustFeedAdditions(
                added = additions.added.map { it.toRust() },
                alreadySubscribed = additions.alreadySubscribed,
                invalid = additions.invalid,
            ),
        )
}
