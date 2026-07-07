package yarr.controller

import org.jsoup.Jsoup
import org.springframework.http.HttpStatus
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.RestController
import yarr.mapper.Storage
import yarr.service.extractReadableContent
import yarr.util.BrowserUserAgent
import yarr.util.sanitizeHtml
import yarr.util.selectFirstContent
import yarr.util.sendWithRetry
import java.net.InetAddress
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.time.Duration

@RestController
class PageController(
    private val storage: Storage,
    private val pageFetcher: PageFetcher = HttpPageFetcher(),
) {
    @GetMapping("/page")
    fun page(
        @RequestParam("url") url: String,
        @RequestParam("feed_id", required = false) feedId: Long?,
    ): ResponseEntity<Map<String, String>> {
        val targetUrl = redirectUrl(url)
        videoIFrame(targetUrl)?.let { iframe ->
            return ResponseEntity.ok(mapOf("content" to sanitizeHtml(targetUrl, iframe)))
        }
        if (isInternalUrl(targetUrl)) {
            return ResponseEntity.status(HttpStatus.BAD_REQUEST).build()
        }

        val body = runCatching { pageFetcher.getBody(targetUrl) }.getOrElse {
            return ResponseEntity.status(HttpStatus.BAD_REQUEST).build()
        }
        val document = Jsoup.parse(body, targetUrl)
        val selector = feedId?.let { storage.getFeed(it)?.contentSelector }.orEmpty().trim()
        val selected = selector.takeIf { it.isNotBlank() }?.let {
            selectFirstContent(document, it)
        }
        val content = selected?.html() ?: extractReadableContent(body, targetUrl)
        return ResponseEntity.ok(mapOf("content" to sanitizeHtml(targetUrl, content)))
    }

}

fun interface PageFetcher {
    fun getBody(url: String): String
}

class HttpPageFetcher : PageFetcher {
    private val httpClient = HttpClient.newBuilder()
        .followRedirects(HttpClient.Redirect.NORMAL)
        .connectTimeout(Duration.ofSeconds(10))
        .build()

    override fun getBody(url: String): String {
        val request = HttpRequest.newBuilder(URI(url))
            .timeout(Duration.ofSeconds(20))
            .GET()
            .header("User-Agent", BrowserUserAgent)
            .build()
        val response = httpClient.sendWithRetry(request, HttpResponse.BodyHandlers.ofString())
        if (response.statusCode() !in 200..399) {
            error("status code ${response.statusCode()}")
        }
        return response.body()
    }
}

internal fun redirectUrl(link: String): String {
    val uri = runCatching { URI(link) }.getOrNull() ?: return link
    if (uri.scheme == "https" && uri.host == "www.google.com" && uri.path == "/url") {
        queryParams(uri.rawQuery)["url"]?.takeIf { it.isNotBlank() }?.let { return it }
    }
    return link
}

internal fun videoIFrame(link: String): String? {
    val uri = runCatching { URI(link) }.getOrNull() ?: return null
    val youtubeId = when {
        uri.host == "www.youtube.com" && uri.path == "/watch" -> queryParams(uri.rawQuery)["v"]
        uri.host == "www.youtube.com" && uri.path.startsWith("/shorts/") -> uri.path.removePrefix("/shorts/")
        uri.host == "youtu.be" -> uri.path.trimStart('/')
        else -> null
    }
    if (!youtubeId.isNullOrBlank()) {
        return """<iframe src="https://www.youtube.com/embed/$youtubeId" width="560" height="315" frameborder="0" allowfullscreen></iframe>"""
    }
    if (uri.host == "vimeo.com") {
        Regex("""/(\d+)$""").find(uri.path)?.groupValues?.get(1)?.let { id ->
            return """<iframe src="https://player.vimeo.com/video/$id" width="640" height="360" frameborder="0" allowfullscreen></iframe>"""
        }
    }
    return null
}

internal fun isInternalUrl(link: String): Boolean {
    val uri = runCatching { URI(link) }.getOrNull() ?: return false
    val host = uri.host ?: return false
    if (host == "localhost") {
        return true
    }
    val address = runCatching { InetAddress.getByName(host) }.getOrNull() ?: return false
    return address.isSiteLocalAddress || address.isLoopbackAddress || address.isLinkLocalAddress
}

private fun queryParams(rawQuery: String?): Map<String, String> =
    rawQuery.orEmpty()
        .split('&')
        .filter { it.isNotBlank() }
        .mapNotNull { part ->
            val key = part.substringBefore('=')
            val value = part.substringAfter('=', "")
            runCatching {
                java.net.URLDecoder.decode(key, Charsets.UTF_8) to java.net.URLDecoder.decode(value, Charsets.UTF_8)
            }.getOrNull()
        }
        .toMap()
