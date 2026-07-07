package yarr.configuration

import java.nio.file.Path
import kotlin.io.path.absolutePathString

const val AppVersion = "0.1.0-SNAPSHOT"
const val AppGitHash = "unknown"

data class AppOptions(
    val addr: String,
    val basePath: String,
    val certFile: String,
    val keyFile: String,
    val dbPath: String,
    val logFile: String,
    val open: Boolean,
    val version: Boolean,
    val overrides: Set<String> = emptySet(),
)

fun parseAppOptions(
    args: Array<String>,
    env: Map<String, String> = System.getenv(),
    executablePath: String? = ProcessHandle.current().info().command().orElse(null),
): AppOptions {
    val envKeys = mapOf(
        "addr" to "YARR_ADDR",
        "base" to "YARR_BASE",
        "cert-file" to "YARR_CERTFILE",
        "key-file" to "YARR_KEYFILE",
        "db" to "YARR_DB",
        "log-file" to "YARR_LOGFILE",
    )
    val values = mutableMapOf(
        "addr" to "127.0.0.1:7070",
        "base" to "",
        "cert-file" to "",
        "key-file" to "",
        "db" to "",
        "log-file" to "",
    )
    val overrides = mutableSetOf<String>()
    for ((name, envKey) in envKeys) {
        env[envKey]?.takeIf { it.isNotBlank() }?.let {
            values[name] = it
            overrides += name
        }
    }
    var open = false
    var version = false
    var index = 0
    while (index < args.size) {
        val arg = args[index]
        if (!arg.startsWith("-")) {
            index += 1
            continue
        }
        val raw = arg.trimStart('-')
        val name = raw.substringBefore("=")
        val inlineValue = raw.substringAfter("=", "")
        when (name) {
            "open" -> open = parseBooleanFlag(raw)
            "version" -> version = parseBooleanFlag(raw)
            in values.keys -> {
                val value = if ('=' in raw) inlineValue else args.getOrNull(index + 1).orEmpty()
                values[name] = value
                overrides += name
                if ('=' !in raw) {
                    index += 1
                }
            }
        }
        index += 1
    }

    if (open && values.getValue("addr").startsWith("unix:")) {
        error("Cannot open ${values.getValue("addr")} in browser")
    }
    if ((values.getValue("cert-file").isNotBlank() || values.getValue("key-file").isNotBlank()) &&
        (values.getValue("cert-file").isBlank() || values.getValue("key-file").isBlank())
    ) {
        error("Both cert & key files are required")
    }

    val dbPath = values.getValue("db").ifBlank { defaultDBPath(executablePath) }
    return AppOptions(
        addr = values.getValue("addr"),
        basePath = normalizeBasePath(values.getValue("base")),
        certFile = values.getValue("cert-file"),
        keyFile = values.getValue("key-file"),
        dbPath = dbPath,
        logFile = values.getValue("log-file"),
        open = open,
        version = version,
        overrides = overrides,
    )
}

fun springArgs(options: AppOptions): Array<String> {
    val args = mutableListOf<String>()
    if ("addr" in options.overrides) {
        val (host, port) = splitAddr(options.addr)
        args += "--server.address=$host"
        args += "--server.port=$port"
        if (options.addr.startsWith("unix:")) {
            args += "--yarr.unix-socket.path=${options.addr.removePrefix("unix:")}"
        }
    }
    if ("base" in options.overrides && options.basePath.isNotBlank()) {
        args += "--server.servlet.context-path=${options.basePath}"
    }
    if ("cert-file" in options.overrides || "key-file" in options.overrides) {
        args += "--server.ssl.enabled=true"
        args += "--server.ssl.certificate=${options.certFile}"
        args += "--server.ssl.certificate-private-key=${options.keyFile}"
    }
    if ("log-file" in options.overrides && options.logFile.isNotBlank()) {
        args += "--logging.file.name=${options.logFile}"
    }
    if ("db" in options.overrides) {
        args += "--yarr.db=${options.dbPath}"
    }
    return args.toTypedArray()
}

private fun splitAddr(addr: String): Pair<String, String> {
    if (addr.startsWith("unix:")) {
        if (addr.removePrefix("unix:").isBlank()) {
            error("Unix socket path is required")
        }
        return "127.0.0.1" to "0"
    }
    val host = addr.substringBeforeLast(":", "127.0.0.1").ifBlank { "127.0.0.1" }
    val port = addr.substringAfterLast(":", addr).ifBlank { "7070" }
    return host to port
}

private fun normalizeBasePath(raw: String): String =
    raw.trim('/').takeIf { it.isNotBlank() }?.let { "/$it" }.orEmpty()

private fun parseBooleanFlag(raw: String): Boolean {
    if ('=' in raw) {
        return raw.substringAfter("=").toBooleanFlag()
    }
    return true
}

private fun String.toBooleanFlag(): Boolean =
    when (this.lowercase()) {
        "1", "t", "true" -> true
        "0", "f", "false" -> false
        else -> error("invalid boolean flag value: $this")
    }

private fun defaultDBPath(executablePath: String?): String {
    val command = executablePath?.takeIf { it.isNotBlank() } ?: return "storage.db"
    val path = Path.of(command)
    val parent = runCatching { path.toRealPath().parent }
        .getOrElse { runCatching { path.toAbsolutePath().parent }.getOrNull() }
    return parent?.resolve("storage.db")?.absolutePathString() ?: "storage.db"
}
