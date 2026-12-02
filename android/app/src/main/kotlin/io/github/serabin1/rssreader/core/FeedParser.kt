package io.github.serabin1.rssreader.core

import io.github.serabin1.rssreader.core.rust.parseFeed
import uniffi.rss_reader_core.FeedParseException as RustFeedParseException

// Port of the web app's feed parser — backed by the shared Rust crate via
// UniFFI (see Bridge.kt), so RSS/Atom handling matches the web app byte-for-byte.

class FeedParseException(
    message: String,
    cause: Throwable? = null,
) : Exception(message, cause)

object FeedParser {
    fun parse(
        bytes: ByteArray,
        feedUrl: String,
    ): ParsedFeed = parse(feedUrl) { String(bytes, Charsets.UTF_8) }

    fun parse(
        text: String,
        feedUrl: String,
    ): ParsedFeed = parse(feedUrl) { text }

    // The crate's typed error carries the same Display text the JSON envelope
    // used to; the post's publishedAt is ISO and the app stores epoch millis.
    private fun parse(
        feedUrl: String,
        load: () -> String,
    ): ParsedFeed {
        val parsed = try {
            parseFeed(load(), feedUrl)
        } catch (error: RustFeedParseException) {
            throw FeedParseException(error.text(), error)
        }
        return ParsedFeed(
            title = parsed.title,
            siteUrl = parsed.siteUrl,
            posts = parsed.posts.map { post ->
                Post(
                    feedUrl = post.feedUrl,
                    guid = post.guid,
                    title = post.title,
                    link = post.link,
                    publishedAt = post.publishedAt.toMillis(),
                    content = post.content,
                )
            },
        )
    }
}

// UniFFI names tuple-variant fields v1; this is the one place that knows it.
private fun RustFeedParseException.text(): String = when (this) {
    is RustFeedParseException.InvalidFeedXml -> v1
    is RustFeedParseException.UnrecognizedFeedFormat -> v1
    is RustFeedParseException.MissingRequiredField -> v1
}
