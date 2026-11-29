package io.github.serabin1.rssreader.core

import io.github.serabin1.rssreader.core.rust.parseOpml
import io.github.serabin1.rssreader.core.rust.writeOpml
import uniffi.rss_reader_core.OpmlParseException as RustOpmlParseException

// Port of the web app's OPML parse/write — backed by the shared Rust crate via
// UniFFI, so imports/exports behave identically on every platform.

class OpmlParseException(
    message: String,
    cause: Throwable? = null,
) : Exception(message, cause)

object Opml {
    // Flattens outlines at any nesting depth. A malformed document throws.
    fun parse(text: String): List<Feed> = try {
        parseOpml(text).map { it.toApp() }
    } catch (error: RustOpmlParseException) {
        throw OpmlParseException(error.text(), error)
    }

    // htmlUrl is written only when the feed's own homepage is known, and never
    // as a copy of xmlUrl — the exporter habit that links readers at raw XML.
    fun write(
        feeds: List<Feed>,
        title: String,
    ): String = writeOpml(feeds.map { it.toRust() }, title)
}

private fun RustOpmlParseException.text(): String = when (this) {
    is RustOpmlParseException.InvalidOpml -> v1
}
