package io.github.serabin1.rssreader.core

import org.junit.Assert.assertEquals
import org.junit.Test

class SubscriptionsTest {

    // Regression: adding https://feeds.feedburner.com/bitfieldconsulting
    // crashed with a StackOverflowError (the same frame repeating in the
    // release trace) before the feed was ever fetched.
    @Test fun `normalizes the Bitfield Consulting feed URL`() {
        assertEquals(
            "https://feeds.feedburner.com/bitfieldconsulting",
            Subscriptions.normalizeFeedUrl("https://feeds.feedburner.com/bitfieldconsulting"),
        )
    }
}
