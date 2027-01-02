package app.stikling.account

import app.stikling.core.sync.Membership
import app.stikling.core.sync.collectionLabel
import org.json.JSONArray
import org.json.JSONObject

/** What the device keeps of a sign-in. Only [EncryptedTokenStore] writes it to disk. */
internal class StoredAccount(
    val accessToken: String,
    /** Wall-clock time in milliseconds, worked out from `expires_in` when the token arrived. */
    val accessExpiresAt: Long,
    val refreshToken: String,
    val name: String?,
    val email: String?,
    val personId: String? = null,
    /** Set after this sign-in has dealt with the signed-out records. */
    val mainCollectionId: String? = null,
    /** The collections the person has asked to leave, and when, until the server has said how it went. */
    val leaving: Map<String, Long> = emptyMap(),
    /** Durable only for this sign-in and the named destination. Cleared by a fresh sign-in. */
    val phoneCopies: List<PhoneCopyAnswer> = emptyList(),
) {
    fun copy(
        accessToken: String = this.accessToken,
        accessExpiresAt: Long = this.accessExpiresAt,
        refreshToken: String = this.refreshToken,
        name: String? = this.name,
        email: String? = this.email,
        personId: String? = this.personId,
        mainCollectionId: String? = this.mainCollectionId,
        leaving: Map<String, Long> = this.leaving,
        phoneCopies: List<PhoneCopyAnswer> = this.phoneCopies,
    ) = StoredAccount(accessToken, accessExpiresAt, refreshToken, name, email, personId, mainCollectionId, leaving, phoneCopies)

    fun toJson(): String = JSONObject()
        .put(VERSION, 1)
        .put(ACCESS, accessToken)
        .put(EXPIRES, accessExpiresAt)
        .put(REFRESH, refreshToken)
        .putOpt(NAME, name)
        .putOpt(EMAIL, email)
        .putOpt(PERSON, personId)
        .putOpt(MAIN, mainCollectionId)
        .putOpt(PHONE_COPY, phoneCopies.takeIf { it.isNotEmpty() }?.let { answers ->
            JSONArray(answers.map {
                JSONObject().put("person", it.person).put("collection", it.collection).put("combine", it.combine)
                    .putOpt("label", it.label).putOpt("owner", it.owner)
            })
        })
        .putOpt(LEAVING, leaving.takeIf { it.isNotEmpty() }?.let { JSONObject(it) })
        .toString()

    // Keeps the tokens and the address out of logs and test failures.
    override fun toString() = "StoredAccount(expiresAt=$accessExpiresAt)"

    companion object {
        private const val VERSION = "v"
        private const val ACCESS = "access"
        private const val EXPIRES = "expiresAt"
        private const val REFRESH = "refresh"
        private const val NAME = "name"
        private const val MAIN = "mainCollectionId"
        private const val PHONE_COPY = "phoneCopy"
        private const val LEAVING = "leaving"
        private const val PERSON = "personId"
        private const val EMAIL = "email"

        fun fromJson(json: String): StoredAccount {
            val o = JSONObject(json)
            require(o.getInt(VERSION) == 1)
            return StoredAccount(
                accessToken = o.getString(ACCESS),
                accessExpiresAt = o.getLong(EXPIRES),
                refreshToken = o.getString(REFRESH),
                name = o.optString(NAME).ifEmpty { null },
                email = o.optString(EMAIL).ifEmpty { null },
                personId = o.optString(PERSON).ifEmpty { null },
                mainCollectionId = o.optString(MAIN).ifEmpty { null },
                leaving = o.optJSONObject(LEAVING)?.let { left ->
                    left.keys().asSequence().associateWith { left.getLong(it) }
                }.orEmpty(),
                phoneCopies = o.optJSONArray(PHONE_COPY)?.let { answers ->
                    (0 until answers.length()).mapNotNull { i ->
                        val entry = answers.optJSONObject(i) ?: return@mapNotNull null
                        val person = entry.opt("person") as? String
                        val collection = entry.opt("collection") as? String
                        val combine = entry.opt("combine") as? Boolean
                        if (person.isNullOrBlank() || collection.isNullOrBlank() || combine == null) null
                        else PhoneCopyAnswer(person, collection, combine, entry.opt("label") as? String, entry.opt("owner") as? Boolean)
                    }
                }.orEmpty(),
            )
        }
    }
}

internal data class PhoneCopyAnswer(
    val person: String, val collection: String, val combine: Boolean, val label: String? = null, val owner: Boolean? = null,
) {
    companion object {
        // The same semantic label as the UI, including the other owner's name for a default collection.
        fun forMember(person: String, member: Membership, combine: Boolean): PhoneCopyAnswer {
            val text = collectionLabel(member.name, member.isOwner, member.ownerName)
            return if (combine) PhoneCopyAnswer(person, member.id, true, "${text.kind.name}:${text.text}", member.isOwner)
            else PhoneCopyAnswer(person, member.id, false)
        }
    }
}
