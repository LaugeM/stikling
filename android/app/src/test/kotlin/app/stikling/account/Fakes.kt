package app.stikling.account

import android.content.Intent
import java.io.IOException
import java.util.Base64

internal class FakeTokenStore(var saved: StoredAccount? = null) : TokenStore {
    /** Every call in order, so a test can check what reached the disk before what. */
    val events = mutableListOf<String>()
    var failSave = false

    override fun load(): StoredAccount? {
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
}

internal class FakeAuthServer : AuthServer {
    val refreshed = mutableListOf<String>()
    val revoked = mutableListOf<String>()
    var onExchange: suspend () -> TokenGrant = { error("No exchange expected.") }
    var onRefresh: suspend (String) -> TokenGrant = { error("No refresh expected.") }
    var onRevoke: suspend () -> Unit = {}

    override fun signInIntent(): Intent = error("Not used.")

    override suspend fun exchange(result: Intent?): TokenGrant = onExchange()

    override suspend fun refresh(refreshToken: String): TokenGrant {
        refreshed += refreshToken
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
