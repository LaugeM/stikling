package app.stikling.account

import android.content.Context
import android.content.Intent
import android.util.Base64
import app.stikling.core.sync.HttpSyncServer
import io.ktor.client.HttpClient
import io.ktor.client.engine.android.Android
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File

internal sealed interface AccountState {
    /** The saved sign-in hasn't been read yet. */
    data object Loading : AccountState

    data object SignedOut : AccountState

    data class SignedIn(val name: String?, val email: String?) : AccountState
}

/** The saved sign-in couldn't be written. The person is signed out, since the old refresh token is spent. */
internal class AccountStorageException(cause: Throwable) : Exception("The sign-in couldn't be saved.", cause)

/**
 * The one way into the account for the rest of the app. Use the process-wide instance from
 * [Accounts.session], so there is never more than one refresh at a time: Clerk's refresh tokens
 * rotate on every use, and using an old one again ends the sign-in on every device it reached.
 */
internal class AccountSession(
    private val store: TokenStore,
    private val server: AuthServer,
    private val now: () -> Long = System::currentTimeMillis,
    private val io: CoroutineDispatcher = Dispatchers.IO,
) {
    // Guards account, loaded, every store write and every refresh.
    private val lock = Mutex()
    private var account: StoredAccount? = null
    private var loaded = false

    private val mutableState = MutableStateFlow<AccountState>(AccountState.Loading)
    val state: StateFlow<AccountState> = mutableState.asStateFlow()

    suspend fun load() = lock.withLock { ensureLoaded() }

    /** Opens Clerk's sign-in page. Give its result to [finishSignIn]. */
    fun signInIntent(): Intent = server.signInIntent()

    /** Throws [SignInFailedException] or [AccountStorageException] when the person isn't signed in afterwards. */
    suspend fun finishSignIn(result: Intent?) {
        val grant = server.exchange(result)
        val refreshToken = grant.refreshToken
            ?: throw SignInFailedException(cancelled = false, "Clerk gave no refresh token.")
        val claims = IdTokenClaims.read(grant.idToken)
        val next = StoredAccount(grant.accessToken, grant.accessExpiresAt, refreshToken, claims.name, claims.email)
        withContext(NonCancellable) {
            lock.withLock {
                // Loaded first, so the state is right if the save fails.
                ensureLoaded()
                try {
                    withContext(io) { store.save(next) }
                } catch (e: Exception) {
                    throw AccountStorageException(e)
                }
                account = next
                publish()
            }
        }
    }

    /**
     * An access token for the API, refreshed first when it has less than [REFRESH_MARGIN_MS]
     * left. Null when nobody is signed in, or when Clerk ended the sign-in. Throws when Clerk
     * can't be reached, and keeps the sign-in for the next try.
     */
    suspend fun accessToken(): String? = lock.withLock {
        ensureLoaded()
        val current = account ?: return null
        if (current.accessExpiresAt - now() > REFRESH_MARGIN_MS) return current.accessToken
        // Once Clerk has rotated the token, the answer must be saved even if the caller has gone.
        withContext(NonCancellable) { refreshLocked(current) }
    }

    /** The name the API knows the person by, from `GET /me`. */
    suspend fun updateName(name: String?) {
        if (name.isNullOrBlank()) return
        withContext(NonCancellable) {
            lock.withLock {
                val current = account ?: return@withLock
                if (current.name == name) return@withLock
                val next = current.copy(name = name)
                // Only the name is new, so a failed write changes nothing that matters.
                if (runCatching { withContext(io) { store.save(next) } }.isSuccess) {
                    account = next
                    publish()
                }
            }
        }
    }

    /** Forgets the sign-in on this device, then asks Clerk to revoke it. Offline, the revoke is skipped. */
    suspend fun signOut() {
        val refreshToken = withContext(NonCancellable) {
            lock.withLock {
                ensureLoaded()
                account?.refreshToken.also { forgetLocked() }
            }
        } ?: return
        withContext(NonCancellable) {
            try {
                server.revoke(refreshToken)
            } catch (_: Exception) {
                // The device has already forgotten the token. Clerk drops it when it expires.
            }
        }
    }

    private suspend fun refreshLocked(current: StoredAccount): String? {
        val grant = try {
            server.refresh(current.refreshToken)
        } catch (_: RefreshRefusedException) {
            forgetLocked()
            return null
        }
        val next = current.copy(
            accessToken = grant.accessToken,
            accessExpiresAt = grant.accessExpiresAt,
            refreshToken = grant.refreshToken ?: current.refreshToken,
        )
        try {
            withContext(io) { store.save(next) }
        } catch (e: Exception) {
            // The saved refresh token is spent, and the new one would die with this process.
            // Using the old one again would end the sign-in everywhere, so sign out here.
            forgetLocked()
            throw AccountStorageException(e)
        }
        account = next
        return next.accessToken
    }

    private suspend fun ensureLoaded() {
        if (loaded) return
        account = withContext(io) { store.load() }
        loaded = true
        publish()
    }

    private suspend fun forgetLocked() {
        account = null
        loaded = true
        try {
            withContext(io) { store.clear() }
        } catch (_: Exception) {
            // A file left behind reads as a sign-in Clerk refuses, which signs out again.
        }
        publish()
    }

    private fun publish() {
        mutableState.value = account?.let { AccountState.SignedIn(it.name, it.email) } ?: AccountState.SignedOut
    }

    companion object {
        const val REFRESH_MARGIN_MS = 5 * 60_000L
    }
}

/** The name and address in the ID token, for showing who is signed in. AppAuth has checked the token. */
internal data class IdTokenClaims(val name: String?, val email: String?) {
    companion object {
        fun read(idToken: String?): IdTokenClaims {
            val payload = idToken?.split('.')?.getOrNull(1) ?: return IdTokenClaims(null, null)
            return runCatching {
                val json = JSONObject(Base64.decode(payload, Base64.URL_SAFE or Base64.NO_PADDING or Base64.NO_WRAP).decodeToString())
                IdTokenClaims(json.optString("name").ifBlank { null }, json.optString("email").ifBlank { null })
            }.getOrDefault(IdTokenClaims(null, null))
        }
    }
}

/** The process-wide account and API client. The widget and background work use the same ones. */
internal object Accounts {
    private const val FILE_NAME = "account"

    @Volatile
    private var instance: AccountSession? = null

    fun session(context: Context): AccountSession = instance ?: synchronized(this) {
        instance ?: AccountSession(
            EncryptedTokenStore(File(context.applicationContext.noBackupFilesDir, FILE_NAME), TokenCipher.keystore()),
            AppAuthServer(context),
        ).also { instance = it }
    }

    private val client by lazy {
        HttpClient(Android) {
            engine {
                connectTimeout = 15_000
                socketTimeout = 30_000
            }
        }
    }

    /** The API, with the account's access token on every request. */
    fun api(context: Context) = HttpSyncServer(client, AccountConfig.API_BASE, accessToken = session(context)::accessToken)
}
