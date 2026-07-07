package yarr.util

import java.io.ByteArrayOutputStream
import java.io.PrintStream
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertTrue

class CliCommandsTest {
    @Test
    fun feed2jsonParsesLocalFeedFile() {
        val file = Files.createTempFile("yarr-feed2json", ".xml")
        try {
            Files.writeString(
                file,
                """
                <?xml version="1.0"?>
                <rss version="2.0">
                  <channel>
                    <title>Feed</title>
                    <item><title>One</title><description>Body</description></item>
                  </channel>
                </rss>
                """.trimIndent(),
            )
            val output = ByteArrayOutputStream()

            assertTrue(runCliCommand(arrayOf("feed2json", file.toString()), PrintStream(output)))

            val json = output.toString(Charsets.UTF_8)
            assertTrue(json.contains("\"Title\" : \"Feed\""), json)
            assertTrue(json.contains("\"Title\" : \"One\""), json)
        } finally {
            Files.deleteIfExists(file)
        }
    }

    @Test
    fun readabilityExtractsLocalHtmlFile() {
        val file = Files.createTempFile("yarr-readability", ".html")
        try {
            Files.writeString(
                file,
                """
                <html><body>
                  <nav><p>navigation links should not be selected as the article.</p></nav>
                  <main class="article-content">
                    <h1>Readable Title</h1>
                    <p>This paragraph has enough meaningful article text, commas, and detail to be selected as readable content.</p>
                  </main>
                </body></html>
                """.trimIndent(),
            )
            val output = ByteArrayOutputStream()

            assertTrue(runCliCommand(arrayOf("readability", file.toString()), PrintStream(output)))

            val html = output.toString(Charsets.UTF_8)
            assertTrue(html.contains("Readable Title"), html)
            assertTrue(html.contains("meaningful article text"), html)
        } finally {
            Files.deleteIfExists(file)
        }
    }
}
