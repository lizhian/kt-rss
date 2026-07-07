package yarr.parser

import com.fasterxml.jackson.annotation.JsonIgnoreProperties
import com.fasterxml.jackson.annotation.JsonProperty
import com.fasterxml.jackson.module.kotlin.jacksonObjectMapper
import com.fasterxml.jackson.module.kotlin.readValue
import com.rometools.rome.io.impl.DateParser
import org.jsoup.Jsoup
import org.w3c.dom.Element
import org.w3c.dom.Node
import org.xml.sax.InputSource
import java.io.ByteArrayInputStream
import java.io.StringWriter
import java.net.URI
import java.nio.charset.Charset
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneOffset
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.time.format.DateTimeFormatterBuilder
import java.time.temporal.ChronoField
import java.util.Locale
import javax.xml.parsers.DocumentBuilderFactory
import javax.xml.transform.OutputKeys
import javax.xml.transform.TransformerFactory
import javax.xml.transform.dom.DOMSource
import javax.xml.transform.stream.StreamResult

class UnknownFeedFormatException : RuntimeException("unknown feed format")

enum class FeedType {
    RSS,
    RDF,
    ATOM,
    JSON,
}

data class FeedProbe(
    val feedType: FeedType? = null,
    val encoding: String = "",
)

object FeedParser {
    private val objectMapper = jacksonObjectMapper()

    fun sniff(input: String): FeedProbe {
        val lookup = input.trim().trimStart('\u0000', '\uFEFF')
        if (lookup.isEmpty()) {
            return FeedProbe()
        }

        return when (lookup.first()) {
            '{' -> FeedProbe(FeedType.JSON)
            '<' -> sniffXml(lookup)
            else -> FeedProbe()
        }
    }

    fun parse(input: String): Feed {
        val probe = sniff(input)
        val feed = when (probe.feedType) {
            FeedType.RSS -> parseRss(input)
            FeedType.JSON -> parseJson(input)
            FeedType.ATOM -> parseAtom(input)
            FeedType.RDF -> parseRdf(input)
            null -> throw UnknownFeedFormatException()
        }
        feed.cleanup(keepContentMediaImages = probe.feedType == FeedType.RSS)
        return feed
    }

    fun parse(input: ByteArray, fallbackEncoding: String = ""): Feed =
        parse(decodeFeedBytes(input, fallbackEncoding))

    fun parseAndFix(input: String, baseUrl: String = "", fallbackEncoding: String = ""): Feed {
        val feed = parse(input)
        feed.translateUrls(baseUrl)
        feed.setMissingDatesTo(Instant.now())
        feed.setMissingGuids()
        return feed
    }

    fun parseAndFix(input: ByteArray, baseUrl: String = "", fallbackEncoding: String = ""): Feed {
        val feed = parse(input, fallbackEncoding)
        feed.translateUrls(baseUrl)
        feed.setMissingDatesTo(Instant.now())
        feed.setMissingGuids()
        return feed
    }

    private fun sniffXml(input: String): FeedProbe {
        val encoding = Regex("""<\?xml\s+[^>]*encoding=["']([^"']+)["']""", RegexOption.IGNORE_CASE)
            .find(input)
            ?.groupValues
            ?.get(1)
            ?.lowercase()
            .orEmpty()

        val document = parseXml(input)
        val localName = document.documentElement.localName ?: document.documentElement.tagName.substringAfter(':')
        return when (localName) {
            "rss" -> FeedProbe(FeedType.RSS, encoding)
            "RDF" -> FeedProbe(FeedType.RDF, encoding)
            "feed" -> FeedProbe(FeedType.ATOM, encoding)
            else -> FeedProbe(encoding = encoding)
        }
    }

    private fun parseJson(input: String): Feed {
        val source = objectMapper.readValue<JsonFeed>(input)
        return Feed(
            title = source.title.orEmpty(),
            siteUrl = source.homePageUrl.orEmpty(),
            items = source.items.mapTo(mutableListOf()) { item ->
                Item(
                    guid = firstNonEmpty(item.id, item.url),
                    date = parseDate(firstNonEmpty(item.datePublished, item.dateModified)),
                    url = item.url.orEmpty(),
                    title = item.title.orEmpty(),
                    content = firstNonEmpty(item.contentHtml, item.contentText, item.summary),
                )
            },
        )
    }

