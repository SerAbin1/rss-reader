package io.github.serabin1.rssreader.ui.reader

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ArticleHtmlTest {
    private val meta = ArticleMeta(
        title = "Fish & <Chips>",
        feedTitle = "Kitchen \"Notes\"",
        date = "Apr 9, 2019",
    )

    private val body = "<p>First <strong>body</strong>.</p>"

    @Test fun `dark theme emits dark background and light text`() {
        val html = articleHtml(body, meta, darkPalette)

        assertTrue(html.contains("--bg: #181612;"))
        assertTrue(html.contains("--text: #E9E1D9;"))
        assertTrue(html.contains("--muted: #C9BDB0;"))
        assertTrue(html.contains("--link: #D8C5A0;"))
        assertTrue(html.contains("--divider: #4F4539;"))
        assertTrue(html.contains("--code: #2A251F;"))
        assertTrue(html.contains("color-scheme: dark;"))
        assertFalse(html.contains("prefers-color-scheme"))
    }

    @Test fun `light theme emits light background and dark text`() {
        val html = articleHtml(body, meta, lightPalette)

        assertTrue(html.contains("--bg: #FAF8F4;"))
        assertTrue(html.contains("--text: #22201C;"))
        assertTrue(html.contains("--muted: #6F685D;"))
        assertTrue(html.contains("--link: #6B5D3F;"))
        assertTrue(html.contains("--divider: #D8D0C2;"))
        assertTrue(html.contains("--code: #EDE1CF;"))
        assertTrue(html.contains("color-scheme: light;"))
        assertFalse(html.contains("prefers-color-scheme"))
    }

    @Test fun `header metadata is escaped and body markup is preserved`() {
        val html = articleHtml(body, meta, darkPalette)

        assertTrue(html.contains("Fish &amp; &lt;Chips&gt;"))
        assertTrue(html.contains("Kitchen &quot;Notes&quot;"))
        assertTrue(html.contains("Apr 9, 2019"))
        assertTrue(html.contains(body))
    }

    private val darkPalette = ArticlePalette(
        dark = true,
        background = "#181612",
        text = "#E9E1D9",
        muted = "#C9BDB0",
        link = "#D8C5A0",
        divider = "#4F4539",
        codeBackground = "#2A251F",
    )

    private val lightPalette = ArticlePalette(
        dark = false,
        background = "#FAF8F4",
        text = "#22201C",
        muted = "#6F685D",
        link = "#6B5D3F",
        divider = "#D8D0C2",
        codeBackground = "#EDE1CF",
    )
}
