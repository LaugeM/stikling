package app.stikling.core.calendar

import app.stikling.core.sync.SyncHttpException
import app.stikling.core.sync.guid
import io.ktor.http.HttpMethod
import kotlinx.serialization.json.*

/** Only the server issues links. Never print a token in exception text, URLs passed to the API or toString. */
class CalendarAddress private constructor(val https: String) {
    val webcal get() = "webcal://" + https.substringAfter("://")
    companion object {
        private val tokenFormat = Regex("[A-Za-z0-9_-]{43}")
        fun fromToken(base: String, token: String): CalendarAddress {
            require(tokenFormat.matches(token)) { "Invalid calendar address." }
            return CalendarAddress(base.trimEnd('/') + "/calendar/" + token + ".ics")
        }
    }
}

/** Journal each destructive calendar request at the transport boundary, not during access-token refresh. */
class CalendarMutation(
    private val begin: () -> Unit,
    private val restore: () -> Unit,
) {
    internal fun beforeSend() = begin()

    internal fun received(status: Int) {
        // These are pre-operation refusals. In particular restore on 401 *before* refreshing
        // for a possible second attempt: that refresh may itself fail, or the process may stop.
        // 5xx, a timeout and an unreadable success response do not prove the absence of a mutation.
        when (status) { 400, 401, 403, 404, 405, 413, 415, 426, 429 -> restore() }
    }
}

/** Uses the same credential, Android version gate and 401 handling as the record API. */
class CalendarApi internal constructor(
    private val base: String,
    private val request: suspend (HttpMethod, String, String?, CalendarMutation?) -> String,
) {
    suspend fun isOn() = Json.parseToJsonElement(request(HttpMethod.Get, "me/calendar", null, null))
        .jsonObject.getValue("on").jsonPrimitive.boolean

    suspend fun newLink(mutation: CalendarMutation? = null): CalendarAddress {
        val token = Json.parseToJsonElement(request(HttpMethod.Post, "me/calendar", null, mutation))
            .jsonObject.getValue("token").jsonPrimitive
        require(token.isString)
        return CalendarAddress.fromToken(base, token.content)
    }

    suspend fun turnOff(mutation: CalendarMutation? = null) { request(HttpMethod.Delete, "me/calendar", null, mutation) }

    /** A 404 here means that another device turned the link off. Do not mark the payload as sent. */
    suspend fun putDays(collection: String, body: String): Boolean {
        val id = requireNotNull(guid(collection))
        return try {
            request(HttpMethod.Put, "collections/$id/calendar", body, null)
            true
        } catch (e: SyncHttpException) {
            if (e.status != 404) throw e
            false
        }
    }

    companion object {
        fun body(days: List<CalendarDay>) = buildJsonObject { put("days", Json.encodeToJsonElement(days)) }.toString()
    }
}
