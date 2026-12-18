package app.stikling.livesync

import app.stikling.core.sync.HttpSyncServer
import io.ktor.client.HttpClient
import io.ktor.client.engine.java.Java
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.plugins.api.createClientPlugin
import io.ktor.client.request.bearerAuth
import io.ktor.client.request.get
import io.ktor.client.request.request
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpMethod
import io.ktor.http.contentType
import io.ktor.http.isSuccess
import java.io.File
import java.util.Base64
import java.util.UUID
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec
import kotlin.test.fail
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put

/** The API named by -Pstikling.live, running in Development, where it takes test people's tokens. */
internal object LiveApi {
    val baseUrl: String = requireNotNull(System.getProperty("stikling.live")).trimEnd('/')

    // Read from the API's own settings, so the key is never copied into this code.
    private val signingKey: ByteArray by lazy {
        val settings = Json.parseToJsonElement(File(System.getProperty("stikling.settings")).readText()).jsonObject
        val key = settings.getValue("TestSignIn").jsonObject.getValue("SigningKey").jsonPrimitive.content
        Base64.getDecoder().decode(key)
    }

    fun client(paths: MutableList<String>? = null) = HttpClient(Java) {
        install(HttpTimeout) { requestTimeoutMillis = 60_000 }
        if (paths != null) {
            install(createClientPlugin("RecordPaths") { onRequest { request, _ -> paths += request.url.buildString() } })
        }
    }

    /** Fails, never skips, when there is no API to test against. */
    suspend fun requireRunning() {
        val problem = client().use { client ->
            try {
                val response = client.get("$baseUrl/health/live")
                if (response.status.isSuccess()) null else "it answered ${response.status}"
            } catch (e: Exception) {
                e.toString()
            }
        }
        if (problem != null) {
            fail("The API at $baseUrl can't be reached ($problem). Run `docker compose up --build` from the repo root first.")
        }
    }

    /** A token like the one the web app's test sign-in makes, good for a few minutes. */
    fun testToken(subject: String): String {
        val encoder = Base64.getUrlEncoder().withoutPadding()
        fun encode(text: String) = encoder.encodeToString(text.toByteArray())
        val now = System.currentTimeMillis() / 1000
        val claims = buildJsonObject {
            put("iss", "stikling-test-sign-in")
            put("sub", subject)
            // AppOrigins in appsettings.Development.json takes localhost with a port.
            put("azp", "http://localhost:5170")
            put("iat", now)
            put("nbf", now)
            put("exp", now + 300)
        }
        val signed = encode("""{"alg":"HS256","typ":"JWT"}""") + "." + encode(claims.toString())
        val mac = Mac.getInstance("HmacSHA256").apply { init(SecretKeySpec(signingKey, "HmacSHA256")) }
        return signed + "." + encoder.encodeToString(mac.doFinal(signed.toByteArray()))
    }
}

/** A test person that no earlier run has used, so old data in the database never gets in the way. */
internal class Person : AutoCloseable {
    private val subject = "test_" + UUID.randomUUID().toString().replace("-", "")

    /** The address of every request made for this person. */
    val requests: MutableList<String> = java.util.concurrent.CopyOnWriteArrayList()
    val client = LiveApi.client(requests)
    private val server = HttpSyncServer(client, LiveApi.baseUrl) { token() }

    fun token(): String = LiveApi.testToken(subject)

    override fun close() = client.close()

    suspend fun me() = server.getMe()

    suspend fun personId(): String = me().personId

    /** The collection the API makes for a new person. */
    suspend fun ownCollection(): String = me().collections.single { it.isOwner }.id

    suspend fun setName(name: String) {
        send(HttpMethod.Put, "me/name", buildJsonObject { put("name", name) })
    }

    suspend fun inviteHelper(collectionId: String): String {
        val body = buildJsonObject {
            put("role", "Helper")
            put("managesPeople", false)
        }
        return Json.parseToJsonElement(send(HttpMethod.Post, "collections/$collectionId/invites", body))
            .jsonObject.getValue("token").jsonPrimitive.content
    }

    suspend fun accept(invite: String) {
        send(HttpMethod.Post, "invites/$invite/accept")
    }

    suspend fun removeMember(collectionId: String, personId: String) {
        send(HttpMethod.Delete, "collections/$collectionId/members/$personId")
    }

    /** The answer to a pull from the start, as the text the API wrote. */
    suspend fun serverPage(collectionId: String): String = send(HttpMethod.Get, "collections/$collectionId/records?after=0")

    /** The record the server has, or null. The tests here never fill a page. */
    suspend fun serverRecord(collectionId: String, kind: String, id: String): JsonObject? =
        Json.parseToJsonElement(serverPage(collectionId)).jsonObject.getValue("records").jsonArray
            .map { it.jsonObject }
            .filter { it.getValue("kind").jsonPrimitive.content == kind }
            .map { it.getValue("data").jsonObject }
            .singleOrNull { it.getValue("id").jsonPrimitive.content == id }

    private suspend fun send(verb: HttpMethod, path: String, body: JsonObject? = null): String {
        val response = client.request("${LiveApi.baseUrl}/$path") {
            method = verb
            bearerAuth(token())
            if (body != null) {
                contentType(ContentType.Application.Json)
                setBody(body.toString())
            }
        }
        val text = response.bodyAsText()
        if (!response.status.isSuccess()) fail("$verb $path answered ${response.status}: $text")
        return text
    }
}
