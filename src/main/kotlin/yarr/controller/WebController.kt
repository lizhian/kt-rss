package yarr.controller

import com.fasterxml.jackson.module.kotlin.jacksonObjectMapper
import jakarta.servlet.http.HttpServletRequest
import jakarta.servlet.http.HttpServletResponse
import org.springframework.core.io.ClassPathResource
import org.springframework.http.HttpHeaders
import org.springframework.http.HttpStatus
import org.springframework.http.MediaType
import org.springframework.http.ResponseEntity
import org.springframework.util.StreamUtils
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RestController
import yarr.mapper.Storage
import yarr.util.authenticate
import yarr.util.constantTimeEquals
import yarr.util.isAuthenticated
import yarr.util.logout

@RestController
class WebController(
    private val storage: Storage,
) {
    private val objectMapper = jacksonObjectMapper()

    @GetMapping("/")
    fun index(request: HttpServletRequest): ResponseEntity<String> {
        val config = storage.getAuthConfig()
        if (config.enabled && !isAuthenticated(request, config.username, config.password)) {
            return loginHtml()
        }
        return indexHtml()
    }

    @PostMapping("/")
    fun login(request: HttpServletRequest, response: HttpServletResponse): ResponseEntity<String> {
        val config = storage.getAuthConfig()
        if (!config.enabled) {
            return indexHtml()
        }
        val username = request.getParameter("username").orEmpty()
        val password = request.getParameter("password").orEmpty()
        if (constantTimeEquals(username, config.username) && constantTimeEquals(password, config.password)) {
            authenticate(response, config.username, config.password, request.contextPath)
            response.setHeader(HttpHeaders.LOCATION, request.contextPath + "/")
            return ResponseEntity.status(HttpStatus.FOUND).build()
        }
        return loginHtml(username, "用户名或密码错误")
    }

    @GetMapping("/logout")
    fun logoutEndpoint(request: HttpServletRequest, response: HttpServletResponse): ResponseEntity<Void> {
        logout(response, request.contextPath)
        return ResponseEntity.noContent().build()
    }

    private fun indexHtml(): ResponseEntity<String> {
        val settings = storage.getSettings()
        val authenticated = storage.getAuthConfig().enabled
        val html = readResourceText("index.html")
            .replace("{% .settings %}", objectMapper.writeValueAsString(settings))
            .replace("{% .authenticated %}", objectMapper.writeValueAsString(authenticated))
            .replace("{% .settings.theme_name %}", settings["theme_name"].toString())
            .replace("{% .settings.theme_font %}", settings["theme_font"].toString())
            .replaceInlineSvgs()
        return ResponseEntity.ok()
            .contentType(MediaType.TEXT_HTML)
            .body(html)
    }

    private fun loginHtml(username: String = "", error: String = ""): ResponseEntity<String> {
        val settings = storage.getSettings()
        val html = readResourceText("login.html")
            .replace("{% .settings.theme_name %}", settings["theme_name"].toString())
            .replace("{% .settings.theme_font %}", settings["theme_font"].toString())
            .replace(
                Regex("""\{% if \.error %}.*?\{% end %}""", setOf(RegexOption.DOT_MATCHES_ALL)),
                if (error.isBlank()) "" else """<div class="text-danger text-center my-3">$error</div>""",
            )
            .replace(
                Regex("""\{% if \.username %}\{% \.username %}\{% end %}"""),
                escapeHtmlAttribute(username),
            )
        return ResponseEntity.ok().contentType(MediaType.TEXT_HTML).body(html)
    }

    @GetMapping("/manifest.json")
    fun manifest(request: HttpServletRequest): Map<String, Any> {
        val basePath = request.contextPath
        return mapOf(
            "\$schema" to "https://json.schemastore.org/web-manifest-combined.json",
            "name" to "yarr!",
            "short_name" to "yarr",
            "description" to "RSS 阅读器",
            "display" to "standalone",
            "start_url" to basePath.ifBlank { "/" },
            "icons" to listOf(
                mapOf(
                    "src" to "$basePath/static/graphicarts/favicon.png",
                    "sizes" to "64x64",
                    "type" to "image/png",
                ),
            ),
        )
    }

    @GetMapping("/static/**")
    fun staticAsset(request: HttpServletRequest): ResponseEntity<ByteArray> {
        val path = request.requestURI.substringAfter("/static/").trimStart('/')
        if (path.isBlank() || path.substringAfterLast('/').endsWith(".html")) {
            return ResponseEntity.status(HttpStatus.NOT_FOUND).build()
        }
        val resource = ClassPathResource(path)
        if (!resource.exists() || !resource.isReadable) {
            return ResponseEntity.status(HttpStatus.NOT_FOUND).build()
        }
        val mediaType = mediaTypeFor(path)
        return ResponseEntity.ok()
            .header(HttpHeaders.CONTENT_TYPE, mediaType.toString())
            .body(StreamUtils.copyToByteArray(resource.inputStream))
    }
}

private fun readResourceText(path: String): String =
    ClassPathResource(path).inputStream.use { it.readBytes().toString(Charsets.UTF_8) }

private fun escapeHtmlAttribute(value: String): String =
    value
        .replace("&", "&amp;")
        .replace("\"", "&quot;")
        .replace("<", "&lt;")
        .replace(">", "&gt;")

private fun String.replaceInlineSvgs(): String =
    Regex("""\{% inline "([^"]+)" %}""").replace(this) { match ->
        runCatching { readResourceText("graphicarts/${match.groupValues[1]}") }.getOrDefault("")
    }

private fun mediaTypeFor(path: String): MediaType =
    when (path.substringAfterLast('.').lowercase()) {
        "css" -> MediaType.valueOf("text/css")
        "js" -> MediaType.valueOf("application/javascript")
        "svg" -> MediaType.valueOf("image/svg+xml")
        "png" -> MediaType.IMAGE_PNG
        "json" -> MediaType.APPLICATION_JSON
        else -> MediaType.APPLICATION_OCTET_STREAM
    }
