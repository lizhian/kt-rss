package yarr.parser

import java.time.Instant
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

class FeedParserTest {
    @Test
    fun sniffDetectsSupportedFeedTypes() {
        assertEquals(FeedProbe(FeedType.RDF), FeedParser.sniff("""<?xml version="1.0"?><rdf:RDF xmlns:rdf="http://www.w3.org/1999/02/22-rdf-syntax-ns#"></rdf:RDF>"""))
        assertEquals(FeedProbe(FeedType.RSS, "iso-8859-1"), FeedParser.sniff("""<?xml version="1.0" encoding="ISO-8859-1"?><rss version="2.0"><channel></channel></rss>"""))
        assertEquals(FeedProbe(FeedType.ATOM, "utf-8"), FeedParser.sniff("""<?xml version="1.0" encoding="utf-8"?><feed xmlns="http://www.w3.org/2005/Atom"></feed>"""))
        assertEquals(FeedProbe(FeedType.JSON), FeedParser.sniff("{}"))
        assertEquals(FeedProbe(), FeedParser.sniff("<!DOCTYPE html><html><head><title></title></head><body></body></html>"))
    }

    @Test
    fun parseRssFeed() {
        val feed = FeedParser.parse(
            """
            <?xml version="1.0"?>
            <rss version="0.91">
            <channel>
                <link>http://www.scripting.com/</link>
                <title>Scripting News</title>
                <item>
                    <title>Title 1</title>
                    <link>http://www.scripting.com/one/</link>
                    <description>Description 1</description>
                </item>
                <item>
                    <title>Title 2</title>
                    <link>http://www.scripting.com/two/</link>
                    <description>Description 2</description>
                </item>
            </channel>
            </rss>
            """.trimIndent(),
        )

        assertEquals("Scripting News", feed.title)
        assertEquals("http://www.scripting.com/", feed.siteUrl)
        assertEquals(
            listOf(
                Item(guid = "http://www.scripting.com/one/", url = "http://www.scripting.com/one/", title = "Title 1", content = "Description 1"),
                Item(guid = "http://www.scripting.com/two/", url = "http://www.scripting.com/two/", title = "Title 2", content = "Description 2"),
            ),
            feed.items,
        )
    }

    @Test
    fun parseJsonFeed() {
        val feed = FeedParser.parse(
            """
            {
              "version": "https://jsonfeed.org/version/1",
              "title": "My Example Feed",
              "home_page_url": "https://example.org/",
              "items": [
                {"id": "2", "content_text": "This is a second item.", "url": "https://example.org/second-item"},
                {"id": "1", "content_html": "<p>Hello, world!</p>", "url": "https://example.org/initial-post"}
              ]
            }
            """.trimIndent(),
        )

        assertEquals("My Example Feed", feed.title)
        assertEquals("https://example.org/", feed.siteUrl)
        assertEquals("2", feed.items[0].guid)
        assertEquals("This is a second item.", feed.items[0].content)
        assertEquals("<p>Hello, world!</p>", feed.items[1].content)
    }

    @Test
    fun parseAtomFeed() {
        val feed = FeedParser.parse(
            """
            <?xml version="1.0" encoding="utf-8"?>
            <feed xmlns="http://www.w3.org/2005/Atom">
                <title>Example Feed</title>
                <link href="http://example.org/feed/" rel="self" />
                <link href="http://example.org/" />
                <entry>
                    <title>Atom-Powered Robots Run Amok</title>
                    <link href="http://example.org/2003/12/13/atom03" />
                    <link rel="alternate" type="text/html" href="http://example.org/2003/12/13/atom03.html"/>
                    <id>urn:uuid:1225c695-cfb8-4ebb-aaaa-80da344efa6a</id>
                    <updated>2003-12-13T18:30:02Z</updated>
                    <summary>Some text.</summary>
                    <content type="xhtml">
                        <div xmlns="http://www.w3.org/1999/xhtml"><p>This is the entry content.</p></div>
                    </content>
                </entry>
            </feed>
            """.trimIndent(),
        )

        assertEquals("Example Feed", feed.title)
        assertEquals("http://example.org/", feed.siteUrl)
        assertEquals("urn:uuid:1225c695-cfb8-4ebb-aaaa-80da344efa6a", feed.items[0].guid)
        assertEquals("http://example.org/2003/12/13/atom03.html", feed.items[0].url)
        assertEquals("Atom-Powered Robots Run Amok", feed.items[0].title)
        assertEquals("""<div xmlns="http://www.w3.org/1999/xhtml"><p>This is the entry content.</p></div>""", feed.items[0].content)
    }

