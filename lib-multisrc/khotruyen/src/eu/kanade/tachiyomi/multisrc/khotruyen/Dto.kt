package eu.kanade.tachiyomi.multisrc.khotruyen

import eu.kanade.tachiyomi.source.model.Page
import eu.kanade.tachiyomi.source.model.SChapter
import eu.kanade.tachiyomi.source.model.SManga
import keiyoushi.utils.MarkdownDescription
import keiyoushi.utils.tryParseDateTime
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.time.ZoneId
import java.time.format.DateTimeFormatter

@Serializable
class StoryListResponse(
    val data: List<StoryDto>,
    val meta: PageMetaDto,
)

@Serializable
class PageMetaDto(
    val page: Int,
    val totalPages: Int,
)

@Serializable
class StoryDto(
    val isAdult: Boolean,
    private val type: String,
    private val slug: String,
    private val title: String,
    private val cover: String? = null,
    private val author: String? = null,
    private val status: String? = null,
    private val taxonomies: List<TaxonomyDto>? = null,
    private val contributors: List<ContributorDto>? = null,
    private val chapters: List<ChapterDto>? = null,
    private val description: String? = null,
) {
    /** Image stories carry page images; the API's `novel` type is text only. */
    fun isImageStory(): Boolean = type == IMAGE_STORY_TYPE

    fun toSManga(assetBaseUrl: String): SManga {
        val authors = contributors.orEmpty().filter { it.role == ROLE_AUTHOR }.joinToString { it.name }.takeIf { it.isNotEmpty() }
        val artists = contributors.orEmpty().filter { it.role == ROLE_ARTIST }.joinToString { it.name }.takeIf { it.isNotEmpty() }
        val storyGenres = genres()

        return SManga.create().apply {
            title = this@StoryDto.title
            thumbnail_url = this@StoryDto.cover?.let { assetBaseUrl + it }
            author = authors ?: this@StoryDto.author?.takeIf(String::isNotBlank)
            artist = artists
            genre = storyGenres.joinToString { it.name }.takeIf { it.isNotEmpty() }
            status = this@StoryDto.status.toStatus()
            description = buildDescription()
            setUrlWithoutDomain("/$MANGA_PATH/${this@StoryDto.slug}")
            memo = buildJsonObject {
                storyGenres.firstOrNull()?.let { put(GENRE_MEMO, it.slug) }
            }
        }
    }

    fun toSChapters(): List<SChapter> = chapters.orEmpty()
        .filter { it.mediaType == MEDIA_TYPE_IMAGE }
        .map { it.toSChapter(slug) }

    fun toPages(chapterSlug: String, assetBaseUrl: String): List<Page> = chapters.orEmpty()
        .firstOrNull { it.slug == chapterSlug }
        ?.toPages(assetBaseUrl)
        .orEmpty()

    fun genreSlugs(): List<String> = genres().map { it.slug }

    private fun genres(): List<TaxonomyDto> = taxonomies.orEmpty().filter { it.group == GENRE_GROUP }

    private fun buildDescription(): String? = MarkdownDescription.Builder()
        .description(description?.replace(paragraphBreakRegex, "\n\n"))
        .build()
}

@Serializable
class TaxonomyDto(
    val group: String,
    val slug: String,
    val name: String,
)

@Serializable
class ContributorDto(
    val role: String,
    val name: String,
)

@Serializable
class ChapterDto(
    val slug: String,
    private val title: String,
    val mediaType: String? = null,
    private val num: Double? = null,
    private val updatedAt: String? = null,
    private val pages: List<PageDto>? = null,
) {
    fun toSChapter(storySlug: String): SChapter = SChapter.create().apply {
        name = this@ChapterDto.title
        setUrlWithoutDomain("/$MANGA_PATH/$storySlug/chuong/${this@ChapterDto.slug}")
        date_upload = this@ChapterDto.updatedAt?.let { chapterDateFormat.tryParseDateTime(it, chapterZone) } ?: 0L
        this@ChapterDto.num?.let { chapter_number = it.toFloat() }
    }

    fun toPages(assetBaseUrl: String): List<Page> = pages.orEmpty()
        .sortedBy { it.index }
        .mapIndexed { index, page -> Page(index, imageUrl = assetBaseUrl + page.url) }
}

@Serializable
class PageDto(
    val index: Int,
    val url: String,
)

@Serializable
class GenreListResponse(
    val data: List<Genre>,
    val meta: PageMetaDto,
)

@Serializable
class Genre(
    val name: String,
    val slug: String,
)

internal const val MANGA_PATH = "truyen"
internal const val GENRE_MEMO = "genre"

private fun String?.toStatus(): Int = when (this) {
    "Đang phát hành" -> SManga.ONGOING
    "Hoàn thành" -> SManga.COMPLETED
    else -> SManga.UNKNOWN
}

private const val GENRE_GROUP = "genre"
private const val ROLE_AUTHOR = "author"
private const val ROLE_ARTIST = "artist"
private const val MEDIA_TYPE_IMAGE = "image"
private const val IMAGE_STORY_TYPE = "manga"

private val chapterDateFormat = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss")
private val chapterZone = ZoneId.of("Asia/Ho_Chi_Minh")
private val paragraphBreakRegex = Regex("""\n+""")
