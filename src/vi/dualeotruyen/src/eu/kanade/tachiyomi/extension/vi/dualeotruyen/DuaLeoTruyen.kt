package eu.kanade.tachiyomi.extension.vi.dualeotruyen

import android.os.Handler
import android.os.Looper
import android.util.Log
import android.webkit.WebResourceResponse
import eu.kanade.tachiyomi.source.model.FilterList
import keiyoushi.annotation.Source
import keiyoushi.network.Fetch
import keiyoushi.network.get
import keiyoushi.network.rateLimit
import keiyoushi.source.KeiSource
import keiyoushi.source.model.MangasPage
import keiyoushi.source.model.Page
import keiyoushi.source.model.SChapter
import keiyoushi.source.model.SManga
import keiyoushi.source.model.SMangaUpdate
import keiyoushi.utils.MarkdownDescription
import keiyoushi.utils.asJsoup
import keiyoushi.utils.firstInstanceOrNull
import keiyoushi.utils.parseAs
import keiyoushi.utils.runWebView
import keiyoushi.utils.textOrNull
import keiyoushi.utils.toJsonElement
import keiyoushi.utils.tryParseDate
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

@Source
abstract class DuaLeoTruyen : KeiSource() {
    override fun OkHttpClient.Builder.configureClient(): OkHttpClient.Builder = rateLimit(5)

    override suspend fun getPopularMangaList(page: Int): MangasPage = mangaListParse(client.get("$baseUrl/truyen-tranh-hot?page=$page", Fetch.DOCUMENT).asJsoup())

    override suspend fun getLatestMangaList(page: Int): MangasPage = mangaListParse(client.get("$baseUrl/truyen-moi-cap-nhat?page=$page", Fetch.DOCUMENT).asJsoup())

    override suspend fun getSearchMangaList(page: Int, query: String, filters: FilterList): MangasPage {
        if (query.isNotBlank()) {
            val url = "$baseUrl/tim-kiem".toHttpUrl().newBuilder()
                .addQueryParameter("key", query)
                .build()
            return mangaListParse(client.get(url, Fetch.DOCUMENT).asJsoup())
        }

        val genrePath = filters.firstInstanceOrNull<GenreFilter>()?.toUriPart()
        return if (genrePath != null) {
            mangaListParse(client.get("$baseUrl$genrePath?page=$page", Fetch.DOCUMENT).asJsoup())
        } else {
            getPopularMangaList(page)
        }
    }

    private fun mangaListParse(document: Document): MangasPage {
        val mangas = document.select(".box_list .li_truyen").map(::mangaFromElement)
        val hasNextPage = document.selectFirst(".pagination a.next") != null

        return MangasPage(mangas, hasNextPage)
    }

    private fun mangaFromElement(element: Element): SManga {
        val linkElement = element.selectFirst("a[href*=/truyen-tranh/]")!!
        return SManga(
            url = "",
            title = linkElement.selectFirst(".name")!!.text(),
        ).apply {
            setUrlWithoutDomain(linkElement.absUrl("href"))
            thumbnailUrl = linkElement.selectFirst(".img img")?.absUrl("data-src")
        }
    }

    override suspend fun getMangaByUrl(url: HttpUrl): SManga? {
        if (url.host != baseUrl.toHttpUrl().host || url.pathSegments.firstOrNull() != "truyen-tranh") return null

        val slug = url.pathSegments.getOrNull(1) ?: return null
        val manga = SManga(url = "/truyen-tranh/$slug", title = "")
        return getMangaUpdate(manga, emptyList(), fetchDetails = true, fetchChapters = false).manga()
    }

    override suspend fun getMangaUpdate(
        manga: SManga,
        chapters: List<SChapter>,
        fetchDetails: Boolean,
        fetchChapters: Boolean,
    ): SMangaUpdate {
        val document = client.get(getMangaUrl(manga), Fetch.DOCUMENT).asJsoup()
        return SMangaUpdate(
            manga = mangaDetailsParse(document, manga),
            chapters = chapterListParse(document),
        )
    }

    private fun mangaDetailsParse(document: Document, manga: SManga): SManga = SManga(
        url = manga.url,
        title = document.selectFirst(".box_info_right h1")!!.text(),
    ).apply {
        genre = document.select(".list-tag-story a")
            .joinToString { it.text() }
            .ifEmpty { null }
        description = MarkdownDescription.Builder()
            .description(document.selectFirst(".story-detail-info"))
            .field("Nhóm dịch", document.infoItem("Nhóm dịch"))
            .altTitles(document.infoItem("Tên Khác")?.split(",").orEmpty(), "Tên khác")
            .build()
        status = parseStatus(document.infoItem("Tình trang"))
        thumbnailUrl = document.selectFirst(".box_info_left .img img")?.absUrl("src")
    }

    private fun Document.infoItem(label: String): String? = selectFirst(".info-item:containsOwn($label:)")
        ?.text()
        ?.substringAfter(':')

    private fun parseStatus(statusText: String?): SManga.Status {
        val normalized = statusText?.lowercase(Locale.ROOT)

        return when {
            normalized == null -> SManga.Status.UNKNOWN
            "hoàn thành" in normalized || "full" in normalized -> SManga.Status.COMPLETED
            "đang cập nhật" in normalized -> SManga.Status.ONGOING
            else -> SManga.Status.UNKNOWN
        }
    }

    private fun chapterListParse(document: Document): List<SChapter> = document
        .select(".chapter-item")
        .map { element ->
            val linkElement = element.selectFirst(".chap_name a")!!
            SChapter(
                url = "",
                name = linkElement.text(),
                dateUpload = parseDate(element.selectFirst(".chap_update")?.text()),
            ).apply {
                setUrlWithoutDomain(linkElement.absUrl("href"))
            }
        }

