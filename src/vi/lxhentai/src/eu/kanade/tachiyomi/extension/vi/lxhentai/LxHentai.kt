package eu.kanade.tachiyomi.extension.vi.lxhentai

import android.util.Log
import eu.kanade.tachiyomi.source.model.FilterList
import keiyoushi.annotation.Source
import keiyoushi.network.DEFAULT_CACHE_CONTROL
import keiyoushi.network.Fetch
import keiyoushi.network.fetch
import keiyoushi.network.get
import keiyoushi.network.post
import keiyoushi.network.rateLimit
import keiyoushi.source.KeiSource
import keiyoushi.source.model.MangasPage
import keiyoushi.source.model.Page
import keiyoushi.source.model.SChapter
import keiyoushi.source.model.SManga
import keiyoushi.source.model.SMangaUpdate
import keiyoushi.utils.MarkdownDescription
import keiyoushi.utils.asJsoup
import keiyoushi.utils.comicTypeLanguage
import keiyoushi.utils.firstInstanceOrNull
import keiyoushi.utils.getObjectOrNull
import keiyoushi.utils.getStringOrNull
import keiyoushi.utils.getTurnstileToken
import keiyoushi.utils.parseAs
import keiyoushi.utils.parseCount
import keiyoushi.utils.runWebView
import keiyoushi.utils.toJsonElement
import keiyoushi.utils.toJsonRequestBody
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element
import org.jsoup.parser.Parser
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant

@Source
abstract class LxHentai : KeiSource() {

    override fun OkHttpClient.Builder.configureClient(): OkHttpClient.Builder = apply {
        rateLimit(3)
        addNetworkInterceptor { chain ->
            val request = chain.request()
            debug("HTTP -> ${request.method} ${request.url}, headers=${request.headers}")
            val response = try {
                chain.proceed(request)
            } catch (e: Exception) {
                debug("HTTP request failed: ${request.url}", e)
                throw e
            }
            debug("HTTP <- ${response.code} ${request.url}, headers=${response.headers}")
            response
        }
    }

    override suspend fun getPopularMangaList(page: Int): MangasPage = parseMangaPage(client.get(browseMangaUrl(page, "-views"), Fetch.DOCUMENT))

    override suspend fun getLatestMangaList(page: Int): MangasPage = parseMangaPage(client.get(browseMangaUrl(page, "-updated_at"), Fetch.DOCUMENT))

    override suspend fun getSearchMangaList(page: Int, query: String, filters: FilterList): MangasPage {
        val sort = filters.firstInstanceOrNull<SortFilter>()?.toUriPart() ?: "-updated_at"
        val searchType = filters.firstInstanceOrNull<SearchTypeFilter>()?.toUriPart() ?: "name"
        val statuses = filters.firstInstanceOrNull<StatusFilter>()?.selectedValues().orEmpty()
        val includedGenres = filters.firstInstanceOrNull<GenreFilter>()?.includedValues().orEmpty()
        val excludedGenres = filters.firstInstanceOrNull<GenreFilter>()?.excludedValues().orEmpty()

        val url = "$baseUrl/tim-kiem".toHttpUrl().newBuilder()
            .addQueryParameter("sort", sort)
            .addQueryParameter("page", page.toString())
            .apply {
                if (query.isNotBlank()) {
                    addQueryParameter("filter[$searchType]", query)
                }
                if (statuses.isNotEmpty()) {
                    addQueryParameter("filter[status]", statuses.joinToString(","))
                }
                if (includedGenres.isNotEmpty()) {
                    addQueryParameter("filter[accept_genres]", includedGenres.joinToString(","))
                }
                if (excludedGenres.isNotEmpty()) {
                    addQueryParameter("filter[reject_genres]", excludedGenres.joinToString(","))
                }
            }
            .build()
        return parseMangaPage(client.get(url, Fetch.DOCUMENT))
    }

    override suspend fun getMangaByUrl(url: HttpUrl): SManga? {
        if (url.host != baseUrl.toHttpUrl().host || url.pathSegments.firstOrNull() != "truyen") return null

        val slug = url.pathSegments.getOrNull(1) ?: return null
        val mangaUrl = "/truyen/$slug"
        val document = client.get("$baseUrl$mangaUrl", Fetch.DOCUMENT).asJsoup()
        return parseMangaDetails(document, mangaUrl).apply { initialized = true }
    }