    @Test
    fun parseAtomHtmlTitleAndLinkInId() {
        val feed = FeedParser.parse(
            """
            <?xml version="1.0" encoding="utf-8"?>
            <feed xmlns="http://www.w3.org/2005/Atom">
                <entry>
                    <title type="html">say &lt;code&gt;what&lt;/code&gt;?</title>
                    <id>https://example.com/posts/1</id>
                    <updated>2003-12-13T09:17:51</updated>
                </entry>
            </feed>
            """.trimIndent(),
        )

        assertEquals("say what?", feed.items[0].title)
        assertEquals("https://example.com/posts/1::2003-12-13T09:17:51", feed.items[0].guid)
        assertEquals("https://example.com/posts/1", feed.items[0].url)
    }

    @Test
    fun parseAtomXhtmlNestedTitleImageAndEscapedHtmlContent() {
        val feed = FeedParser.parse(
            """
            <?xml version="1.0" encoding="utf-8"?>
            <feed xmlns="http://www.w3.org/2005/Atom" xmlns:media="http://search.yahoo.com/mrss/">
                <entry>
                    <title type="xhtml">
                        <div xmlns="http://www.w3.org/1999/xhtml">
                            <a href="https://example.com">Link to Example</a>
                        </div>
                    </title>
                    <summary type="html">&amp;lt;script&amp;gt;alert(1);&amp;lt;/script&amp;gt;</summary>
                    <media:thumbnail url="https://example.com/image.png?width=100&amp;height=100"/>
                </entry>
                <entry>
                    <content type="html">&lt;img src="https://example.com/image.png?width=100&amp;height=100"&gt;</content>
                    <media:thumbnail url="https://example.com/image.png?width=100&amp;height=100"/>
                </entry>
            </feed>
            """.trimIndent(),
        )

        assertEquals("Link to Example", feed.items[0].title)
        assertEquals("&lt;script&gt;alert(1);&lt;/script&gt;", feed.items[0].content)
        assertEquals(mutableListOf(MediaLink("https://example.com/image.png?width=100&height=100", "image")), feed.items[0].mediaLinks)
        assertEquals("""<img src="https://example.com/image.png?width=100&height=100">""", feed.items[1].content)
        assertEquals(mutableListOf(), feed.items[1].mediaLinks)
    }

    @Test
    fun parseRdfFeed() {
        val feed = FeedParser.parse(
            """
            <?xml version="1.0"?>
            <rdf:RDF
                xmlns:rdf="http://www.w3.org/1999/02/22-rdf-syntax-ns#"
                xmlns="http://channel.netscape.com/rdf/simple/0.9/">
                <channel>
                    <title>Mozilla Dot Org</title>
                    <link>http://www.mozilla.org</link>
                </channel>
                <item>
                    <title>New Status Updates</title>
                    <link>http://www.mozilla.org/status/</link>
                </item>
                <item>
                    <title>Bugzilla Reorganized</title>
                    <link>http://www.mozilla.org/bugs/</link>
                </item>
            </rdf:RDF>
            """.trimIndent(),
        )

        assertEquals("Mozilla Dot Org", feed.title)
        assertEquals("http://www.mozilla.org", feed.siteUrl)
        assertEquals("http://www.mozilla.org/status/", feed.items[0].guid)
        assertEquals("New Status Updates", feed.items[0].title)
        assertEquals("http://www.mozilla.org/bugs/", feed.items[1].url)
    }

