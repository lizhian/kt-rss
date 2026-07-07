package yarr

import org.springframework.boot.autoconfigure.SpringBootApplication
import org.springframework.boot.runApplication
import yarr.configuration.AppGitHash
import yarr.configuration.AppVersion
import yarr.configuration.parseAppOptions
import yarr.configuration.springArgs
import yarr.util.runCliCommand
import java.awt.Desktop
import java.net.URI

@SpringBootApplication
class YarrApplication

fun main(args: Array<String>) {
    if (runCliCommand(args)) {
        return
    }
    val options = parseAppOptions(args)
    if (options.version) {
        println("v$AppVersion ($AppGitHash)")
        return
    }
    runApplication<YarrApplication>(*springArgs(options)) {
        setDefaultProperties(mapOf("yarr.db" to options.dbPath))
    }
    if (options.open) {
        runCatching {
            Desktop.getDesktop().browse(URI("${if (options.certFile.isBlank()) "http" else "https"}://${options.addr}${options.basePath}"))
        }
    }
}
