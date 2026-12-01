package eu.kanade.tachiyomi.multisrc.khotruyen

import eu.kanade.tachiyomi.source.model.FilterList
import eu.kanade.tachiyomi.source.model.MangasPage
import eu.kanade.tachiyomi.source.model.Page
import eu.kanade.tachiyomi.source.model.SChapter
import eu.kanade.tachiyomi.source.model.SManga
import keiyoushi.network.Fetch
import keiyoushi.network.get
import keiyoushi.network.rateLimit
import keiyoushi.source.KeiSource
import keiyoushi.source.SMangaUpdate
import keiyoushi.utils.firstInstanceOrNull
import keiyoushi.utils.parseAs
import keiyoushi.utils.stringOrNull
import keiyoushi.utils.toJsonElement
import kotlinx.serialization.json.JsonElement
import okhttp3.Headers
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Response

abstract class KhoTruyen : KeiSource() {

    protected open val contentRating: ContentRating get() = ContentRating.SAFE

    protected open val apiUrl: String
        get() = "https://api." + baseUrl.toHttpUrl().host

    private val apiHeaders: Headers
        get() = headersBuilder()
            .set("Accept", "application/json")
            .build()

    // Page images are CDN assets; only the JSON endpoints need spacing out
    override fun OkHttpClient.Builder.configureClient(): OkHttpClient.Builder =
        rateLimit(permits = 5) { !it.encodedPath.startsWith("/api/assets/") }

    // ============================== Popular ==============================

    override suspend fun getPopularManga(page: Int): MangasPage =
        parseMangaList(client.get(storyListUrl(page, "", POPULAR_SORT), Fetch.XHR))

    // =============================== Latest ===============================

    override suspend fun getLatestUpdates(page: Int): MangasPage =
        parseMangaList(client.get(storyListUrl(page, "", LATEST_SORT), Fetch.XHR))

    // =============================== Search ===============================

    override suspend fun getSearchMangaList(page: Int, query: String, filters: FilterList): MangasPage {
        val sort = filters.firstInstanceOrNull<SortFilter>()?.selected ?: POPULAR_SORT
        val genres = filters.firstInstanceOrNull<GenreFilter>()?.selected.orEmpty()

        return parseMangaList(client.get(storyListUrl(page, query, sort, genres), Fetch.XHR))
    }

    private fun storyListUrl(
        page: Int,
        query: String,
        sort: String,
        genres: List<String> = emptyList(),
        perPage: Int = 20,
    ): HttpUrl = "$apiUrl/api/stories".toHttpUrl().newBuilder().apply {
        addQueryParameter("filter", "manga")
        addQueryParameter("rating", contentRating.apiValue)
        addQueryParameter("sort", sort)
        addQueryParameter("page", page.toString())
        addQueryParameter("perPage", perPage.toString())
        addQueryParameter("paginated", "1")
        if (query.isNotBlank()) addQueryParameter("q", query.trim())
        if (genres.isNotEmpty()) addQueryParameter("genres", genres.joinToString(","))
    }.build()

    private fun parseMangaList(response: Response): MangasPage {
        val result = response.parseAs<StoryListResponse>()
        return MangasPage(
            mangas = result.data.map { it.toSManga(apiUrl) },
            hasNextPage = result.meta.page < result.meta.totalPages,
        )
    }

    // ============================== Details ==============================

    override suspend fun getMangaByUrl(url: HttpUrl): SManga? {
        if (url.host != baseUrl.toHttpUrl().host) return null
        if (url.pathSegments.firstOrNull() != MANGA_PATH) return null

        val slug = url.pathSegments.getOrNull(1)?.takeIf { it.isNotEmpty() } ?: return null
        val story = fetchStory(slug)
        if (!story.isImageStory()) return null
        if (story.isAdult != (contentRating == ContentRating.NSFW)) return null

        return story.toSManga(apiUrl).apply { initialized = true }
    }

    override suspend fun fetchMangaUpdate(
        manga: SManga,
        chapters: List<SChapter>,
        fetchDetails: Boolean,
        fetchChapters: Boolean,
    ): SMangaUpdate {
        val story = fetchStory(mangaSlug(manga))
        return SMangaUpdate(
            manga = story.toSManga(apiUrl),
            chapters = story.toSChapters(),
        )
    }

    private suspend fun fetchStory(slug: String): StoryDto = client.get(storyApiUrl(slug), apiHeaders, Fetch.XHR).parseAs<StoryDto>()