    private fun parseRss(input: String): Feed {
        val document = parseXml(input)
        val channel = document.documentElement.childElements("channel").firstOrNull()
            ?: return Feed()

        return Feed(
            title = channel.firstText("title"),
            siteUrl = channel.childElements("link")
                .firstOrNull { (it.namespaceURI == null || it.namespaceURI == "rss") && it.textContent.trim().isNotEmpty() }
                ?.textContent
                ?.trim()
                .orEmpty(),
            imageUrl = channel.childElements("image").firstOrNull()?.firstText("url").orEmpty(),
            items = channel.childElements("item").mapTo(mutableListOf()) { item ->
                val guid = item.childElements("guid").firstOrNull()
                val link = item.firstText("link")
                val permalink = if (guid?.getAttribute("isPermaLink") == "true") guid.textContent.trim() else ""
                val description = item.childElements("description").firstOrNull()?.rssText().orEmpty()
                val contentEncoded = item.firstTextByNamespace("http://purl.org/rss/1.0/modules/content/", "encoded")
                val date = firstNonEmpty(
                    item.firstTextByNamespace("http://purl.org/dc/elements/1.1/", "date"),
                    item.firstText("pubDate"),
                )
                val mediaLinks = item.mediaLinks()
                for (enclosure in item.childElements("enclosure")) {
                    val url = enclosure.getAttribute("url")
                    val type = enclosure.getAttribute("type")
                    when {
                        url.isBlank() -> Unit
                        type.startsWith("image/") || (type.isBlank() && url.hasImageExtension()) -> mediaLinks += MediaLink(url, "image")
                        type.startsWith("audio/") -> mediaLinks += MediaLink(url, "audio")
                    }
                }
                if (mediaLinks.none { it.type == "image" }) {
                    firstImageSrc(firstNonEmpty(contentEncoded, description))?.let { mediaLinks += MediaLink(it, "image") }
                }

                Item(
                    guid = firstNonEmpty(guid?.textContent, link),
                    date = parseDate(date),
                    url = firstNonEmpty(
                        item.firstTextByNamespace("http://rssnamespace.org/feedburner/ext/1.0", "origLink"),
                        link,
                        permalink,
                    ),
                    title = item.firstText("title"),
                    author = item.firstText("author").trim(),
                    content = firstNonEmpty(contentEncoded, description, item.firstMediaDescription()),
                    mediaLinks = mediaLinks,
                )
            },
        )
    }

    private fun parseAtom(input: String): Feed {
        val feed = parseXml(input).documentElement
        return Feed(
            title = feed.childElements("title").firstOrNull()?.atomText().orEmpty(),
            siteUrl = feed.childElements("link").firstAtomHref("alternate")
                .ifBlank { feed.childElements("link").firstAtomHref("") },
            items = feed.childElements("entry").mapTo(mutableListOf()) { entry ->
                val id = entry.firstText("id")
                val updated = entry.firstText("updated")
                val linkFromId = if (id.isHttpUrl()) id else ""
                val guidFromId = if (linkFromId.isNotBlank()) "$id::$updated" else ""
                val mediaLinks = entry.mediaLinks()
                val content = firstNonEmpty(
                    entry.childElements("content").firstOrNull { it.namespaceURI == "http://www.w3.org/2005/Atom" }?.atomContent(),
                    entry.childElements("summary").firstOrNull()?.atomContent(),
                    mediaLinks.firstOrNull { it.description.isNotBlank() }?.description,
                )

                Item(
                    guid = firstNonEmpty(guidFromId, id, entry.childElements("link").firstAtomHref("alternate"), linkFromId),
                    date = parseDate(firstNonEmpty(entry.firstText("published"), updated)),
                    url = firstNonEmpty(
                        entry.firstTextByNamespace("http://rssnamespace.org/feedburner/ext/1.0", "origLink"),
                        entry.childElements("link").firstAtomHref("alternate"),
                        entry.childElements("link").firstAtomHref(""),
                        linkFromId,
                    ),
                    title = entry.childElements("title").firstOrNull()?.atomText().orEmpty(),
                    content = content,
                    mediaLinks = mediaLinks,
                )
            },
        )
    }

