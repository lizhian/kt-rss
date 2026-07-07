package yarr.util

import jakarta.servlet.http.Cookie
import jakarta.servlet.http.HttpServletRequest
import jakarta.servlet.http.HttpServletResponse
import java.security.MessageDigest
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

const val AuthCookieName = "auth"
const val AuthCookieMaxAgeSeconds = 604800

fun isAuthenticated(request: HttpServletRequest, username: String, password: String): Boolean {
    val cookie = request.cookies?.firstOrNull { it.name == AuthCookieName } ?: return false
    val parts = cookie.value.split(":")
    if (parts.size != 2 || !constantTimeEquals(parts[0], username)) {
        return false
    }
    return constantTimeEquals(parts[1], authSecret(username, password))
}

fun authenticate(response: HttpServletResponse, username: String, password: String, path: String = "/") {
    response.addCookie(
        Cookie(AuthCookieName, "$username:${authSecret(username, password)}").apply {
            maxAge = AuthCookieMaxAgeSeconds
            this.path = path.ifBlank { "/" }
            secure = true
            setAttribute("SameSite", "Lax")
        },
    )
}

fun logout(response: HttpServletResponse, path: String = "/") {
    response.addCookie(
        Cookie(AuthCookieName, "").apply {
            maxAge = -1
            this.path = path.ifBlank { "/" }
        },
    )
}

fun constantTimeEquals(left: String, right: String): Boolean =
    MessageDigest.isEqual(left.toByteArray(Charsets.UTF_8), right.toByteArray(Charsets.UTF_8))

private fun authSecret(message: String, key: String): String {
    val mac = Mac.getInstance("HmacSHA256")
    mac.init(SecretKeySpec(key.toByteArray(Charsets.UTF_8), "HmacSHA256"))
    return mac.doFinal(message.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }
}
