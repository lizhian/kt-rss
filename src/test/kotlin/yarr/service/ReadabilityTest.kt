package yarr.service

import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class ReadabilityTest {
    @Test
    fun extractsMainContentWhenPageHasNoArticleElement() {
        val html = """
            <html><body>
              <header><p>site header links and navigation should not be chosen even if present.</p></header>
              <div id="comments"><p>comment content should be removed before scoring because comments are unlikely candidates.</p></div>
              <div class="post-content">
                <h1>Readable Title</h1>
                <p>This is the central story paragraph, with commas, useful details, and enough text to score above navigation.</p>
                <p>A short related sentence.</p>
              </div>
              <aside class="sidebar"><p>sidebar related links links links links links links links links links.</p></aside>
            </body></html>
        """.trimIndent()

        val content = extractReadableContent(html, "https://example.com/story")

        assertTrue(content.contains("central story paragraph"), content)
        assertTrue(content.contains("Readable Title"), content)
        assertFalse(content.contains("comment content"), content)
        assertFalse(content.contains("sidebar related links"), content)
        assertFalse(content.contains("site header links"), content)
    }
}
