package app.stikling.account

import android.content.Intent
import java.io.IOException
import java.util.Base64

internal class FakeTokenStore(var saved: StoredAccount? = null) : TokenStore {
    /** Every call in order, so a test can check what reached the disk before what. */
    val events = mutableListOf<String>()
    var failSave = false
    var ended = false
    var onLoad: () -> Unit = {}

    override fun load(): StoredAccount? {
        onLoad()
        events += "load"
        return saved
    }

    override fun save(account: StoredAccount) {
        if (failSave) {
            events += "save failed"
            throw IOException("Disk full.")
        }
        saved = account
        events += "save:${account.refreshToken}"
    }

    override fun clear() {
        saved = null
        events += "clear"
    }

    override fun hasEnded() = ended

    override fun markEnded(ended: Boolean) {
        this.ended = ended
        events += if (ended) "ended" else "not ended"
    }
}

internal class FakeAuthServer : AuthServer {
    val refreshed = mutableListOf<String>()
    val revoked = mutableListOf<String>()
    var onExchange: suspend () -> TokenGrant = { error("No exchange expected.") }
    /** Finding and connecting to Clerk, before the token is sent. */
    var connecting: suspend () -> Unit = {}
    var onRefresh: suspend (String) -> TokenGrant = { error("No refresh expected.") }
    var onRevoke: suspend () -> Unit = {}

    override fun signInIntent(): Intent = error("Not used.")

    override suspend fun exchange(result: Intent?): TokenGrant = onExchange()

    override suspend fun refresh(refreshToken: String, onSent: () -> Unit): TokenGrant {
        refreshed += refreshToken
        connecting()
        onSent()
        return onRefresh(refreshToken)
    }

    override suspend fun revoke(refreshToken: String) {
        revoked += refreshToken
        onRevoke()
    }
}

/** An unsigned token in the shape of a JWT, which is all the session reads. */
internal fun idToken(payload: String): String {
    val encoder = Base64.getUrlEncoder().withoutPadding()
    return listOf("""{"alg":"RS256"}""", payload, "signature")
        .joinToString(".") { encoder.encodeToString(it.encodeToByteArray()) }
}
