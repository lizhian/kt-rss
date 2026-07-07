package yarr.util

import org.jsoup.nodes.Document
import org.jsoup.nodes.Element
import org.jsoup.nodes.Node
import java.util.ArrayDeque

private val nodeNameRegex = Regex("""^[A-Za-z][A-Za-z0-9_-]*$|^\*$""")
private val identifierRegex = Regex("""^[A-Za-z0-9_-]+$""")
private val simpleSelectorRegex = Regex("""^([A-Za-z][A-Za-z0-9_-]*|\*)?([.#])?([A-Za-z0-9_-]+)?$""")

internal fun isValidCssSelector(selector: String): Boolean =
    runCatching { compileContentSelector(selector) }.isSuccess

internal fun selectFirstContent(document: Document, selector: String): Element? {
    val matcher = runCatching { compileContentSelector(selector) }.getOrNull() ?: return null
    val queue = ArrayDeque<Node>()
    queue.add(document)
    while (queue.isNotEmpty()) {
        val current = queue.removeFirst()
        if (current is Element && current !is Document && matcher.matches(current)) {
            return current
        }
        current.childNodes().forEach(queue::add)
    }
    return null
}

private fun compileContentSelector(selector: String): ContentSelector {
    val matchers = selector.split(",").map { parseSimpleSelector(it.trim()) }
    if (matchers.isEmpty()) {
        error("empty selector")
    }
    return ContentSelector(matchers)
}

private fun parseSimpleSelector(selector: String): ElementMatcher {
    if (selector.isEmpty()) {
        error("empty selector")
    }
    if (nodeNameRegex.matches(selector)) {
        return ElementMatcher(name = selector.lowercase())
    }
    val match = simpleSelectorRegex.matchEntire(selector)
        ?: error("unsupported selector: $selector")
    val marker = match.groupValues[2]
    val identifier = match.groupValues[3]
    if (marker.isEmpty() || identifier.isEmpty() || !identifierRegex.matches(identifier)) {
        error("unsupported selector: $selector")
    }
    return when (marker) {
        "." -> ElementMatcher(name = match.groupValues[1].lowercase(), className = identifier)
        "#" -> ElementMatcher(name = match.groupValues[1].lowercase(), id = identifier)
        else -> error("unsupported selector: $selector")
    }
}

private class ContentSelector(
    private val matchers: List<ElementMatcher>,
) {
    fun matches(element: Element): Boolean =
        matchers.any { it.matches(element) }
}

private data class ElementMatcher(
    val name: String = "",
    val className: String = "",
    val id: String = "",
) {
    fun matches(element: Element): Boolean {
        if (name.isNotEmpty() && name != "*" && element.tagName() != name) {
            return false
        }
        if (id.isNotEmpty() && element.id() != id) {
            return false
        }
        if (className.isNotEmpty() && !element.classNames().contains(className)) {
            return false
        }
        return true
    }
}
