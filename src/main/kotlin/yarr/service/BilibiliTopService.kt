package yarr.service

import yarr.parser.Feed
import yarr.parser.FeedParser
import yarr.parser.MediaLink
import yarr.mapper.Storage
import yarr.pojo.BilibiliHotSource
import yarr.pojo.BilibiliTopSource
import yarr.pojo.BilibiliZhishiSource
import yarr.pojo.GeneratedRSSSourceConfig
import yarr.util.BrowserUserAgent
import yarr.util.sendWithRetry
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.time.Duration
import java.time.Instant
import java.time.ZoneOffset
import java.time.temporal.ChronoUnit

data class BilibiliTopEntry(
    val rank: Int,
    val title: String,
    val author: String = "",
    val coverUrl: String = "",
    val videoUrl: String,
)

class BilibiliTopService(
    private val storage: Storage,
) {
    private val httpClient = HttpClient.newBuilder()
        .followRedirects(HttpClient.Redirect.NORMAL)
        .connectTimeout(Duration.ofSeconds(10))
        .build()

    fun refreshAll() {
        listOf(BilibiliTopSource, BilibiliZhishiSource, BilibiliHotSource).forEach(::refresh)
    }

    fun refresh(source: GeneratedRSSSourceConfig): Boolean {
        storage.upsertGeneratedRSSSource(source.key, source.title, source.link, source.description)
        val feed = runCatching { fetchFeed(source) }.getOrElse { return false }
        return save(source, feed, Instant.now())
    }

    fun save(source: GeneratedRSSSourceConfig, body: String, now: Instant): Boolean =
        runCatching { save(source, FeedParser.parseAndFix(body, source.link), now) }.getOrDefault(false)

    fun save(source: GeneratedRSSSourceConfig, feed: Feed, now: Instant): Boolean {
        val entries = bilibiliRankingEntries(feed)
        if (entries.isEmpty()) {
            return false
        }
        val localNow = now.atZone(BilibiliTopTimeZone).truncatedTo(ChronoUnit.HOURS)
        val title = "%04d 年 %02d 月 %02d 日 %02d 时 %s".format(
            localNow.year,
            localNow.monthValue,
            localNow.dayOfMonth,
            localNow.hour,
            source.title,
        )
        val guid = "${source.key}:${localNow.format(BilibiliTopGuidFormatter)}"
        storage.upsertGeneratedRSSSource(source.key, source.title, source.link, source.description)
        return storage.upsertGeneratedRSSItem(
            source.key,
            guid,
            title,
            source.link,
            renderBilibiliTopContent(entries),
            localNow.toInstant(),
        )
    }

    private fun fetchFeed(source: GeneratedRSSSourceConfig): Feed {
        var lastError: RuntimeException? = null
        for (requestLink in generatedRSSHubRequestLinks(source.link)) {
            val result = runCatching {
                val request = HttpRequest.newBuilder(URI(requestLink))
                    .timeout(Duration.ofSeconds(20))
                    .GET()
                    .header("User-Agent", BrowserUserAgent)
                    .build()
                val response = httpClient.sendWithRetry(request, HttpResponse.BodyHandlers.ofByteArray())
                if (response.statusCode() !in 200..399) {
                    error("status code ${response.statusCode()}")
                }
                FeedParser.parseAndFix(response.body(), requestLink)
            }
            result.onSuccess { return it }
            lastError = result.exceptionOrNull() as? RuntimeException ?: RuntimeException(result.exceptionOrNull())
        }
        throw lastError ?: RuntimeException("feed not found")
    }

    internal fun generatedRSSHubRequestLinks(link: String): List<String> {
        if (!isRSSHubLink(link)) {
            return listOf(link)
        }
        val bases = enabledRSSHubBases().take(BilibiliRSSHubMaxAttempts)
        if (bases.isEmpty()) {
            error("RSSHub base URL is not configured")
        }
        return bases.map { base -> resolveRSSHubForGeneratedFeed(link, base) }
    }

    private fun enabledRSSHubBases(): List<String> =
        storage.getSettingsValueString("rsshub_base_url")
            .lineSequence()
            .map { it.trim() }
            .filter { it.isNotBlank() && !it.startsWith("#") }
            .toList()
}

fun bilibiliRankingEntries(feed: Feed?): List<BilibiliTopEntry> {
    if (feed == null) {
        return emptyList()
    }
    return feed.items.mapIndexedNotNull { index, item ->
        if (item.title.isBlank() || item.url.isBlank()) {
            null
        } else {
            BilibiliTopEntry(
                rank = index + 1,
                title = item.title,
                author = item.author,
                coverUrl = firstImageMediaLink(item.mediaLinks),
                videoUrl = item.url,
            )
        }
    }
}

fun renderBilibiliTopContent(entries: List<BilibiliTopEntry>): String =
    buildString {
        entries.forEach { entry ->
            val title = escapeHtml(entry.title)
            val videoUrl = escapeHtml(entry.videoUrl)
            val coverUrl = escapeHtml(entry.coverUrl)
            val author = escapeHtml(entry.author)

            append("""<a href="$videoUrl" class="bilibili-ranking-link">""")
            append("""<article class="bilibili-ranking-card">""")
            if (coverUrl.isNotBlank()) {
                append("""<img src="$coverUrl" alt="$title" class="bilibili-ranking-image">""")
            }
            append("""<div class="bilibili-ranking-body">""")
            append("""<p class="bilibili-ranking-meta">%02d｜""".format(entry.rank))
            if (author.isNotBlank()) {
                append(author)
            }
            append("</p>")
            append("""<p class="bilibili-ranking-title">""")
            append(title)
            append("</p>")
            append("</div>")
            append("</article></a>")
        }
    }

private fun firstImageMediaLink(links: List<MediaLink>): String =
    links.firstOrNull { it.type == "image" && it.url.isNotBlank() }?.url.orEmpty()

private fun resolveRSSHubForGeneratedFeed(link: String, base: String): String {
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

private fun escapeHtml(value: String): String =
    buildString(value.length) {
        for (ch in value) {
            append(
                when (ch) {
                    '&' -> "&amp;"
                    '<' -> "&lt;"
                    '>' -> "&gt;"
                    '"' -> "&#34;"
                    '\'' -> "&#39;"
                    else -> ch
                },
            )
        }
    }

private const val BilibiliRSSHubMaxAttempts = 5
private val BilibiliTopTimeZone = ZoneOffset.ofHours(8)
private val BilibiliTopGuidFormatter = java.time.format.DateTimeFormatter.ofPattern("yyyyMMddHH")
