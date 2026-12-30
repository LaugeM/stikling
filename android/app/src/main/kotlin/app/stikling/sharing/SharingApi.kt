package app.stikling.sharing

import app.stikling.BuildConfig
import app.stikling.account.AccountConfig
import app.stikling.account.AccountSession
import app.stikling.account.Login
import io.ktor.client.HttpClient
import io.ktor.client.engine.android.Android
import io.ktor.client.request.*
import io.ktor.client.statement.bodyAsText
import io.ktor.http.*
import kotlin.uuid.Uuid
import kotlinx.datetime.TimeZone
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.*

@Serializable
internal data class PageFilter(val kind: String, val value: String?)

@Serializable
internal data class PublicPage(
    val id: String, val url: String, val namedUrl: String?, val name: String?,
    val title: String?, val line: String?, val layout: String, val order: String,
    val showPropagations: Boolean, val showSwap: Boolean, val showWishlist: Boolean,
    val showStories: Boolean, val searchable: Boolean, val language: String, val createdAt: String,
    val swapRequests: Boolean, val swapContact: String?, val filter: PageFilter?,
)

@Serializable
internal data class ShareLink(
    val id: String, val subjectId: String, val subjectType: Int, val url: String,
    val showNotes: Boolean, val name: String?, val line: String?, val leftOutPhotoIds: List<String>,
)

internal class SharingFailure(val status: Int) : Exception()

private val sharingHttp by lazy {
    HttpClient(Android) {
        followRedirects = false
        engine {
            connectTimeout = 15_000
            socketTimeout = 30_000
        }
    }
}

internal fun sharingApi(account: AccountSession, login: Login, collection: String, current: () -> Boolean) =
    SharingApi(sharingHttp, collection, current, { account.accessToken(login) },
        { rejected, retried -> account.unauthorized(login, rejected, retried) })

