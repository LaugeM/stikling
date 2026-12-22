package app.stikling.account

import android.content.Context
import android.content.Intent
import android.util.Base64
import app.stikling.BuildConfig
import app.stikling.core.sync.HttpSyncServer
import io.ktor.client.HttpClient
import io.ktor.client.engine.android.Android
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.io.IOException

/** Identity by reference. Even a fresh sign-in with the same address starts a new session. */
internal class Login(val savedPersonId: String?, val savedMain: String? = null)

internal sealed interface AccountState {
    /** The saved sign-in hasn't been read yet. */
    data object Loading : AccountState

    /** [ended] is true when Clerk or the phone ended the sign-in, and false when the person signed out or never signed in. */
    data class SignedOut(val ended: Boolean = false) : AccountState

    data class SignedIn(val name: String?, val email: String?) : AccountState
}

/** The saved sign-in couldn't be written. The person is signed out, since the old refresh token is spent. */
internal class AccountStorageException(cause: Throwable) : Exception("The sign-in couldn't be saved.", cause)

/**
 * The one way into the account for the rest of the app. Use the process-wide instance from
 * [Accounts.session], so there is never more than one refresh at a time: Clerk's refresh tokens
 * rotate on every use. Only the immediately previous token can be retried during the grace period.
 */
internal class AccountSession(
    private val store: TokenStore,
    private val server: AuthServer,
    private val now: () -> Long = System::currentTimeMillis,
    private val io: CoroutineDispatcher = Dispatchers.IO,
    private val elapsedMs: () -> Long = android.os.SystemClock::elapsedRealtime,
) {
    // Guards account, ended, loaded, every store write and every refresh.
    private val lock = Mutex()
    private var account: StoredAccount? = null
    private var ended = false
    private var loaded = false
    private var login: Login? = null
    private var changed: (Login?) -> Unit = {}

    suspend fun observe(onChange: (Login?) -> Unit) = lock.withLock {
        ensureLoaded()
        changed = onChange
        changed(login)
    }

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
                endedLocked(false)
                publish()
            }
        }
    }

    /**
     * An access token for the API, refreshed first when it has less than [REFRESH_MARGIN_MS]
     * left. Null when nobody is signed in, or when Clerk ended the sign-in. Throws when Clerk
     * can't be reached, and keeps the sign-in for the next try.
     */
    suspend fun accessToken(expected: Login? = null): String? = lock.withLock {
        ensureLoaded()
        if (expected != null && login !== expected) throw CancellationException()
        val current = account ?: return null
        if (current.accessExpiresAt - now() > REFRESH_MARGIN_MS) return current.accessToken
        // Once Clerk has rotated the token, the answer must be saved even if the caller has gone.
        withContext(NonCancellable) { refreshLocked(current) }
    }

    /** Parallel downloads can all get a 401 for the same token. Only the first rotates it. */
    suspend fun unauthorized(expected: Login, rejected: String, retried: Boolean): String? = lock.withLock {
        if (login !== expected) throw CancellationException()
        val current = account ?: return null
        if (current.accessToken != rejected) return current.accessToken
        withContext(NonCancellable) {
            if (retried) {
                forgetLocked(ended = true)
                null
            } else refreshLocked(current)
        }
    }

    /** Save the identity from /me for offline starts and return the main collection for this sign-in. */
    suspend fun identify(expected: Login, personId: String, name: String?): String? = lock.withLock {
        if (login !== expected) throw CancellationException()
        val current = checkNotNull(account)
        if (current.personId != null && current.personId != personId) {
            withContext(NonCancellable) { forgetLocked(ended = true) }
            throw CancellationException()
        }
        val display = name?.takeIf { it.isNotBlank() } ?: current.name
        if (personId == current.personId && display == current.name) return@withLock current.mainCollectionId
        val next = current.copy(name = display, personId = personId)
        withContext(NonCancellable + io) {
            store.save(next)
            account = next
            publishName()
        }
        next.mainCollectionId
    }

    /** Serialize a local write with sign-out. Release the lock between media writes. */
    suspend fun <T> ifCurrent(expected: Login, write: suspend () -> T): T = lock.withLock {
        if (login !== expected) throw CancellationException()
        write()
    }

    suspend fun rememberMain(expected: Login, id: String) = ifCurrent(expected) {
        val next = checkNotNull(account).copy(mainCollectionId = id)
        withContext(NonCancellable + io) {
            store.save(next)
            account = next
        }
    }

    /** Forgets the sign-in on this device, then asks Clerk to revoke it. Offline, the revoke is skipped. */
    suspend fun signOut() {
        val refreshToken = withContext(NonCancellable) {
            lock.withLock {
                ensureLoaded()
                account?.refreshToken.also { forgetLocked(ended = false) }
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

    // Clerk accepts the most recently rotated token once more within its grace period. So after
    // an attempt that may have reached Clerk, only one more such attempt is made. Attempts that
    // never connected spend nothing and are tried again while the retry can still arrive in time.
    // Elapsed time is checked after each wait in case the phone slept.
    private suspend fun refreshWithRetry(token: String): TokenGrant {
        val start = elapsedMs()
        var reachedOnce = false
        var attempt = 0
        while (true) {
            try {
                return if (attempt++ == 0) server.refresh(token) else withContext(io) { server.refresh(token) }
            } catch (e: IOException) {
                if (e is RefreshHttpException) throw e
                val mayHaveReached = e !is RefreshNotSentException
                // Nothing has reached Clerk, so the saved token is unspent and there is nothing to recover.
                if (!reachedOnce && !mayHaveReached) throw e
                // A second attempt that may have reached Clerk would be reuse and end the sign-in.
                if (reachedOnce && mayHaveReached) throw e
                reachedOnce = true
                if (elapsedMs() - start + RETRY_WAIT_MS >= RETRY_WINDOW_MS) throw e
                delay(RETRY_WAIT_MS)
                if (elapsedMs() - start >= RETRY_WINDOW_MS) throw e
            }
        }
    }

    private suspend fun refreshLocked(current: StoredAccount): String? {
        val grant = try {
            refreshWithRetry(current.refreshToken)
        } catch (_: RefreshRefusedException) {
            forgetLocked(ended = true)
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
            forgetLocked(ended = true)
            throw AccountStorageException(e)
        }
        account = next
        return next.accessToken
    }

    private suspend fun ensureLoaded() {
        if (loaded) return
        withContext(io) {
            account = store.load()
            ended = account == null && store.hasEnded()
        }
        loaded = true
        publish()
    }

    // Written down before the sign-in is forgotten, so a process that stops in between still says it ended.
    private suspend fun forgetLocked(ended: Boolean) {
        account = null
        loaded = true
        val written = endedLocked(ended)
        try {
            withContext(io) { store.clear() }
        } catch (_: Exception) {
            // A file left behind reads as a sign-in Clerk refuses, which signs out again.
        }
        // A full disk may have room now that the account is gone.
        if (!written) endedLocked(ended)
        publish()
    }

    private suspend fun endedLocked(value: Boolean): Boolean {
        ended = value
        return try {
            withContext(io) { store.markEnded(value) }
            true
        } catch (_: Exception) {
            false
        }
    }

    private fun publish() {
        login = account?.let { Login(it.personId, it.mainCollectionId) }
        changed(login)
        publishName()
    }

    private fun publishName() {
        mutableState.value = account?.let { AccountState.SignedIn(it.name, it.email) } ?: AccountState.SignedOut(ended)
    }

    companion object {
        // Retries start early enough to usually reach Clerk inside a 30 second grace period after
        // the 15 second connect timeout in AuthServer. Slower ones are refused, as they would be anyway.
        private const val RETRY_WINDOW_MS = 15_000L
        // Long enough for a network switch to finish, short enough for several tries in the window.
        private const val RETRY_WAIT_MS = 2_000L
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

    fun api(session: AccountSession, login: Login, http: HttpClient = client) =
        HttpSyncServer(http, AccountConfig.API_BASE, versionCode = BuildConfig.VERSION_CODE, unauthorized = { token, retried ->
            session.unauthorized(login, token, retried)
        }) { session.accessToken(login) }
}