    private fun browseMangaUrl(page: Int, sortBy: String): HttpUrl = "$baseUrl/tim-kiem".toHttpUrl().newBuilder()
        .addQueryParameter("sort", sortBy)
        .addQueryParameter("page", page.toString())
        .addQueryParameter("filter[status]", "ongoing,completed,paused")
        .build()

    private fun parseMangaPage(response: Response): MangasPage {
        val document = response.asJsoup()
        val currentPage = response.request.url.queryParameter("page")?.toIntOrNull() ?: 1
        val mangaList = document.select("div.manga-vertical")
            .map { element: Element -> mangaFromElement(element) }
        val hasNextPage = document.select("a#pagination[data-page]")
            .asSequence()
            .mapNotNull { element: Element -> element.attr("data-page").toIntOrNull() }
            .any { page: Int -> page > currentPage }

        debug("Manga list: page=$currentPage, count=${mangaList.size}, hasNext=$hasNextPage")
        return MangasPage(mangaList, hasNextPage)
    }

    private fun mangaFromElement(element: Element): SManga {
        val titleElement = element.selectFirst("a.text-ellipsis[href^=/truyen/]")!!
        val coverElement = element.selectFirst("div.cover")

        return SManga(
            url = titleElement.attr("href"),
            title = titleElement.text(),
            thumbnailUrl = coverElement?.let { element: Element -> getThumbnailUrl(element) },
        )
    }

    private fun getThumbnailUrl(element: Element): String? = element.absUrl("data-bg")
        .ifEmpty { parseBackgroundUrl(element.attr("style")).orEmpty() }
        .ifBlank { null }

    override suspend fun getMangaUpdate(
        manga: SManga,
        chapters: List<SChapter>,
        fetchDetails: Boolean,
        fetchChapters: Boolean,
    ): SMangaUpdate {
        debug("Manga update: ${manga.url}, details=$fetchDetails, chapters=$fetchChapters")
        val document = client.get("$baseUrl${manga.url}", Fetch.DOCUMENT).asJsoup()
        debug("Details HTML length=${document.html().length}")
        return SMangaUpdate(
            manga = parseMangaDetails(document, manga.url),
            chapters = parseChapterList(document, scanlatorsFrom(document)),
        )
    }

    private fun scanlatorsFrom(document: Document): List<String> = document
        .infoRowValue("Nhóm dịch:")
        ?.split(",")
        ?.map { it.trim() }
        ?.filter { it.isNotEmpty() }
        .orEmpty()
        .distinct()

    private fun parseMangaDetails(document: Document, url: String): SManga {
        val format = document.infoRowValue("Định dạng:")
        val description = MarkdownDescription.Builder()
            .description(document.selectFirst("p:contains(Tóm tắt) ~ p"))
            .build()

        return SManga(
            url = url,
            title = document.selectFirst("div.flex.flex-row.truncate.mb-4 span.grow.text-lg.ml-1.text-ellipsis.font-semibold")!!.text(),
            thumbnailUrl = document.selectFirst("div.md\\:col-span-2 div.cover-frame > div.cover")
                ?.let { element: Element -> getThumbnailUrl(element) },
            author = document.infoRow("Tác giả:")
                ?.select("a[href*=/tac-gia/]")
                ?.joinToString { it: Element -> it.text() }
                ?.ifEmpty { null },
            artist = document.infoRow("Tác giả:")
                ?.select("a[href*=/tac-gia/]")
                ?.joinToString { it: Element -> it.text() }
                ?.ifEmpty { null },
            genres = document.infoRow("Thể loại:")
                ?.select("a[href*=/the-loai/]")
                ?.map { it: Element -> it.text() }.orEmpty(),
            altTitles = document.parseAltTitles(),
            description = description,
            status = parseStatus(document.infoRow("Tình trạng:")?.text()),
            contentRating = SManga.ContentRating.Adults,
            originalLanguage = comicTypeLanguage(format),
            stats = SManga.Stats(
                views = document.infoRowValue("Lượt xem:")?.parseCount(),
                likes = document.parseUpVotes(),
            ),
            extraInfo = listOfNotNull(
                format?.let { SManga.ExtraInfo("Định dạng", it) },
                document.infoRowValue("Nhóm dịch:")?.let { SManga.ExtraInfo("Nhóm dịch", it) },
                document.infoRowValue("Doujinshi:")?.let { SManga.ExtraInfo("Doujinshi", it) },
                document.infoRowValue("Thực hiện:")?.let { SManga.ExtraInfo("Thực hiện", it) },
                document.infoRowValue("Hoàn thiện:")?.let { SManga.ExtraInfo("Hoàn thiện", it) },
                document.parseLastUpdated()?.let { SManga.ExtraInfo("Lần cuối", it) },
            ),
        )
    }

