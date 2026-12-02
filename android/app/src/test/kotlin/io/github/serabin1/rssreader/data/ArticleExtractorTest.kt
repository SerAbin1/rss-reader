package io.github.serabin1.rssreader.data

import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ArticleExtractorTest {

    private val page = """
        <html>
          <head><title>A long read</title></head>
          <body>
            <nav>Home About Contact</nav>
            <header>Site name</header>
            <article>
              <h1>A long read</h1>
              <p>This is the first paragraph of the article, long enough to look like real
                 prose rather than a caption or a stray label in the page's chrome.</p>
              <p>This is the second paragraph, which carries the rest of the argument and
                 makes the article the most text-heavy block on the page by a wide margin.</p>
            </article>
            <aside>Related stories you might like</aside>
            <footer>Copyright 2026 Example</footer>
          </body>
        </html>
    """.trimIndent()

    @Test fun `keeps the article and drops the page furniture`() {
        val content = ArticleExtractor.extract("https://example.com/read", page)

        assertNotNull(content)
        assertTrue(content!!.contains("first paragraph of the article"))
        assertTrue(content.contains("second paragraph"))
        assertFalse(content.contains("Home About Contact"))
        assertFalse(content.contains("Related stories"))
        assertFalse(content.contains("Copyright 2026"))
    }

    @Test fun `has nothing to give back for an empty page`() {
        assertNull(ArticleExtractor.extract("https://example.com/read", ""))
        assertNull(ArticleExtractor.extract("https://example.com/read", "   "))
    }

    @Test fun `has nothing to give back when the page cannot be parsed`() {
        assertNull(ArticleExtractor.extract("not a url", "not html at all"))
    }
}
