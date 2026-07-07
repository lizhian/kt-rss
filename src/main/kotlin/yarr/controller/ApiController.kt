package yarr.controller

import com.fasterxml.jackson.annotation.JsonProperty
import org.jsoup.Jsoup
import org.springframework.http.HttpStatus
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.DeleteMapping
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.PutMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.RestController
import jakarta.servlet.http.HttpServletRequest
import jakarta.servlet.http.HttpServletResponse
import yarr.job.RuntimeScheduler
import yarr.pojo.FeedContentModeNormal
import yarr.pojo.ItemFilter
import yarr.pojo.ItemStatus
import yarr.pojo.MarkFilter
import yarr.mapper.Storage
import yarr.pojo.validFeedContentMode
import yarr.service.BackupService
import yarr.service.FeedRefreshService
import yarr.service.isRSSHubLink
import yarr.service.normalizeSubscriptionInput
import yarr.service.validateRSSHubLink
import yarr.util.authenticate
import yarr.util.isValidCssSelector
import yarr.util.logout
import yarr.util.sanitizeHtml
import java.net.URI

@RestController
@RequestMapping("/api")
class ApiController(
    private val storage: Storage,
    private val backupService: BackupService,
    private val feedRefreshService: FeedRefreshService,
    private val runtimeScheduler: RuntimeScheduler,
) {
    @GetMapping("/settings")
    fun getSettings(): Map<String, Any> = storage.getSettings()

    @PutMapping("/settings")
    fun updateSettings(@RequestBody settings: Map<String, Any?>): ResponseEntity<Void> {
        if (!storage.updateSettings(settings)) {
            return ResponseEntity.badRequest().build()
        }
        if (settings.containsKey("refresh_rate")) {
            runtimeScheduler.setRefreshRate(storage.getSettingsValueInt64("refresh_rate"))
        }
        if (settings.containsKey("rsshub_base_url") && !settings.containsKey("refresh_rate")) {
            feedRefreshService.checkRSSHubAvailability()
        }
        if (settings.containsKey("backup_enabled") && storage.getSettingsValueBool("backup_enabled")) {
            runtimeScheduler.startBackupScheduler()
        }
        return ResponseEntity.ok().build()
    }

    @GetMapping("/auth")
    fun getAuth(): AuthResponse {
        val config = storage.getAuthConfig()
        return AuthResponse(enabled = config.enabled, username = config.username)
    }

    @PutMapping("/auth")
    fun setAuth(@RequestBody body: AuthRequest, request: HttpServletRequest, response: HttpServletResponse): ResponseEntity<Void> =
        if (storage.setAuthConfig(body.enabled, body.username.orEmpty(), body.password.orEmpty())) {
            val config = storage.getAuthConfig()
            if (config.enabled) {
                authenticate(response, config.username, config.password, request.contextPath)
            } else {
                logout(response, request.contextPath)
            }
            ResponseEntity.ok().build()
        } else {
            ResponseEntity.badRequest().build()
        }

    @GetMapping("/folders")
    fun listFolders() = storage.listFolders()

    @PostMapping("/folders")
    fun createFolder(@RequestBody request: FolderCreateRequest): ResponseEntity<Any> {
        if (request.title.isBlank()) {
            return ResponseEntity.status(HttpStatus.BAD_REQUEST).body(mapOf("error" to "文件夹名称不能为空。"))
        }
        return ResponseEntity.status(HttpStatus.CREATED).body(storage.createFolder(request.title))
    }

    @PutMapping("/folders/{id}")
    fun updateFolder(@PathVariable id: Long, @RequestBody request: FolderUpdateRequest): ResponseEntity<Void> {
        request.title?.let { storage.renameFolder(id, it) }
        request.isExpanded?.let { storage.toggleFolderExpanded(id, it) }
        return ResponseEntity.ok().build()
    }

    @DeleteMapping("/folders/{id}")
    fun deleteFolder(@PathVariable id: Long): ResponseEntity<Void> {
        storage.deleteFolder(id)
        return ResponseEntity.noContent().build()
    }

    @GetMapping("/feeds")
    fun listFeeds() = storage.listFeeds()

    @PostMapping("/feeds")
    fun createFeed(@RequestBody request: FeedCreateRequest): ResponseEntity<Any> {
        val url = normalizeSubscriptionInput(request.url)
        val mode = request.contentMode?.trim()?.ifBlank { FeedContentModeNormal } ?: FeedContentModeNormal
        if (!validFeedContentMode(mode)) {
            return ResponseEntity.badRequest().body(mapOf("error" to "内容方式不支持。"))
        }
        val selector = request.contentSelector.orEmpty().trim()
        if (selector.isNotBlank() && !isValidCssSelector(selector)) {
            return ResponseEntity.badRequest().body(mapOf("error" to "正文选择器格式不支持。"))
        }
        if (isRSSHubLink(url)) {
            validateRSSHubLink(url)?.let { return ResponseEntity.ok(mapOf("status" to "error", "message" to it)) }
            val feed = storage.createFeedWithContentMode(
                rawTitle = "",
                description = "",
                link = "",
                feedLink = url,
                contentSelector = selector,
                requestedContentMode = mode,
                folderId = request.folderId,
            )
            return ResponseEntity.ok(mapOf("status" to "success", "feed" to feed))
        }
        val discovered = runCatching { feedRefreshService.discoverFeed(url) }.getOrElse {
            return ResponseEntity.ok(mapOf("status" to "notfound"))
        }
        if (discovered.sources.isNotEmpty()) {
            return ResponseEntity.ok(mapOf("status" to "multiple", "choice" to discovered.sources))
        }
        val parsed = discovered.feed ?: return ResponseEntity.ok(mapOf("status" to "notfound"))
        val feed = storage.createFeedWithContentMode(
            rawTitle = parsed.title,
            description = "",
            link = parsed.siteUrl,
            feedLink = discovered.feedLink,
            contentSelector = selector,
            requestedContentMode = mode,
            folderId = request.folderId,
        ) ?: return ResponseEntity.ok(mapOf("status" to "notfound"))
        val items = parsed.items.map {
            yarr.pojo.Item(
                guid = it.guid,
                feedId = feed.id,
                title = it.title,
                link = it.url,
                content = it.content,
                date = it.date ?: java.time.Instant.now(),
                mediaLinks = it.mediaLinks.map { media -> yarr.pojo.MediaLink(media.url, media.type, media.description) },
            )
        }
        if (items.isNotEmpty()) {
            storage.createItems(items)
            storage.setFeedSize(feed.id, items.size)
            storage.syncSearch()
        }
        if (parsed.imageUrl.isNotBlank() && validFeedIconUrl(parsed.imageUrl)) {
            storage.updateFeedIconUrl(feed.id, parsed.imageUrl)
        }
        return ResponseEntity.ok(mapOf("status" to "success", "feed" to storage.getFeed(feed.id)))
    }

    @PostMapping("/feeds/refresh")
    fun refreshFeeds(): ResponseEntity<Void> {
        feedRefreshService.refreshFeeds()
        return ResponseEntity.ok().build()
    }

    @PostMapping("/feeds/{id}/refresh")
    fun refreshFeed(@PathVariable id: Long): ResponseEntity<Void> {
        val feed = storage.getFeed(id) ?: return ResponseEntity.badRequest().build()
        feedRefreshService.refreshFeed(feed)
        return ResponseEntity.ok().build()
    }

    @PostMapping("/feeds/icons/refresh")
    fun refreshFeedIcons(): ResponseEntity<Void> {
        feedRefreshService.refreshFeedIconUrls()
        return ResponseEntity.ok().build()
    }

    @PostMapping("/feeds/{id}/icon/refresh")
    fun refreshFeedIcon(@PathVariable id: Long): ResponseEntity<Any> {
        val feed = storage.getFeed(id) ?: return ResponseEntity.badRequest().build()
        return ResponseEntity.ok(feedRefreshService.refreshFeedIconUrl(feed))
    }

    @GetMapping("/feeds/errors")
    fun feedErrors(): Map<Long, String> = storage.getFeedErrors()

    @PutMapping("/feeds/{id}")
    fun updateFeed(@PathVariable id: Long, @RequestBody body: Map<String, Any?>): ResponseEntity<Any> {
        if (storage.getFeed(id) == null) {
            return ResponseEntity.badRequest().build()
        }
        (body["title"] as? String)?.let { storage.renameFeed(id, it) }
        if (body.containsKey("folder_id")) {
            val folderId = body["folder_id"]
            when (folderId) {
                null -> storage.updateFeedFolder(id, null)
                is Number -> storage.updateFeedFolder(id, folderId.toLong())
            }
        }
        (body["feed_link"] as? String)?.let { link ->
            if (isRSSHubLink(link)) {
                validateRSSHubLink(link)?.let { return ResponseEntity.badRequest().body(mapOf("error" to it)) }
            }
            storage.updateFeedLink(id, link)
        }
        if (body.containsKey("content_selector")) {
            val value = body["content_selector"]
            if (value == null) {
                storage.updateFeedContentSelector(id, "")
            } else if (value is String) {
                val selector = value.trim()
                if (selector.isNotBlank() && !isValidCssSelector(selector)) {
                    return ResponseEntity.badRequest().body(mapOf("error" to "正文选择器格式不支持。"))
                }
                storage.updateFeedContentSelector(id, selector)
            }
        }
        if (body.containsKey("content_mode")) {
            val mode = (body["content_mode"] as? String)?.trim()
            if (mode == null || !storage.updateFeedContentMode(id, mode)) {
                return ResponseEntity.badRequest().body(mapOf("error" to "内容方式不支持。"))
            }
        }
        if (body.containsKey("icon_url")) {
            val value = body["icon_url"]
            if (value == null) {
                storage.updateFeedIconUrl(id, "")
            } else if (value is String) {
                val iconUrl = value.trim()
                if (!validFeedIconUrl(iconUrl)) {
                    return ResponseEntity.badRequest().body(mapOf("error" to "订阅源图标链接必须是 HTTP(S) URL。"))
                }
                storage.updateFeedIconUrl(id, iconUrl)
            }
        }
        return ResponseEntity.ok().build()
    }

    @DeleteMapping("/feeds/{id}")
    fun deleteFeed(@PathVariable id: Long): ResponseEntity<Void> {
        storage.deleteFeed(id)
        return ResponseEntity.noContent().build()
    }

    @GetMapping("/items")
    fun listItems(
        @RequestParam("folder_id", required = false) folderId: Long?,
        @RequestParam("feed_id", required = false) feedId: Long?,
        @RequestParam("after", required = false) after: Long?,
        @RequestParam("status", required = false) status: String?,
        @RequestParam("search", required = false) search: String?,
        @RequestParam("oldest_first", required = false) oldestFirst: String?,
    ): ItemListResponse {
        val perPage = 20
        val filter = ItemFilter(
            folderId = folderId,
            feedId = feedId,
            after = after,
            status = status?.let { itemStatusFromJson(it) },
            search = search?.takeIf { it.isNotBlank() },
        )
        val items = storage.listItems(filter, perPage + 1, newestFirst = oldestFirst != "true", withContent = true).toMutableList()
        val hasMore = items.size == perPage + 1
        if (hasMore) {
            items.removeAt(items.lastIndex)
        }
        val list = items.map { item ->
            if (item.title.isNotBlank()) {
                item
            } else {
                item.copy(title = Jsoup.parse(item.content).text().take(140))
            }
        }
        return ItemListResponse(list = list, hasMore = hasMore)
    }

    @PutMapping("/items")
    fun markItemsRead(
        @RequestParam("folder_id", required = false) folderId: Long?,
        @RequestParam("feed_id", required = false) feedId: Long?,
        @RequestParam("search", required = false) search: String?,
    ): ResponseEntity<Void> {
        storage.markItemsRead(MarkFilter(folderId = folderId, feedId = feedId, search = search?.takeIf { it.isNotBlank() }))
        return ResponseEntity.ok().build()
    }

    @GetMapping("/items/{id}")
    fun getItem(@PathVariable id: Long): ResponseEntity<Any> {
        val item = storage.getItem(id) ?: return ResponseEntity.notFound().build()
        val link = itemLinkWithFeedBase(storage, item)
        return ResponseEntity.ok(
            item.copy(
                link = link,
                content = sanitizeHtml(link, item.content),
                mediaLinks = item.mediaLinks.map { media ->
                    media.copy(description = sanitizeHtml(link, media.description))
                },
            ),
        )
    }

    @PutMapping("/items/{id}")
    fun updateItem(@PathVariable id: Long, @RequestBody request: ItemUpdateRequest): ResponseEntity<Void> {
        request.status?.let { storage.updateItemStatus(id, it) }
        return ResponseEntity.ok().build()
    }

    @GetMapping("/status")
    fun status(): Map<String, Any> =
        mapOf(
            "running" to (feedRefreshService.pending() > 0),
            "stats" to storage.feedStats(),
            "rsshub_details" to feedRefreshService.rsshubDetails(),
            "feed_refresh_details" to feedRefreshService.refreshDetails(),
        )

    @PostMapping("/backups")
    fun backup(): ResponseEntity<Any> =
        runCatching { backupService.run() }
            .fold(
                onSuccess = { ResponseEntity.ok(it) },
                onFailure = { ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR).body(mapOf("error" to it.message.orEmpty())) },
            )
}

