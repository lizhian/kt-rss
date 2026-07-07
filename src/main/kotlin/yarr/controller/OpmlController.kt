package yarr.controller

import org.springframework.http.HttpHeaders
import org.springframework.http.HttpStatus
import org.springframework.http.MediaType
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.RestController
import org.springframework.web.multipart.MultipartFile
import yarr.opml.OpmlFeed
import yarr.opml.parseOpml
import yarr.mapper.Storage
import yarr.service.FeedRefreshService
import yarr.service.buildOpml
import yarr.util.isValidCssSelector

@RestController
class OpmlController(
    private val storage: Storage,
    private val feedRefreshService: FeedRefreshService,
) {
    @GetMapping("/opml/export")
    fun export(): ResponseEntity<String> =
        ResponseEntity.ok()
            .contentType(MediaType.APPLICATION_XML)
            .header(HttpHeaders.CONTENT_DISPOSITION, """attachment; filename="subscriptions.opml"""")
            .body(buildOpml(storage).toOpml())

    @PostMapping("/opml/import")
    fun import(@RequestParam("opml") file: MultipartFile): ResponseEntity<Void> {
        val document = runCatching { file.inputStream.use { parseOpml(it) } }
            .getOrElse { return ResponseEntity.status(HttpStatus.BAD_REQUEST).build() }

        document.feeds.forEach { createFeedFromOpml(it, null) }
        document.folders.forEach { folder ->
            val created = storage.createFolder(folder.title) ?: return@forEach
            folder.allFeeds().forEach { createFeedFromOpml(it, created.id) }
        }
        feedRefreshService.findFavicons()
        feedRefreshService.refreshFeeds()
        return ResponseEntity.ok().build()
    }

    private fun createFeedFromOpml(feed: OpmlFeed, folderId: Long?) {
        val selector = feed.contentSelector.trim().takeIf { isValidCssSelector(it) }.orEmpty()
        val created = storage.createFeedWithContentSelector(
            title = feed.title,
            description = "",
            link = feed.siteUrl,
            feedLink = feed.feedUrl,
            contentSelector = selector,
            folderId = folderId,
        ) ?: return

        val iconUrl = feed.iconUrl.trim()
        if (iconUrl.isNotBlank() && validFeedIconUrl(iconUrl)) {
            storage.updateFeedIconUrl(created.id, iconUrl)
        }
    }
}