    private fun Document.infoRow(label: String): Element? = select("div")
        .firstOrNull { row: Element -> row.selectFirst("> span.font-semibold")?.text() == label }

    private fun Document.infoRowValue(label: String): String? {
        val row = infoRow(label) ?: return null
        val container = row.selectFirst("> span:not(.font-semibold)") ?: row.selectFirst("> a") ?: return null
        val links = if (container.normalName() == "a") listOf(container) else container.select("a")
        return links.map { it.text() }
            .filter { it.isNotEmpty() }
            .joinToString()
            .ifEmpty { container.text() }
            .takeIf { it.isNotEmpty() }
    }

    private fun Document.parseAltTitles(): List<String> {
        val row = infoRow("Tên khác:") ?: return emptyList()
        val cell = row.selectFirst("> span:not(.font-semibold)") ?: return emptyList()
        val fragments = cell.select("a")
            .map { it.text() }
            .filter { it.isNotEmpty() }
            .ifEmpty { listOf(cell.text()).filter { it.isNotEmpty() } }
        val titles = mutableListOf<String>()
        var current = ""
        var depth = 0
        for (fragment in fragments) {
            if (current.isNotEmpty()) {
                if (depth > 0) {
                    current += " "
                } else {
                    titles += current
                    current = ""
                }
            }
            current += fragment
            val opened = fragment.count { it == '[' || it == '(' }
            val closed = fragment.count { it == ']' || it == ')' }
            depth = (depth + opened - closed).coerceAtLeast(0)
        }
        if (current.isNotEmpty()) titles += current
        return titles.filter { it.isNotEmpty() }.distinct()
    }

    private fun Document.parseLastUpdated(): String? {
        val raw = infoRow("Lần cuối:")
            ?.selectFirst("> span.timeago[datetime]")
            ?.attr("datetime")
            ?: return null
        val instant = Instant.parseOrNull(raw) ?: return null
        return java.time.Instant.ofEpochMilli(instant.toEpochMilliseconds())
            .atZone(siteZone)
            .format(lastUpdatedFormat)
    }

    private fun Document.parseUpVotes(): Long? = select("[wire\\:initial-data]")
        .asSequence()
        .map { it.attr("wire:initial-data") }
        .firstOrNull { it.contains("vote-manga") }
        ?.let { Parser.unescapeEntities(it, false) }
        ?.let { upVoteRegex.find(it)?.groupValues?.get(1)?.toLongOrNull() }

    private fun parseStatus(rawStatus: String?): SManga.Status {
        val status = rawStatus?.lowercase() ?: return SManga.Status.UNKNOWN
        return when {
            "đang tiến hành" in status -> SManga.Status.ONGOING
            "hoàn thành" in status || "completed" in status -> SManga.Status.COMPLETED
            else -> SManga.Status.UNKNOWN
        }
    }

    private fun parseChapterList(document: Document, scanlators: List<String>): List<SChapter> {
        val chapterElements = document.select("ul.overflow-y-auto a[href^=/truyen/]:has(span.timeago)")
            .ifEmpty { document.select("a[href^=/truyen/]:has(span.timeago)") }

        return chapterElements.mapNotNull { element: Element ->
            val chapterName = element.selectFirst("span.text-ellipsis")?.text()
                ?.takeIf { it.isNotEmpty() }
                ?: return@mapNotNull null

            SChapter(
                url = element.attr("href"),
                name = chapterName,
                dateUpload = parseChapterDate(element.selectFirst("span.timeago")),
            ).apply {
                this.scanlators = scanlators
                stats = SChapter.Stats(
                    views = element.selectFirst("div.flex > span:not(.timeago)")?.text()?.parseCount(),
                )
            }
        }
    }

