package yarr.controller

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class PageControllerTest {
    @Test
    fun redirectUrlUnwrapsGoogleNewsLinksOnly() {
        val link = "https://www.google.com/url?rct=j&sa=t&url=https%3A%2F%2Fwww.cryptoglobe.com%2Flatest%2F2022%2F08%2Farticle%2F&ct=ga"

        assertEquals("https://www.cryptoglobe.com/latest/2022/08/article/", redirectUrl(link))
        assertEquals("https://example.com", redirectUrl("https://example.com"))
        assertEquals("https://example.com/url?url=test.com", redirectUrl("https://example.com/url?url=test.com"))
    }

    @Test
    fun videoIFrameSupportsYoutubeAndVimeoLinks() {
        val youtube = """<iframe src="https://www.youtube.com/embed/dQw4w9WgXcQ" width="560" height="315" frameborder="0" allowfullscreen></iframe>"""
        assertEquals(youtube, videoIFrame("https://www.youtube.com/watch?v=dQw4w9WgXcQ"))
        assertEquals(youtube, videoIFrame("https://youtu.be/dQw4w9WgXcQ"))
        assertEquals(youtube, videoIFrame("https://www.youtube.com/shorts/dQw4w9WgXcQ"))

        val vimeo = """<iframe src="https://player.vimeo.com/video/526381128" width="640" height="360" frameborder="0" allowfullscreen></iframe>"""
        assertEquals(vimeo, videoIFrame("https://vimeo.com/channels/staffpicks/526381128"))
        assertEquals(vimeo, videoIFrame("https://vimeo.com/526381128"))
    }

    @Test
    fun isInternalUrlMatchesGoPrivateAddressRules() {
        assertTrue(isInternalUrl("http://192.168.1.1:8080"))
        assertTrue(isInternalUrl("http://10.0.0.5"))
        assertTrue(isInternalUrl("http://172.16.0.1"))
        assertTrue(isInternalUrl("http://172.31.255.255"))
        assertFalse(isInternalUrl("http://172.32.0.1"))
        assertTrue(isInternalUrl("http://127.0.0.1:7000/secret"))
        assertTrue(isInternalUrl("http://169.254.0.5"))
        assertTrue(isInternalUrl("http://localhost"))
        assertFalse(isInternalUrl("http://8.8.8.8"))
        assertFalse(isInternalUrl("invalid-url"))
        assertFalse(isInternalUrl(""))
    }
}
