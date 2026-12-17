package app.stikling.core.sync

import io.ktor.client.HttpClient
import io.ktor.client.plugins.expectSuccess
import io.ktor.client.request.bearerAuth
import io.ktor.client.request.request
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentType
import io.ktor.http.isSuccess
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long

class SyncHttpException(val status: Int) : Exception("The API answered $status.")

/** The caller owns the client and supplies a fresh access token for each request. */
class HttpSyncServer(
    private val client: HttpClient,
    baseUrl: String,
    private val accessToken: suspend () -> String?,
) : SyncServer {
    private val base = baseUrl.trimEnd('/')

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

    override suspend fun putSettings(settings: String) =
        request(HttpMethod.Put, "me/settings", settings, HttpStatusCode.BadRequest)
            ?.also { require(wireJson.parseToJsonElement(it) is JsonObject) }

    private suspend fun request(
        verb: HttpMethod,
        path: String,
        body: String? = null,
        nullableStatus: HttpStatusCode? = null,
    ): String? {
        val token = accessToken() ?: throw SyncHttpException(401)
        val response = client.request("$base/$path") {
            method = verb
            expectSuccess = false
            bearerAuth(token)
            if (body != null) {
                contentType(ContentType.Application.Json)
                setBody(body)
            }
        }
        if (response.status == nullableStatus) return null
        if (!response.status.isSuccess()) throw SyncHttpException(response.status.value)
        return response.bodyAsText().trim()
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
