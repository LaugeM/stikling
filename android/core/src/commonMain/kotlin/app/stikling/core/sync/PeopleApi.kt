package app.stikling.core.sync

import io.ktor.http.HttpMethod
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

data class CollectionMember(
    val id: String, val name: String?, val role: CollectionRole, val manages: Boolean, val owner: Boolean,
) {
    val canManage get() = owner || role == CollectionRole.Editor && manages

    fun canChange(target: CollectionMember) = id != target.id && !target.owner &&
        (owner || canManage && target.role != CollectionRole.Editor)
}

data class CollectionPeople(val name: String, val members: List<CollectionMember>)

// No generated toString or serialization. Only the people screen holds these links.
class OpenInvite(
    val id: String, val token: String?, val role: CollectionRole, val manages: Boolean,
    val forName: String?, val by: String?, val expires: String,
)

private fun JsonObject.readId(key: String) = requireNotNull(guid(this[key].string))
private fun JsonObject.flag(key: String) = getValue(key).jsonPrimitive.boolean
private fun JsonObject.role() = CollectionRole.entries.find { it.name.equals(this["role"].string, ignoreCase = true) } ?: CollectionRole.Viewer
private fun collection(id: String) = "collections/${requireNotNull(guid(id))}"

private fun choice(role: CollectionRole, manages: Boolean, forName: String? = null) = buildJsonObject {
    require(!manages || role == CollectionRole.Editor)
    put("role", JsonPrimitive(role.name.lowercase()))
    put("managesPeople", JsonPrimitive(manages))
    if (!forName.isNullOrBlank()) put("forName", JsonPrimitive(forName.trim()))
}.toString()

/** Uses the same session, refresh and version checks as sync. No membership change writes local records. */
class PeopleApi internal constructor(private val request: suspend (HttpMethod, String, String?) -> String) {
    suspend fun people(id: String): CollectionPeople {
        val result = wireJson.parseToJsonElement(request(HttpMethod.Get, collection(id), null)).jsonObject
        require(result.readId("id") == id)
        return CollectionPeople(requireNotNull(result["name"].string), result.getValue("members").jsonArray.map {
            with(it.jsonObject) {
                CollectionMember(readId("personId"), this["name"].string, role(), flag("managesPeople"), flag("isOwner"))
            }
        })
    }

    suspend fun invites(id: String): List<OpenInvite> {
        val result = request(HttpMethod.Get, "${collection(id)}/invites", null)
        return wireJson.parseToJsonElement(result).jsonArray.map { it.jsonObject.openInvite() }
    }

    private fun JsonObject.openInvite() = OpenInvite(
        readId("id"), this["token"].string, role(), flag("managesPeople"),
        this["forName"].string, this["createdByName"].string, requireNotNull(this["expiresAt"].string),
    )

    suspend fun rename(id: String, name: String) {
        request(HttpMethod.Put, "${collection(id)}/name", nameBody(name))
    }

    suspend fun setName(name: String) {
        request(HttpMethod.Put, "me/name", nameBody(name))
    }

    private fun nameBody(name: String) = buildJsonObject { put("name", JsonPrimitive(name.trim())) }.toString()

    suspend fun change(id: String, person: String, role: CollectionRole, manages: Boolean) {
        request(HttpMethod.Put, "${collection(id)}/members/${requireNotNull(guid(person))}", choice(role, manages))
    }

    suspend fun remove(id: String, person: String) {
        request(HttpMethod.Delete, "${collection(id)}/members/${requireNotNull(guid(person))}", null)
    }

    suspend fun handOver(id: String, person: String) {
        val body = buildJsonObject { put("personId", JsonPrimitive(requireNotNull(guid(person)))) }
        request(HttpMethod.Put, "${collection(id)}/owner", body.toString())
    }

    suspend fun leave(id: String) {
        request(HttpMethod.Post, "${collection(id)}/leave", null)
    }

    suspend fun invite(id: String, role: CollectionRole, manages: Boolean, forName: String?): OpenInvite {
        val result = request(HttpMethod.Post, "${collection(id)}/invites", choice(role, manages, forName))
        return wireJson.parseToJsonElement(result).jsonObject.openInvite()
    }

    suspend fun withdraw(id: String, invite: String) {
        request(HttpMethod.Delete, "${collection(id)}/invites/${requireNotNull(guid(invite))}", null)
    }
}
