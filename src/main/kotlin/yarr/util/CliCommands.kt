package yarr.util

import com.fasterxml.jackson.module.kotlin.jacksonObjectMapper
import yarr.service.extractReadableContent
import yarr.parser.Feed
import yarr.parser.FeedParser
import java.io.PrintStream
import java.net.URI
import java.nio.file.Files
import java.nio.file.Path

fun runCliCommand(
    args: Array<String>,
    out: PrintStream = System.out,
    err: PrintStream = System.err,
): Boolean {
    if (args.isEmpty()) {
        return false
    }
    return when (args[0]) {
        "feed2json" -> {
            runFeed2Json(args.drop(1), out, err)
            true
        }
        "readability" -> {
            runReadability(args.drop(1), out, err)
            true
        }
        else -> false
    }
}

private fun runFeed2Json(args: List<String>, out: PrintStream, err: PrintStream) {
    if (args.size != 1) {
        out.println("usage: feed2json [url|filepath]")
        return
    }
    val source = args.single()
    val feed = runCatching { FeedParser.parse(readSourceBytes(source)) }
        .getOrElse { error ->
            err.println("failed to parse feed: ${error.message}")
            return
        }
    out.println(jacksonObjectMapper().writerWithDefaultPrettyPrinter().writeValueAsString(feedJsonShape(feed)))
}

private fun runReadability(args: List<String>, out: PrintStream, err: PrintStream) {
    if (args.size != 1) {
        out.println("usage: readability [url|filepath]")
        return
    }
    val source = args.single()
    val html = runCatching { readSourceBytes(source).toString(Charsets.UTF_8) }
        .getOrElse { error ->
            err.println("failed to read source: ${error.message}")
            return
        }
    out.println(extractReadableContent(html, sourceBaseUrl(source)))
}

private fun readSourceBytes(source: String): ByteArray =
    if (source.startsWith("http://") || source.startsWith("https://")) {
        URI(source).toURL().openStream().use { it.readBytes() }
    } else {
        Files.readAllBytes(Path.of(source))
    }

private fun sourceBaseUrl(source: String): String =
    if (source.startsWith("http://") || source.startsWith("https://")) {
        source
    } else {
        Path.of(source).toUri().toString()
    }

private fun feedJsonShape(feed: Feed): Map<String, Any?> =
    mapOf(
        "Title" to feed.title,
        "SiteURL" to feed.siteUrl,
        "ImageURL" to feed.imageUrl,
        "Items" to feed.items.map { item ->
            mapOf(
                "GUID" to item.guid,
                "Date" to item.date?.toString(),
                "URL" to item.url,
                "Title" to item.title,
                "Author" to item.author,
                "Content" to item.content,
                "MediaLinks" to item.mediaLinks.map { media ->
                    mapOf(
                        "URL" to media.url,
                        "Type" to media.type,
                        "Description" to media.description,
                    )
                },
            )
        },
    )
