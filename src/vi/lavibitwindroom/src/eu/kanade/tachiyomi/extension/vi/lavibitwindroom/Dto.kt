package eu.kanade.tachiyomi.extension.vi.lavibitwindroom

import keiyoushi.source.model.SChapter
import keiyoushi.source.model.SManga
import keiyoushi.utils.MarkdownDescription
import keiyoushi.utils.comicTypeLanguage
import keiyoushi.utils.tryParse
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlin.time.Instant

@Serializable
class SeriesDto(
    private val slug: String,
    private val title: String,
    @SerialName("cover_url") private val coverUrl: String? = null,
    private val author: String? = null,
    private val description: String? = null,
    private val status: String? = null,
    private val tags: List<String>? = null,
    @SerialName("total_views") private val totalViews: Long? = null,
    @SerialName("total_likes") private val totalLikes: Long? = null,
    @SerialName("updated_at") private val updatedAt: String? = null,
    private val chapters: List<ChapterDto> = emptyList(),
) {
    fun toSManga() = SManga.create().apply {
        url = slug
        title = this@SeriesDto.title
        thumbnailUrl = coverUrl
    }

    fun toSMangaDetails() = SManga.create().apply {
        url = slug
        title = this@SeriesDto.title
        thumbnailUrl = coverUrl
        author = this@SeriesDto.author
        val tagList = tags.orEmpty()
        genres = tagList
        originalLanguage = tagList.firstNotNullOfOrNull { comicTypeLanguage(it) }
            ?: tagList.firstNotNullOfOrNull { tagLanguage(it) }
        if (isAdult(tagList)) contentRating = SManga.ContentRating.Adults
        description = MarkdownDescription.Builder()
            .description(this@SeriesDto.description)
            .build()
        status = when (this@SeriesDto.status?.lowercase()) {
            "đang ra", "đang tiến hành" -> SManga.Status.ONGOING
            "hoàn thành" -> SManga.Status.COMPLETED
            "tạm ngưng" -> SManga.Status.ON_HIATUS
            "drop", "đã drop" -> SManga.Status.DROPPED
            "sắp ra mắt" -> SManga.Status.UPCOMING
            else -> SManga.Status.UNKNOWN
        }
        stats = SManga.Stats(
            views = totalViews,
            likes = totalLikes,
        )
        extraInfo = listOfNotNull(
            updatedAt?.substringBefore('T')?.takeIf { it.isNotBlank() }
                ?.let { SManga.ExtraInfo("Cập nhật", it) },
        )
    }

    private fun tagLanguage(tag: String): String? = when {
        tag.contains("manga", ignoreCase = true) -> "ja"
        tag.contains("manhwa", ignoreCase = true) || tag.contains("webtoon", ignoreCase = true) -> "ko"
        tag.contains("manhua", ignoreCase = true) -> "zh"
        else -> null
    }

    private fun isAdult(tagList: List<String>): Boolean = tagList.any {
        val lower = it.lowercase()
        "19+" in lower || "18+" in lower || "smut" in lower || "nsfw" in lower || "adult" in lower
    } || title.contains("[19+]") || title.contains("[18+]")

    fun toChapterList(): List<SChapter> = chapters
        .sortedByDescending { it.chapterNumber }
        .map { it.toSChapter(slug) }
}

@Serializable
class ChapterDto(
    private val id: Int,
    @SerialName("chapter_number") val chapterNumber: Double,
    private val title: String? = null,
    private val views: Long? = null,
    @SerialName("created_at") private val createdAt: String? = null,
    @SerialName("is_locked") private val isLocked: Boolean = false,
) {
    fun toSChapter(slug: String) = SChapter.create().apply {
        url = id.toString()
        val numberString = this@ChapterDto.chapterNumber.toString().removeSuffix(".0")
        name = buildString {
            append("Chapter $numberString")
            this@ChapterDto.title?.takeIf { it.isNotBlank() }?.let { append(": $it") }
        }
        dateUpload = Instant.tryParse(createdAt)
        memo = buildJsonObject {
            put("slug", slug)
            put("chapter_number", numberString)
        }
        number = this@ChapterDto.chapterNumber
        stats = SChapter.Stats(views = this@ChapterDto.views)
        if (isLocked) contentAccess = SChapter.ContentAccess.Locked
    }
}

@Serializable
class PageDto(
    @SerialName("image_url") val imageUrl: String,
)

@Serializable
class TagListDto(
    val tags: List<String> = emptyList(),
)
