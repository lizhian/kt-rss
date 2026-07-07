package yarr.configuration

import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class AppOptionsTest {
    @Test
    fun parsesDefaultsFromEnvironmentAndFlagsOverrideThem() {
        val options = parseAppOptions(
            args = arrayOf("-addr", "0.0.0.0:8080", "-base=/reader", "-db", "/tmp/custom.db", "-open"),
            env = mapOf(
                "YARR_ADDR" to "127.0.0.1:7070",
                "YARR_BASE" to "ignored",
                "YARR_DB" to "/tmp/env.db",
            ),
            executablePath = "/opt/yarr/yarr",
        )

        assertEquals("0.0.0.0:8080", options.addr)
        assertEquals("/reader", options.basePath)
        assertEquals("/tmp/custom.db", options.dbPath)
        assertTrue(options.open)
    }

    @Test
    fun parsesInlineBooleanFlagsLikeGoFlagPackage() {
        val options = parseAppOptions(arrayOf("-open=0", "--version=t"), env = emptyMap(), executablePath = "/opt/yarr/yarr")

        assertEquals(false, options.open)
        assertEquals(true, options.version)
    }

    @Test
    fun usesDefaultDbNextToExecutable() {
        val options = parseAppOptions(emptyArray(), env = emptyMap(), executablePath = "/opt/yarr/yarr")

        assertEquals("/opt/yarr/storage.db", options.dbPath)
    }

    @Test
    fun resolvesSymlinkBeforeChoosingDefaultDbPath() {
        val dir = Files.createTempDirectory("yarr-options-test")
        try {
            val packageDir = Files.createDirectory(dir.resolve("package"))
            val binDir = Files.createDirectory(dir.resolve("bin"))
            val executable = Files.createFile(packageDir.resolve("yarr"))
            val link = binDir.resolve("yarr")
            Files.createSymbolicLink(link, executable)

            val options = parseAppOptions(emptyArray(), env = emptyMap(), executablePath = link.toString())

            assertEquals(packageDir.toRealPath().resolve("storage.db").toString(), options.dbPath)
        } finally {
            dir.toFile().deleteRecursively()
        }
    }

    @Test
    fun rejectsPartialTlsConfigAndOpenWithUnixSocket() {
        assertFailsWith<IllegalStateException> {
            parseAppOptions(arrayOf("-cert-file", "/tmp/cert.pem"), env = emptyMap(), executablePath = "/opt/yarr/yarr")
        }
        assertFailsWith<IllegalStateException> {
            parseAppOptions(arrayOf("-addr", "unix:/tmp/yarr.sock", "-open"), env = emptyMap(), executablePath = "/opt/yarr/yarr")
        }
        assertFailsWith<IllegalStateException> {
            springArgs(parseAppOptions(arrayOf("-addr", "unix:"), env = emptyMap(), executablePath = "/opt/yarr/yarr"))
        }
    }

    @Test
    fun convertsOptionsToSpringArgs() {
        val options = parseAppOptions(
            args = arrayOf(
                "-addr",
                "0.0.0.0:8443",
                "-base",
                "rss",
                "-cert-file",
                "/tmp/cert.pem",
                "-key-file",
                "/tmp/key.pem",
                "-log-file",
                "/tmp/yarr.log",
            ),
            env = emptyMap(),
            executablePath = "/opt/yarr/yarr",
        )

        assertContentEquals(
            arrayOf(
                "--server.address=0.0.0.0",
                "--server.port=8443",
                "--server.servlet.context-path=/rss",
                "--server.ssl.enabled=true",
                "--server.ssl.certificate=/tmp/cert.pem",
                "--server.ssl.certificate-private-key=/tmp/key.pem",
                "--logging.file.name=/tmp/yarr.log",
            ),
            springArgs(options),
        )
    }

    @Test
    fun convertsUnixSocketAddrToLoopbackSpringServerAndProxyPath() {
        val options = parseAppOptions(
            args = arrayOf("-addr", "unix:/tmp/yarr.sock"),
            env = emptyMap(),
            executablePath = "/opt/yarr/yarr",
        )

        assertContentEquals(
            arrayOf(
                "--server.address=127.0.0.1",
                "--server.port=0",
                "--yarr.unix-socket.path=/tmp/yarr.sock",
            ),
            springArgs(options),
        )
    }
}
