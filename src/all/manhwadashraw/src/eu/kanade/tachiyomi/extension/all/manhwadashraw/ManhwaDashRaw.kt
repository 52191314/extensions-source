package eu.kanade.tachiyomi.extension.all.manhwadashraw

import eu.kanade.tachiyomi.multisrc.madara.MadaraNoAjax
import eu.kanade.tachiyomi.network.HttpException
import eu.kanade.tachiyomi.source.model.FilterList
import keiyoushi.annotation.Source
import keiyoushi.network.Fetch
import keiyoushi.network.get
import keiyoushi.source.model.MangasPage
import keiyoushi.utils.asJsoup
import keiyoushi.utils.getPreferencesLazy
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import org.jsoup.nodes.Document
import java.text.Normalizer

@Source
abstract class ManhwaDashRaw : MadaraNoAjax() {
    override val mangaDetailsSelectorStatus = "div.post-content_item:contains(Status) > div.summary-content"
    override val mangaDetailsSelectorDescription = "div.post-content_item:contains(Summary) div.summary-container"
    override val pageListParseSelector = ".reading-content img.wp-manga-chapter-img"
    override val titleHasTypeSuffix = true
    override val chapterDatesWithoutYear = true
    override val archivePathFromHome = true
    override val sendViewCount = false

    override fun OkHttpClient.Builder.configureClient(): OkHttpClient.Builder = answerWebShield().answerReaderChecks()

    private val preferences by getPreferencesLazy()
    private val searchTokenLock = Mutex()

    private data class SearchResult(val page: MangasPage?, val errorCode: Int? = null)

    // The site answers WordPress search (?s=) with HTTP 410 and serves results from
    // /search/<token>/<slug>/ instead, the token coming from the homepage search form.
    override suspend fun getSearchMangaList(page: Int, query: String, filters: FilterList): MangasPage {
        if (query.isBlank()) return super.getSearchMangaList(page, query, filters)

        val slug = query.toSearchSlug()
        if (slug.isEmpty()) return MangasPage(emptyList(), false)

        var result = searchPage(searchToken(), slug, page)
        if (result.page == null) {
            // Tokens rotate on the site; refresh once and retry with the new one
            result = searchPage(searchToken(refresh = true), slug, page)
        }
        return result.page ?: throw HttpException(result.errorCode ?: 404)
    }

    override suspend fun fetchChapterDocument(chapterUrl: String): Document = renderChapterDocument(chapterUrl)

    private suspend fun searchToken(refresh: Boolean = false): String {
        val prefs = preferences
        if (!refresh) {
            prefs.getString(SEARCH_TOKEN_KEY, null)?.takeIf(String::isNotBlank)?.let { return it }
        }
        return searchTokenLock.withLock {
            if (!refresh) {
                prefs.getString(SEARCH_TOKEN_KEY, null)?.takeIf(String::isNotBlank)?.let { return@withLock it }
            }
            val token = client.get(baseUrl, Fetch.DOCUMENT).asJsoup()
                .selectFirst("input[name=mbk_token]")?.attr("value")?.takeIf(String::isNotBlank)
                ?: error("Missing mbk_token on home page")
            prefs.edit().putString(SEARCH_TOKEN_KEY, token).apply()
            token
        }
    }

    private suspend fun searchPage(token: String, slug: String, page: Int): SearchResult {
        val url = baseUrl.toHttpUrl().newBuilder().apply {
            addPathSegments("search/$token/$slug/")
            if (page > 1) addPathSegments("page/$page/")
        }.build()
        val response = client.get(url, Fetch.DOCUMENT, ensureSuccess = false)
        if (!response.isSuccessful) {
            val code = response.code
            response.close()
            return SearchResult(null, code)
        }
        val document = response.asJsoup()
        // An expired token can answer with the home page instead of the search results
        val path = document.location().toHttpUrlOrNull()?.encodedPath.orEmpty()
        if ("/search/" !in path) return SearchResult(null)
        return SearchResult(
            MangasPage(parseArchive(document), document.selectFirst(nextPageSelector()) != null),
        )
    }

    // Same transformation as the site's own search form script.
    private fun String.toSearchSlug() = Normalizer.normalize(lowercase().trim(), Normalizer.Form.NFD)
        .replace(DIACRITICS, "")
        .replace(NON_SLUG_CHARS, "-")
        .trim('-')

    companion object {
        private const val SEARCH_TOKEN_KEY = "mbk_token"
        private val DIACRITICS = Regex("""[\u0300-\u036f]""")
        private val NON_SLUG_CHARS = Regex("[^a-z0-9]+")
    }
}
