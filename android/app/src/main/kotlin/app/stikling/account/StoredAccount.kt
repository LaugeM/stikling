package app.stikling.account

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
    ) = StoredAccount(accessToken, accessExpiresAt, refreshToken, name, email, personId, mainCollectionId, leaving)

    fun toJson(): String = JSONObject()
        .put(VERSION, 1)
        .put(ACCESS, accessToken)
        .put(EXPIRES, accessExpiresAt)
        .put(REFRESH, refreshToken)
        .putOpt(NAME, name)
        .putOpt(EMAIL, email)
        .putOpt(PERSON, personId)
        .putOpt(MAIN, mainCollectionId)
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
            )
        }
    }
}
