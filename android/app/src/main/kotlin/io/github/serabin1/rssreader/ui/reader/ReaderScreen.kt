package io.github.serabin1.rssreader.ui.reader

import android.graphics.Color
import android.os.Build
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.serabin1.rssreader.core.RelativeDate
import io.github.serabin1.rssreader.ui.common.openInBrowser
import io.github.serabin1.rssreader.ui.common.readerViewModel
import java.util.Locale

// The in-app reader, reached from "Offline reading": a WebView drawing the
// persisted article body, so an open offline renders the same content the
// browser would have — full HTML, not just text (Read You's renderer choice,
// minus the native fallback it doesn't need). The body is local, so nothing
// here needs the network to display; links are handed to the browser.
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ReaderScreen(
    feedUrl: String,
    guid: String,
    onBack: () -> Unit,
) {
    val vm = readerViewModel { ReaderViewModel(it, feedUrl, guid) }
    val state by vm.state.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val webViewRef = remember { mutableStateOf<WebView?>(null) }
    val loaded = state as? ReaderState.Loaded
    val dark = isSystemInDarkTheme()
    val colors = MaterialTheme.colorScheme
    val palette = remember(dark, colors) { articlePalette(colors, dark) }
    val html = remember(loaded, palette) {
        loaded?.let {
            articleHtml(
                content = it.content,
                meta = ArticleMeta(
                    title = it.title,
                    feedTitle = it.feedTitle,
                    date = RelativeDate.formatFullDate(it.publishedAt),
                ),
                palette = palette,
            )
        }
    }
    val pageBackground = remember(palette) { Color.parseColor(palette.background) }

    LaunchedEffect(html) {
        val page = html ?: return@LaunchedEffect
        webViewRef.value?.loadDataWithBaseURL(null, page, "text/html", "UTF-8", null)
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Text(
                        when (val current = state) {
                            is ReaderState.Loaded -> current.title
                            is ReaderState.Unavailable -> current.title
                            ReaderState.Loading -> ""
                        },
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                },
                navigationIcon = {
                    IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back") }
                },
            )
        },
    ) { padding ->
        Box(modifier = Modifier.fillMaxSize().padding(padding)) {
            AndroidView(
                modifier = Modifier.fillMaxSize(),
                update = { view -> view.setBackgroundColor(pageBackground) },
                factory = { ctx ->
                    WebView(ctx).apply {
                        // Article markup comes from the feed or a scraped page;
                        // it has no business running code on this device.
                        settings.javaScriptEnabled = false
                        disableAlgorithmicDarkening()
                        setBackgroundColor(pageBackground)
                        webViewClient = object : WebViewClient() {
                            override fun shouldOverrideUrlLoading(
                                view: WebView,
                                request: WebResourceRequest,
                            ): Boolean {
                                openInBrowser(view.context, request.url.toString())
                                return true
                            }
                        }
                        webViewRef.value = this
                        html?.let {
                            loadDataWithBaseURL(null, it, "text/html", "UTF-8", null)
                        }
                    }
                },
            )
            when (val current = state) {
                ReaderState.Loading ->
                    CircularProgressIndicator(Modifier.align(Alignment.Center))
                is ReaderState.Unavailable ->
                    Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(24.dp),
                        verticalArrangement = Arrangement.Center,
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        Text("Not saved for offline reading", style = MaterialTheme.typography.titleMedium)
                        Spacer(Modifier.height(8.dp))
                        Text(
                            "The feed only carried a link, and the article couldn't be downloaded. Try again once you're online.",
                            style = MaterialTheme.typography.bodyMedium,
                            textAlign = TextAlign.Center,
                        )
                        if (current.link.isNotBlank()) {
                            Spacer(Modifier.height(8.dp))
                            TextButton(onClick = { openInBrowser(context, current.link) }) { Text("Open online") }
                        }
                    }
                is ReaderState.Loaded -> Unit
            }
        }
    }
}

private fun articlePalette(colors: ColorScheme, dark: Boolean) = ArticlePalette(
    dark = dark,
    background = colors.surface.toHex(),
    text = colors.onSurface.toHex(),
    muted = colors.onSurfaceVariant.toHex(),
    link = colors.primary.toHex(),
    divider = colors.outlineVariant.toHex(),
    codeBackground = colors.surfaceVariant.toHex(),
)

private fun androidx.compose.ui.graphics.Color.toHex(): String =
    String.format(Locale.US, "#%06X", toArgb() and 0xFFFFFF)

// The page already carries exact light or dark colours from the Compose theme;
// let the WebView invert it too and the two schemes fight each other.
@Suppress("DEPRECATION")
private fun WebView.disableAlgorithmicDarkening() {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        settings.isAlgorithmicDarkeningAllowed = false
    } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
        settings.forceDark = WebSettings.FORCE_DARK_OFF
    }
}
