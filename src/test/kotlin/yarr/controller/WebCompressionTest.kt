package yarr.controller

import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Value
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.test.annotation.DirtiesContext
import org.springframework.test.context.DynamicPropertyRegistry
import org.springframework.test.context.DynamicPropertySource
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.assertEquals
import kotlin.test.assertTrue

@SpringBootTest(
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties = [
        "server.compression.enabled=true",
        "server.compression.mime-types=text/html,text/xml,text/plain,text/css,application/json,application/javascript,image/svg+xml",
        "server.compression.min-response-size=1B",
    ],
)
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
class WebCompressionTest {
    @Value("\${local.server.port}")
    private var port: Int = 0

    @Test
    fun indexSupportsGzipCompression() {
        val request = HttpRequest.newBuilder(URI("http://127.0.0.1:$port/"))
            .header("Accept-Encoding", "gzip")
            .GET()
            .build()

        val response = HttpClient.newHttpClient().send(request, HttpResponse.BodyHandlers.ofByteArray())

        assertEquals(200, response.statusCode())
        assertEquals("gzip", response.headers().firstValue("Content-Encoding").orElse(""))
        assertTrue(response.headers().firstValue("Content-Type").orElse("").startsWith("text/html"))
        assertTrue(response.body().isNotEmpty())
    }

    companion object {
        private val tempDir: Path = Files.createTempDirectory("yarr-compression-test")

        @JvmStatic
        @DynamicPropertySource
        fun properties(registry: DynamicPropertyRegistry) {
            registry.add("yarr.db") { tempDir.resolve("storage.db").toString() }
        }
    }
}
