package yarr.util

import java.io.EOFException
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse

const val BrowserUserAgent = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Safari/537.36"

fun <T> HttpClient.sendWithRetry(
    request: HttpRequest,
    bodyHandler: HttpResponse.BodyHandler<T>,
): HttpResponse<T> =
    try {
        send(request, bodyHandler)
    } catch (error: Exception) {
        if (shouldRetryGet(error)) {
            send(request, bodyHandler)
        } else {
            throw error
        }
    }

internal fun shouldRetryGet(error: Throwable?): Boolean {
    var current = error
    while (current != null) {
        if (current is EOFException) {
            return true
        }
        if (current.message?.contains("unexpected EOF", ignoreCase = true) == true) {
            return true
        }
        current = current.cause
    }
    return false
}