internal class SharingApi(
    private val http: HttpClient,
    collection: String,
    private val current: () -> Boolean,
    private val token: suspend () -> String?,
    private val unauthorized: suspend (String, Boolean) -> String? = { _, _ -> null },
) {
    private val base = "${AccountConfig.API_BASE}/collections/${Uuid.parse(collection)}/"
    private val json = Json { ignoreUnknownKeys = true }

    private suspend fun call(method: HttpMethod, path: String, data: JsonObject? = null): String? {
        check(current())
        var bearer = checkNotNull(token())
        for (retry in listOf(false, true)) {
            check(current())
            val response = http.request(base + path) {
                this.method = method
                bearerAuth(bearer)
                header("X-Stikling-Android", BuildConfig.VERSION_CODE)
                if (data != null) {
                    contentType(ContentType.Application.Json)
                    setBody(data.toString())
                }
            }
            val body = response.bodyAsText()
            check(current())
            val status = response.status.value
            when {
                status == 401 -> {
                    val next = unauthorized(bearer, retry)
                    if (retry || next == null) throw SharingFailure(status)
                    bearer = next
                }
                method == HttpMethod.Get && path == "public-page" && status == 404 -> return null
                method == HttpMethod.Delete && status == 204 -> return null
                method != HttpMethod.Delete && (status == 200 || method == HttpMethod.Post && status == 201) -> return body
                else -> throw SharingFailure(status)
            }
        }
        error("No response")
    }

    private fun page(data: String, filtered: Boolean) = json.decodeFromString<PublicPage>(data).also {
        require(Uuid.parse(it.id).toString() == it.id)
        require((it.filter != null) == filtered && it.url.startsWith("https://share.stikling.app/"))
        require(it.namedUrl == null || it.namedUrl.startsWith("https://share.stikling.app/@"))
        require(it.layout in listOf("Shelves", "LongPage", "PhotoWall") && it.order in listOf("Newest", "Name"))
        require(it.filter == null || it.filter.kind in listOf("Tag", "Genus", "Swap"))
    }

    suspend fun pages(): List<PublicPage> {
        val whole = call(HttpMethod.Get, "public-page")?.let { page(it, false) }
        val parts = json.parseToJsonElement(call(HttpMethod.Get, "public-page/filtered")!!).jsonArray
        return listOfNotNull(whole) + parts.map { page(it.toString(), true) }
    }

    private fun PublicPage.path() = if (filter == null) "public-page" else "public-page/filtered/${Uuid.parse(id)}"
    private fun JsonObjectBuilder.zone() = put("timeZone", TimeZone.currentSystemDefault().id)

    suspend fun create(filter: PageFilter?, language: String) = page(call(HttpMethod.Post,
        if (filter == null) "public-page" else "public-page/filtered", buildJsonObject {
            zone()
            put("language", language)
            if (filter != null) {
                put("kind", filter.kind)
                put("value", filter.value)
            }
        })!!, filter != null)

    suspend fun save(before: PublicPage, draft: PublicPage): PublicPage {
        check(before in pages())
        val fields = json.encodeToJsonElement(draft).jsonObject
        val body = buildJsonObject {
            zone()
            for (key in listOf("title", "line", "layout", "order", "showPropagations", "showSwap",
                "showWishlist", "showStories", "searchable", "language", "swapRequests")) put(key, fields.getValue(key))
            put("swapContact", draft.swapContact.orEmpty())
        }
        return page(call(HttpMethod.Put, before.path(), body)!!, before.filter != null).also { check(it.id == before.id) }
    }

    suspend fun name(before: PublicPage, name: String?): PublicPage {
        check(before.filter == null && before in pages())
        return page(call(HttpMethod.Put, "public-page/name", buildJsonObject { put("name", name) })!!, false)
            .also { check(it.id == before.id) }
    }

    suspend fun remove(before: PublicPage) {
        check(before in pages())
        call(HttpMethod.Delete, before.path())
    }

    suspend fun rename(data: JsonObject) {
        require(call(HttpMethod.Post, "public-page/filtered/rename-tag", data)!!.toInt() >= 0)
    }

    private fun link(raw: JsonObject): ShareLink {
        val type = when (raw.getValue("subjectType").jsonPrimitive.content) {
            "Plant" -> 0
            "Propagation" -> 1
            else -> error("Unknown subject")
        }
        return json.decodeFromJsonElement<ShareLink>(JsonObject(raw + ("subjectType" to JsonPrimitive(type)))).also {
            require(Uuid.parse(it.id).toString() == it.id)
            require(Uuid.parse(it.subjectId).toString() == it.subjectId)
            require(it.url.startsWith("https://share.stikling.app/"))
        }
    }

    suspend fun link(id: String, propagation: Boolean): ShareLink? {
        val links = json.parseToJsonElement(call(HttpMethod.Get, "shares")!!).jsonArray.map { link(it.jsonObject) }
        return links.filter { it.subjectId == id && it.subjectType == (if (propagation) 1 else 0) }
            .let { if (it.isEmpty()) null else it.single() }
    }

    suspend fun createLink(id: String, propagation: Boolean, notes: Boolean) =
        link(json.parseToJsonElement(call(HttpMethod.Post, "shares", buildJsonObject {
            zone()
            put("subjectType", if (propagation) "Propagation" else "Plant")
            put("subjectId", id)
            put("showNotes", notes)
        })!!).jsonObject).also { check(it.subjectId == id && it.subjectType == (if (propagation) 1 else 0)) }

    suspend fun saveLink(before: ShareLink, draft: ShareLink): ShareLink {
        check(before == link(before.subjectId, before.subjectType == 1))
        return link(json.parseToJsonElement(call(HttpMethod.Put, "shares/${Uuid.parse(before.id)}", buildJsonObject {
            zone()
            put("name", draft.name)
            put("line", draft.line)
            put("showNotes", draft.showNotes)
            put("leftOutPhotoIds", json.encodeToJsonElement(draft.leftOutPhotoIds))
        })!!).jsonObject).also { check(it.id == before.id) }
    }

    suspend fun removeLink(before: ShareLink) {
        call(HttpMethod.Delete, "shares/${Uuid.parse(before.id)}")
    }
}
