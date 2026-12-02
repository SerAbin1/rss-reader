package io.github.serabin1.rssreader.ui.reader

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import io.github.serabin1.rssreader.data.ArticleRow
import io.github.serabin1.rssreader.data.Reader
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

// The article the in-app reader shows, straight off the persisted row: the
// body travels with it, so an offline open finds the same content the list did.
class ReaderViewModel(
    private val reader: Reader,
    private val feedUrl: String,
    private val guid: String,
) : ViewModel() {
    private val _article = MutableStateFlow<ArticleRow?>(null)
    val article: StateFlow<ArticleRow?> = _article.asStateFlow()

    init {
        viewModelScope.launch {
            _article.value = reader.article(feedUrl, guid)
        }
    }

    // Same watermark rule as a tap on the list: opening the very next unread
    // marks it read, opening ahead reads just that post.
    fun open() {
        viewModelScope.launch { reader.open(feedUrl, guid) }
    }
}
