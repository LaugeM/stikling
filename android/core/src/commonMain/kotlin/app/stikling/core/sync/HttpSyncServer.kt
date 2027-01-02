package app.stikling.core.sync

import app.stikling.core.calendar.CalendarApi
import app.stikling.core.calendar.CalendarMutation
import io.ktor.client.HttpClient
import io.ktor.client.plugins.expectSuccess
import io.ktor.client.request.bearerAuth
import io.ktor.client.request.request
import io.ktor.client.request.setBody
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsBytes
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentType
import io.ktor.http.isSuccess
import kotlin.concurrent.Volatile
import kotlin.random.Random
import kotlinx.coroutines.delay
import kotlinx.io.IOException
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.add
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import kotlinx.serialization.json.putJsonArray

class SyncHttpException(val status: Int) : Exception("The API answered $status.") {
    /** A lost sign-in, or a version of the app the API no longer takes. No other call gets past it. */
    val endsRun: Boolean get() = status == 401 || status == 426
}

/**
 * The caller owns the client and supplies a fresh access token for each request. [pause] and
 * [jitter] are for the waits after a 429 on a photo or file call.
 */
class HttpSyncServer(
    private val client: HttpClient,
    baseUrl: String,
    private val pause: suspend (milliseconds: Long) -> Unit = { delay(it) },
    private val jitter: () -> Long = { Random.nextLong(0, 1000) },
    /** The app's version code, so the API can turn away a version that is too old to sync. */
    private val versionCode: Int? = null,
    /** Receives the rejected token and whether this request has already been retried. */
    private val unauthorized: (suspend (String, Boolean) -> String?)? = null,
    private val accessToken: suspend () -> String?,
) : SyncServer, MediaServer {
    private val base = baseUrl.trimEnd('/')
    val calendar = CalendarApi(base) { method, path, body, mutation ->
        send(method, path, body, ContentType.Application.Json, mutation = mutation).successText()
    }
    val people = PeopleApi { method, path, body -> checkNotNull(request(method, path, body)) }

    /** This run lost the connection, even if the engine continued with another collection. */
    @Volatile
    var unreachable = false
        private set

    /** The API answered that this version of the app is too old to sync. */
    @Volatile
    var tooOld = false
        private set

    override suspend fun getMe(): Me {
        val me = request(HttpMethod.Get, "me")!!.json()
        val collections = me.getValue("collections").jsonArray.map { item ->
            val entry = item.jsonObject
            Membership(
                id = requireNotNull(guid(entry["id"].string)),
                name = requireNotNull(entry["name"].string),
                role = CollectionRole.entries.find { it.name.equals(entry["role"].string, ignoreCase = true) }
                    ?: CollectionRole.Viewer,
                managesPeople = entry["managesPeople"]?.jsonPrimitive?.boolean ?: false,
                isOwner = entry["isOwner"]?.jsonPrimitive?.boolean ?: false,
                ownerName = entry["ownerName"].string,
            )
        }
        return Me(requireNotNull(guid(me["personId"].string)), collections, me["name"].string)
    }

    override suspend fun pull(collectionId: String, after: Long): PullResponse {
        val body = request(HttpMethod.Get, "collections/$collectionId/records?after=$after")!!
        val page = body.json()
        return PullResponse(
            page.records(body, "records"),
            page.getValue("next").jsonPrimitive.long,
            page.getValue("more").jsonPrimitive.boolean,
            page["startOver"]?.jsonPrimitive?.boolean ?: false,
        )
    }

    override suspend fun push(collectionId: String, records: List<SyncRecord>): PushResponse {
        val payload = records.joinToString(",", """{"records":[""", "]}") {
            require(wireJson.parseToJsonElement(it.data) is JsonObject)
            """{"kind":${JsonPrimitive(it.kind)},"data":${it.data},"createdBy":${JsonPrimitive(it.createdBy)}}"""
        }
        val body = request(HttpMethod.Post, "collections/$collectionId/records", payload)!!
        val response = body.json()
        val refused = response.getValue("refused").jsonArray.map {
            RefusedRecord(it.jsonObject.getValue("index").jsonPrimitive.int, requireNotNull(it.jsonObject["reason"].string))
        }
        return PushResponse(response.records(body, "newer"), refused)
    }

    override suspend fun getSettings() = request(HttpMethod.Get, "me/settings", nullableStatus = HttpStatusCode.NoContent)
        ?.also { require(wireJson.parseToJsonElement(it) is JsonObject) }

    override suspend fun putSettings(settings: String, first: Boolean) =
        request(HttpMethod.Put, "me/settings", settings, HttpStatusCode.BadRequest, first)
            ?.also { require(wireJson.parseToJsonElement(it) is JsonObject) }

    override suspend fun storedPhotos(collectionId: String, ids: List<String>): List<StoredPhoto> =
        stored(collectionId, "photos", ids).map {
            val photo = it.jsonObject
            StoredPhoto(
                requireNotNull(guid(photo["id"].string)),
                photo.getValue("full").jsonPrimitive.boolean,
                photo.getValue("thumbnail").jsonPrimitive.boolean,
            )
        }

    override suspend fun uploadPhoto(
        collectionId: String,
        photoId: String,
        size: PhotoSize,
        bytes: ByteArray,
    ): UploadOutcome {
        val type = PhotoRules.formatOf(bytes)?.contentType ?: "image/jpeg"
        return outcome(put(photoPath(collectionId, photoId, size), bytes, type).status.value)
    }

    override suspend fun downloadPhoto(collectionId: String, photoId: String, size: PhotoSize): ByteArray? =
        download(photoPath(collectionId, photoId, size))

    override suspend fun storedFiles(collectionId: String, ids: List<String>): List<String> =
        stored(collectionId, "files", ids).map { requireNotNull(guid(it.string)) }

    override suspend fun uploadFile(collectionId: String, fileId: String, bytes: ByteArray): UploadOutcome {
        val type = FileRules.formatOf(bytes)?.contentType ?: "application/octet-stream"
        val status = put(filePath(collectionId, fileId), bytes, type).status.value
        // The files endpoint also answers 400 to bytes it will never take.
        return if (status == 400) UploadOutcome.Refused else outcome(status)
    }

    override suspend fun downloadFile(collectionId: String, fileId: String): ByteArray? =
        download(filePath(collectionId, fileId))

    override suspend fun photoUsage(collectionId: String): PhotoUsage {
        val usage = mediaRequest(HttpMethod.Get, "collections/$collectionId/photos/usage").successText().json()
        return PhotoUsage(
            usage.getValue("usedBytes").jsonPrimitive.long,
            usage.getValue("limitBytes").jsonPrimitive.long,
        )
    }

    private fun photoPath(collectionId: String, photoId: String, size: PhotoSize) =
        "collections/$collectionId/photos/$photoId/${size.pathName()}"

    private fun filePath(collectionId: String, fileId: String) = "collections/$collectionId/files/$fileId"

    private suspend fun stored(collectionId: String, list: String, ids: List<String>) = mediaRequest(
        HttpMethod.Post,
        "collections/$collectionId/$list/stored",
        buildJsonObject { putJsonArray("ids") { ids.forEach { add(it) } } }.toString(),
        ContentType.Application.Json,
    ).successText().json().getValue(list).jsonArray

    private suspend fun put(path: String, bytes: ByteArray, type: String) =
        mediaRequest(HttpMethod.Put, path, bytes, ContentType.parse(type))

    private fun outcome(status: Int): UploadOutcome = when (status) {
        in 200..299 -> UploadOutcome.Uploaded
        404 -> UploadOutcome.NotYet
        410 -> UploadOutcome.Gone
        403 -> UploadOutcome.Forbidden
        507 -> UploadOutcome.Full
        413, 415 -> UploadOutcome.Refused
        else -> throw SyncHttpException(status)
    }

    private suspend fun download(path: String): ByteArray? {
        val response = mediaRequest(HttpMethod.Get, path)
        return when (response.status) {
            HttpStatusCode.OK -> response.bodyAsBytes()
            HttpStatusCode.NotFound -> null
            else -> throw SyncHttpException(response.status.value)
        }
    }

    private suspend fun request(
        verb: HttpMethod,
        path: String,
        body: String? = null,
        nullableStatus: HttpStatusCode? = null,
        first: Boolean = false,
    ): String? {
        val response = send(verb, path, body, ContentType.Application.Json, first)
        if (response.status == nullableStatus) return null
        return response.successText()
    }

    // A first sync with a lot of photos can go past what the server takes from one account at
    // once. It answers 429, and the call is made again after a pause, as StiklingApi does.
    private suspend fun mediaRequest(
        verb: HttpMethod,
        path: String,
        body: Any? = null,
        type: ContentType? = null,
    ): HttpResponse {
        var response = send(verb, path, body, type)
        var tries = 1
        while (response.status == HttpStatusCode.TooManyRequests && tries <= TOO_MANY_RETRIES) {
            pause(waitFor(tries, response.headers[HttpHeaders.RetryAfter]))
            response = send(verb, path, body, type)
            tries++
        }
        return response
    }

    // The server's Retry-After when it sent one, else a wait that doubles each try. Both are
    // capped, with a little jitter so devices don't all try again at the same moment.
    private fun waitFor(tries: Int, retryAfter: String?): Long {
        val seconds = retryAfter?.toLongOrNull()?.takeIf { it > 0 }
        val wait = seconds?.let { it.coerceAtMost(TOO_MANY_MAX_WAIT / 1000) * 1000 }
            ?: (TOO_MANY_WAIT shl (tries - 1))
        return wait.coerceAtMost(TOO_MANY_MAX_WAIT) + jitter()
    }

    private suspend fun send(
        verb: HttpMethod, path: String, body: Any?, type: ContentType?, first: Boolean = false,
        mutation: CalendarMutation? = null,
    ): HttpResponse = try {
        authenticated(verb, path, body, type, first, mutation)
    } catch (e: IOException) {
        unreachable = true
        throw e
    }

    private suspend fun authenticated(
        verb: HttpMethod, path: String, body: Any?, type: ContentType?, first: Boolean, mutation: CalendarMutation?,
    ): HttpResponse {
        suspend fun attempt(token: String): HttpResponse {
            mutation?.beforeSend() // authentication finished; persist before handing the mutation to HTTP
            return sendWith(token, verb, path, body, type, first).also { mutation?.received(it.status.value) }
        }
        val token = accessToken() ?: throw SyncHttpException(401)
        val response = attempt(token)
        if (response.status != HttpStatusCode.Unauthorized || unauthorized == null) return response
        val fresh = unauthorized(token, false) ?: return response
        val second = attempt(fresh)
        if (second.status == HttpStatusCode.Unauthorized) {
            val _ = unauthorized(fresh, true)
        }
        return second
    }

    private suspend fun sendWith(token: String, verb: HttpMethod, path: String, body: Any?, type: ContentType?, first: Boolean) =
        client.request("$base/$path") {
            method = verb
            expectSuccess = false
            bearerAuth(token)
            versionCode?.let { headers.append("X-Stikling-Android", it.toString()) }
            if (first) headers.append(HttpHeaders.IfNoneMatch, "*")
            if (body != null) {
                type?.let { contentType(it) }
                setBody(body)
            }
        }.also { if (it.status == HttpStatusCode.UpgradeRequired) tooOld = true }

    private suspend fun HttpResponse.successText(): String {
        if (!status.isSuccess()) throw SyncHttpException(status.value)
        return bodyAsText().trim()
    }

    private fun String.json() = wireJson.parseToJsonElement(this).jsonObject

    private fun JsonObject.records(body: String, name: String): List<SyncRecord> {
        val entries = getValue(name).jsonArray
        val raw = body.field(name).parts()
        require(entries.size == raw.size)
        return entries.mapIndexed { index, item ->
            val record = item.jsonObject
            val creator = record["createdBy"].string?.let { requireNotNull(guid(it)) }
            SyncRecord(requireNotNull(record["kind"].string), raw[index].field("data"), creator)
        }
    }

    private companion object {
        const val TOO_MANY_RETRIES = 6
        const val TOO_MANY_WAIT = 10_000L
        const val TOO_MANY_MAX_WAIT = 60_000L
    }
}

// The response has already been validated by wireJson. JsonElement alone loses spacing,
// escapes and repeated keys. Slice the original data value out of each record envelope.
private fun String.field(name: String): String {
    val fields = parts()
    for (index in fields.indices.reversed() step 2) {
        if (wireJson.decodeFromString<String>(fields[index - 1]) == name) return fields[index]
    }
    error("Missing $name in sync response.")
}

private fun String.parts(): List<String> {
    val parts = mutableListOf<String>()
    var depth = 0
    var quoted = false
    var start = 1
    var i = start
    while (i < lastIndex) {
        when (this[i]) {
            '\\' -> if (quoted) i++
            '"' -> quoted = !quoted
            '{', '[' -> if (!quoted) depth++
            '}', ']' -> if (!quoted) depth--
            ':', ',' -> if (!quoted && depth == 0) {
                parts.add(substring(start, i).trim())
                start = i + 1
            }
        }
        i++
    }
    val last = substring(start, lastIndex).trim()
    if (last.isNotEmpty()) parts.add(last)
    return parts
}