    private fun parseRdf(input: String): Feed {
        val rdf = parseXml(input).documentElement
        val channel = rdf.childElements("channel").firstOrNull()
        return Feed(
            title = channel?.firstText("title").orEmpty(),
            siteUrl = channel?.firstText("link").orEmpty(),
            items = rdf.childElements("item").mapTo(mutableListOf()) { item ->
                val link = item.firstText("link")
                Item(
                    guid = link,
                    date = parseDate(item.firstTextByNamespace("http://purl.org/dc/elements/1.1/", "date")),
                    url = link,
                    title = item.firstText("title"),
                    content = firstNonEmpty(
                        item.firstTextByNamespace("http://purl.org/rss/1.0/modules/content/", "encoded"),
                        item.firstText("description"),
                    ),
                )
            },
        )
    }

    private fun parseXml(input: String) =
        DocumentBuilderFactory.newInstance().apply {
            isNamespaceAware = true
            setFeature("http://apache.org/xml/features/disallow-doctype-decl", false)
            setFeature("http://xml.org/sax/features/external-general-entities", false)
            setFeature("http://xml.org/sax/features/external-parameter-entities", false)
            setFeature("http://apache.org/xml/features/nonvalidating/load-external-dtd", false)
        }.newDocumentBuilder().parse(InputSource(ByteArrayInputStream(normalizeXmlEncoding(cleanXml(input)).toByteArray(StandardCharsets.UTF_8))))
}

private fun decodeFeedBytes(input: ByteArray, fallbackEncoding: String): String {
    val lookup = input.take(512).toByteArray().toString(StandardCharsets.ISO_8859_1)
    val declared = Regex("""<\?xml\s+[^>]*encoding=["']([^"']+)["']""", RegexOption.IGNORE_CASE)
        .find(lookup)
        ?.groupValues
        ?.get(1)
        .orEmpty()
    val charset = charsetOrNull(declared)
        ?: charsetOrNull(fallbackEncoding)
        ?: StandardCharsets.UTF_8
    return input.toString(charset)
}

private fun charsetOrNull(name: String): Charset? =
    name.takeIf { it.isNotBlank() }?.let { runCatching { Charset.forName(it) }.getOrNull() }

private fun Feed.cleanup(keepContentMediaImages: Boolean) {
    title = cleanFeedTitle(title)
    siteUrl = siteUrl.trim()
    imageUrl = imageUrl.trim()

    for (item in items) {
        item.guid = item.guid.trim()
        item.url = item.url.trim()
        item.title = Jsoup.parse(item.title).text().trim()
        item.content = item.content.trim()

        val seen = mutableSetOf<Pair<String, String>>()
        item.mediaLinks = item.mediaLinks
            .filter { link -> (link.type == "image" && keepContentMediaImages) || !item.content.contains(link.url) }
            .filter { link -> seen.add(link.type to link.url) }
            .toMutableList()
    }
}

private fun Feed.translateUrls(base: String) {
    val baseUri = URI.create(base)
    val siteUri = URI.create(siteUrl.ifBlank { base })
    siteUrl = baseUri.resolve(siteUri).toString()
    if (imageUrl.isNotBlank()) {
        imageUrl = baseUri.resolve(imageUrl).toString()
    }
    for (item in items) {
        item.url = siteUri.resolve(item.url).toString()
    }
}

private fun Feed.setMissingDatesTo(date: Instant) {
    for (item in items) {
        if (item.date == null) {
            item.date = date
        }
    }
}

private fun Feed.setMissingGuids() {
    for (item in items) {
        if (item.guid.isBlank()) {
            val source = listOf(item.title, item.date?.let(DateTimeFormatter.ISO_INSTANT::format).orEmpty(), item.url)
                .joinToString(";;")
            item.guid = MessageDigest.getInstance("SHA-256")
                .digest(source.toByteArray(Charsets.UTF_8))
                .joinToString("") { "%02x".format(it) }
        }
    }
}

private fun cleanFeedTitle(title: String) = title.trim()
    .removeSuffix(" 的 bilibili 动态")
    .removeSuffix(" 的 bilibili 空间")
    .removeSuffix(" - Telegram Channel")
    .trim()

private fun firstNonEmpty(vararg values: String?): String =
    values.firstOrNull { !it.isNullOrBlank() }?.trim().orEmpty()

