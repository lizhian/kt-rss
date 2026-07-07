package yarr.controller

import org.jsoup.Jsoup
import org.springframework.http.HttpStatus
import org.springframework.http.MediaType
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.RestController
import yarr.pojo.BilibiliHotSource
import yarr.pojo.BilibiliTopSource
import yarr.pojo.BilibiliZhishiSource
import yarr.pojo.GeneratedRSSItem
import yarr.pojo.GeneratedRSSSource
import yarr.pojo.GeneratedRSSSourceConfig
import yarr.mapper.Storage
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.Locale

private const val GeneratedRSSItemLimit = 100

@RestController
class GeneratedRssController(
    private val storage: Storage,
) {
    @GetMapping("/rss/bilibili/top")
    fun bilibiliTop(): ResponseEntity<String> = render(BilibiliTopSource, "/rss/bilibili/top")

    @GetMapping("/rss/bilibili/zhishi")
    fun bilibiliZhishi(): ResponseEntity<String> = render(BilibiliZhishiSource, "/rss/bilibili/zhishi")

    @GetMapping("/rss/bilibili/hot")
    fun bilibiliHot(): ResponseEntity<String> = render(BilibiliHotSource, "/rss/bilibili/hot")

    private fun render(sourceConfig: GeneratedRSSSourceConfig, self: String): ResponseEntity<String> {
        storage.upsertGeneratedRSSSource(
            sourceConfig.key,
            sourceConfig.title,
            sourceConfig.link,
            sourceConfig.description,
        )
        val source = storage.getGeneratedRSSSource(sourceConfig.key)
            ?: return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR).build()
        val body = generatedRSSFeedForSource(source, storage.listGeneratedRSSItems(source.key, GeneratedRSSItemLimit), self)
        return ResponseEntity.ok()
            .contentType(MediaType.valueOf("application/rss+xml; charset=utf-8"))
            .body(body)
    }
}

fun generatedRSSFeedForSource(source: GeneratedRSSSource, items: List<GeneratedRSSItem>, self: String): String {
    val updated = items.firstOrNull()?.publishedAt ?: Instant.now()
    val channelLink = self.ifBlank { source.link }
    return buildString {
        append("""<?xml version="1.0" encoding="UTF-8"?>""").append('\n')
        append("""<rss version="2.0"><channel>""")
        appendElement("title", source.title)
        appendElement("link", channelLink)
        appendElement("description", source.description)
        appendElement("lastBuildDate", rssDate(updated))
        items.forEach { item ->
            append("<item>")
            appendElement("title", item.title)
            appendElement("guid", item.guid)
            appendElement("link", item.link)
            appendElement("pubDate", rssDate(item.publishedAt))
            appendElement("description", item.content)
            generatedRSSEnclosure(item)?.let { enclosure ->
                append("""<enclosure url="${escapeXml(enclosure.url)}" type="${escapeXml(enclosure.type)}"/>""")
            }
            append("</item>")
        }
        append("</channel></rss>")
    }
}

data class RSSEnclosure(
    val url: String,
    val type: String,
)

fun generatedRSSEnclosure(item: GeneratedRSSItem): RSSEnclosure? =
    firstImageURL(item.content)?.let { RSSEnclosure(url = it, type = "image/jpeg") }

private fun firstImageURL(content: String): String? =
    Jsoup.parse(content).selectFirst("img[src]")?.attr("src")?.takeIf { it.isNotBlank() }

private fun StringBuilder.appendElement(name: String, value: String) {
    append('<').append(name).append('>')
    append(escapeXml(value))
    append("</").append(name).append('>')
}

private fun escapeXml(value: String): String =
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

private val RSSDateFormatter: DateTimeFormatter =
    DateTimeFormatter.ofPattern("EEE, dd MMM yyyy HH:mm:ss Z", Locale.ENGLISH).withZone(ZoneOffset.UTC)

private fun rssDate(instant: Instant): String = RSSDateFormatter.format(instant)