    private fun parseChapterDate(timeElement: Element?): Long = Instant.parseOrNull(timeElement?.attr("datetime").orEmpty())?.toEpochMilliseconds() ?: 0L

    override suspend fun getPageList(chapter: SChapter): List<Page> {
        val chapterUrl = "$baseUrl${chapter.url}"

        var lastError: Exception? = null
        var stage = "initial"
        repeat(2) { attempt ->
            stage = "native chapter page"
            debug("Reader attempt ${attempt + 1}: $chapterUrl")
            try {
                val nativePage = loadChapterWithWebView(chapterUrl)
                    ?: throw Exception("Không tải được trang chương bằng WebView")
                debug("Native HTML length=${nativePage.html.length}")

                stage = "viewer config"
                val viewer = fromWebViewerDto(nativePage.viewer)
                    ?: throw Exception("Không giải mã được viewer")
                debug(
                    "Viewer key=${viewer.key}, action=${viewer.action}, " +
                        "cData=${viewer.cData}, scheme=${viewer.scheme}",
                )

                stage = "Livewire component"
                val component = findViewerComponent(nativePage.html)
                    ?: throw Exception("Không tìm thấy component ảnh")
                val mfKid = component.serverMemo.getObjectOrNull("data")?.getStringOrNull("manifestKid") ?: viewer.mfKid
                val csrfToken = csrfTokenRegex.find(nativePage.html)?.groupValues?.get(1).orEmpty()
                debug("Livewire found; CSRF=$csrfToken, mfKid=$mfKid")

                stage = "action token"
                val actionToken = getActionToken(chapterUrl, csrfToken, nativePage.html, viewer, mfKid)
                debug("Action token=$actionToken")

                stage = "image manifest"
                val imageUrls = fetchImageManifest(chapterUrl, component, csrfToken, actionToken, viewer)
                debug("Manifest returned ${imageUrls.size} URLs")
                if (imageUrls.isEmpty()) {
                    debug("Empty image list; retrying")
                    return@repeat
                }

                val pageUrl = "$chapterUrl#$actionToken"

                return imageUrls.mapIndexed { index, imageUrl ->
                    Page(index, url = pageUrl, imageUrl = imageUrl)
                }
            } catch (e: CancellationException) {
                debug("Reader cancelled at $stage", e)
                throw e
            } catch (e: Exception) {
                debug("Reader failed at $stage", e)
                lastError = e
            }
        }

        val failure = lastError ?: Exception("Không tải được danh sách trang")
        debug("Reader failed after all attempts at $stage", failure)
        throw failure
    }

    private fun findViewerComponent(html: String): LivewireInitialData? = wireInitialDataRegex.findAll(html)
        .mapNotNull { match ->
            try {
                decodeHtmlEntities(match.groupValues[1]).parseAs<LivewireInitialData>()
            } catch (e: Exception) {
                debug("Livewire component parse failed; raw length=${match.groupValues[1].length}", e)
                null
            }
        }
        .onEach { debug("Livewire candidate name=${it.fingerprint.getStringOrNull("name")}") }
        .firstOrNull { component ->
            component.fingerprint.getStringOrNull("name") == "chapter-viewer-images"
        }

    private fun decodeHtmlEntities(text: String): String = Parser.unescapeEntities(text, false)

