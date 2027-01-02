package app.stikling.core.sync

import io.ktor.client.HttpClient
import io.ktor.client.request.accept
import io.ktor.client.request.bearerAuth
import io.ktor.client.request.header
import io.ktor.client.request.prepareGet
import io.ktor.client.request.preparePost
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsChannel
import io.ktor.http.ContentType
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentLength
import io.ktor.http.contentType
import io.ktor.utils.io.readAvailable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.serialization.json.*

/** The ZIP always comes from the signed-in person's export, never from their open collection.
 * The caller supplies the app's two trusted origins and a client that does not follow redirects. */
class AccountDataExport(
    private val http: HttpClient,
    private val api: String,
    private val issuer: String,
    private val versionCode: Int,
    private val token: suspend () -> String?,
    private val unauthorized: suspend (String, Boolean) -> String?,
) {
    suspend fun writeTo(write: (bytes: ByteArray, count: Int) -> Unit) {
        var bearer = checkNotNull(token())
        val profile = http.prepareGet("${issuer.trimEnd('/')}/oauth/userinfo") {
            bearerAuth(bearer)
            accept(ContentType.Application.Json)
        }.execute { response ->
            // A refusal from the sign-in service isn't a refusal from the Stikling API:
            // never end the person's sign-in because this profile could not be read.
            check(response.status == HttpStatusCode.OK)
            val limit = 64 * 1024
            val bytes = ByteArray(limit + 1)
            var size = 0
            val source = response.bodyAsChannel()
            while (size <= limit) {
                val n = source.readAvailable(bytes, size, bytes.size - size)
                if (n < 0) break
                size += n
            }
            source.closedCause?.let { throw it }
            check(size <= limit)
            exportProfile(Json.parseToJsonElement(bytes.decodeToString(0, size)).jsonObject)
        }
        val payload = buildJsonObject { put("account", profile) }.toString()
        check(payload.encodeToByteArray().size <= 64 * 1024)
        // Asked for again, since the person can have signed out while the profile was read
        bearer = checkNotNull(token())
        for (retried in listOf(false, true)) {
            val rejected = http.preparePost("${api.trimEnd('/')}/me/export") {
                bearerAuth(bearer)
                header("X-Stikling-Android", versionCode)
                accept(ContentType("application", "zip"))
                contentType(ContentType.Application.Json)
                setBody(payload)
            }.execute { response ->
                if (response.status == HttpStatusCode.Unauthorized) return@execute true
                // In particular, do not accept a partial-content response or a sign-in HTML page.
                check(response.status == HttpStatusCode.OK && response.contentType()?.match(ContentType("application", "zip")) == true)
                val source = response.bodyAsChannel()
                val buffer = ByteArray(64 * 1024)
                val archive = ExportZipEnd()
                while (true) {
                    currentCoroutineContext().ensureActive()
                    val n = source.readAvailable(buffer, 0, buffer.size)
                    if (n < 0) break
                    if (n > 0) {
                        archive.add(buffer, n)
                        write(buffer, n)
                    }
                }
                source.closedCause?.let { throw it }
                archive.requireComplete(response.contentLength())
                false
            }
            if (!rejected) return
            val next = unauthorized(bearer, retried)
            check(!retried && next != null)
            bearer = next
        }
    }
}

/** Only the fields the sign-in service grants through openid, profile and email enter account.json.
 * Never forward a token, provider metadata, or unrecognised fields. */
private fun exportProfile(user: JsonObject): JsonObject = buildJsonObject {
    fun text(key: String) = (user[key] as? JsonPrimitive)?.takeIf { it.isString }?.content
    put("id", checkNotNull(text("sub") ?: text("user_id")))
    for ((source, key) in listOf("given_name" to "firstName", "family_name" to "lastName",
        "name" to "name", "preferred_username" to "username", "picture" to "imageUrl")) {
        text(source)?.let { put(key, it) }
    }
    text("email")?.let { email ->
        put("primaryEmailAddress", email)
        putJsonArray("emailAddresses") {
            add(buildJsonObject {
                put("emailAddress", email)
                (user["email_verified"] as? JsonPrimitive)?.booleanOrNull?.let { put("verified", it) }
            })
        }
    }
}

/** A clean EOF (or even a ZIP signature) can be the end of an attachment inside the ZIP.
 * Check the directory against absolute positions in this stream. ExportEndpoints uses a single
 * disk, no comment and, for large exports, the fixed ZipArchive ZIP64 record without extensions.
 * PKWARE APPNOTE 4.3.14–16: 56-byte ZIP64 end, 20-byte locator, 22-byte ordinary end. */
private class ExportZipEnd {
    private var size = 0L
    private val first = ByteArray(4)
    private val end = ByteArray(56 + 20 + 22)

    fun add(bytes: ByteArray, count: Int) {
        if (size < first.size) bytes.copyInto(first, size.toInt(), 0, minOf(count, first.size - size.toInt()))
        if (count < end.size) {
            end.copyInto(end, 0, count, end.size)
            bytes.copyInto(end, end.size - count, 0, count)
        } else bytes.copyInto(end, 0, count - end.size, count)
        size += count
    }

    private fun little(at: Int, bytes: Int): Long {
        var value = 0L
        for (i in at + bytes - 1 downTo at) value = (value shl 8) or (end[i].toLong() and 255)
        return value
    }

    private fun coversDirectory(start: Long, length: Long, entries: Long, next: Long): Boolean =
        start in 4L..next && length == next - start && entries in 1L..(length / 46)

    fun requireComplete(length: Long?) {
        val e = end.size - 22
        check((length == null || length == size) && first.contentEquals(byteArrayOf(0x50, 0x4b, 3, 4)) &&
            little(e, 4) == 0x06054b50L && little(e + 4, 4) == 0L && little(e + 20, 2) == 0L)
        val count = little(e + 10, 2)
        val dirSize = little(e + 12, 4)
        val dirStart = little(e + 16, 4)
        check(little(e + 8, 2) == count)
        if (coversDirectory(dirStart, dirSize, count, size - 22)) return

        // Larger ZIPs put the true positions or entry count in the two records just before the end.
        val next = size - end.size
        val count64 = little(32, 8)
        val size64 = little(40, 8)
        val start64 = little(48, 8)
        check(next >= 0 && little(0, 4) == 0x06064b50L && little(4, 8) == 44L && little(16, 8) == 0L &&
            little(24, 8) == count64 && coversDirectory(start64, size64, count64, next) &&
            little(56, 4) == 0x07064b50L && little(60, 4) == 0L && little(64, 8) == next && little(72, 4) == 1L &&
            (count == 0xffffL || count == count64) && (dirSize == 0xffffffffL || dirSize == size64) &&
            (dirStart == 0xffffffffL || dirStart == start64))
    }
}
