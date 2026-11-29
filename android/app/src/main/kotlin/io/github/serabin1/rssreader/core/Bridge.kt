package io.github.serabin1.rssreader.core

import uniffi.rss_reader_core.Feed as RustFeed
import uniffi.rss_reader_core.RemoteFeed as RustRemoteFeed

// The app's own models stay the public surface (`publishedAt` is epoch millis,
// defaults are filled in). UniFFI's generated records are the boundary types;
// these two conversions are the whole cost of keeping the app models intact.

internal fun Feed.toRust(): RustFeed = RustFeed(feedUrl, title, siteUrl)

internal fun RustFeed.toApp(): Feed = Feed(feedUrl, title, siteUrl)

internal fun RemoteFeed.toRust(): RustRemoteFeed = RustRemoteFeed(feedUrl, title, deleted)

internal fun RustRemoteFeed.toApp(): RemoteFeed = RemoteFeed(feedUrl, title, deleted)
