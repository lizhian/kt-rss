package yarr.util

import kotlin.test.Test
import kotlin.test.assertEquals

class HtmlSanitizerTest {
    @Test
    fun sanitizesLinksImagesAndRelativeUrls() {
        val input = """<p>Hello <a href="/next" onclick="bad()">next</a><img src="../image.png" alt="Cover" onload="bad()"></p>"""

        assertEquals(
            """<p>Hello <a href="https://example.com/next" rel="noopener noreferrer" target="_blank" referrerpolicy="no-referrer">next</a><img src="https://example.com/image.png" alt="Cover" loading="lazy" referrerpolicy="no-referrer"></p>""",
            sanitizeHtml("https://example.com/articles/one", input),
        )
    }

    @Test
    fun removesScriptsInvalidSchemesAndBlockedResources() {
        val input = """<p><script>alert(1)</script><a href="file:///etc/passwd">bad</a><img src="https://stats.wordpress.com/tracker.png">ok</p>"""

        assertEquals("<p>badok</p>", sanitizeHtml("https://example.com/", input))
    }

    @Test
    fun preservesBilibiliRankingClassesAndDropsUnknownClasses() {
        val input = """<a class="bilibili-ranking-link external" href="https://example.org/video"><article class="bilibili-ranking-card unknown"><img class="bilibili-ranking-image ignored" src="https://example.org/cover.jpg"><div class="bilibili-ranking-body"><p class="bilibili-ranking-meta x">01｜作者</p><p class="bilibili-ranking-title">标题</p></div></article></a>"""

        assertEquals(
            """<a class="bilibili-ranking-link" href="https://example.org/video" rel="noopener noreferrer" target="_blank" referrerpolicy="no-referrer"><article class="bilibili-ranking-card"><img class="bilibili-ranking-image" src="https://example.org/cover.jpg" loading="lazy" referrerpolicy="no-referrer"><div class="bilibili-ranking-body"><p class="bilibili-ranking-meta">01｜作者</p><p class="bilibili-ranking-title">标题</p></div></article></a>""",
            sanitizeHtml("https://example.org/", input),
        )
    }

    @Test
    fun filtersIframesAndWrapsVideoIframes() {
        assertEquals(
            """<iframe src="https://example.com/embed" sandbox="allow-scripts allow-same-origin allow-popups" loading="lazy"></iframe>""",
            sanitizeHtml("https://example.com/page", """<iframe src="https://example.com/embed"><p>fallback</p></iframe>"""),
        )
        assertEquals("", sanitizeHtml("https://example.com/page", """<iframe src="https://evil.example/embed"></iframe>"""))
        assertEquals(
            """<div class="video-wrapper"><iframe src="https://www.youtube.com/embed/foobar" sandbox="allow-scripts allow-same-origin allow-popups" loading="lazy"></iframe></div>""",
            sanitizeHtml("https://example.com/page", """<iframe src="https://www.youtube.com/embed/foobar"></iframe>"""),
        )
    }

    @Test
    fun sanitizesDataImagesSrcsetAndSources() {
        assertEquals(
            "",
            sanitizeHtml("http://example.org/", """<img src="data:text/plain;base64,SGVsbG8=" alt="Example">"""),
        )
        assertEquals(
            """<img src="data:image/gif;base64,test" alt="Example" loading="lazy" referrerpolicy="no-referrer">""",
            sanitizeHtml("http://example.org/", """<img src="data:image/gif;base64,test" alt="Example">"""),
        )
        assertEquals(
            """<img srcset="http://example.org/example-320w.jpg, http://example.org/example-480w.jpg 1.5x, http://example.org/example-640w.jpg 2x, http://example.org/example-640w.jpg 640w" src="http://example.org/example-640w.jpg" alt="Example" loading="lazy" referrerpolicy="no-referrer">""",
            sanitizeHtml("http://example.org/", """<img srcset="example-320w.jpg, example-480w.jpg 1.5x,   example-640w.jpg 2x, example-640w.jpg 640w" src="example-640w.jpg" alt="Example">"""),
        )
        assertEquals(
            """<picture><source media="(min-width: 800px)" srcset="http://example.org/elva-800w.jpg"></picture>""",
            sanitizeHtml("http://example.org/", """<picture><source media="(min-width: 800px)" srcset="elva-800w.jpg"></picture>"""),
        )
    }

    @Test
    fun sanitizesMediaTagsAndSpecialLinkSchemes() {
        assertEquals(
            """<p>My valid <video src="http://example.org/videofile.webm" poster="http://example.org/posterimage.jpg" controls="">fallback</video>.</p>""",
            sanitizeHtml("http://example.org/", """<p>My valid <video src="videofile.webm" autoplay poster="posterimage.jpg">fallback</video>.</p>"""),
        )
        assertEquals(
            """<p>My music <audio controls=""><source src="http://example.org/foo.wav" type="audio/wav"></audio>.</p>""",
            sanitizeHtml("http://example.org/", """<p>My music <audio controls="controls"><source src="foo.wav" type="audio/wav"></audio>.</p>"""),
        )
        assertEquals(
            """<p><a href="mailto:jsmith@example.com?subject=A%20Test&amp;body=My%20idea%20is%3A%20%0A" rel="noopener noreferrer" target="_blank" referrerpolicy="no-referrer">mail</a><a href="tel:+1-201-555-0123" rel="noopener noreferrer" target="_blank" referrerpolicy="no-referrer">tel</a><a href="xmpp:user@host?subscribe&amp;type=subscribed" rel="noopener noreferrer" target="_blank" referrerpolicy="no-referrer">xmpp</a></p>""",
            sanitizeHtml("http://example.org/", """<p><a href="mailto:jsmith@example.com?subject=A%20Test&amp;body=My%20idea%20is%3A%20%0A">mail</a><a href="tel:+1-201-555-0123">tel</a><a href="xmpp:user@host?subscribe&amp;type=subscribed">xmpp</a></p>"""),
        )
    }

    @Test
    fun unwrapsUnknownTagsAndRemovesBlockedTagsWithContent() {
        assertEquals(
            "<p>My invalid tag with some <em>valid</em> tag.</p>",
            sanitizeHtml("http://example.org/", "<p>My invalid <wtf>tag with some <em>valid</em> tag</wtf>.</p>"),
        )
        assertEquals(
            "<p>Before paragraph.</p><p>After paragraph.</p>",
            sanitizeHtml("http://example.org/", """<p>Before paragraph.</p><script>alert("1");</script><style>body{color:red}</style><noscript><img src="http://example.org/"></noscript><p>After paragraph.</p>"""),
        )
    }

    @Test
    fun sanitizesProtocolRelativeUrlsAndEscapesAttributes() {
        assertEquals(
            """This <a href="http://static.example.org/index.html" rel="noopener noreferrer" target="_blank" referrerpolicy="no-referrer">link is relative</a>.""",
            sanitizeHtml("http://example.org/", """This <a href="//static.example.org/index.html">link is relative</a>."""),
        )
        assertEquals(
            """<td rowspan="&lt;b&gt;test&lt;/b&gt;">test</td>""",
            sanitizeHtml("http://example.org/", """<td rowspan="<b>test</b>">test</td>"""),
        )
        assertEquals(
            """<pre>echo "test" &gt; /etc/hosts</pre>""",
            sanitizeHtml("http://example.org/", """<pre>echo "test" &gt; /etc/hosts</pre>"""),
        )
    }
}
