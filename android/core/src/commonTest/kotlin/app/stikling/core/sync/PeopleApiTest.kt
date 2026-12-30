package app.stikling.core.sync

import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.engine.mock.toByteArray
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import kotlinx.coroutines.test.runTest
import kotlin.test.*

class PeopleApiTest {
    private val id = "550e8400-e29b-41d4-a716-446655440000"
    private val other = "550e8400-e29b-41d4-a716-446655440001"

    @Test
    fun onlyOwnersCanChangeEditorsAndNobodyCanChangeTheOwnerOrThemselves() {
        val owner = CollectionMember(id, null, CollectionRole.Editor, true, true)
        val manager = owner.copy(owner = false)
        val editor = manager.copy(manages = false)
        val helper = editor.copy(role = CollectionRole.Helper)
        val viewer = helper.copy(role = CollectionRole.Viewer)
        for (caller in listOf(owner, manager, editor, helper, viewer)) {
            assertFalse(caller.canChange(caller))
            assertFalse(caller.canChange(owner.copy(id = other)))
            assertEquals(caller.owner, caller.canChange(editor.copy(id = other)))
            assertEquals(caller == manager || caller == owner, caller.canChange(helper.copy(id = other)))
            assertEquals(caller == manager || caller == owner, caller.canChange(viewer.copy(id = other)))
        }
    }

    @Test
    fun requestsShareTheAccountAndVersionAndKeepHiddenLinksHidden() = runTest {
        val calls = mutableListOf<String>()
        val path = "/collections/$id"
        val client = HttpClient(MockEngine { request ->
            assertEquals("Bearer current", request.headers[HttpHeaders.Authorization])
            assertEquals("7", request.headers["X-Stikling-Android"])
            val call = "${request.method.value} ${request.url.encodedPath}"
            calls += call
            when (call) {
                "GET $path" -> respond("""{"id":"$id","name":"Home","members":[{"personId":"$other","role":"helper","isOwner":false,"managesPeople":false}]}""")
                "GET $path/invites" -> respond("""[{"id":"$other","role":"editor","managesPeople":true,"expiresAt":"2027-01-01T00:00:00Z","token":null}]""")
                "POST $path/invites" -> {
                    assertEquals("""{"role":"helper","managesPeople":false,"forName":"Pat"}""", request.body.toByteArray().decodeToString())
                    respond("""{"id":"$other","role":"helper","managesPeople":false,"expiresAt":"2027-01-01T00:00:00Z","token":"private"}""", HttpStatusCode.Created)
                }
                "POST $path/leave" -> respond("", HttpStatusCode.Conflict)
                else -> respond("", HttpStatusCode.NoContent)
            }
        })
        val api = HttpSyncServer(client, "https://example.test", versionCode = 7) { "current" }.people
        assertEquals(CollectionRole.Helper, api.people(id).members.single().role)
        assertNull(api.invites(id).single().token)
        val made = api.invite(id, CollectionRole.Helper, false, " Pat ")
        assertEquals("private", made.token)
        assertFalse(made.toString().contains("private"))
        api.withdraw(id, other)
        api.change(id, other, CollectionRole.Editor, true)
        api.remove(id, other)
        api.handOver(id, other)
        api.rename(id, "Home")
        api.setName("Sam")
        assertFailsWith<IllegalArgumentException> { api.invite(id, CollectionRole.Viewer, true, null) }
        assertEquals(409, assertFailsWith<SyncHttpException> { api.leave(id) }.status)
        assertEquals(listOf("GET $path", "GET $path/invites", "POST $path/invites", "DELETE $path/invites/$other",
            "PUT $path/members/$other", "DELETE $path/members/$other", "PUT $path/owner", "PUT $path/name",
            "PUT /me/name", "POST $path/leave"), calls)
        client.close()
    }
}
