package yarr.configuration

import org.junit.jupiter.api.Test
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.test.annotation.DirtiesContext
import org.springframework.test.context.DynamicPropertyRegistry
import org.springframework.test.context.DynamicPropertySource
import java.net.StandardProtocolFamily
import java.net.UnixDomainSocketAddress
import java.nio.ByteBuffer
import java.nio.channels.SocketChannel
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.assertContains
import kotlin.test.assertTrue

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
class UnixSocketProxyTest {
    @Test
    fun forwardsHttpRequestsFromUnixSocketToSpringServer() {
        waitForSocket()

        SocketChannel.open(StandardProtocolFamily.UNIX).use { channel ->
            channel.connect(UnixDomainSocketAddress.of(socketPath))
            channel.write(StandardCharsets.UTF_8.encode("GET / HTTP/1.1\r\nHost: yarr\r\nConnection: close\r\n\r\n"))

            val response = StringBuilder()
            val buffer = ByteBuffer.allocate(8192)
            while (channel.read(buffer) != -1) {
                buffer.flip()
                response.append(StandardCharsets.UTF_8.decode(buffer))
                buffer.clear()
            }

            val text = response.toString()
            assertTrue(text.startsWith("HTTP/1.1 200"), text)
            assertContains(text, "window.app.settings")
        }
    }

    private fun waitForSocket() {
        repeat(50) {
            if (Files.exists(socketPath)) {
                return
            }
            Thread.sleep(100)
        }
        error("Unix socket was not created at $socketPath")
    }

    companion object {
        private val tempDir: Path = Files.createTempDirectory("yarr-unix-test")
        private val socketPath: Path = tempDir.resolve("yarr.sock")

        @JvmStatic
        @DynamicPropertySource
        fun properties(registry: DynamicPropertyRegistry) {
            registry.add("yarr.unix-socket.path") { socketPath.toString() }
            registry.add("yarr.db") { tempDir.resolve("storage.db").toString() }
        }
    }
}
