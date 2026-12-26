# Manga details fields supported by the source API

Reference for the data a source can provide on the manga details page. Based on [`SManga.kt`](core/src/main/kotlin/keiyoushi/source/model/SManga.kt), [`SChapter.kt`](core/src/main/kotlin/keiyoushi/source/model/SChapter.kt) and the **Manga Details** section of [`CONTRIBUTING.md`](CONTRIBUTING.md#manga-details).

## Manga details (`SManga`)

| Field | Type / default | What it is / supported values |
|---|---|---|
| `url` | `String` — **required** | Unique identifier of the entry; the app identifies a manga by this. Store the site's id/slug here, not a full URL. |
| `title` | `String` — **required** | Main display title. |
| `altTitles` | `List<String>` — `emptyList()` | Alternative titles listed by the source. Do not repeat the main `title`, and do not put them in the description. |
| `thumbnailUrl` | `String?` — `null` | Cover/thumbnail image URL. Also needed in listings alongside `url` and `title`. |
| `banner` | `String?` — `null` | Wide header/background image URL. |
| `artist` | `String?` — `null` | Artist name. |
| `author` | `String?` — `null` | Author name. |
| `status` | `SManga.Status` — `UNKNOWN` | `UNKNOWN`, `ONGOING`, `COMPLETED`, `LICENSED`, `PUBLISHING_FINISHED`, `CANCELLED`, `ON_HIATUS`, `DROPPED`, `UPCOMING`. Use `DROPPED` when the scanlator/translation site stopped releasing it, `CANCELLED` when publication ended early, `UPCOMING` when not started. |
| `language` | `String?` — `null` | Only for sources with `lang = "all"`: the manga's language as an IETF BCP 47 tag, e.g. `en`, `pt-BR`. Other sources leave it `null`. |
| `originalLanguage` | `String?` — `null` | Language the manga originally came out in (e.g. `ja`, `ko`, `zh`). `comicTypeLanguage(type)` maps Manga/Manhwa/Manhua to these. |
| `contentRating` | `SManga.ContentRating?` — `null` | `Everyone`, `Teen`, `Mature`, `Adults`. Keep any rating genre tags in `genres` too. |
| `rating` | `SManga.Rating?` — `null` | `Rating(score: Int /* 0..100 */, votes: Int? = null)`. Build with `SManga.Rating.of(value, max, votes)`, where `max` is the top of the site's scale. Leave `null` for unrated — not `0`. |
| `description` | `String?` — `null` | Description in **Markdown**. Build with `MarkdownDescription.Builder` or `toMarkdown`; pass plain text through `escapeMarkdown`. |
| `genres` | `List<String>` — `emptyList()` | One entry per genre/tag. Do not join them into one string. |
| `externalLinks` | `List<SManga.ExternalLink>` — `emptyList()` | Links to other sites about the manga (official site, stores, raw source, etc.). Each is `ExternalLink(label: String, url: String?, language: String? = null)`. Label is shown as given; URL must be absolute; entries with null/blank URL are omitted; optional language tag identifies the link site's language. |
| `extraInfo` | `List<SManga.ExtraInfo>` — `emptyList()` | Labelled facts with no dedicated field — publisher, year, characters, parodies, etc. Use `ExtraInfo(label, value)` or `ExtraInfo(label, values)` (values joined by commas). Label is in the source's language; entries with null/blank value are omitted. |
| `trackers` | `SManga.Trackers` — all `null` | Tracker IDs as each tracker's API uses them. Available subfields: `aniList`, `bangumi`, `comick`, `hikka`, `kitsu`, `mangaBaka`, `mangaUpdates`, `myAnimeList`, `shikimori`, `animePlanet`, `novelUpdates`. |
| `stats` | `SManga.Stats` — all `null` | Counts for the manga: `views: Long?`, `likes: Long?`, `followers: Long?` (subscribers/bookmarks). Leave out any count the source does not provide. |
| `readingMode` | `SManga.ReadingMode?` — `null` | `RightToLeft`, `LeftToRight`, `LongStrip`. Leave `null` when the source does not state it. |
| `updateStrategy` | `UpdateStrategy` — `ALWAYS_UPDATE` | `ALWAYS_UPDATE` or `ONLY_FETCH_ONCE`. Not a displayed field; use `ONLY_FETCH_ONCE` for gallery/upload-once sources so library updates skip them. |
| `memo` | `JsonObject` — empty | Internal/source-specific data, **not visible to users**. Good for extra data the source needs later instead of putting it in the URL. |
| `initialized` | `Boolean` — `false` | Internal flag telling the app whether details were fetched. You do not set it — `KeiSource` sets it to `true` on the manga returned from `getMangaUpdate`. |

There is **no separate field for cover vs. thumbnail** — `thumbnailUrl` is the cover. There are also no dedicated fields for publisher, year, characters or parodies; those belong in `extraInfo`. Genres/tags are a plain `List<String>` — there is no separate "tag" vs. "genre" field.

## Data shown in the chapter list on the details page (`SChapter`)

Required: `url` and `name`.

| Field | Type / default | Notes |
|---|---|---|
| `volume` | `Int?` — `null` | Set when the site groups chapters into volumes. |
| `number` | `Double?` — `Double.NaN` | Only set from a number the site gives. Leave `NaN` to read the number off the name; set `null` for an unnumbered chapter. |
| `scanlators` | `List<String>` — `emptyList()` | One entry per group. |
| `dateUpload` | `Long` — `0` | UNIX epoch time in **milliseconds**. `0` means the app uses its default date. |
| `language` | `String?` — `null` | Only for `lang = "all"` sources; IETF BCP 47 tag. |
| `thumbnail` | `SChapter.Thumbnail?` — `null` | `Thumbnail(url, aspectRatio = 1.0)`; aspect ratio is width/height and the app clamps it to 0.5–2. |
| `contentAccess` | `SChapter.ContentAccess` — `Open` | `Open`, `Unlocked`, `Locked`, or `Scheduled(unlockAt)`. Don't put 🔒 in the name. |
| `note` | `String?` — `null` | Short text shown next to the chapter (e.g. when a locked chapter unlocks). |
| `stats` | `SChapter.Stats` — both `null` | `views: Long?`, `likes: Long?`. |
| `hasMusic` | `Boolean` — `false` | Set if the site plays background music; pages also need `Page.musicKey`. |
| `memo` | `JsonObject` — empty | Internal/source-specific data. |

The chapter list must be sorted **descending by source order**.

## Related manga support on the details page

- `supportsRelatedMangas` — default `false`; set `true` and implement `getRelatedMangaList(manga)` when the site surfaces related/similar manga (Komikku and tachiyomix 1.7 apps).
- `supportRelatedMangasBySearch` — default `false`; fallback that searches the source by title (Komikku only).

## Caveat for older apps (without tachiyomix 1.7)

From the [older-apps table](CONTRIBUTING.md#apps-without-tachiyomix-17):

- `contentRating`, `trackers`, `banner`, `readingMode`, `language`, `originalLanguage` are ignored.
- `altTitles`, `externalLinks`, `rating`, `stats`, `extraInfo` are folded into the description under English headings.
- `DROPPED` is sent as `CANCELLED`; `UPCOMING` as `UNKNOWN`.
- `SChapter.thumbnail` is not shown; `volume`, `language`, `note`, `stats` are ignored; locking becomes a `🔒 ` prefix and music becomes a note symbol in the chapter name.

> Details are cached, and only re-fetched on a manual swipe-to-refresh, so fill in every field you can during `getMangaUpdate`.