    private suspend fun loadChapterWithWebView(chapterUrl: String): NativeChapterPage? {
        debug("Native WebView start: $chapterUrl")
        val firstPage = loadChapterPage(chapterUrl) ?: return null
        if (!firstPage.viewer.m.isNullOrEmpty()) return firstPage

        debug("Viewer key m missing on first load (keyless variant); unlocking gate via Turnstile")
        val siteKey = recaptchaRegex.find(firstPage.html)?.groupValues?.get(1).orEmpty()
        if (siteKey.isEmpty()) {
            debug("Gate unlock skipped: no recaptcha site key in HTML")
            return firstPage
        }
        val gateToken = try {
            getTurnstileToken(
                url = chapterUrl,
                siteKey = siteKey,
                action = firstPage.viewer.t,
                cData = firstPage.viewer.u,
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            debug("Gate Turnstile failed", e)
            return firstPage
        }
        debug("Gate Turnstile token=$gateToken")

        val gatedPage = loadChapterPage(chapterUrl, gateToken) ?: return firstPage
        debug("Gated page viewer key present=${!gatedPage.viewer.m.isNullOrEmpty()}")
        return gatedPage
    }

    private suspend fun loadChapterPage(chapterUrl: String, gateToken: String? = null): NativeChapterPage? = try {
        val pageOrigin = setOf(baseUrl)
        runWebView(timeout = 30.seconds) {
            var viewer: WebViewerDto? = null
            var html: String? = null
            var completed = false
            var gatePosted = false

            fun resolveWhenReady() {
                debug(
                    "Native synchronization: viewer=${viewer != null}, key=${!viewer?.m.isNullOrEmpty()}, " +
                        "html length=${html?.length}, completed=$completed",
                )
                if (completed) return
                val currentViewer = viewer ?: return
                val currentHtml = html ?: return
                if (gateToken != null && currentViewer.m.isNullOrEmpty()) return
                completed = true
                debug("Native page and viewer ready")
                resolve(NativeChapterPage(currentHtml, currentViewer))
            }

            webMessageBridge("lxViewerConfig", allowedOriginRules = pageOrigin) { message ->
                debug("Viewer bridge: message=$message")
                if (message.trimStart().startsWith('{')) {
                    try {
                        viewer = message.parseAs<WebViewerDto>()
                        debug("Viewer bridge parsed: key present=${!viewer?.m.isNullOrEmpty()}")
                        resolveWhenReady()
                    } catch (e: Exception) {
                        debug("Viewer bridge JSON parse failed", e)
                    }
                } else {
                    debug("Viewer bridge ignored message")
                }
            }
            webMessageBridge("lxViewerGate", allowedOriginRules = pageOrigin) { message ->
                debug("Gate POST result: $message")
            }
            debug("Inject early hook: length=${viewerHookScript.length}, origin=$pageOrigin")
            injectAtDocumentStart(viewerHookScript, pageOrigin)
            onPageStarted {
                debug("Native page started: $it")
                viewer = null
                html = null
            }
            onPageFinished {
                debug("Native page finished; requesting HTML")
                evaluateJs("document.documentElement.outerHTML") { value ->
                    debug("Native HTML raw JS result: length=${value.length}, prefix=${value.take(10)}")
                    html = value.parseAs<String?>()
                    if (gateToken != null && !gatePosted) {
                        gatePosted = true
                        debug("Posting gate token from page context")
                        evaluateJs(gateUnlockScript(gateToken)) { result ->
                            debug("Gate script result: ${result.take(200)}")
                        }
                    }
                    resolveWhenReady()
                }
            }
            loadUrl(chapterUrl)
        }
    } catch (e: CancellationException) {
        debug("Native WebView cancelled", e)
        throw e
    } catch (e: Exception) {
        debug("Native WebView failed", e)
        null
    }

    private fun gateUnlockScript(gateToken: String): String = """
        (function() {
          try {
            var csrf = (typeof csrf_token !== 'undefined' && csrf_token) ? csrf_token : '';
            fetch('/get_token', {
              method: 'POST',
              credentials: 'same-origin',
              headers: {
                'Accept': 'application/json',
                'Content-Type': 'application/json',
                'X-CSRF-TOKEN': csrf
              },
              body: JSON.stringify({ 'cf-turnstile-response': ${JsonPrimitive(gateToken)} })
            }).then(function(r) {
              return r.text().then(function(t) {
                try { window.lxViewerGate.postMessage(JSON.stringify({ status: r.status, body: t })); } catch (e) {}
                setTimeout(function() { location.reload(); }, 200);
              });
            }).catch(function(e) {
              try { window.lxViewerGate.postMessage('ERR ' + e); } catch (e2) {}
              setTimeout(function() { location.reload(); }, 200);
            });
            return 'posted';
          } catch (e) {
            return 'ERR ' + e;
          }
        })()
    """.trimIndent()

    private fun fromWebViewerDto(dto: WebViewerDto): ViewerConfig? {
        if (dto.m.isNullOrEmpty()) return null
        return ViewerConfig(
            key = dto.m,
            action = dto.t,
            cData = dto.u,
            mfKid = dto.k?.takeIf { it.isNotEmpty() },
            scheme = XorScheme(
                a = dto.a?.takeIf { it > 0 } ?: 3,
                b = dto.b?.takeIf { it >= 0 } ?: 7,
                c = dto.c?.takeIf { it > 0 } ?: 31,
                d = dto.d?.takeIf { it >= 0 } ?: 13,
                f = dto.f?.takeIf { it >= 0 } ?: 0,
            ),
        )
    }

    private suspend fun decodeBase64WithWebView(payload: String, key: String, scheme: XorScheme): String? {
        debug("Decode request: payload=$payload, key=$key, scheme=$scheme")
        if (payload.isEmpty() || key.isEmpty()) {
            debug("Decode skipped because payload or key is empty")
            return null
        }
        val script = manifestDecryptScript
            .replace("__LX_PAYLOAD__", JsonPrimitive(payload).toString())
            .replace("__LX_KEY__", JsonPrimitive(key).toString())
            .replace("__LX_A__", scheme.a.toString())
            .replace("__LX_B__", scheme.b.toString())
            .replace("__LX_C__", scheme.c.toString())
            .replace("__LX_D__", scheme.d.toString())
            .replace("__LX_F__", scheme.f.toString())
        debug("Decode script prepared: length=${script.length}")
        return try {
            runWebView<String?>(timeout = 15.seconds) {
                onPageFinished {
                    debug("Decoder page finished; evaluating script")
                    evaluateJs(script) { value ->
                        debug("Decoder raw result: $value")
                        val decoded = value.parseAs<String?>()
                        debug("Decoder unwrapped: $decoded")
                        resolve(decoded)
                    }
                }
                loadData(baseUrl, """<link rel="icon" href="data:,">""")
            }
        } catch (e: CancellationException) {
            debug("Decoder cancelled", e)
            throw e
        } catch (e: Exception) {
            debug("Decoder WebView failed", e)
            null
        }
    }

    private suspend fun getActionToken(
        chapterUrl: String,
        csrfToken: String,
        chapterHtml: String,
        viewer: ViewerConfig,
        mfKid: String?,
    ): String {
        val siteKey = recaptchaRegex.find(chapterHtml)?.groupValues?.get(1).orEmpty()
            .ifEmpty { cachedActionTokenSiteKey.orEmpty() }
            .also { if (it.isNotEmpty()) cachedActionTokenSiteKey = it }

        val tokenHeaders = headersBuilder()
            .set("Accept", "application/json")
            .set("Content-Type", "application/json")
            .set("X-CSRF-TOKEN", csrfToken)
            .set("Origin", baseUrl)
            .build()

        val tokenUrl = buildString {
            append("$baseUrl/get_token")
            if (!mfKid.isNullOrEmpty()) {
                append("?kid=", mfKid)
            }
        }

        suspend fun TokenResponse.resolveActionToken(): String? {
            debug("Token response: isBot=$isBot, actionToken=$actionToken, encrypted=$e")
            actionToken?.takeIf { it.isNotEmpty() }?.let { return it }
            val encrypted = e ?: return null
            return decodeBase64WithWebView(encrypted, viewer.key, viewer.scheme)
                ?.also { debug("Decrypted token response=$it") }
                ?.takeIf { it.trim().startsWith('{') }
                ?.parseAs<EncryptedToken>()
                ?.at
        }

        val getResponse = client.get(tokenUrl, tokenHeaders, Fetch.XHR.from(chapterUrl), ensureSuccess = false)
        debug("Token GET status=${getResponse.code}")
        if (getResponse.isSuccessful) {
            getResponse.parseNonNullJson<TokenResponse>()?.resolveActionToken()?.let { return it }
        } else {
            getResponse.close()
        }

        debug("Turnstile site key present=${siteKey.isNotEmpty()}")
        if (siteKey.isNotEmpty()) {
            debug("Requesting Turnstile: action=${viewer.action}, cData=${viewer.cData}")
            val turnstileToken = getTurnstileToken(
                url = chapterUrl,
                siteKey = siteKey,
                action = viewer.action,
                cData = viewer.cData,
            )
            debug("Turnstile response=$turnstileToken")

            val payload = TurnstilePayload(turnstileResponse = turnstileToken).toJsonRequestBody()
            val postResponse = client.post(tokenUrl, tokenHeaders, Fetch.XHR.from(chapterUrl), payload, ensureSuccess = false)
            debug("Token POST status=${postResponse.code}")
            if (postResponse.isSuccessful) {
                postResponse.parseNonNullJson<TokenResponse>()?.resolveActionToken()?.let { return it }
            } else {
                postResponse.close()
            }
        }

        debug("No action token obtained")
        return ""
    }

    private suspend fun fetchImageManifest(
        chapterUrl: String,
        component: LivewireInitialData,
        csrfToken: String,
        actionToken: String,
        viewer: ViewerConfig,
    ): List<String> {
        val manifestHeaders = headersBuilder()
            .set("Accept", "text/html, application/xhtml+xml")
            .set("Content-Type", "application/json")
            .set("X-Livewire", "true")
            .set("X-CSRF-TOKEN", csrfToken)
            .set("Origin", baseUrl)
            .build()

        val imageUrls = mutableListOf<String>()
        var serverMemo = component.serverMemo
        var cursor: String? = null
        repeat(20) {
            val message = LivewireMessage(
                fingerprint = component.fingerprint,
                serverMemo = serverMemo,
                updates = listOf(
                    LivewireUpdate(
                        type = "fireEvent",
                        payload = LivewireUpdatePayload(
                            id = (1..7).map { "abcdefghijklmnopqrstuvwxyz0123456789".random() }.joinToString(""),
                            event = "lxViewerImagesUnlock",
                            params = listOf(
                                JsonPrimitive(actionToken),
                                cursor?.let { JsonPrimitive(it) } ?: JsonNull,
                                JsonPrimitive("v2"),
                            ),
                        ),
                    ),
                ),
            )

            val response = client.post(
                "$baseUrl/livewire/message/chapter-viewer-images",
                manifestHeaders,
                Fetch.XHR.from(chapterUrl),
                message.toJsonRequestBody(),
            )

            val parsed = response.parseNonNullJson<LivewireResponse>() ?: return imageUrls
            debug(
                "Livewire response: dispatches=${parsed.effects?.dispatches?.size}, " +
                    "events=${parsed.effects?.dispatches?.map { it.event }}",
            )
            val dispatch = parsed.effects
                ?.dispatches
                ?.firstOrNull { it.event == "lx:srcs" }
                ?: return imageUrls
            parsed.serverMemo?.let { serverMemo = mergeJsonObjects(serverMemo, it) }

            val rawPayload = dispatch.data?.data
            debug("Manifest payload=$rawPayload")
            val decodedPayload = rawPayload?.let { decodeBase64WithWebView(it, viewer.key, viewer.scheme) }
            if (decodedPayload == null) {
                debug("Manifest decoder returned null")
                throw Exception("WebView giải mã trả về null")
            }
            debug("Decoded manifest=$decodedPayload")
            if (!decodedPayload.trim().startsWith('{')) {
                throw Exception("Manifest giải mã không phải JSON")
            }
            val manifest = decodedPayload.parseAs<ImageManifest>()

            val flags = manifest.f ?: dispatch.data.flags.orEmpty()
            val limit = manifest.k?.takeIf { it in 0..manifest.u.size } ?: manifest.u.size
            debug("Manifest: images=${manifest.u.size}, flags=${flags.size}, limit=$limit, next=${manifest.n != null}")
            val chunk = manifest.u.take(limit)
            if ((manifest.m ?: 0) == 0) imageUrls.clear()

            chunk.forEachIndexed { index, url ->
                if ((flags.getOrNull(index) ?: 0) and 1 == 0) imageUrls += url
            }
            debug("Images after this chunk: ${imageUrls.size}")

            cursor = manifest.n?.takeIf { it.isNotEmpty() } ?: return imageUrls
        }

        debug("Manifest stopped after 20 requests; images=${imageUrls.size}")
        return imageUrls
    }

    private fun mergeJsonObjects(base: JsonObject, patch: JsonObject): JsonObject = JsonObject(
        base + patch.mapValues { (key, value) ->
            val existing = base[key]
            if (existing is JsonObject && value is JsonObject) mergeJsonObjects(existing, value) else value
        },
    )

    override fun getImageRequest(page: Page): Request {
        val imageUrl = page.imageUrl ?: throw Exception("Không tìm thấy URL ảnh")
        val chapterUrl = page.url.substringBefore('#')
        val actionToken = page.url.substringAfter('#', "")
        debug("Image request: index=${page.index}, url=$imageUrl, token=$actionToken")
        return Request.Builder()
            .url(imageUrl)
            .headers(imageHeaders(actionToken))
            .fetch(Fetch.IMAGE.from(chapterUrl))
            .cacheControl(DEFAULT_CACHE_CONTROL)
            .build()
    }

    private fun imageHeaders(actionToken: String) = super.headersBuilder()
        .set("Origin", baseUrl)
        .set("Token", actionToken.ifEmpty { "x" })
        .build()

    override val supportsFilterFetching get() = true

    override suspend fun fetchFilterData(): JsonElement = client.get("$baseUrl/tim-kiem", Fetch.DOCUMENT).asJsoup()
        .select("label")
        .mapNotNull { element ->
            val slug = genreSlugRegex.matchEntire(element.attr("@click"))
                ?.groupValues
                ?.get(1)
                ?: return@mapNotNull null
            val genreName = element.text().takeIf { it.isNotEmpty() } ?: return@mapNotNull null
            GenreOption(genreName, slug)
        }
        .distinctBy { it.slug }
        .toJsonElement()

    override fun getFilterList(data: JsonElement?): FilterList = getFilters(data?.parseAs<List<GenreOption>>())

    private fun parseBackgroundUrl(styleValue: String?): String? {
        if (styleValue.isNullOrBlank()) return null

        val rawUrl = backgroundUrlRegex.find(styleValue)?.groupValues?.get(1) ?: return null
        return rawUrl.toHttpUrlOrNull()?.toString()
            ?: "$baseUrl${rawUrl.takeIf { it.startsWith("/") } ?: "/$rawUrl"}"
    }

    private var cachedActionTokenSiteKey: String? = null
    private val viewerHookScript: String by lazy { asset("lxhentai_hook.js") }
    private val manifestDecryptScript: String by lazy { asset("lxhentai_manifest_decrypt.js") }

    private inline fun <reified T> Response.parseNonNullJson(): T? {
        val text = body.string()
        debug("JSON ${T::class.simpleName}: HTTP $code, body=$text")
        if (!text.trim().startsWith('{')) return null
        return try {
            text.parseAs<T>()
        } catch (e: Exception) {
            debug("JSON parsing failed for ${T::class.simpleName}", e)
            throw e
        }
    }

    private fun asset(name: String): String = javaClass.getResource("/assets/$name")?.readText() ?: error("Missing asset: $name")

    private val csrfTokenRegex = Regex("""var\s+csrf_token\s*=\s*'([^']+)'""")
    private val wireInitialDataRegex = Regex("""wire:initial-data="((?:[^"\\]|\\.)*)"""")
    private val recaptchaRegex = Regex("""var\s+recaptcha\s*=\s*'([^']+)'""")
    private val backgroundUrlRegex = Regex("""background-image:\s*url\(['"]?([^'")]+)""", RegexOption.IGNORE_CASE)
    private val genreSlugRegex = Regex("""toggleGenre\('([^']+)'\)""")
    private val upVoteRegex = Regex(""""total_up_vote":(\d+)""")
    private val lastUpdatedFormat = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm", Locale.ROOT)
    private val siteZone = ZoneId.of("Asia/Ho_Chi_Minh")

    private fun debug(message: String, error: Throwable? = null) {
        if (error == null) {
            Log.e(DEBUG_TAG, message)
        } else {
            Log.e(DEBUG_TAG, message, error)
        }
    }

    companion object {
        private const val DEBUG_TAG = "LxHentaiDebug"
    }
}

private class NativeChapterPage(
    val html: String,
    val viewer: WebViewerDto,
)

private class ViewerConfig(
    val key: String,
    val action: String?,
    val cData: String?,
    val mfKid: String?,
    val scheme: XorScheme,
)

private data class XorScheme(
    val a: Int,
    val b: Int,
    val c: Int,
    val d: Int,
    val f: Int,
)
