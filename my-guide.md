# General Extension Development Notes

[CONTRIBUTING.md](CONTRIBUTING.md) is the source of truth for this repository. These notes add
detail and site-specific patterns; where they disagree, CONTRIBUTING wins.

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

