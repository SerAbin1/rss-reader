package io.github.serabin1.rssreader.data

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import net.dankito.readability4j.extended.Readability4JExtended
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.IOException
import java.util.concurrent.TimeUnit

// Where a post's body comes from when its feed didn't carry one. An interface
// so the refresh path has no opinion about the network, and tests can hand it
// fixed pages.
fun interface ArticleBodySource {
    /** The article's readable markup, or null when the page can't provide it. */
    suspend fun fetch(url: String): String?
}

// Pages in, article markup out: a pure function over one downloaded page, so
// the extraction can be tested without a server. The extended flavour is the
// one that resolves lazy-loaded images and a page's own <base href>.
object ArticleExtractor {
    // A real page carries markup; plain text that happened to come back from
    // a URL (an error message, say) would otherwise be wrapped in a <div> and
    // stored as if it were the article.
    private val markup = Regex("""(?is)<[a-z][^>]*>""")

    fun extract(url: String, html: String): String? {
        if (html.isBlank() || !markup.containsMatchIn(html)) return null
        val article = runCatching { Readability4JExtended(url, html).parse() }.getOrNull() ?: return null
        return article.content?.trim()?.takeIf { it.isNotEmpty() }
    }
}

class ArticleContentFetcher(
    client: OkHttpClient,
) : ArticleBodySource {
    // An article that won't answer quickly is not worth holding up a refresh
    // for; the next pass can try again.
    private val client =
        client
            .newBuilder()
            .callTimeout(20, TimeUnit.SECONDS)
            .readTimeout(15, TimeUnit.SECONDS)
            .build()

    override suspend fun fetch(url: String): String? =
        withContext(Dispatchers.IO) {
            val request =
                try {
                    Request.Builder().url(url).build()
                } catch (e: IllegalArgumentException) {
                    return@withContext null
                }
            try {
                client.newCall(request).execute().use { response ->
                    if (!response.isSuccessful) return@withContext null
                    // An article is a web page. A PDF or an image has nothing
                    // Readability can turn into a body, and downloading it
                    // would only waste the read.
                    val type = response.header("Content-Type")?.lowercase()
                    if (type != null && !type.contains("html")) return@withContext null
                    val body = response.body.string()
                    ArticleExtractor.extract(response.request.url.toString(), body)
                }
            } catch (e: IOException) {
                null
            }
        }
}
