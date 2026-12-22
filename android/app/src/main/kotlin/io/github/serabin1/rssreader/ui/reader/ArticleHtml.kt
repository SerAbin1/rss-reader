package io.github.serabin1.rssreader.ui.reader

// Stub for the failing test; implementation follows.
internal data class ArticleMeta(
    val title: String,
    val feedTitle: String,
    val date: String,
)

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
): String = ""
