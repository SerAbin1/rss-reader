package io.github.serabin1.rssreader.ui.reader

import android.webkit.WebView
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.serabin1.rssreader.data.Reader
import io.github.serabin1.rssreader.ui.common.readerViewModel

// The in-app reader: a WebView drawing the persisted article body, so an open
// offline renders the same content a browser would have — full HTML, not just
// text (Read You's renderer choice, minus the native fallback it doesn't need).
// The WebView is the browser, and the body is local, so nothing here needs the
// network to display.
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ReaderScreen(
    feedUrl: String,
    guid: String,
    onBack: () -> Unit,
) {
    val vm = readerViewModel { ReaderViewModel(it, feedUrl, guid) }
    val article by vm.article.collectAsStateWithLifecycle()
    val webViewRef = remember { mutableStateOf<WebView?>(null) }

    LaunchedEffect(article?.content) {
        val content = article?.content ?: return@LaunchedEffect
        val webView = webViewRef.value ?: return@LaunchedEffect
        webView.loadData(articleHtml(content), "text/html", "UTF-8")
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(article?.title ?: "") },
                navigationIcon = {
                    IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back") }
                },
            )
        },
    ) { padding ->
        Box(modifier = Modifier.fillMaxSize().padding(padding)) {
            AndroidView(
                modifier = Modifier.fillMaxSize(),
                factory = { ctx -> WebView(ctx).also { webViewRef.value = it } },
            )
        }
    }
}

private fun articleHtml(content: String): String =
    "<html><head><meta charset=\"utf-8\"><style>body { font-family: sans-serif; padding: 16px; line-height: 1.5; }</style></head><body>$content</body></html>"