    @Test
    fun parseRdfDublinCoreDateAndContentEncoded() {
        val feed = FeedParser.parse(
            """
            <?xml version="1.0" encoding="utf-8"?>
            <rdf:RDF xmlns="http://purl.org/rss/1.0/"
                xmlns:rdf="http://www.w3.org/1999/02/22-rdf-syntax-ns#"
                xmlns:dc="http://purl.org/dc/elements/1.1/"
                xmlns:content="http://purl.org/rss/1.0/modules/content/">
              <item>
                <dc:date>2006-01-02T15:04:05-07:00</dc:date>
                <content:encoded><![CDATA[test]]></content:encoded>
              </item>
            </rdf:RDF>
            """.trimIndent(),
        )

        assertEquals(Instant.parse("2006-01-02T22:04:05Z"), feed.items[0].date)
        assertEquals("test", feed.items[0].content)
    }

    @Test
    fun parseRssCommonNonIsoDateFormats() {
        val feed = FeedParser.parse(
            """
            <?xml version="1.0" encoding="UTF-8"?>
            <rss version="2.0">
              <channel>
                <item><pubDate>Mon, 02 Jan 2006 15:04:05 -0700</pubDate></item>
                <item><pubDate>January 2, 2006 3:04 PM</pubDate></item>
              </channel>
            </rss>
            """.trimIndent(),
        )

        assertEquals(Instant.parse("2006-01-02T22:04:05Z"), feed.items[0].date)
        assertEquals(Instant.parse("2006-01-02T15:04:00Z"), feed.items[1].date)
    }

    @Test
    fun cleansFeedTitleSuffixes() {
        listOf(
            "Alice 的 bilibili 动态",
            "Alice 的 bilibili 空间",
            "Alice - Telegram Channel",
            "Alice",
        ).forEach { title ->
            val feed = FeedParser.parse("""<?xml version="1.0"?><rss version="2.0"><channel><title>$title</title></channel></rss>""")
            assertEquals("Alice", feed.title)
        }
    }

    @Test
    fun parseAndFixResolvesImageUrlAndMissingGuids() {
        val feed = FeedParser.parseAndFix(
            """
            <?xml version="1.0"?>
            <rss version="2.0">
            <channel>
                <title>Feed</title>
                <link>https://example.com/feed.xml</link>
                <image><url>/icon.png</url></image>
                <item><title>foo</title></item>
                <item><title>bar</title></item>
            </channel>
            </rss>
            """.trimIndent(),
            "https://example.com/feed.xml",
        )

        assertEquals("https://example.com/icon.png", feed.imageUrl)
        assertTrue(feed.items.all { it.guid.isNotBlank() })
        assertNotEquals(feed.items[0].guid, feed.items[1].guid)
    }

    @Test
    fun parseRemovesIllegalXmlCharacters() {
        val feed = FeedParser.parse(
            """
            <?xml version="1.0" encoding="UTF-8"?>
            <rss version="2.0">
              <channel>
                <item>
                  <title>${'\u0007'}hello ${'\u000c'}world${'\uFFFE'}${'\uFFFF'}</title>
                </item>
              </channel>
            </rss>
            """.trimIndent(),
        )

        assertEquals("hello world", feed.items[0].title)
    }

    @Test
    fun parseByteFeedUsesDeclaredXmlEncodingAndRemovesIllegalCharacters() {
        val input = """
            <?xml version="1.0" encoding="windows-1251"?>
            <rss version="2.0">
              <channel>
                <item>
                  <title>${'\u0007'} привет ${'\u0007'}</title>
                </item>
              </channel>
            </rss>
        """.trimIndent().toByteArray(java.nio.charset.Charset.forName("windows-1251"))

        val feed = FeedParser.parse(input)

        assertEquals("привет", feed.items[0].title)
    }

    @Test
    fun parseRssWithLeadingStylesheetAndLargeWhitespace() {
        val feed = FeedParser.parse(
            """
            <?xml version="1.0" encoding="UTF-8"?>
            <?xml-stylesheet type="text/xsl" media="screen" href="/feed.xsl"?>
            ${" ".repeat(500)}
            <rss version="2.0">
              <channel>
                <title>finally</title>
              </channel>
            </rss>
            """.trimIndent(),
        )

        assertEquals("finally", feed.title)
    }

