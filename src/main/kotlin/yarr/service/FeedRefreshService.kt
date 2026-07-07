package yarr.service

import org.jsoup.Jsoup
import yarr.parser.FeedParser
import yarr.pojo.Feed
import yarr.pojo.Item
import yarr.pojo.ItemStatus
import yarr.pojo.MediaLink
import yarr.mapper.Storage
import yarr.util.BrowserUserAgent
import yarr.util.sendWithRetry
import java.net.URI
import java.net.URLDecoder
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.time.Duration
import java.time.Instant
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

data class FeedSource(
    val title: String,
    val url: String,
)

data class FeedDiscoverResult(
    val feed: yarr.parser.Feed? = null,
    val feedLink: String = "",
    val sources: List<FeedSource> = emptyList(),
)

data class FeedRefreshDetail(
    val ok: Boolean,
    val error: String = "",
    val items: Int = 0,
    val new: Int = 0,
    val at: Instant = Instant.now(),
)

data class RSSHubRefreshFeedDetail(
    val title: String,
    val link: String,
)

data class RSSHubRefreshDetail(
    @com.fasterxml.jackson.annotation.JsonProperty("base_url")
    val baseUrl: String,
    val feeds: Int,
    val details: List<RSSHubRefreshFeedDetail> = emptyList(),
)

private data class RSSHubRefreshHit(
    val baseUrl: String,
    val link: String,
)

private const val RSSHubMaxAttempts = 5

private enum class RSSHubAvailability {
    AVAILABLE,
    UNAVAILABLE,
}

