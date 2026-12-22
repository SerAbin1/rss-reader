package io.github.serabin1.rssreader.ui.reader

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import io.github.serabin1.rssreader.data.ArticleRow
import io.github.serabin1.rssreader.data.Reader
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

sealed interface ReaderState {
    data object Loading : ReaderState
    data class Loaded(
        val title: String,
        val feedTitle: String,
        val publishedAt: Long,
        val content: String,
    ) : ReaderState
    // The row is gone, or its feed carried no body and the page couldn't be
    // downloaded (offline, paywall, a page Readability found nothing in).
    data class Unavailable(val title: String, val link: String) : ReaderState
}

// The article the in-app reader shows, straight off the persisted row: the
// body travels with it, so an offline open finds the same content the list
// did. A post that's still missing a body is fetched once here, so the first
// offline read doesn't fail just because a background pass hasn't run yet.
class ReaderViewModel(
    private val reader: Reader,
    private val feedUrl: String,
    private val guid: String,
) : ViewModel() {
    private val _state = MutableStateFlow<ReaderState>(ReaderState.Loading)
    val state: StateFlow<ReaderState> = _state.asStateFlow()

    init {
        viewModelScope.launch { load() }
    }

    private suspend fun load() {
        var article = storedArticle()
        if (article?.content.isNullOrBlank()) {
            reader.downloadContent(feedUrl, guid)
            article = reader.article(feedUrl, guid)
        }
        val current = article
        val content = current?.content
        _state.value = when {
            current == null -> ReaderState.Unavailable("", "")
            !content.isNullOrBlank() -> ReaderState.Loaded(current.title, current.feedTitle, current.publishedAt, content)
            else -> ReaderState.Unavailable(current.title, current.link)
        }
    }

    // The list remembers the post in the same breath as navigating here, so
    // the row can land a moment after this screen does. A short wait covers
    // that hand-off without hiding a row that really is gone.
    private suspend fun storedArticle(): ArticleRow? {
        repeat(10) {
            reader.article(feedUrl, guid)?.let { return it }
            delay(50)
        }
        return reader.article(feedUrl, guid)
    }
}
