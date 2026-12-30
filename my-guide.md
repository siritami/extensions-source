# General Extension Development Notes

## Source Class Organization

Group the source's members by the app's call flow, in the order Popular → Latest → Search → Details → Chapters → Pages → Filters → Utilities. Keep related members together and put each private helper right after the method that calls it. The style is taken from `src/vi/ariverse`:

```kotlin
@Source
abstract class Example : KeiSource() {

    override fun OkHttpClient.Builder.configureClient(): OkHttpClient.Builder = rateLimit(3)

    override suspend fun getPopularMangaList(page: Int): MangasPage = getMangaList(listingUrl(page))

    private fun listingUrl(page: Int): HttpUrl = ...

    private suspend fun getMangaList(url: HttpUrl): MangasPage = ...

    override suspend fun getSearchMangaList(page: Int, query: String, filters: FilterList): MangasPage = ...
}
```

- Do not add section header comments or banner comments; the grouping and flow order show the structure (CONTRIBUTING: "without section header comments").
- Keep flow methods in CONTRIBUTING's call order: Popular → Latest → Search → Details → Chapters → Pages → Filters → Utilities.
- Don't give `getChapterUrl`/`getMangaUrl` a group of their own: `KeiSource` already returns `baseUrl + url`, so override them only when the site needs a different shape, and call them from `getPageList`/`getMangaUpdate` instead of rebuilding the URL by hand.
- Put each private helper immediately after the method that calls it. A helper shared by several flows lives with the first one that uses it. Keep `Utilities` as small as possible: only members that genuinely serve several flows and fit nowhere else go last; never use it as a catch-all.
- Nested `Filter` classes and the `Regex`es they use close the `Filters` group, after `fetchFilterData`/`getFilterList` - they do not get a group of their own.
- Do not give a single trivial member a group of its own; two short related methods share one group.

## Chapter Numbers

- Leave `SChapter.number` alone (its default `Double.NaN`) when the site only shows the number inside the chapter name. The app reads the number off the name itself, so assigning `number = chapterNumberRegex.find(name)?.groupValues?.get(1)?.toDoubleOrNull() ?: Double.NaN` (and keeping that regex around) is wasted work. Set it only if the app can't parse the name correctly. Then set `number` only from a number the site gives in its own field, not from a position in the list, and `null` for a chapter the site leaves unnumbered (CONTRIBUTING: Chapter).
- Example: `src/vi/mimihentai` `MiMiHentai.kt` - `chapterListParse` no longer sets `number` from `chapterNumberRegex`, and the now-unused `chapterNumberRegex` property was deleted.

## `getMangaUpdate`

- At least one of `fetchDetails`/`fetchChapters` is always true, so never write a nullable document guard like `if (fetchDetails || fetchChapters) client.get(...) else null`, and never re-check `fetchDetails && document != null` or `fetchChapters && document != null` inside the `SMangaUpdate` lambdas.
- When the details and the chapter list come from the same page/request (the usual case for HTML sites), fetch the document once and return both values unconditionally - no `manga = { ... else manga }` / `chapters = { ... else chapters }` branches:

  ```kotlin
  override suspend fun getMangaUpdate(
      manga: SManga,
      chapters: List<SChapter>,
      fetchDetails: Boolean,
      fetchChapters: Boolean,
  ): SMangaUpdate {
      val document = client.get(getMangaUrl(manga), Fetch.DOCUMENT).asJsoup()
      return SMangaUpdate(
          manga = parseMangaDetails(document, manga.url),
          chapters = parseChapterList(document, scanlatorsFrom(document)),
      )
  }
  ```

- Keep the `SMangaUpdate` lambdas only when details and chapters need separate requests, so each one runs only when its flag is true: `SMangaUpdate(manga = { if (fetchDetails) ... else manga }, chapters = { if (fetchChapters) ... else chapters })`.
- When the detail comes from one request and the chapter list from another, the detail is still fetched unconditionally and passed directly as `manga = detail.toSManga(...)` (it also feeds values the chapter list needs, e.g. scanlators) - only the `chapters` lambda stays, e.g. `chapters = { if (fetchChapters) fetchChapters(...) else chapters }`. Don't wrap `manga` in an `if (fetchDetails)` branch or make the detail nullable.
- Examples: `src/vi/otakusic` `Otakusic.kt`, `src/vi/lxhentai` `LxHentai.kt`, `src/vi/luvevaland` `LuvEvaLand.kt`, `src/vi/luvaholic` `Luvaholic.kt`, `src/vi/loppytoon` `LoppyToon.kt`, `src/vi/navyteam` `NavyTeam.kt`, `src/vi/meosua` `MeoSua.kt`, `src/vi/mangamori` `MangaMori.kt`.