class FeedRefreshService(
    private val storage: Storage,
) : AutoCloseable {
    private val pending = AtomicInteger(0)
    private val details = ConcurrentHashMap<Long, FeedRefreshDetail>()
    private val rsshubHits = ConcurrentHashMap<Long, RSSHubRefreshHit>()
    private val rsshubLastSuccess = ConcurrentHashMap<Long, String>()
    private val rsshubAvailability = AtomicReference<Map<String, RSSHubAvailability>>(emptyMap())
    private var rsshubRoundRobin = 0
    private val executor = Executors.newFixedThreadPool(4)
    private val httpClient = HttpClient.newBuilder()
        .followRedirects(HttpClient.Redirect.NORMAL)
        .connectTimeout(Duration.ofSeconds(10))
        .build()

    fun pending(): Int = pending.get()

    fun refreshDetails(): Map<Long, FeedRefreshDetail> = details.toMap()

    fun resetRSSHubAvailability() {
        rsshubAvailability.set(emptyMap())
    }

    fun resetRSSHubRefreshHits() {
        rsshubHits.clear()
        rsshubLastSuccess.clear()
        synchronized(this) {
            rsshubRoundRobin = 0
        }
    }

    fun checkRSSHubAvailability() {
        resetRSSHubAvailability()
        resetRSSHubRefreshHits()
        if (storage.getSettingsValueInt64("refresh_rate") > 0) {
            executor.submit { refreshRSSHubAvailability() }
        }
    }

    fun refreshRSSHubAvailability() {
        val bases = enabledRSSHubBases()
        if (bases.isEmpty()) {
            return
        }
        rsshubAvailability.set(
            bases.associateWith { base ->
                if (checkRSSHubBase(base)) RSSHubAvailability.AVAILABLE else RSSHubAvailability.UNAVAILABLE
            },
        )
    }

    fun rsshubDetails(): List<RSSHubRefreshDetail> {
        val bases = enabledRSSHubBases()
        val counts = bases.associateWith { 0 }.toMutableMap()
        val feedDetails = bases.associateWith { mutableListOf<RSSHubRefreshFeedDetail>() }

        rsshubHits.forEach { (feedId, hit) ->
            val feed = storage.getFeed(feedId)
            if (feed == null || !isRSSHubLink(feed.feedLink) || hit.baseUrl !in counts) {
                return@forEach
            }
            counts[hit.baseUrl] = counts.getValue(hit.baseUrl) + 1
            feedDetails.getValue(hit.baseUrl) += RSSHubRefreshFeedDetail(title = feed.title, link = hit.link)
        }

        return bases.map { base ->
            RSSHubRefreshDetail(
                baseUrl = base,
                feeds = counts.getValue(base),
                details = feedDetails.getValue(base),
            )
        }
    }

    fun refreshFeeds() {
        refreshFeeds(storage.listFeeds())
    }

    fun refreshFeed(feed: Feed) {
        refreshFeeds(listOf(feed))
    }

    fun findFavicons() {
        executor.submit {
            storage.listFeedsMissingIconUrls().forEach { refreshFeedIconUrl(it) }
        }
    }

    private fun refreshFeeds(feeds: List<Feed>) {
        if (feeds.isEmpty() || !pending.compareAndSet(0, feeds.size)) {
            return
        }
        storage.resetFeedErrors()
        feeds.forEach { feed ->
            executor.submit {
                try {
                    refreshFeedNow(feed)
                } finally {
                    pending.decrementAndGet()
                }
            }
        }
    }

    fun refreshFeedNow(feed: Feed): FeedRefreshDetail {
        val result = runCatching {
            // 刷新流程保持 Go 版顺序：条件请求、解析 feed、更新元数据、写入新条目、同步全文搜索。
            val refreshed = fetchFeed(feed, forRefresh = true)
            recordRSSHubRefreshHit(feed, refreshed)
            val storedFeedLink = if (isRSSHubLink(feed.feedLink)) feed.feedLink else refreshed.feedLink
            storage.updateFeedMetadata(feed.id, refreshed.feed.title, refreshed.feed.siteUrl, storedFeedLink)
            if (refreshed.feed.imageUrl.isNotBlank()) {
                storage.updateFeedIconUrl(feed.id, refreshed.feed.imageUrl)
            }
            val items = convertItems(refreshed.feed.items, feed.id)
            var newItems = 0
            if (items.isNotEmpty()) {
                val before = storage.countItems(yarr.pojo.ItemFilter(feedId = feed.id))
                storage.createItems(items)
                val after = storage.countItems(yarr.pojo.ItemFilter(feedId = feed.id))
                newItems = after - before
                storage.setFeedSize(feed.id, items.size)
                storage.syncSearch()
            }
            FeedRefreshDetail(ok = true, items = items.size, new = newItems)
        }.getOrElse { error ->
            storage.setFeedError(feed.id, error.message.orEmpty())
            FeedRefreshDetail(ok = false, error = error.message.orEmpty())
        }
        details[feed.id] = result
        return result
    }

    fun refreshFeedIconUrls() {
        storage.listFeeds().forEach { refreshFeedIconUrl(it) }
    }

    fun refreshFeedIconUrl(feed: Feed): Feed {
        val iconUrl = findFeedIconUrl(feed)
        if (iconUrl.isNotBlank()) {
            storage.updateFeedIconUrl(feed.id, iconUrl)
        }
        return storage.getFeed(feed.id) ?: feed
    }

    fun discoverFeed(rawUrl: String): FeedDiscoverResult {
        val candidateUrl = rawUrl.trim()
        val response = httpClient.sendWithRetry(getRequest(candidateUrl).build(), HttpResponse.BodyHandlers.ofByteArray())
        if (response.statusCode() != 200) {
            error("status code ${response.statusCode()}")
        }
        val body = response.body()
        runCatching {
            return FeedDiscoverResult(feed = FeedParser.parseAndFix(body, candidateUrl), feedLink = candidateUrl)
        }

        val sources = findFeeds(body.toString(Charsets.UTF_8), candidateUrl)
        return when (sources.size) {
            0 -> error("No feeds found at the given url")
            1 -> {
                if (sources[0].url == candidateUrl) {
                    error("Recursion!")
                }
                discoverFeed(sources[0].url)
            }
            else -> FeedDiscoverResult(sources = sources)
        }
    }

    private fun fetchFeed(feed: Feed, forRefresh: Boolean): RefreshedFeed {
        // RSSHub 订阅会按可用 base URL 轮询，普通订阅则优先使用 HTTP 缓存头减少无效下载。
        val candidates = resolveFeedLinks(feed.feedLink, feed.id.takeIf { forRefresh })
        val state = storage.getHTTPState(feed.id)
        val lastModified = if (!feed.hasRefreshMetadataPlaceholder()) state?.lastModified?.takeIf { it.isNotBlank() } else null
        val etag = if (!feed.hasRefreshMetadataPlaceholder()) state?.etag?.takeIf { it.isNotBlank() } else null
        var lastError: RuntimeException? = null
        for (resolved in candidates) {
            val result = runCatching { fetchFeedFromLink(resolved, lastModified, etag, feed) }
            result.onSuccess { return it }
            lastError = result.exceptionOrNull() as? RuntimeException ?: RuntimeException(result.exceptionOrNull())
        }
        throw lastError ?: RuntimeException("feed not found")
    }

    private fun fetchFeedFromLink(
        resolved: ResolvedFeedLink,
        lastModified: String?,
        etag: String?,
        feed: Feed,
    ): RefreshedFeed {
        val requestLink = resolved.link
        val request = getRequest(requestLink).let { builder ->
            if (!feed.hasRefreshMetadataPlaceholder()) {
                lastModified?.let { builder.header("If-Modified-Since", it) }
                etag?.let { builder.header("If-None-Match", it) }
            }
            builder.build()
        }
        val response = httpClient.sendWithRetry(request, HttpResponse.BodyHandlers.ofByteArray())
        when {
            response.statusCode() == 304 -> return RefreshedFeed(yarr.parser.Feed(), requestLink, resolved.rsshubBase, requestLink)
            response.statusCode() == 404 -> error("feed not found")
            response.statusCode() !in 200..399 -> error("status code ${response.statusCode()}")
        }
        response.headers().firstValue("Last-Modified").orElse("").let { lastModified ->
            val etag = response.headers().firstValue("Etag").orElse("")
            if (lastModified.isNotBlank() || etag.isNotBlank()) {
                storage.setHTTPState(feed.id, lastModified, etag)
            }
        }
        return RefreshedFeed(FeedParser.parseAndFix(response.body(), requestLink), response.uri().toString(), resolved.rsshubBase, requestLink)
    }

    private fun findFeedIconUrl(feed: Feed): String {
        val feedImageUrl = runCatching { fetchFeed(feed, forRefresh = false).feed.imageUrl }.getOrDefault("")
        if (feedImageUrl.isNotBlank()) {
            return feedImageUrl
        }
        val candidates = mutableListOf<String>()
        if (feed.link.isNotBlank()) {
            candidates += runCatching {
                val response = httpClient.sendWithRetry(getRequest(feed.link).build(), HttpResponse.BodyHandlers.ofString())
                if (response.statusCode() == 200) findIcons(response.body(), feed.link) else emptyList()
            }.getOrDefault(emptyList())
            faviconUrl(feed.link)?.let { candidates += it }
        }
        faviconUrl(feed.feedLink)?.let { candidates += it }
        return candidates.firstOrNull { validImageUrl(it) }.orEmpty()
    }

    private fun validImageUrl(url: String): Boolean =
        runCatching {
            val response = httpClient.sendWithRetry(getRequest(url).build(), HttpResponse.BodyHandlers.ofByteArray())
            if (response.statusCode() != 200 || response.body().isEmpty()) {
                return false
            }
            val contentType = response.headers().firstValue("Content-Type").orElse("")
            contentType.startsWith("image/")
        }.getOrDefault(false)

    private fun resolveFeedLinks(link: String, refreshFeedId: Long? = null): List<ResolvedFeedLink> =
        if (isRSSHubLink(link)) {
            val bases = if (refreshFeedId == null) rsshubBasesForRequest() else rsshubBasesForRefresh(refreshFeedId)
            bases.map { base -> ResolvedFeedLink(link = resolveRSSHub(link, base), rsshubBase = base) }
        } else {
            listOf(ResolvedFeedLink(link = link))
        }

    internal fun rsshubRequestLinks(link: String): List<String> =
        resolveFeedLinks(link).map { it.link }

    internal fun rsshubRefreshLinks(feed: Feed): List<String> =
        resolveFeedLinks(feed.feedLink, feed.id).map { it.link }

    internal fun setRSSHubAvailabilityForTest(baseUrl: String, available: Boolean) {
        rsshubAvailability.set(
            rsshubAvailability.get() + (baseUrl to if (available) RSSHubAvailability.AVAILABLE else RSSHubAvailability.UNAVAILABLE),
        )
    }

    private fun rsshubBasesForRequest(): List<String> =
        enabledRSSHubBasesForRequest().take(RSSHubMaxAttempts)

    private fun rsshubBasesForRefresh(feedId: Long): List<String> {
        val bases = enabledRSSHubBasesForRequest()
        synchronized(this) {
            val selected = mutableListOf<String>()
            val used = mutableSetOf<String>()
            val lastSuccess = rsshubLastSuccess[feedId]
            if (!lastSuccess.isNullOrBlank() && lastSuccess in bases) {
                selected += lastSuccess
                used += lastSuccess
            }

            val start = if (bases.isNotEmpty()) rsshubRoundRobin % bases.size else 0
            var consumed = 0
            for (offset in bases.indices) {
                if (selected.size >= RSSHubMaxAttempts) {
                    break
                }
                consumed = offset + 1
                val base = bases[(start + offset) % bases.size]
                if (used.add(base)) {
                    selected += base
                }
            }
            if (bases.isNotEmpty()) {
                rsshubRoundRobin = (start + consumed) % bases.size
            }
            return selected
        }
    }

    private fun enabledRSSHubBasesForRequest(): List<String> {
        val enabled = enabledRSSHubBases()
        if (enabled.isEmpty()) {
            error("RSSHub base URL is not configured")
        }
        val statuses = rsshubAvailability.get()
        val available = enabled.filter { statuses[it] == RSSHubAvailability.AVAILABLE }
        return available.ifEmpty { enabled }
    }

    private fun enabledRSSHubBases(): List<String> =
        storage.getSettingsValueString("rsshub_base_url")
            .lineSequence()
            .map { it.trim() }
            .filter { it.isNotBlank() && !it.startsWith("#") }
            .toList()

    private fun recordRSSHubRefreshHit(feed: Feed, refreshed: RefreshedFeed) {
        if (!isRSSHubLink(feed.feedLink) || refreshed.rsshubBase.isBlank()) {
            return
        }
        recordRSSHubRefreshHit(feed.id, refreshed.rsshubBase, refreshed.rsshubLink)
    }

    internal fun recordRSSHubRefreshHit(feedId: Long, baseUrl: String, link: String) {
        rsshubHits[feedId] = RSSHubRefreshHit(baseUrl = baseUrl, link = link)
        rsshubLastSuccess[feedId] = baseUrl
    }

    private fun getRequest(url: String): HttpRequest.Builder =
        HttpRequest.newBuilder(URI(url))
            .timeout(Duration.ofSeconds(20))
            .GET()
            .header("User-Agent", BrowserUserAgent)

    private fun checkRSSHubBase(baseUrl: String): Boolean =
        runCatching {
            val client = HttpClient.newBuilder()
                .followRedirects(HttpClient.Redirect.NEVER)
                .connectTimeout(Duration.ofSeconds(10))
                .build()
            val response = client.send(getRequest(baseUrl).build(), HttpResponse.BodyHandlers.discarding())
            response.statusCode() in 200..399
        }.getOrDefault(false)

    override fun close() {
        executor.shutdownNow()
    }
}

