package yarr.util

import org.jsoup.Jsoup
import org.jsoup.nodes.Element
import java.net.URI

private val AllowedTags = setOf(
    "a",
    "abbr",
    "acronym",
    "article",
    "audio",
    "blockquote",
    "br",
    "caption",
    "cite",
    "code",
    "dd",
    "del",
    "dfn",
    "div",
    "dl",
    "dt",
    "em",
    "figcaption",
    "figure",
    "h1",
    "h2",
    "h3",
    "h4",
    "h5",
    "h6",
    "iframe",
    "img",
    "ins",
    "kbd",
    "li",
    "ol",
    "p",
    "picture",
    "pre",
    "q",
    "rp",
    "rt",
    "rtc",
    "ruby",
    "s",
    "samp",
    "source",
    "strong",
    "sub",
    "sup",
    "table",
    "tbody",
    "td",
    "tfoot",
    "th",
    "thead",
    "time",
    "tr",
    "ul",
    "var",
    "video",
    "wbr",
)

private val AllowedAttributes = mapOf(
    "a" to setOf("href", "title", "class"),
    "abbr" to setOf("title"),
    "acronym" to setOf("title"),
    "article" to setOf("class"),
    "audio" to setOf("src"),
    "div" to setOf("class"),
    "iframe" to setOf("width", "height", "frameborder", "src", "allowfullscreen"),
    "img" to setOf("alt", "title", "src", "srcset", "sizes", "class"),
    "p" to setOf("class"),
    "q" to setOf("cite"),
    "source" to setOf("src", "type", "srcset", "sizes", "media"),
    "td" to setOf("rowspan", "colspan"),
    "th" to setOf("rowspan", "colspan"),
    "time" to setOf("datetime"),
    "video" to setOf("poster", "height", "width", "src"),
)

private val AllowedClasses = setOf(
    "bilibili-ranking-body",
    "bilibili-ranking-card",
    "bilibili-ranking-image",
    "bilibili-ranking-link",
    "bilibili-ranking-meta",
    "bilibili-ranking-title",
    "video-wrapper",
)

private val ValidSchemes = setOf("http", "https", "ftp", "ftps", "tel", "mailto", "callto", "cid", "xmpp")
private val IFrameDomains = setOf(
    "bandcamp.com",
    "cdn.embedly.com",
    "invidio.us",
    "player.bilibili.com",
    "player.vimeo.com",
    "soundcloud.com",
    "vk.com",
    "w.soundcloud.com",
    "www.dailymotion.com",
    "www.youtube-nocookie.com",
    "www.youtube.com",
)
private val VideoIFrameDomains = setOf(
    "player.bilibili.com",
    "player.vimeo.com",
    "www.dailymotion.com",
    "www.youtube-nocookie.com",
    "www.youtube.com",
)
private val BlockedResourceFragments = listOf(
    "feedsportal.com",
    "api.flattr.com",
    "stats.wordpress.com",
    "plus.google.com/share",
    "twitter.com/share",
    "feeds.feedburner.com",
)
private val DataImagePrefixes = listOf(
    "data:image/avif",
    "data:image/apng",
    "data:image/png",
    "data:image/svg",
    "data:image/svg+xml",
    "data:image/jpg",
    "data:image/jpeg",
    "data:image/gif",
    "data:image/webp",
)

internal fun sanitizeHtml(baseUrl: String, html: String): String {
    val fragment = tableFragmentContext(html)
    val document = Jsoup.parseBodyFragment(fragment.prefix + html + fragment.suffix, baseUrl)
    document.outputSettings().prettyPrint(false)
    document.select("script,style,noscript").remove()

    document.body().getAllElements().drop(1).toList().forEach { element ->
        if (element.tagName() !in AllowedTags) {
            element.unwrap()
            return@forEach
        }
        sanitizeAttributes(baseUrl, element)
    }

    document.body().select("iframe").forEach { iframe ->
        iframe.empty()
        if (urlDomain(iframe.attr("src")) in VideoIFrameDomains && iframe.parent()?.className() != "video-wrapper") {
            iframe.wrap("""<div class="video-wrapper"></div>""")
        }
    }
    return fragment.output(document)
}

private data class HtmlFragmentContext(
    val prefix: String = "",
    val suffix: String = "",
    val output: (org.jsoup.nodes.Document) -> String = { it.body().html() },
)

