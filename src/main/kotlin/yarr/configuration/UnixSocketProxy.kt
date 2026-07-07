package yarr.configuration

import org.slf4j.LoggerFactory
import org.springframework.beans.factory.DisposableBean
import org.springframework.beans.factory.annotation.Value
import org.springframework.boot.web.server.servlet.context.ServletWebServerInitializedEvent
import org.springframework.context.ApplicationListener
import org.springframework.stereotype.Component
import java.net.InetSocketAddress
import java.net.StandardProtocolFamily
import java.net.UnixDomainSocketAddress
import java.nio.ByteBuffer
import java.nio.channels.ClosedChannelException
import java.nio.channels.ServerSocketChannel
import java.nio.channels.SocketChannel
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger

@Component
class UnixSocketProxy(
    @Value("\${yarr.unix-socket.path:}") private val socketPath: String,
) : ApplicationListener<ServletWebServerInitializedEvent>, DisposableBean {
    private val logger = LoggerFactory.getLogger(javaClass)
    private val threadCounter = AtomicInteger()
    private val executor: ExecutorService = Executors.newCachedThreadPool { task ->
        Thread(task, "yarr-unix-socket-${threadCounter.incrementAndGet()}").also { it.isDaemon = true }
    }
    @Volatile
    private var server: ServerSocketChannel? = null
    @Volatile
    private var running = false

    override fun onApplicationEvent(event: ServletWebServerInitializedEvent) {
        if (socketPath.isBlank() || running) {
            return
        }

        val path = Path.of(socketPath)
        runCatching { Files.deleteIfExists(path) }.onFailure { logger.warn("Unable to remove existing Unix socket {}", path, it) }

        val channel = ServerSocketChannel.open(StandardProtocolFamily.UNIX)
        channel.bind(UnixDomainSocketAddress.of(path))
        server = channel
        running = true

        val targetPort = event.webServer.port
        executor.execute {
            acceptLoop(channel, targetPort)
        }
    }

    private fun acceptLoop(channel: ServerSocketChannel, targetPort: Int) {
        while (running) {
            val client = try {
                channel.accept()
            } catch (_: ClosedChannelException) {
                break
            } catch (ex: Exception) {
                if (running) {
                    logger.warn("Unix socket accept failed", ex)
                }
                continue
            }
            executor.execute {
                proxy(client, targetPort)
            }
        }
    }

    private fun proxy(client: SocketChannel, targetPort: Int) {
        SocketChannel.open(InetSocketAddress("127.0.0.1", targetPort)).use { target ->
            client.use {
                val done = CountDownLatch(2)
                executor.execute { transfer(client, target, done) }
                executor.execute { transfer(target, client, done) }
                done.await()
            }
        }
    }

    private fun transfer(source: SocketChannel, target: SocketChannel, done: CountDownLatch) {
        try {
            val buffer = ByteBuffer.allocateDirect(16 * 1024)
            while (source.read(buffer) != -1) {
                buffer.flip()
                while (buffer.hasRemaining()) {
                    target.write(buffer)
                }
                buffer.clear()
            }
        } catch (_: Exception) {
            // Either side closing is normal for short-lived HTTP connections.
        } finally {
            runCatching { target.shutdownOutput() }
            done.countDown()
        }
    }

    override fun destroy() {
        running = false
        runCatching { server?.close() }
        executor.shutdownNow()
        if (socketPath.isNotBlank()) {
            runCatching { Files.deleteIfExists(Path.of(socketPath)) }
        }
    }
}