private data class RefreshedFeed(
    val feed: yarr.parser.Feed,
    val feedLink: String,
    val rsshubBase: String = "",
    val rsshubLink: String = "",
)

private data class ResolvedFeedLink(
    val link: String,
    val rsshubBase: String = "",
)

fun normalizeSubscriptionInput(raw: String): String {
    val value = raw.trim()
    parseBilibili(value)?.let { return "rsshub://bilibili/user/video/$it" }
    parseTelegram(value)?.let { return "rsshub://telegram/channel/$it" }
    return value
}

internal fun normalizeBilibiliInput(raw: String): String {
    val value = raw.trim()
    if (value.all(Char::isDigit) && value.isNotBlank()) {
        return "rsshub://bilibili/user/video/$value"
    }
    parseBilibili(value)?.let { return "rsshub://bilibili/user/video/$it" }
    return value
}

internal fun normalizeTelegramInput(raw: String): String {
    val value = raw.trim()
    val id = value.removePrefix("@")
    if (Regex("""[A-Za-z0-9_]+""").matches(id)) {
        return "rsshub://telegram/channel/$id"
    }
    parseTelegram(value)?.let { return "rsshub://telegram/channel/$it" }
    return value
}

fun isRSSHubLink(link: String): Boolean =
    link.trimStart().startsWith("rsshub:", ignoreCase = true)

