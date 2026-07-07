package yarr.util

import org.jsoup.Jsoup
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class ContentSelectorTest {
    @Test
    fun validatesSimpleSelectorSubset() {
        listOf("p", "*", ".content", "#main", "div.content", "div#main", "p, span").forEach {
            assertTrue(isValidCssSelector(it), it)
        }

        listOf("", "main .content", "main:unsupported", "a[href]", ".").forEach {
            assertFalse(isValidCssSelector(it), it)
        }
    }

    @Test
    fun selectsFirstMatchingNodeBreadthFirst() {
        val document = Jsoup.parse(
            """
                <!DOCTYPE html>
                <html><body>
                  <p>foo</p>
                  <div><p>bar</p><span>baz</span></div>
                </body></html>
            """.trimIndent(),
        )

        assertEquals("foo", selectFirstContent(document, "p, span")?.text())
    }
}
