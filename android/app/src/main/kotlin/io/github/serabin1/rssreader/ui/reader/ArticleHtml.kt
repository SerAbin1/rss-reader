package io.github.serabin1.rssreader.ui.reader

// The article's metadata, shown above the body in the reader.
internal data class ArticleMeta(
    val title: String,
    val feedTitle: String,
    val date: String,
)

// The Compose palette, already resolved to CSS colour strings. The HTML never
// consults prefers-color-scheme: the WebView's own idea of dark mode can lag
// or disagree with the app's Compose theme, which is what left black text on
// a transparent page.
internal data class ArticlePalette(
    val dark: Boolean,
    val background: String,
    val text: String,
    val muted: String,
    val link: String,
    val divider: String,
    val codeBackground: String,
)

internal fun articleHtml(
    content: String,
    meta: ArticleMeta,
    palette: ArticlePalette,
): String {
    val scheme = if (palette.dark) "dark" else "light"
    return """
        <!DOCTYPE html>
        <html>
        <head>
        <meta charset="utf-8">
        <meta name="viewport" content="width=device-width, initial-scale=1">
        <meta name="color-scheme" content="$scheme">
        <style>
          :root {
            color-scheme: $scheme;
            --bg: ${palette.background};
            --text: ${palette.text};
            --muted: ${palette.muted};
            --link: ${palette.link};
            --divider: ${palette.divider};
            --code: ${palette.codeBackground};
          }
          * { box-sizing: border-box; }
          html { background: var(--bg); }
          body {
            margin: 0 auto;
            padding: 20px 20px 56px;
            max-width: 720px;
            background: var(--bg);
            color: var(--text);
            font-family: -apple-system, Roboto, "Noto Sans", sans-serif;
            font-size: 17px;
            line-height: 1.7;
            overflow-wrap: break-word;
            -webkit-text-size-adjust: 100%;
          }
          .article-header {
            margin: 0 0 24px;
            padding-bottom: 16px;
            border-bottom: 1px solid var(--divider);
          }
          .article-header h1 {
            margin: 0 0 10px;
            font-size: 1.6em;
            line-height: 1.25;
            letter-spacing: -0.01em;
          }
          .byline {
            margin: 0;
            color: var(--muted);
            font-size: 0.85em;
          }
          .article-body > :first-child { margin-top: 0; }
          .article-body p { margin: 0 0 1.1em; }
          .article-body h1,
          .article-body h2,
          .article-body h3,
          .article-body h4 {
            margin: 1.4em 0 0.5em;
            line-height: 1.25;
          }
          .article-body h1 { font-size: 1.5em; }
          .article-body h2 { font-size: 1.35em; }
          .article-body h3 { font-size: 1.15em; }
          .article-body h4 { font-size: 1em; }
          img, video, iframe {
            display: block;
            max-width: 100%;
            height: auto;
            margin: 1.2em auto;
            border-radius: 8px;
          }
          figure { margin: 1.4em 0; }
          figcaption {
            margin-top: 0.5em;
            color: var(--muted);
            font-size: 0.85em;
            text-align: center;
          }
          a {
            color: var(--link);
            text-decoration-thickness: 1px;
            text-underline-offset: 2px;
          }
          blockquote {
            margin: 1.2em 0;
            padding: 0.1em 0 0.1em 1em;
            border-left: 3px solid var(--link);
            color: var(--muted);
          }
          pre {
            margin: 1.2em 0;
            padding: 14px;
            border-radius: 8px;
            background: var(--code);
            overflow-x: auto;
            font-size: 0.88em;
            line-height: 1.5;
          }
          code { font-family: ui-monospace, Menlo, Consolas, monospace; font-size: 0.9em; }
          pre code { font-size: inherit; }
          ul, ol { margin: 0 0 1.1em; padding-left: 1.4em; }
          li { margin: 0.35em 0; }
          table {
            display: block;
            margin: 1.2em 0;
            border-collapse: collapse;
            overflow-x: auto;
          }
          th, td { padding: 8px 10px; border: 1px solid var(--divider); }
          hr { margin: 1.8em 0; border: 0; border-top: 1px solid var(--divider); }
        </style>
        </head>
        <body>
        <header class="article-header">
          <h1>${escape(meta.title)}</h1>
          <p class="byline">${escape(meta.feedTitle)} &middot; ${escape(meta.date)}</p>
        </header>
        <article class="article-body">$content</article>
        </body>
        </html>
    """.trimIndent()
}

private fun escape(text: String): String =
    buildString(text.length) {
        for (ch in text) {
            when (ch) {
                '&' -> append("&amp;")
                '<' -> append("&lt;")
                '>' -> append("&gt;")
                '"' -> append("&quot;")
                '\'' -> append("&#39;")
                else -> append(ch)
            }
        }
    }
