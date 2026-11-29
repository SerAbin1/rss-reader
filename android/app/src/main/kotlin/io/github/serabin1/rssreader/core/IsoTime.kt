package io.github.serabin1.rssreader.core

import io.github.serabin1.rssreader.core.rust.isoFromMillis
import io.github.serabin1.rssreader.core.rust.millisFromIso

// ISO ↔ millis interop for the watermark. The watermark crosses the wire as
// the JS `Date.toISOString()` shape on every platform; the Android app keeps
// it in memory as epoch-millis Longs.
internal fun Long.toIso(): String = isoFromMillis(this)

// Invalid input maps to -1 at the crate boundary; the call sites decide
// whether that is an error or just "unknown".
internal fun String.toMillis(): Long = millisFromIso(this)
