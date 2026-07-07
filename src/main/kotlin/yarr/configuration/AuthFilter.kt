package yarr.configuration

import jakarta.servlet.FilterChain
import jakarta.servlet.http.HttpServletRequest
import jakarta.servlet.http.HttpServletResponse
import org.springframework.stereotype.Component
import org.springframework.web.filter.OncePerRequestFilter
import yarr.mapper.Storage
import yarr.util.isAuthenticated

@Component
class AuthFilter(
    private val storage: Storage,
) : OncePerRequestFilter() {
    private val publicPrefixes = listOf("/static", "/fever", "/api/greader.php", "/manifest.json", "/rss")

    override fun doFilterInternal(
        request: HttpServletRequest,
        response: HttpServletResponse,
        filterChain: FilterChain,
    ) {
        val authConfig = storage.getAuthConfig()
        val path = request.requestURI.removePrefix(request.contextPath).ifBlank { "/" }
        if (!authConfig.enabled || publicPrefixes.any { path.startsWith(it) }) {
            filterChain.doFilter(request, response)
            return
        }

        if (isAuthenticated(request, authConfig.username, authConfig.password)) {
            filterChain.doFilter(request, response)
            return
        }

        if (path != "/") {
            response.status = HttpServletResponse.SC_UNAUTHORIZED
            return
        }

        filterChain.doFilter(request, response)
    }
}
