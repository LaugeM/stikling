package app.stikling.core.sync

import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.engine.mock.toByteArray
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.test.fail

class HttpSyncServerTest {
    private val base = "https://example.test/api"
    private val id = "550e8400-e29b-41d4-a716-446655440000"
    private val person = "550e8400-e29b-41d4-a716-446655440001"
    private val data = """{ "note": "},\"\\[:", "n":1, "n":2.00, "future":[{"x":"\u00EB"}] }"""
    private val envelope = """{"kind":"plants", "data" : $data, "createdBy":"$person"}"""

    @Test
    fun endpointsUseFreshTokensAndKeepRawValuesInBothDirections() = runTest {
        var calls = 0
        val engine = MockEngine { request ->
            assertEquals("Bearer token${++calls}", request.headers[HttpHeaders.Authorization])
            val url = request.url.toString()
            if (request.method != HttpMethod.Get) {
                assertTrue(request.body.contentType.toString().startsWith("application/json"))
            }
            when (calls) {
                1 -> {
                    assertEquals(HttpMethod.Get, request.method)
                    assertEquals("$base/me", url)
                    respond("""{"personId":"$person","name":"Sam","collections":[
                        {"id":"$id","name":"Home","role":"editor","isOwner":true,"managesPeople":true},
                        {"id":"$person","name":"Office","role":"future","ownerName":"Kim"}
                    ]}""")
                }
                2 -> {
                    assertEquals(HttpMethod.Get, request.method)
                    assertEquals("$base/collections/$id/records?after=9223372036854775806", url)
                    respond("""{"extra":"data","records":[ $envelope, {"data":{},"kind":"files"} ],
                        "next":9223372036854775807,"more":true,"startOver":true}""")
                }
                3 -> {
                    assertEquals(HttpMethod.Post, request.method)
                    assertEquals("$base/collections/$id/records", url)
                    assertEquals(
                        """{"records":[{"kind":"plants","data":$data,"createdBy":null}]}""",
                        request.body.toByteArray().decodeToString(),
                    )
                    respond("""{"newer":[$envelope],"refused":[{"index":0,"reason":"late"}]}""")
                }
                4 -> {
                    assertEquals(HttpMethod.Get, request.method)
                    assertEquals("$base/me/settings", url)
                    respond(data)
                }
                5 -> {
                    assertEquals(HttpMethod.Put, request.method)
                    assertEquals("$base/me/settings", url)
                    assertEquals(data, request.body.toByteArray().decodeToString())
                    respond(data)
                }
                else -> fail("Unexpected request")
            }
        }
        HttpClient(engine).use { client ->
            val api = HttpSyncServer(client, "$base/") { "token${calls + 1}" }
            val me = api.getMe()
            assertEquals(person, me.personId)
            assertEquals("Sam", me.name)
            assertEquals(Membership(id, "Home", CollectionRole.Editor, true, true), me.collections.first())
            assertEquals(Membership(person, "Office", CollectionRole.Viewer, ownerName = "Kim"), me.collections.last())
            val incoming = SyncRecord("plants", data, person)
            assertEquals(
                PullResponse(listOf(incoming, SyncRecord("files", "{}")), Long.MAX_VALUE, true, true),
                api.pull(id, Long.MAX_VALUE - 1),
            )
            assertEquals(
                PushResponse(listOf(incoming), listOf(RefusedRecord(0, "late"))),
                api.push(id, listOf(SyncRecord("plants", data))),
            )
            assertEquals(data, api.getSettings())
            assertEquals(data, api.putSettings(data))
        }
    }

    @Test
    fun onlyTheFirstSettingsPutIsConditional() = runTest {
        val engine = MockEngine {
            if (it.headers[HttpHeaders.IfNoneMatch] == "*") respond("", HttpStatusCode.PreconditionFailed)
            else {
                assertNull(it.headers[HttpHeaders.IfNoneMatch])
                respond(data)
            }
        }
        HttpClient(engine).use { client ->
            val api = HttpSyncServer(client, base) { "token" }
            assertEquals(412, assertFailsWith<SyncHttpException> { api.putSettings(data, first = true) }.status)
            assertEquals(data, api.putSettings(data))
        }
    }

    @Test
    fun onlyNoSettingsAndRefusedSettingsReturnNull() = runTest {
        val engine = MockEngine {
            respond("", if (it.method == HttpMethod.Get) HttpStatusCode.NoContent else HttpStatusCode.BadRequest)
        }
        HttpClient(engine) { expectSuccess = true }.use { client ->
            val api = HttpSyncServer(client, base) { "token" }
            assertNull(api.getSettings())
            assertNull(api.putSettings(data))
            assertEquals(400, assertFailsWith<SyncHttpException> { api.push(id, emptyList()) }.status)
        }
    }

    @Test
    fun noTokenIsUnauthorizedWithoutSendingARequest() = runTest {
        HttpClient(MockEngine { fail("Unexpected request") }).use { client ->
            val api = HttpSyncServer(client, base) { null }
            assertEquals(401, assertFailsWith<SyncHttpException> { api.getMe() }.status)
        }
    }

    @Test
    fun httpErrorsKeepTheirStatusEvenOnARemovedCollectionOrAnOversizedPush() = runTest {
        for (code in listOf(401, 403, 404, 410, 413, 429, 500)) {
            val engine = MockEngine { respond("error", HttpStatusCode.fromValue(code)) }
            HttpClient(engine).use { client ->
                val api = HttpSyncServer(client, base) { "token" }
                assertEquals(code, assertFailsWith<SyncHttpException> { api.getMe() }.status)
                assertEquals(code, assertFailsWith<SyncHttpException> { api.pull(id, 0) }.status)
                assertEquals(code, assertFailsWith<SyncHttpException> { api.push(id, emptyList()) }.status)
                assertEquals(code, assertFailsWith<SyncHttpException> { api.getSettings() }.status)
                assertEquals(code, assertFailsWith<SyncHttpException> { api.putSettings(data) }.status)
            }
        }
    }

    @Test
    fun emptyOrIncompleteSuccessCannotAcknowledgeAChange() = runTest {
        for (body in listOf("", "null", "{}", """{"newer":[]}""")) {
            HttpClient(MockEngine { respond(body) }).use { client ->
                val api = HttpSyncServer(client, base) { "token" }
                assertFailsWith<Exception> { api.push(id, listOf(SyncRecord("plants", data))) }
            }
        }
    }
}