    private fun parseDate(dateStr: String?): Long = dateFormat.tryParseDate(dateStr, dateZone)

    override suspend fun getPageList(chapter: SChapter): List<Page> {
        val pages = capturePages(getChapterUrl(chapter))
        return pages.mapIndexed { index, imageUrl -> Page(index, imageUrl = imageUrl) }
    }

    private suspend fun capturePages(chapterUrl: String): List<String> {
        val resultName = randomName()
        val siteHost = baseUrl.toHttpUrl().host
        val siteOrigin = chapterUrl.toHttpUrl().run { "$scheme://$host" }
        return runWebView<String>(timeout = 60.seconds) {
            val emptyResponse = WebResourceResponse("text/plain", "utf-8", "".byteInputStream())
            interceptRequest { request ->
                val requestUrl = request.url?.toString()?.toHttpUrlOrNull()
                    ?: return@interceptRequest emptyResponse
                val host = requestUrl.host
                val isImage = request.requestHeaders["Accept"]?.startsWith("image/") == true ||
                    IMAGE_EXTENSIONS.any { requestUrl.encodedPath.endsWith(it, ignoreCase = true) }
                val allowed = host == siteHost ||
                    host.endsWith(".$siteHost") ||
                    host.endsWith(".challenges.cloudflare.com") ||
                    isImage
                if (allowed) null else emptyResponse
            }

            // Runs before page scripts: hides webdriver and upgrades http image URLs.
            injectAtDocumentStart(asset("dualeo_hook.js"), setOf(siteOrigin))

            // The walker writes its outcome to a global instead of posting through a
            // bridge: web message objects are not reliably available in this WebView.
            // The walker hands back a JSON string, so parse it before nesting it.
            val captureScript = """
                (function () {
                    const done = (value) => { window.$resultName = JSON.stringify(value); };
                    const parse = (payload) => {
                        try {
                            return JSON.parse(payload);
                        } catch (error) {
                            return { pages: [] };
                        }
                    };
                    try {
                        (${asset("dualeo_pages.js")})(
                            (payload) => done({ ok: true, payload: parse(payload) }),
                            (message) => done({ ok: false, error: String(message) }),
                        );
                    } catch (error) {
                        done({ ok: false, error: (error && error.message) || String(error) });
                    }
                })();
            """.trimIndent()

            // onPageFinished can be delayed or never fire when third-party scripts on the
            // page hang, so the walker is also started on a timer and guarded against
            // running twice.
            val startScript = """
                (function () {
                    if (window.__duetStarted) return;
                    window.__duetStarted = true;
                    $captureScript
                })();
            """.trimIndent()

            onPageStarted { url ->
                Log.d(TAG, "page started: $url")
            }
            onPageFinished { url ->
                Log.d(TAG, "page finished: $url")
                evaluateJs(startScript)
            }
            onReceivedError { request, error ->
                Log.e(TAG, "request error ${request.url}: ${error.description}")
            }

            loadUrl(chapterUrl)

            // Fallback start in case onPageFinished never fires. The WebView is never
            // attached to a window, so View.post* runnables don't run; use a Handler.
            Handler(Looper.getMainLooper()).postDelayed({
                Log.d(TAG, "timer start")
                evaluateJs(startScript)
            }, CAPTURE_START_DELAY_MS)

            poll(interval = 500.milliseconds) {
                // evaluateJavascript hands back a JSON-encoded value, so the stored JSON
                // string arrives quoted and escaped; decode it before parsing.
                evaluateJs("window.$resultName || ''") { value ->
                    val text = runCatching { Json.decodeFromString<String>(value) }.getOrNull()
                    if (text.isNullOrBlank()) return@evaluateJs
                    Log.d(TAG, "capture result: ${text.take(200)}")
                    resolve(text)
                }
            }
        }.let { payload ->
            val result = payload.parseAs<CaptureResult>()
            if (!result.ok) {
                Log.e(TAG, "capture failed: ${result.error}")
                throw Exception(result.error ?: "capture failed")
            }
            val pages = result.payload?.pages.orEmpty()
            Log.d(TAG, "captured ${pages.size} pages")
            pages
        }
    }

    private fun asset(name: String) = javaClass.getResource("/assets/$name")!!.readText()

    private fun randomName() = (1..(10..20).random())
        .map { (('a'..'z') + ('A'..'Z')).random() }
        .joinToString("")

    override val supportsFilterFetching get() = true

    override suspend fun fetchFilterData(): JsonElement = client.get(baseUrl, Fetch.DOCUMENT).asJsoup()
        .select(".main_menu .sub_menu a[href*=/the-loai/]")
        .mapNotNull { element ->
            val name = element.textOrNull() ?: return@mapNotNull null
            val path = element.absUrl("href").toHttpUrl().encodedPath
            GenreOption(name, path)
        }
        .distinctBy { it.uriPart }
        .toJsonElement()

    override fun getFilterList(data: JsonElement?): FilterList = getFilters(data?.parseAs<List<GenreOption>>())

    private val dateFormat = DateTimeFormatter.ofPattern("dd/MM/yyyy", Locale.ROOT)
    private val dateZone = ZoneId.of("Asia/Ho_Chi_Minh")

    @Serializable
    private class CaptureResult(
        val ok: Boolean = false,
        val payload: CapturePayload? = null,
        val error: String? = null,
    )

    @Serializable
    private class CapturePayload(
        val pages: List<String> = emptyList(),
    )

    private companion object {
        const val TAG = "DuaLeoTruyen"
        const val CAPTURE_START_DELAY_MS = 8000L
        val IMAGE_EXTENSIONS = listOf(".webp", ".jpg", ".jpeg", ".png", ".gif", ".avif")
    }
}