fun validateRSSHubLink(link: String): String? {
    if (!isRSSHubLink(link)) {
        return null
    }
    val uri = runCatching { URI(link) }.getOrElse { return "RSSHub link must use rsshub:// route format" }
    if (!uri.scheme.equals("rsshub", ignoreCase = true) || uri.host.isNullOrBlank()) {
        return "RSSHub link must use rsshub:// route format"
    }
    val route = (uri.host.orEmpty() + uri.rawPath.orEmpty()).trim('/')
    return if (route.isBlank()) "RSSHub link has no route" else null
}

private fun resolveRSSHub(link: String, base: String): String {
    val uri = URI(link)
    val route = (uri.host.orEmpty() + uri.rawPath.orEmpty()).trim('/')
    val normalizedBase = base.trimEnd('/')
    return buildString {
        append(normalizedBase).append('/').append(route)
        if (!uri.rawQuery.isNullOrBlank()) {
            append('?').append(uri.rawQuery)
        }
    }
}

private fun parseBilibili(raw: String): String? {
    Regex("""(?i)^uid\s*:\s*(\d+)$""").matchEntire(raw)?.let { return it.groupValues[1] }
    val uri = runCatching { URI(raw) }.getOrNull() ?: return null
    if (uri.scheme !in setOf("http", "https") || uri.host?.lowercase() != "space.bilibili.com") {
        return null
    }
    val parts = uri.path.trim('/').split('/').filter { it.isNotBlank() }
    val uid = parts.firstOrNull()?.takeIf { it.all(Char::isDigit) } ?: return null
    return when {
        parts.size == 1 -> uid
        parts.size == 2 && parts[1] == "dynamic" -> uid
        parts.size == 3 && parts[1] == "upload" && parts[2] == "video" -> uid
        else -> null
    }
}