private fun Element.firstText(localName: String): String =
    childElements(localName).firstOrNull()?.textContent?.trim().orEmpty()

private fun Element.firstTextByNamespace(namespace: String, localName: String): String =
    childElements(localName).firstOrNull { it.namespaceURI == namespace }?.textContent?.trim().orEmpty()

private fun List<Element>.firstAtomHref(rel: String): String =
    firstOrNull { (it.getAttribute("rel") == rel) && it.getAttribute("href").isNotBlank() }
        ?.getAttribute("href")
        ?.trim()
        .orEmpty()

private fun Element.atomText(): String =
    when (getAttribute("type")) {
        "html" -> Jsoup.parse(textContent).text()
        "xhtml" -> Jsoup.parse(innerXml()).text()
        else -> textContent.trim()
    }

private fun Element.atomContent(): String =
    when (getAttribute("type")) {
        "xhtml" -> innerXml().trim()
        else -> textContent.trim()
    }

private fun Element.mediaLinks(): MutableList<MediaLink> {
    val links = mutableListOf<MediaLink>()
    val mediaChildren = childElements().filter { it.namespaceURI == "http://search.yahoo.com/mrss/" }

    for (thumbnail in mediaChildren.filter { it.local() == "thumbnail" }) {
        thumbnail.getAttribute("url").takeIf { it.isNotBlank() }?.let { links += MediaLink(it, "image") }
    }

    for (group in mediaChildren.filter { it.local() == "group" }) {
        for (thumbnail in group.childElements("thumbnail").filter { it.namespaceURI == "http://search.yahoo.com/mrss/" }) {
            thumbnail.getAttribute("url").takeIf { it.isNotBlank() }?.let { links += MediaLink(it, "image") }
        }
    }

    for (content in mediaChildren.filter { it.local() == "content" }) {
        val url = content.getAttribute("url")
        val description = content.childElements("description")
            .firstOrNull { it.namespaceURI == "http://search.yahoo.com/mrss/" }
            ?.textContent
            ?.trim()
            .orEmpty()
        if (url.isNotBlank()) {
            val type = content.getAttribute("type")
            val medium = content.getAttribute("medium")
            when {
                type.startsWith("image/") -> links += MediaLink(url, "image", description)
                type.startsWith("audio/") -> links += MediaLink(url, "audio", description)
                type.startsWith("video/") -> links += MediaLink(url, "video", description)
                medium == "image" || medium == "audio" || medium == "video" -> links += MediaLink(url, medium, description)
                else -> content.childElements("thumbnail")
                    .firstOrNull { it.namespaceURI == "http://search.yahoo.com/mrss/" }
                    ?.getAttribute("url")
                    ?.takeIf { it.isNotBlank() }
                    ?.let { links += MediaLink(it, "image") }
            }
        }
        for (thumbnail in content.childElements("thumbnail").filter { it.namespaceURI == "http://search.yahoo.com/mrss/" }) {
            thumbnail.getAttribute("url").takeIf { it.isNotBlank() }?.let { links += MediaLink(it, "image") }
        }
    }
    return links
}

private fun Element.firstMediaDescription(): String =
    (childElements("description")
        .firstOrNull { it.namespaceURI == "http://search.yahoo.com/mrss/" }
        ?.textContent
        ?: childElements("group")
            .firstOrNull { it.namespaceURI == "http://search.yahoo.com/mrss/" }
            ?.childElements("description")
            ?.firstOrNull { it.namespaceURI == "http://search.yahoo.com/mrss/" }
            ?.textContent)
        ?.trim()
        ?.let(::plainTextToHtml)
        .orEmpty()

private fun Element.rssText(): String =
    if (childElements().isEmpty()) textContent.trim() else innerXml()

private fun Element.local(): String = localName ?: tagName.substringAfter(':')

private fun Element.childElements(localName: String? = null): List<Element> =
    (0 until childNodes.length)
        .map { childNodes.item(it) }
        .filter { it.nodeType == Node.ELEMENT_NODE }
        .map { it as Element }
        .filter { localName == null || (it.localName ?: it.tagName.substringAfter(':')) == localName }

private fun Element.innerXml(): String {
    val transformer = TransformerFactory.newInstance().newTransformer().apply {
        setOutputProperty(OutputKeys.OMIT_XML_DECLARATION, "yes")
    }
    return (0 until childNodes.length).joinToString("") { index ->
        StringWriter().also { writer ->
            transformer.transform(DOMSource(childNodes.item(index)), StreamResult(writer))
        }.toString()
    }.trim()
}

