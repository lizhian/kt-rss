package yarr.pojo

import com.fasterxml.jackson.annotation.JsonProperty
import com.fasterxml.jackson.annotation.JsonValue
import com.fasterxml.jackson.annotation.JsonCreator
import java.time.Instant

data class Folder(
    val id: Long,
    val title: String,
    @JsonProperty("is_expanded")
    val isExpanded: Boolean,
)

const val FeedContentModeNormal = "normal"
const val FeedContentModeReadability = "readability"
const val FeedContentModeEmbed = "embed"

data class Feed(
    val id: Long,
    @JsonProperty("folder_id")
    val folderId: Long?,
    val title: String,
    val description: String = "",
    val link: String,
    @JsonProperty("feed_link")
    val feedLink: String,
    @JsonProperty("content_selector")
    val contentSelector: String = "",
    @JsonProperty("content_mode")
    val contentMode: String = FeedContentModeNormal,
    @JsonProperty("icon_url")
    val iconUrl: String = "",
) {
    fun hasRefreshMetadataPlaceholder(): Boolean =
        isRefreshMetadataPlaceholder(title) || isRefreshMetadataPlaceholder(link)
}

fun validFeedContentMode(mode: String): Boolean =
    mode == FeedContentModeNormal || mode == FeedContentModeReadability || mode == FeedContentModeEmbed

internal fun cleanFeedTitle(title: String): String =
    title.trim()
        .removeSuffix(" 的 bilibili 动态")
        .removeSuffix(" 的 bilibili 空间")
        .removeSuffix(" - Telegram Channel")
        .trim()

internal fun isRefreshMetadataPlaceholder(value: String): Boolean {
    val trimmed = value.trim()
    return trimmed.isEmpty() || trimmed.startsWith("rsshub://")
}

data class HTTPState(
    @JsonProperty("feed_id")
    val feedId: Long,
    @JsonProperty("last_refreshed")
    val lastRefreshed: Instant,
    @JsonProperty("last_modified")
    val lastModified: String,
    val etag: String,
)

enum class ItemStatus(val dbValue: Int, val jsonValue: String) {
    UNREAD(0, "unread"),
    READ(1, "read"),
    STARRED(2, "starred"),

    ;

    @JsonValue
    fun toJson(): String = jsonValue

    companion object {
        @JvmStatic
        @JsonCreator
        fun fromJson(value: String): ItemStatus =
            entries.firstOrNull { it.jsonValue == value } ?: UNREAD
    }
}

data class MediaLink(
    val url: String,
    val type: String,
    val description: String = "",
)

data class Item(
    val id: Long = 0,
    val guid: String,
    @JsonProperty("feed_id")
    val feedId: Long,
    val title: String = "",
    val link: String = "",
    val content: String = "",
    val date: Instant,
    val status: ItemStatus = ItemStatus.UNREAD,
    @JsonProperty("media_links")
    val mediaLinks: List<MediaLink> = emptyList(),
)

data class ItemFilter(
    val folderId: Long? = null,
    val feedId: Long? = null,
    val status: ItemStatus? = null,
    val search: String? = null,
    val after: Long? = null,
    val ids: List<Long>? = null,
    val sinceId: Long? = null,
    val maxId: Long? = null,
    val before: Instant? = null,
)

data class MarkFilter(
    val folderId: Long? = null,
    val feedId: Long? = null,
    val search: String? = null,
    val before: Instant? = null,
)

data class FeedStat(
    @JsonProperty("feed_id")
    val feedId: Long,
    @JsonProperty("unread")
    val unreadCount: Long,
    @JsonProperty("starred")
    val starredCount: Long,
)

data class GeneratedRSSSource(
    val id: Long,
    val key: String,
    val title: String,
    val link: String,
    val description: String,
)

data class GeneratedRSSItem(
    val id: Long,
    val sourceId: Long,
    val guid: String,
    val title: String,
    val link: String,
    val content: String,
    val publishedAt: Instant,
)

data class AuthConfig(
    val enabled: Boolean = false,
    val username: String = "",
    val password: String = "",
)