private fun parseTelegram(raw: String): String? {
    val uri = runCatching { URI(raw) }.getOrNull() ?: return null
    if (uri.scheme !in setOf("http", "https") || uri.host?.lowercase() !in setOf("t.me", "telegram.me")) {
        return null
    }
    val parts = uri.path.trim('/').split('/').filter { it.isNotBlank() }
    val id = when {
        parts.size == 1 && parts[0] != "s" -> parts[0]
        parts.size == 2 && parts[0] == "s" -> parts[1]
        else -> return null
    }
    return id.takeIf { Regex("""[A-Za-z0-9_]+""").matches(it) }
}

internal fun findFeeds(html: String, baseUrl: String): List<FeedSource> {
    val base = URI(baseUrl)
    val candidates = linkedMapOf<String, String>()
    val feedTypes = setOf("application/atom+xml", "application/rss+xml", "application/json")
    val document = Jsoup.parse(html, baseUrl)

    document.select("link[href][type]").forEach { link ->
        if (link.attr("type").lowercase() !in feedTypes) {
            return@forEach
        }
        val title = link.attr("title")
        val url = base.resolve(link.attr("href")).toString()
        candidates[url] = title
        youtubePlaylistFeeds(url, title).forEach { source -> candidates[source.url] = source.title }
    }

    if (candidates.isEmpty()) {
        val feedHrefs = listOf("feed", "feed.xml", "rss.xml", "atom.xml")
        val feedTexts = setOf("rss", "feed")
        document.select("a[href]").forEach { link ->
            val href = link.attr("href").trim('/')
            val text = link.text().trim()
            val isFeedLink = feedHrefs.any { href.endsWith(it) } || text.lowercase() in feedTexts
            if (isFeedLink) {
                candidates[base.resolve(link.attr("href")).toString()] = ""
            }
        }
    }

    return candidates.map { FeedSource(title = it.value, url = it.key) }
}

private fun youtubePlaylistFeeds(url: String, title: String): List<FeedSource> {
    val uri = runCatching { URI(url) }.getOrNull() ?: return emptyList()
    if (uri.host != "www.youtube.com" || uri.path != "/feeds/videos.xml") {
        return emptyList()
    }
    val rawChannelId = queryParams(uri.rawQuery)["channel_id"] ?: return emptyList()
    val channelId = rawChannelId.removePrefix("UC").takeIf { rawChannelId.startsWith("UC") } ?: return emptyList()
    val base = "https://www.youtube.com/feeds/videos.xml?playlist_id="
    return listOf(
        FeedSource(title = "$title - Videos", url = base + "UULF" + channelId),
        FeedSource(title = "$title - Live Streams", url = base + "UULV" + channelId),
        FeedSource(title = "$title - Short videos", url = base + "UUSH" + channelId),
    )
}

private fun queryParams(rawQuery: String?): Map<String, String> =
    rawQuery.orEmpty()
        .split('&')
        .filter { it.isNotBlank() }
        .associate { pair ->
            val key = pair.substringBefore('=')
            val value = pair.substringAfter('=', "")
            URLDecoder.decode(key, Charsets.UTF_8) to URLDecoder.decode(value, Charsets.UTF_8)
        }

internal fun findIcons(html: String, baseUrl: String): List<String> {
    val base = URI(baseUrl)
    return Jsoup.parse(html, baseUrl)
        .select("""link[rel~=(?i)(icon|shortcut icon|apple-touch-icon)][href]""")
        .map { base.resolve(it.attr("href")).toString() }
}

private fun faviconUrl(url: String): String? =
    runCatching {
        val uri = URI(url)
        if (uri.scheme in setOf("http", "https") && !uri.host.isNullOrBlank()) {
            "${uri.scheme}://${uri.authority}/favicon.ico"
        } else {
            null
        }
    }.getOrNull()

private fun convertItems(items: List<yarr.parser.Item>, feedId: Long): List<Item> =
    items.map { item ->
        Item(
            guid = item.guid,
            feedId = feedId,
            title = item.title,
            link = item.url,
            content = item.content,
            date = item.date ?: Instant.now(),
            status = ItemStatus.UNREAD,
            mediaLinks = item.mediaLinks.map { MediaLink(it.url, it.type, it.description) },
        )
    }
