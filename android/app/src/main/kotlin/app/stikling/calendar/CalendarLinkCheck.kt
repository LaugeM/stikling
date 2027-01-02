package app.stikling.calendar

import app.stikling.account.AccountConfig
import app.stikling.core.calendar.CalendarAddress
import java.net.HttpURLConnection
import java.net.URL
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** GET /me/calendar only says on/off. HEAD the already-issued address, on its original server only.
 * No bearer, redirect, body, cache, analytics or exception containing the address. */
internal suspend fun checkIssuedCalendarAddress(
    address: CalendarAddress,
    open: (URL) -> HttpURLConnection = { it.openConnection() as HttpURLConnection },
): Boolean = withContext(Dispatchers.IO) {
    require(address.https.startsWith(AccountConfig.API_BASE + "/calendar/")) { "Unexpected calendar origin." }
    try {
        val connection = open(URL(address.https))
        try {
            connection.instanceFollowRedirects = false
            connection.useCaches = false
            connection.requestMethod = "HEAD"
            connection.connectTimeout = 15_000
            connection.readTimeout = 15_000
            connection.setRequestProperty("Cache-Control", "no-cache")
            when (connection.responseCode) {
                HttpURLConnection.HTTP_OK -> true
                HttpURLConnection.HTTP_NOT_FOUND, HttpURLConnection.HTTP_GONE -> false
                else -> throw IllegalStateException()
            }
        } finally { connection.disconnect() }
    } catch (e: CancellationException) { throw e }
    catch (_: Exception) { throw IllegalStateException("Could not check the calendar address.") }
}