    @Test
    fun parseRssMediaContentThumbnailAndVideoLinks() {
        val feed = FeedParser.parse(
            """
            <?xml version="1.0" encoding="UTF-8"?>
            <rss version="2.0" xmlns:media="http://search.yahoo.com/mrss/">
              <channel>
                <item>
                  <guid isPermaLink="true">http://example.com/posts/1</guid>
                  <media:content>
                    <media:thumbnail url="https://example.com/nested.jpg"/>
                  </media:content>
                  <media:content url="https://example.com/image.png" type="image/png">
                    <media:description type="plain">image description</media:description>
                  </media:content>
                  <media:content url="https://example.com/video.mp4" type="video/mp4">
                    <media:description type="plain">video description</media:description>
                  </media:content>
                </item>
              </channel>
            </rss>
            """.trimIndent(),
        )

        assertEquals("http://example.com/posts/1", feed.items[0].url)
        assertEquals(
            mutableListOf(
                MediaLink("https://example.com/nested.jpg", "image"),
                MediaLink("https://example.com/image.png", "image", "image description"),
                MediaLink("https://example.com/video.mp4", "video", "video description"),
            ),
            feed.items[0].mediaLinks,
        )
    }

    @Test
    fun parseRssImageFallbackUsesContentWhenNoImageMediaExists() {
        val feed = FeedParser.parse(
            """
            <?xml version="1.0" encoding="UTF-8"?>
            <rss version="2.0" xmlns:content="http://purl.org/rss/1.0/modules/content/">
              <channel>
                <item>
                  <description><![CDATA[<img src="https://example.com/description.jpg">]]></description>
                  <enclosure type="audio/mpeg" url="https://example.com/audio.mp3"/>
                </item>
                <item>
                  <description>Plain description</description>
                  <content:encoded><![CDATA[<p><img src="https://example.com/content.png"></p>]]></content:encoded>
                </item>
              </channel>
            </rss>
            """.trimIndent(),
        )

        assertEquals(
            mutableListOf(
                MediaLink("https://example.com/audio.mp3", "audio"),
                MediaLink("https://example.com/description.jpg", "image"),
            ),
            feed.items[0].mediaLinks,
        )
        assertEquals(mutableListOf(MediaLink("https://example.com/content.png", "image")), feed.items[1].mediaLinks)
    }

    @Test
    fun parseRssDeduplicatesImageMediaButDropsAudioWhenPresentInContent() {
        val feed = FeedParser.parse(
            """
            <?xml version="1.0" encoding="UTF-8"?>
            <rss version="2.0" xmlns:content="http://purl.org/rss/1.0/modules/content/" xmlns:media="http://search.yahoo.com/mrss/">
              <channel>
                <item>
                  <description><![CDATA[
                    <img src="https://example.com/image.jpg?size=large" data-lightense-src="https://example.com/image.jpg">
                  ]]></description>
                  <media:content url="https://example.com/image.jpg" medium="image" type="image/jpeg"/>
                  <media:thumbnail url="https://example.com/image.jpg"/>
                  <enclosure url="https://example.com/image.jpg" type="image/jpeg"/>
                </item>
                <item>
                  <content:encoded><![CDATA[<audio src="http://example.com/audio.ext"></audio>]]></content:encoded>
                  <enclosure type="audio/x-m4a" url="http://example.com/audio.ext"/>
                </item>
              </channel>
            </rss>
            """.trimIndent(),
        )

        assertEquals(mutableListOf(MediaLink("https://example.com/image.jpg", "image")), feed.items[0].mediaLinks)
        assertEquals(mutableListOf(), feed.items[1].mediaLinks)
    }

    @Test
    fun unknownFormatFailsExplicitly() {
        assertFailsWith<UnknownFeedFormatException> {
            FeedParser.parse("<html><body>not a feed</body></html>")
        }
    }
}
