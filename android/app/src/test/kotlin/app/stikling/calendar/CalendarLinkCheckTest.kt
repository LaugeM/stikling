package app.stikling.calendar

import app.stikling.account.AccountConfig
import app.stikling.core.calendar.CalendarAddress
import java.net.HttpURLConnection
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class CalendarLinkCheckTest {
    @Test fun onlyAnAnonymousNonRedirectingHeadToTheIssuerCanReleaseAnAddress() = runBlocking {
        val token = "z".repeat(43)
        val address = CalendarAddress.fromToken(AccountConfig.API_BASE, token)
        var calls = 0
        suspend fun check(status: Int) = checkIssuedCalendarAddress(address) { url ->
            calls++
            assertEquals(address.https, url.toExternalForm())
            object : HttpURLConnection(url) {
                override fun connect() = error("No real transport")
                override fun getResponseCode(): Int {
                    assertEquals("HEAD", requestMethod)
                    assertFalse(instanceFollowRedirects); assertFalse(useCaches)
                    assertNull(getRequestProperty("Authorization"))
                    return status
                }
                override fun disconnect() {}
                override fun usingProxy() = false
            }
        }
        assertTrue(check(200)); assertFalse(check(404))
        for (status in listOf(302, 429, 503)) {
            val error = runCatching { check(status) }.exceptionOrNull()
            assertNotNull(error); assertFalse(error.toString().contains(token))
        }
        val foreign = CalendarAddress.fromToken("https://example.invalid", token)
        var foreignCalls = 0
        assertTrue(runCatching { checkIssuedCalendarAddress(foreign) { foreignCalls++; error("No real transport") } }.isFailure)
        assertEquals(0, foreignCalls); assertEquals(5, calls)
    }
}
