package yarr.service

import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element
import org.jsoup.nodes.Node
import org.jsoup.nodes.TextNode
import kotlin.math.max
import kotlin.math.min

private const val TagsToScore = "section,h2,h3,h4,h5,h6,p,td,pre,div"
private val DivToPElementsRegex = Regex("""(?i)<(a|blockquote|dl|div|img|ol|p|pre|table|ul)""")
private val SentenceRegex = Regex("""\.( |$)""")
private val BlacklistCandidatesRegex = Regex("""(?i)popupbody|-ad|g-plus""")
private val OkMaybeCandidateRegex = Regex("""(?i)and|article|body|column|main|shadow""")
private val UnlikelyCandidatesRegex = Regex("""(?i)banner|breadcrumbs|combx|comment|community|cover-wrap|disqus|extra|foot|header|legends|menu|modal|related|remark|replies|rss|shoutbox|sidebar|skyscraper|social|sponsor|supplemental|ad-break|agegate|pagination|pager|popup|yom-remote""")
private val NegativeRegex = Regex("""(?i)hidden|^hid$|hid$|hid|^hid |banner|combx|comment|com-|contact|foot|footer|footnote|masthead|media|meta|modal|outbrain|promo|related|scroll|share|shoutbox|sidebar|skyscraper|sponsor|shopping|tags|tool|widget|byline|author|dateline|writtenby|p-author""")
private val PositiveRegex = Regex("""(?i)article|body|content|entry|hentry|h-entry|main|page|pagination|post|text|blog|story""")

internal fun extractReadableContent(html: String, baseUrl: String): String {
    val document = Jsoup.parse(html, baseUrl)
    document.outputSettings().prettyPrint(false)
    document.select("script,style").remove()
    transformMisusedDivsIntoParagraphs(document)
    removeUnlikelyCandidates(document)

    val scores = candidateScores(document)
    val best = scores.maxByOrNull { it.value }?.key ?: document.body()
    return articleHtml(best, scores)
}

private fun transformMisusedDivsIntoParagraphs(document: Document) {
    document.select("div").forEach { element ->
        if (!DivToPElementsRegex.containsMatchIn(element.html())) {
            element.tagName("p")
        }
    }
}

private fun removeUnlikelyCandidates(document: Document) {
    val body = document.body()
    body.select("*").toList().forEach { element ->
        if (element.closest("table,code") != null) {
            return@forEach
        }
        val signature = element.className() + element.id()
        val blacklisted = BlacklistCandidatesRegex.containsMatchIn(signature) ||
            (UnlikelyCandidatesRegex.containsMatchIn(signature) && !OkMaybeCandidateRegex.containsMatchIn(signature))
        if (blacklisted) {
            element.remove()
        }
    }
}

private fun candidateScores(document: Document): MutableMap<Element, Double> {
    val scores = mutableMapOf<Element, Double>()
    document.select(TagsToScore).forEach { node ->
        val text = node.text()
        if (text.length < 25) {
            return@forEach
        }
        val parent = node.parent() ?: return@forEach
        val grandParent = parent.parent()

        scores.putIfAbsent(parent, scoreNode(parent))
        if (grandParent != null) {
            scores.putIfAbsent(grandParent, scoreNode(grandParent))
        }

        var contentScore = 1.0
        contentScore += text.count { it == ',' } + 1
        contentScore += min((text.length / 100).toDouble(), 3.0)

        scores[parent] = scores.getValue(parent) + contentScore
        if (grandParent != null) {
            scores[grandParent] = scores.getValue(grandParent) + contentScore / 2.0
        }
    }

    scores.keys.toList().forEach { element ->
        scores[element] = scores.getValue(element) * (1.0 - linkDensity(element))
    }
    return scores
}

private fun articleHtml(best: Element, scores: Map<Element, Double>): String {
    val threshold = max(10.0, scores.getOrDefault(best, 0.0) * 0.2)
    val nodes = mutableListOf<Node>()
    nodes.add(best)
    var next = best.nextSibling()
    while (next != null) {
        nodes.add(next)
        next = next.nextSibling()
    }
    var previous = best.previousSibling()
    while (previous != null) {
        nodes.add(previous)
        previous = previous.previousSibling()
    }

    return buildString {
        append("<div>")
        nodes.forEach { node ->
            val element = node as? Element
            val isP = element?.tagName() == "p"
            val shouldAppend = when {
                node === best -> true
                element != null && scores.getOrDefault(element, 0.0) >= threshold -> true
                isP -> {
                    val content = element.text()
                    val density = linkDensity(element)
                    (content.length >= 80 && density < 0.25) ||
                        (content.length < 80 && density == 0.0 && SentenceRegex.containsMatchIn(content))
                }
                else -> false
            }
            if (shouldAppend) {
                val tag = if (isP) "p" else "div"
                append('<').append(tag).append('>')
                append(
                    when (node) {
                        is Element -> node.html()
                        is TextNode -> node.text()
                        else -> ""
                    },
                )
                append("</").append(tag).append('>')
            }
        }
        append("</div>")
    }
}

private fun scoreNode(element: Element): Double {
    val tagScore = when (element.tagName()) {
        "div" -> 5
        "pre", "td", "blockquote", "img" -> 3
        "address", "ol", "ul", "dl", "dd", "dt", "li", "form" -> -3
        "h1", "h2", "h3", "h4", "h5", "h6", "th" -> -5
        else -> 0
    }
    return tagScore + classWeight(element)
}

private fun classWeight(element: Element): Double {
    var weight = 0
    val className = element.className()
    val id = element.id()
    if (className.isNotBlank()) {
        if (NegativeRegex.containsMatchIn(className)) weight -= 25
        if (PositiveRegex.containsMatchIn(className)) weight += 25
    }
    if (id.isNotBlank()) {
        if (NegativeRegex.containsMatchIn(id)) weight -= 25
        if (PositiveRegex.containsMatchIn(id)) weight += 25
    }
    return weight.toDouble()
}

private fun linkDensity(element: Element): Double {
    val textLength = element.text().length
    if (textLength == 0) {
        return 0.0
    }
    val linkLength = element.select("a").sumOf { it.text().length }
    return linkLength.toDouble() / textLength.toDouble()
}