private fun firstImageSrc(html: String): String? =
    Jsoup.parseBodyFragment(html)
        .selectFirst("img[src]")
        ?.attr("src")
        ?.trim()
        ?.takeIf { it.isNotBlank() }

private fun plainTextToHtml(text: String): String =
    Regex("""https?://\S+""")
        .replace(text) { match -> """<a href="${match.value}">${match.value}</a>""" }
        .replace("\n", "<br>")

private fun String.isHttpUrl(): Boolean =
    startsWith("http://") || startsWith("https://")

private fun String.hasImageExtension(): Boolean {
    val path = substringBefore('?').lowercase()
    return listOf(".avif", ".apng", ".gif", ".jpg", ".jpeg", ".png", ".svg", ".webp").any(path::endsWith)
}

private fun cleanXml(input: String): String =
    buildString(input.length) {
        for (ch in input.trimStart('\uFEFF')) {
            if (ch.isXmlChar()) {
                append(ch)
            }
        }
    }

private fun normalizeXmlEncoding(input: String): String =
    Regex("""(<\?xml\s+[^>]*encoding=["'])([^"']+)(["'])""", RegexOption.IGNORE_CASE)
        .find(input)
        ?.groups
        ?.get(2)
        ?.range
        ?.let { input.replaceRange(it, "UTF-8") }
        ?: input

private fun Char.isXmlChar(): Boolean =
    this == '\t' ||
        this == '\n' ||
        this == '\r' ||
        this in '\u0020'..'\uD7FF' ||
        this in '\uE000'..'\uFFFD'

private fun parseDate(value: String): Instant? {
    if (value.isBlank()) {
        return null
    }

    // Feed 日期格式非常分散：先尝试标准格式，再用 ROME 和本地 UTC 兜底以兼容旧 Go 解析行为。
    listOf(
        { ZonedDateTime.parse(value, DateTimeFormatter.RFC_1123_DATE_TIME).toInstant() },
        { Instant.parse(value) },
        { LocalDateTime.parse(value, DateTimeFormatter.ISO_LOCAL_DATE_TIME).toInstant(ZoneOffset.UTC) },
        { DateParser.parseDate(value, Locale.US).toInstant() },
        { parseLocalDateTime(value, "MMMM d, yyyy h:mm a") },
        { parseLocalDateTime(value, "MMMM d, yyyy") },
        { parseLocalDateTime(value, "yyyy-M-d H:mm:ss") },
        { parseLocalDateTime(value, "yyyy-M-d") },
        { parseLocalDateTime(value, "d MMM yyyy") },
    ).forEach { parser ->
        runCatching { parser() }.getOrNull()?.let { return it }
    }
    return null
}

private fun parseLocalDateTime(value: String, pattern: String): Instant =
    DateTimeFormatterBuilder()
        .parseCaseInsensitive()
        .appendPattern(pattern)
        .parseDefaulting(ChronoField.MINUTE_OF_HOUR, 0)
        .parseDefaulting(ChronoField.SECOND_OF_MINUTE, 0)
        .toFormatter(Locale.US)
        .parseBest(value, LocalDateTime::from, LocalDate::from)
        .let { temporal ->
            when (temporal) {
                is LocalDateTime -> temporal
                is LocalDate -> temporal.atStartOfDay()
                else -> error("unreachable date parse result")
            }
        }
        .toInstant(ZoneOffset.UTC)

@JsonIgnoreProperties(ignoreUnknown = true)
private data class JsonFeed(
    val title: String? = null,
    @JsonProperty("home_page_url")
    val homePageUrl: String? = null,
    val items: List<JsonItem> = emptyList(),
)

@JsonIgnoreProperties(ignoreUnknown = true)
private data class JsonItem(
    val id: String? = null,
    val url: String? = null,
    val title: String? = null,
    val summary: String? = null,
    @JsonProperty("content_text")
    val contentText: String? = null,
    @JsonProperty("content_html")
    val contentHtml: String? = null,
    @JsonProperty("date_published")
    val datePublished: String? = null,
    @JsonProperty("date_modified")
    val dateModified: String? = null,
)