    private fun storyApiUrl(slug: String): HttpUrl = "$apiUrl/api/stories".toHttpUrl().newBuilder()
        .addPathSegment(slug)
        .build()

    private fun mangaSlug(manga: SManga): String {
        val url = "$baseUrl${manga.url}".toHttpUrlOrNull() ?: throw Exception("Invalid manga URL")
        return url.pathSegments.getOrNull(1)?.takeIf { it.isNotEmpty() } ?: throw Exception("Invalid manga URL")
    }

    // =============================== Pages ===============================

    override suspend fun getPageList(chapter: SChapter): List<Page> {
        val url = "$baseUrl${chapter.url}".toHttpUrlOrNull() ?: throw Exception("Invalid chapter URL")
        val storySlug = url.pathSegments.getOrNull(1)?.takeIf { it.isNotEmpty() } ?: throw Exception("Invalid chapter URL")
        val chapterSlug = url.pathSegments.getOrNull(3)?.takeIf { it.isNotEmpty() } ?: throw Exception("Invalid chapter URL")

        val story = client.get(chapterApiUrl(storySlug, chapterSlug), apiHeaders, Fetch.XHR.from(getChapterUrl(chapter)))
            .parseAs<StoryDto>()
        return story.toPages(chapterSlug, apiUrl)
    }

    private fun chapterApiUrl(storySlug: String, chapterSlug: String): HttpUrl = "$apiUrl/api/stories".toHttpUrl().newBuilder()
        .addPathSegment(storySlug)
        .addPathSegment("chapters")
        .addPathSegment(chapterSlug)
        .build()

    // ============================== Filters ==============================

    override val supportsFilterFetching get() = true

    override suspend fun fetchFilterData(): JsonElement {
        val genres = loadGenres()
        if (contentRating != ContentRating.SAFE) return genres.toJsonElement()

        // The site's genre list covers every content type, so the safe catalog keeps only the genres it uses
        val used = catalogGenreSlugs()
        return genres.filter { it.slug in used }.toJsonElement()
    }

    private suspend fun loadGenres(): List<Genre> {
        val genres = mutableListOf<Genre>()
        var page = 1

        while (true) {
            val result = client.get(genreListUrl(page), Fetch.XHR).parseAs<GenreListResponse>()
            genres += result.data
            if (page >= result.meta.totalPages) break
            page++
        }

        return genres
    }

    private fun genreListUrl(page: Int): HttpUrl = "$apiUrl/api/genres".toHttpUrl().newBuilder()
        .addQueryParameter("perPage", maxPageSize.toString())
        .addQueryParameter("page", page.toString())
        .build()

    /** Genre slugs used by this source's catalog, read from a bounded number of its pages. */
    private suspend fun catalogGenreSlugs(): Set<String> {
        val slugs = mutableSetOf<String>()
        var page = 1

        while (true) {
            val url = storyListUrl(page, "", LATEST_SORT, perPage = maxPageSize)
            val result = client.get(url, Fetch.XHR).parseAs<StoryListResponse>()
            result.data.forEach { story -> slugs += story.genreSlugs() }
            if (page >= result.meta.totalPages || page >= catalogScanPages) break
            page++
        }

        return slugs
    }

    override fun getFilterList(data: JsonElement?): FilterList {
        val genres = data?.parseAs<List<Genre>>()

        return FilterList(
            buildList {
                add(SortFilter())
                if (!genres.isNullOrEmpty()) add(GenreFilter(genres))
            },
        )
    }

    // ============================== Related ==============================

    override val supportsRelatedMangas get() = true

    override suspend fun fetchRelatedMangaList(manga: SManga): List<SManga> {
        val genre = manga.memo[GENRE_MEMO]?.stringOrNull ?: return emptyList()

        val response = client.get(storyListUrl(1, "", POPULAR_SORT, listOf(genre)), Fetch.XHR)
        return parseMangaList(response).mangas.filterNot { it.url == manga.url }
    }

    // The API caps perPage at 100, for stories and genres alike
    private val maxPageSize = 100

    // Enough of the catalog to cover its genres without turning a filter fetch into a crawl
    private val catalogScanPages = 5
}

/** Catalog a source lists; [apiValue] is the API's `rating` parameter. */
enum class ContentRating(val apiValue: String) {
    SAFE("safe"),
    NSFW("adult"),
}