internal fun validFeedIconUrl(iconUrl: String): Boolean {
    if (iconUrl.isBlank()) {
        return true
    }
    return runCatching {
        val uri = URI(iconUrl)
        (uri.scheme == "http" || uri.scheme == "https") && !uri.host.isNullOrBlank()
    }.getOrDefault(false)
}

private fun itemStatusFromJson(value: String): ItemStatus? =
    ItemStatus.entries.firstOrNull { it.jsonValue == value }

private fun itemLinkWithFeedBase(storage: Storage, item: yarr.pojo.Item): String {
    if (item.link.startsWith("http://") || item.link.startsWith("https://")) {
        return item.link
    }
    val feed = storage.getFeed(item.feedId) ?: return item.link
    return runCatching { URI(feed.link).resolve(item.link).toString() }.getOrDefault(item.link)
}

data class AuthResponse(
    val enabled: Boolean,
    val username: String,
)

data class AuthRequest(
    val enabled: Boolean = false,
    val username: String? = null,
    val password: String? = null,
)

data class FolderCreateRequest(
    val title: String = "",
)

data class FolderUpdateRequest(
    val title: String? = null,
    @JsonProperty("is_expanded")
    val isExpanded: Boolean? = null,
)

data class FeedCreateRequest(
    val url: String = "",
    val title: String? = null,
    val description: String? = null,
    val link: String? = null,
    @JsonProperty("folder_id")
    val folderId: Long? = null,
    @JsonProperty("content_selector")
    val contentSelector: String? = null,
    @JsonProperty("content_mode")
    val contentMode: String? = null,
)

data class ItemUpdateRequest(
    val status: ItemStatus? = null,
)

data class ItemListResponse(
    val list: List<yarr.pojo.Item>,
    @JsonProperty("has_more")
    val hasMore: Boolean,
)