## Stored URLs

- Keeping an existing source's stored `url` form is more important than storing a bare id/slug: changing `SManga.url` or `SChapter.url` (e.g. from `/story/slug` to `slug`) makes every entry in users' libraries look new - a changed chapter `url` brings every stored chapter back as new (CONTRIBUTING: Stored URLs and `memo`).
- For an existing source that stored a path, keep storing the path. Build it from the link's own path (`href.toHttpUrlOrNull()?.encodedPath`, or `"/$type/$slug"` from the parsed path segments) instead of `getUrlWithoutDomain` (which the `KeiUrlWithoutDomain` lint warns about); the default `getMangaUrl`/`getChapterUrl` is `baseUrl + url`, so no override is needed when the path already starts with the type.
- Don't store `HttpUrl.encodedPath` when a slug can hold non-ASCII or special characters (emoji, `×`, …): `encodedPath` percent-encodes them, while the old `setUrlWithoutDomain` stored the decoded path, so the stored url would change and the series/chapters come back as new. Rebuild the decoded path from the segments instead: `toHttpUrlOrNull()?.let { it.pathSegments.joinToString("/", prefix = "/") } ?: this` (the request side still goes through `toHttpUrl()`, which encodes it).
- Only put extra data in `memo` when the source still needs it later; don't move data that the stored path already carries into `memo`. An existing stored url's `#fragment` (e.g. `/truyen/<slug>/chuong-<n>#<comicId>`) is part of the stored url too: leave it in the url, don't drop it and put the same value in `memo` - dropping it changes the url and brings every library chapter back as new.
- Example: `src/vi/dede` `DeDe.kt` - manga url is `/story/<slug>` and chapter url is `/story/<slug>/<chapterSlug>` (the old `setUrlWithoutDomain` form), `mangaFromHref`/`toChapter` derive the path from `href.toHttpUrlOrNull()`, and the `getMangaUrl`/`getChapterUrl` overrides and `type`/`mangaSlug` memo were removed.

## Content Rating

- `SManga.ContentRating.Adults` is for explicitly 18+ / NSFW / hentai / smut / adult content (e.g. `nsfw`, `adult`, `18+`, `smut`, `hentai`, `khỏa thân`). `mature` and `ecchi` tags alone are NOT `Adults` - leave `contentRating` null (or use `Mature` when the site rates the title that way); keep the genre tags themselves in `genres` (CONTRIBUTING: Manga Details).

## WebView

- A WebView call (`getLocalStorage`, `runWebView`) can time out - it throws `WebViewTimeoutException`, a plain `Exception` (not a `CancellationException`), after 10s for `getLocalStorage`. If it runs before every request (e.g. loading an auth token in `loadAuthToken` called at the start of each flow), an uncaught timeout makes every request fail. Wrap it in a `try`/`catch`, rethrow `CancellationException`, and treat other failures as "no value" (e.g. not logged in) so requests still go through; re-arm the auth lookup on an actual auth failure (`retryLoginCheck()`), not on every request.
- Don't use `runCatching { }.getOrNull()` for this - the `KeiSwallowedError` lint flags it; use an explicit `try`/`catch` with a non-empty handler.
- Example: `src/vi/ariverse` `Ariverse.kt` - `readWebViewToken()` catches the `getLocalStorage` failure and `loadAuthToken` marks the user logged out, which `retryLoginCheck()` clears on an auth failure.

## Descriptions

- Build `SManga.description` with `MarkdownDescription.Builder` (`MarkdownDescription.Builder().description(element?.text()).build()`), not the raw text: plain text must be escaped/passed through the builder so Markdown characters don't break rendering. Use `.description(element)` for HTML content (`toMarkdown`) and `.markdown(...)` for text that is already Markdown (CONTRIBUTING: Manga Details).

## DTOs

- Don't put companion-object sort/mapping helpers on a DTO (e.g. `ChapterDto.sortDescending(list)`); sort or filter where the list is used (`.sortedByDescending { it.sortOrder }` in the source), exposing only the needed property (`internal val sortOrder`) instead of a helper. The DTO stays a plain data holder.