private fun tableFragmentContext(html: String): HtmlFragmentContext {
    val trimmed = html.trimStart().lowercase()
    return when {
        trimmed.startsWith("<td") || trimmed.startsWith("<th") -> HtmlFragmentContext(
            prefix = "<table><tbody><tr>",
            suffix = "</tr></tbody></table>",
            output = { document -> document.selectFirst("tr")?.html().orEmpty() },
        )
        trimmed.startsWith("<tr") -> HtmlFragmentContext(
            prefix = "<table><tbody>",
            suffix = "</tbody></table>",
            output = { document -> document.selectFirst("tbody")?.html().orEmpty() },
        )
        else -> HtmlFragmentContext()
    }
}

private fun sanitizeAttributes(baseUrl: String, element: Element) {
    val tag = element.tagName()
    val allowed = AllowedAttributes[tag].orEmpty()
    element.attributes().asList().forEach { attribute ->
        val key = attribute.key
        if (key !in allowed) {
            element.removeAttr(key)
            return@forEach
        }
        val sanitized = sanitizeAttributeValue(baseUrl, tag, key, attribute.value)
        if (sanitized == null) {
            element.removeAttr(key)
        } else {
            element.attr(key, sanitized)
        }
    }

    if (tag in setOf("a", "img", "iframe", "source") && !hasRequiredResourceAttribute(tag, element)) {
        element.unwrap()
        return
    }

    when (tag) {
        "a" -> {
            element.attr("rel", "noopener noreferrer")
            element.attr("target", "_blank")
            element.attr("referrerpolicy", "no-referrer")
        }
        "audio", "video" -> element.attr("controls", "")
        "iframe" -> {
            element.attr("sandbox", "allow-scripts allow-same-origin allow-popups")
            element.attr("loading", "lazy")
        }
        "img" -> {
            element.attr("loading", "lazy")
            element.attr("referrerpolicy", "no-referrer")
        }
    }
}

private fun sanitizeAttributeValue(baseUrl: String, tag: String, key: String, value: String): String? {
    if (key == "class") {
        return value.split(Regex("\\s+"))
            .filter { it in AllowedClasses }
            .joinToString(" ")
            .takeIf { it.isNotBlank() }
    }
    if (key == "srcset" && tag in setOf("img", "source")) {
        return sanitizeSrcset(baseUrl, value).takeIf { it.isNotBlank() }
    }
    if (key !in setOf("src", "href", "poster", "cite")) {
        return value
    }
    if (tag == "iframe") {
        return value.takeIf { isValidIFrameSource(baseUrl, it) }
    }
    if (tag == "img" && key == "src" && isValidDataImage(value)) {
        return value
    }

    val absolute = absoluteUrl(baseUrl, value).takeIf { it.isNotBlank() } ?: return null
    val scheme = runCatching { URI(absolute).scheme?.lowercase() }.getOrNull() ?: return null
    if (scheme !in ValidSchemes || BlockedResourceFragments.any { absolute.contains(it) }) {
        return null
    }
    return absolute
}

private fun hasRequiredResourceAttribute(tag: String, element: Element): Boolean =
    when (tag) {
        "a", "iframe", "img" -> element.hasAttr(if (tag == "a") "href" else "src")
        "source" -> element.hasAttr("src") || element.hasAttr("srcset")
        else -> true
    }

private fun sanitizeSrcset(baseUrl: String, value: String): String =
    value.split(Regex(",\\s+"))
        .mapNotNull { rawSource ->
            val parts = rawSource.trim().split(Regex("\\s+")).filter { it.isNotBlank() }
            if (parts.isEmpty()) {
                return@mapNotNull null
            }
            val source = if (parts[0].startsWith("data:")) parts[0] else absoluteUrl(baseUrl, parts[0])
            if (source.isBlank()) {
                return@mapNotNull null
            }
            if (parts.size == 2 && isValidWidthOrDensityDescriptor(parts[1])) "$source ${parts[1]}" else source
        }
        .joinToString(", ")

private fun isValidWidthOrDensityDescriptor(value: String): Boolean {
    val suffix = value.lastOrNull() ?: return false
    if (suffix != 'w' && suffix != 'x') {
        return false
    }
    return value.dropLast(1).toFloatOrNull() != null
}

private fun isValidDataImage(value: String): Boolean =
    DataImagePrefixes.any { value.startsWith(it) }

private fun isValidIFrameSource(baseUrl: String, src: String): Boolean {
    val domain = urlDomain(src)
    return domain.isNotBlank() && (domain == urlDomain(baseUrl) || domain in IFrameDomains)
}

private fun urlDomain(value: String): String =
    runCatching { URI(value).host.orEmpty().lowercase() }.getOrDefault("")

private fun absoluteUrl(baseUrl: String, value: String): String =
    runCatching { URI(baseUrl).resolve(value).toString() }.getOrDefault("")
