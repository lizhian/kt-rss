package yarr.opml

import org.w3c.dom.Element
import org.w3c.dom.Node
import org.xml.sax.InputSource
import java.io.StringReader
import java.io.InputStream
import javax.xml.parsers.DocumentBuilderFactory

data class OpmlFolder(
    val title: String = "",
    val folders: List<OpmlFolder> = emptyList(),
    val feeds: List<OpmlFeed> = emptyList(),
) {
    fun allFeeds(): List<OpmlFeed> = feeds + folders.flatMap { it.allFeeds() }

    fun toOpml(): String =
        buildString {
            append("""<?xml version="1.0" encoding="UTF-8"?>""").append('\n')
            append("""<opml version="1.1">""").append('\n')
            append("""<head><title>subscriptions</title></head>""").append('\n')
            append("<body>").append('\n')
            append(outline(0))
            append("</body>").append('\n')
            append("</opml>").append('\n')
        }

    private fun outline(level: Int): String =
        buildString {
            val prefix = "  ".repeat(level)
            if (level > 0) {
                append(prefix).append("""<outline text="${escapeXml(title)}">""").append('\n')
            }
            folders.forEach { append(it.outline(level + 1)) }
            feeds.forEach { append(it.outline(level + 1)) }
            if (level > 0) {
                append(prefix).append("</outline>").append('\n')
            }
        }
}

data class OpmlFeed(
    val title: String = "",
    val feedUrl: String = "",
    val siteUrl: String = "",
    val contentSelector: String = "",
    val iconUrl: String = "",
) {
    fun outline(level: Int): String {
        val attrs = mutableListOf(
            """type="rss"""",
            """text="${escapeXml(title)}"""",
            """xmlUrl="${escapeXml(feedUrl)}"""",
            """htmlUrl="${escapeXml(siteUrl)}"""",
        )
        if (iconUrl.isNotBlank()) {
            attrs += """icon_url="${escapeXml(iconUrl)}""""
        }
        if (contentSelector.isNotBlank()) {
            attrs += """content_selector="${escapeXml(contentSelector)}""""
        }
        return "  ".repeat(level) + "<outline ${attrs.joinToString(" ")}/>\n"
    }
}

fun parseOpml(input: InputStream): OpmlFolder =
    parseOpml(InputSource(input))

fun parseOpml(input: String): OpmlFolder {
    return parseOpml(InputSource(StringReader(input)))
}

private fun parseOpml(input: InputSource): OpmlFolder {
    val document = DocumentBuilderFactory.newInstance().apply {
        isNamespaceAware = false
        setFeature("http://apache.org/xml/features/disallow-doctype-decl", false)
        setFeature("http://xml.org/sax/features/external-general-entities", false)
        setFeature("http://xml.org/sax/features/external-parameter-entities", false)
        setFeature("http://apache.org/xml/features/nonvalidating/load-external-dtd", false)
    }.newDocumentBuilder().parse(input)
    val body = document.documentElement.childElements("body").firstOrNull() ?: return OpmlFolder()
    return buildFolder("", body.childElements("outline"))
}

private fun buildFolder(title: String, outlines: List<Element>): OpmlFolder {
    val folders = mutableListOf<OpmlFolder>()
    val feeds = mutableListOf<OpmlFeed>()
    for (outline in outlines) {
        val feedUrl = outline.getAttribute("xmlUrl")
        if (outline.getAttribute("type") == "rss" || feedUrl.isNotBlank()) {
            feeds += OpmlFeed(
                title = outline.getAttribute("text").ifBlank { outline.getAttribute("title") },
                feedUrl = feedUrl,
                siteUrl = outline.getAttribute("htmlUrl"),
                contentSelector = outline.getAttribute("content_selector"),
                iconUrl = outline.getAttribute("icon_url"),
            )
        } else {
            val folderTitle = outline.getAttribute("text").ifBlank { outline.getAttribute("title") }
            folders += buildFolder(folderTitle, outline.childElements("outline"))
        }
    }
    return OpmlFolder(title = title, folders = folders, feeds = feeds)
}

private fun Element.childElements(name: String): List<Element> =
    (0 until childNodes.length)
        .map { childNodes.item(it) }
        .filter { it.nodeType == Node.ELEMENT_NODE }
        .map { it as Element }
        .filter { it.tagName == name }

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
