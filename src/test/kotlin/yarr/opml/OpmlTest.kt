package yarr.opml

import java.io.ByteArrayInputStream
import java.nio.charset.Charset
import kotlin.test.Test
import kotlin.test.assertEquals

class OpmlTest {
    @Test
    fun rendersOpml() {
        val got = OpmlFolder(
            feeds = listOf(
                OpmlFeed(title = "title1", feedUrl = "https://baz.com/feed.xml", siteUrl = "https://baz.com/"),
            ),
            folders = listOf(
                OpmlFolder(
                    title = "sub",
                    feeds = listOf(
                        OpmlFeed(
                            title = "subtitle1",
                            feedUrl = "https://foo.com/feed.xml",
                            siteUrl = "https://foo.com/",
                            contentSelector = """main .content > a[href="https://example.com/?a=1&b=2"]""",
                            iconUrl = "https://foo.com/icon.png?a=1&b=2",
                        ),
                        OpmlFeed(title = "&>", feedUrl = "https://bar.com/feed.xml", siteUrl = "https://bar.com/"),
                    ),
                ),
            ),
        ).toOpml()

        val want = """<?xml version="1.0" encoding="UTF-8"?>
<opml version="1.1">
<head><title>subscriptions</title></head>
<body>
  <outline text="sub">
    <outline type="rss" text="subtitle1" xmlUrl="https://foo.com/feed.xml" htmlUrl="https://foo.com/" icon_url="https://foo.com/icon.png?a=1&amp;b=2" content_selector="main .content &gt; a[href=&#34;https://example.com/?a=1&amp;b=2&#34;]"/>
    <outline type="rss" text="&amp;&gt;" xmlUrl="https://bar.com/feed.xml" htmlUrl="https://bar.com/"/>
  </outline>
  <outline type="rss" text="title1" xmlUrl="https://baz.com/feed.xml" htmlUrl="https://baz.com/"/>
</body>
</opml>
"""
        assertEquals(want, got)
    }

    @Test
    fun parsesOpml() {
        val got = parseOpml(
            """
            <?xml version="1.0" encoding="UTF-8"?>
            <opml version="1.1">
            <body>
                <outline text="sub">
                    <outline type="rss" text="subtitle1" xmlUrl="https://foo.com/feed.xml" htmlUrl="https://foo.com/" icon_url="https://foo.com/icon.png" content_selector="main .content"/>
                    <outline type="rss" text="&amp;&gt;" xmlUrl="https://bar.com/feed.xml" htmlUrl="https://bar.com/"/>
                </outline>
                <outline type="rss" text="title1" xmlUrl="https://baz.com/feed.xml" htmlUrl="https://baz.com/"/>
            </body>
            </opml>
            """.trimIndent(),
        )

        assertEquals(
            OpmlFolder(
                feeds = listOf(OpmlFeed(title = "title1", feedUrl = "https://baz.com/feed.xml", siteUrl = "https://baz.com/")),
                folders = listOf(
                    OpmlFolder(
                        title = "sub",
                        feeds = listOf(
                            OpmlFeed(
                                title = "subtitle1",
                                feedUrl = "https://foo.com/feed.xml",
                                siteUrl = "https://foo.com/",
                                contentSelector = "main .content",
                                iconUrl = "https://foo.com/icon.png",
                            ),
                            OpmlFeed(title = "&>", feedUrl = "https://bar.com/feed.xml", siteUrl = "https://bar.com/"),
                        ),
                    ),
                ),
            ),
            got,
        )
    }

    @Test
    fun parsesFallbackTitleAndFeedsWithoutType() {
        val got = parseOpml(
            """
            <?xml version="1.0" encoding="utf-8"?>
            <opml version="1.0">
              <body>
                <outline title="foldertitle">
                  <outline htmlUrl="https://example.com" text="feedtext" title="feedtitle" xmlUrl="https://example.com/feed.xml"/>
                  <outline htmlUrl="https://example.org" title="only title" xmlUrl="https://example.org/feed.xml"/>
                </outline>
              </body>
            </opml>
            """.trimIndent(),
        )

        assertEquals(
            OpmlFolder(
                folders = listOf(
                    OpmlFolder(
                        title = "foldertitle",
                        feeds = listOf(
                            OpmlFeed(title = "feedtext", feedUrl = "https://example.com/feed.xml", siteUrl = "https://example.com"),
                            OpmlFeed(title = "only title", feedUrl = "https://example.org/feed.xml", siteUrl = "https://example.org"),
                        ),
                    ),
                ),
            ),
            got,
        )
    }

    @Test
    fun parsesInputStreamUsingXmlDeclaredEncoding() {
        val opml = """
            <?xml version="1.0" encoding="windows-1251"?>
            <opml version="1.1">
              <body>
                <outline text="папка">
                  <outline type="rss" text="пример2" xmlUrl="https://foo.com/feed.xml" htmlUrl="https://foo.com/"/>
                </outline>
                <outline type="rss" text="пример1" xmlUrl="https://baz.com/feed.xml" htmlUrl="https://baz.com/"/>
              </body>
            </opml>
        """.trimIndent()

        val got = parseOpml(ByteArrayInputStream(opml.toByteArray(Charset.forName("windows-1251"))))

        assertEquals(
            OpmlFolder(
                feeds = listOf(OpmlFeed(title = "пример1", feedUrl = "https://baz.com/feed.xml", siteUrl = "https://baz.com/")),
                folders = listOf(
                    OpmlFolder(
                        title = "папка",
                        feeds = listOf(OpmlFeed(title = "пример2", feedUrl = "https://foo.com/feed.xml", siteUrl = "https://foo.com/")),
                    ),
                ),
            ),
            got,
        )
    }
}
