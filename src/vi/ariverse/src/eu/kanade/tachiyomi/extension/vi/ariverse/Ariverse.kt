package eu.kanade.tachiyomi.extension.vi.ariverse

import android.content.SharedPreferences
import androidx.preference.CheckBoxPreference
import androidx.preference.PreferenceScreen
import eu.kanade.tachiyomi.source.ConfigurableSource
import eu.kanade.tachiyomi.source.model.FilterList
import eu.kanade.tachiyomi.source.model.MangasPage
import eu.kanade.tachiyomi.source.model.Page
import eu.kanade.tachiyomi.source.model.SChapter
import eu.kanade.tachiyomi.source.model.SManga
import keiyoushi.annotation.Source
import keiyoushi.network.Fetch
import keiyoushi.network.get
import keiyoushi.network.rateLimit
import keiyoushi.source.KeiSource
import keiyoushi.source.SMangaUpdate
import keiyoushi.utils.getLocalStorage
import keiyoushi.utils.getPreferences
import keiyoushi.utils.parseAs
import keiyoushi.utils.stringOrNull
import keiyoushi.utils.toJsonElement
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.JsonElement
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.Interceptor
import okhttp3.OkHttpClient

@Source
abstract class Ariverse :
    KeiSource(),
    ConfigurableSource {

    private val apiUrl get() = baseUrl.replace("https://", "https://be.") + "/api/v1"

    private val imageUrl get() = baseUrl.replace("https://", "https://img.")

    private val preferences: SharedPreferences = getPreferences()

    private val allowR18 get() = preferences.getBoolean("pref_r18", false)

    // ============================== Client ================================

    override fun OkHttpClient.Builder.configureClient(): OkHttpClient.Builder = apply {
        addInterceptor(authInterceptor())
        rateLimit(permits = 3)
    }

    // ============================== Auth ====================================

    private var cachedAuthToken: String? = null
    private var authChecked = false
    private val authMutex = Mutex()

    private suspend fun loadAuthToken() {
        if (authChecked) return
        authMutex.withLock {
            if (authChecked) return
            cachedAuthToken = getLocalStorage(baseUrl, "token")
                ?.takeIf { it.isNotBlank() }
            authChecked = true
        }
    }

    private fun authInterceptor() = Interceptor { chain ->
        val original = chain.request()
        val isApi = original.url.host != baseUrl.toHttpUrl().host && original.url.encodedPath.startsWith("/api/")
        val request = original.newBuilder().apply {
            if (isApi) {
                header("Accept", "application/json")
                cachedAuthToken?.let { header("Authorization", "Bearer $it") }
            }
        }.build()
        chain.proceed(request)
    }

    // ============================== Popular ===============================

    override suspend fun getPopularManga(page: Int): MangasPage {
        loadAuthToken()
        val url = "$apiUrl/stories/hot".toHttpUrl().newBuilder()
            .addQueryParameter("type", "comic")
            .addQueryParameter("is_18_plus", if (allowR18) "1" else "0")
            .addQueryParameter("limit", "50")
            .addQueryParameter("period", "week")
            .build()
        val result = client.get(url, Fetch.XHR).parseAs<HotStoryListResponse>()

        val mangas = result.data.map { it.toSManga(imageUrl) }

        return MangasPage(mangas, false)
    }

    // ============================== Latest ================================

    override suspend fun getLatestUpdates(page: Int): MangasPage {
        loadAuthToken()
        val url = "$apiUrl/stories".toHttpUrl().newBuilder()
            .addQueryParameter("type", "comic")
            .addQueryParameter("is_18_plus", if (allowR18) "1" else "0")
            .addQueryParameter("sort", "updated_at")
            .addQueryParameter("order", "desc")
            .addQueryParameter("per_page", "50")
            .addQueryParameter("page", page.toString())
            .build()
        val result = client.get(url, Fetch.XHR).parseAs<StoryListResponse>()
        return parseMangaPage(result)
    }

    // ============================== Search ================================

    override suspend fun getSearchMangaList(
        page: Int,
        query: String,
        filters: FilterList,
    ): MangasPage {
        loadAuthToken()
        val url = "$apiUrl/stories".toHttpUrl().newBuilder().apply {
            addQueryParameter("type", "comic")
            addQueryParameter("is_18_plus", if (allowR18) "1" else "0")
            addQueryParameter("per_page", "50")
            addQueryParameter("page", page.toString())

            if (query.isNotBlank()) {
                addQueryParameter("q", query)
            }

            filters.forEach { filter ->
                when (filter) {
                    is GenreFilter -> {
                        val selected = filter.selectedValues()
                        if (selected.isNotEmpty()) {
                            addQueryParameter("genre", selected.joinToString(","))
                        }
                    }
                    is StatusFilter -> {
                        filter.toUriPart()?.let { addQueryParameter("status", it) }
                    }
                    is SortFilter -> {
                        filter.toSortValue()?.let { addQueryParameter("sort", it) }
                        filter.toOrderValue()?.let { addQueryParameter("order", it) }
                    }
                    else -> {}
                }
            }
        }.build()

        val result = client.get(url, Fetch.XHR).parseAs<StoryListResponse>()
        return parseMangaPage(result)
    }

    private fun parseMangaPage(result: StoryListResponse): MangasPage {
        val mangas = result.data.map { it.toSManga(imageUrl) }

        val hasNextPage = result.currentPage < result.lastPage

        return MangasPage(mangas, hasNextPage)
    }

    override suspend fun getMangaByUrl(url: HttpUrl): SManga? {
        if (url.host != baseUrl.toHttpUrl().host) return null
        if (url.pathSegments.getOrNull(0) != "comic" || url.pathSegments.getOrNull(1) != "story") return null
        val slug = url.pathSegments.getOrNull(2) ?: return null
        if (slug.isBlank()) return null

        loadAuthToken()
        val story = client.get("$apiUrl/stories/$slug", Fetch.XHR)
            .parseAs<StoryDetailResponse>().data

        return story.toSManga(imageUrl, fullDetails = true)
    }

    // ============================== Filters ===============================

    override val supportsFilterFetching get() = true

    override suspend fun fetchFilterData(): JsonElement {
        loadAuthToken()
        return client.get("$apiUrl/genres", Fetch.XHR)
            .parseAs<GenreListResponse>().data.toJsonElement()
    }

    override fun getFilterList(data: JsonElement?): FilterList =
        getFilters(data?.parseAs<List<Genre>>())

    // ============================== Details + Chapters ====================

    override suspend fun fetchMangaUpdate(
        manga: SManga,
        chapters: List<SChapter>,
        fetchDetails: Boolean,
        fetchChapters: Boolean,
    ): SMangaUpdate = coroutineScope {
        loadAuthToken()
        val slug = manga.url.substringAfterLast("/")

        val updatedManga = if (fetchDetails) {
            async {
                client.get("$apiUrl/stories/$slug", Fetch.XHR)
                    .parseAs<StoryDetailResponse>().data
                    .toSManga(imageUrl, fullDetails = true)
            }
        } else {
            null
        }

        val updatedChapters = if (fetchChapters) {
            async {
                client.get("$apiUrl/stories/$slug/chapters", Fetch.XHR)
                    .parseAs<ChapterListResponse>().data.toSChapters()
                    .sortedByDescending { it.chapter_number }
            }
        } else {
            null
        }

        SMangaUpdate(
            manga = updatedManga?.await() ?: manga,
            chapters = updatedChapters?.await() ?: chapters,
        )
    }

    // ============================== Pages =================================

    override suspend fun getPageList(chapter: SChapter): List<Page> {
        loadAuthToken()
        val parts = chapter.url.trim('/').split("/")
        val storySlug = parts.getOrElse(2) { "" }
        val chapterSlug = parts.getOrElse(3) { "" }
        val url = "$apiUrl/stories/$storySlug/chapters/$chapterSlug".toHttpUrl()
        val chapterDetail = client.get(url, Fetch.XHR).parseAs<ChapterDetailResponse>().data

        if (chapterDetail.contentLocked) {
            val hint = chapterDetail.contentGatingMessage
                ?.takeUnless { it.isBlank() }
                ?.let { "\n($it)" }
                .orEmpty()
            throw Exception(loginWebviewMessage + hint)
        }

        val content = chapterDetail.content.orEmpty()
        if (content.isEmpty()) return emptyList()

        return content.mapIndexed { index, imageUrl ->
            Page(index, imageUrl = imageUrl)
        }
    }

    // ============================== Related ===============================

    override val supportsRelatedMangas get() = true

    override suspend fun fetchRelatedMangaList(manga: SManga): List<SManga> {
        loadAuthToken()
        val slug = manga.url.substringAfterLast("/")
        val genreSlug = manga.memo["genreSlug"]?.stringOrNull
            ?: client.get("$apiUrl/stories/$slug", Fetch.XHR)
                .parseAs<StoryDetailResponse>().data.genres?.firstOrNull()?.slug
            ?: return emptyList()

        val result = client.get(
            "$apiUrl/stories".toHttpUrl().newBuilder()
                .addQueryParameter("type", "comic")
                .addQueryParameter("genre", genreSlug)
                .addQueryParameter("per_page", "12")
                .addQueryParameter("page", "1")
                .build(),
            Fetch.XHR,
        ).parseAs<StoryListResponse>()

        return result.data
            .filter { it.slug != slug }
            .map { it.toSManga(imageUrl) }
    }

    // ============================== Settings ==============================

    override fun setupPreferenceScreen(screen: PreferenceScreen) {
        CheckBoxPreference(screen.context).apply {
            key = "pref_r18"
            title = "Hiển thị nội dung 18+"
            summary = "Cần đăng nhập bằng WebView để sử dụng tính năng này."
            setDefaultValue(false)
        }.let(screen::addPreference)
    }

    private val loginWebviewMessage = "Vui lòng đăng nhập vào tài khoản phù hợp qua WebView để đọc chương này"
}
