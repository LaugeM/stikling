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
internal class Login(
    val savedPersonId: String?, val savedMain: String? = null,
    /** Collections the person had asked to leave when this was read, and no answer had come. */
    val savedLeaving: Set<String> = emptySet(),
)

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

    /**
     * Call before asking the server to leave [id], and get the main collection back. The main one stays
     * as it is, since the person is a member until the server says otherwise. The mark is saved first, so
     * a collection that was left is never copied into another one, even if the answer is lost or the
     * app is stopped.
     */
    suspend fun markLeaving(expected: Login, id: String): String? = ifCurrent(expected) {
        saveMembership { it.copy(leaving = it.leaving + (id to now())) }
    }

    /** The server has confirmed that the person left [id]. */
    suspend fun finishLeaving(expected: Login, id: String) = ifCurrent(expected) {
        saveMembership { it.without(setOf(id)) }
    }

    /**
     * Settles what a lost answer left open, from the collections /me has now. One that is gone was left.
     * One still there keeps its mark for a while, since the server can be working on the request yet.
     * Returns the main collection.
     */
    suspend fun settleLeaving(expected: Login, members: Set<String>): String? = ifCurrent(expected) {
        saveMembership { current ->
            val waiting = current.leaving.filter { (id, at) -> id in members && now() - at in 0..LEAVE_DOUBT_MS }
            current.without(current.leaving.keys - members).copy(leaving = waiting)
        }
    }

    private fun StoredAccount.without(left: Set<String>) =
        copy(mainCollectionId = mainCollectionId.takeUnless { it in left }, leaving = leaving - left)

    // The caller holds the lock.
    private suspend fun saveMembership(change: (StoredAccount) -> StoredAccount): String? {
        val current = checkNotNull(account)
        val next = change(current)
        if (next.mainCollectionId != current.mainCollectionId || next.leaving != current.leaving) {
            withContext(NonCancellable + io) {
                store.save(next)
                account = next
            }
        }
        return next.mainCollectionId
    }

    suspend fun phoneCopyAnswer(expected: Login, person: String, collection: String): PhoneCopyAnswer? = ifCurrent(expected) {
        val current = checkNotNull(account)
        current.phoneCopies.singleOrNull {
            current.personId == person && it.person == person && it.collection == collection
        }
    }

    /** Persist the answer before the first copy/queue write, so a stopped process resumes the same decision. */
    suspend fun savePhoneCopyAnswer(expected: Login, answer: PhoneCopyAnswer, forget: Boolean = false) = ifCurrent(expected) {
        val current = checkNotNull(account)
        if (current.personId != answer.person) throw CancellationException()
        val answers = current.phoneCopies.filterNot { it.person == answer.person && it.collection == answer.collection }
        val next = current.copy(phoneCopies = if (forget) answers else answers + answer)
        withContext(NonCancellable + io) {
            store.save(next)
            account = next
        }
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

    /**
     * A refresh token that was sent without an answer coming back. Clerk may have rotated it at
     * [sentAt], and then takes it only once more. [sentAgain] is true when that has been used.
     */
    private class LostAnswer(val token: String, val sentAt: Long, var sentAgain: Boolean = false)

    // Guarded by the lock and kept between calls, since several callers can be waiting for it.
    private var lostAnswer: LostAnswer? = null

    // Clerk accepts the most recently rotated token once more within its grace period. So after
    // an attempt that may have reached Clerk, only one more such attempt is made, whoever asks.
    // Attempts that never connected spend nothing and are tried again while the retry can still
    // arrive in time. When the grace period is over, the token gets a new chance, since nothing may
    // have reached Clerk at all. Elapsed time is checked after each wait in case the phone slept.
    private suspend fun refreshWithRetry(token: String): TokenGrant {
        var attempt = 0
        while (true) {
            val lost = lostAnswer?.takeIf { it.token == token && elapsedMs() - it.sentAt < GRACE_MS }
            if (lost != null && (lost.sentAgain || elapsedMs() - lost.sentAt >= RETRY_WINDOW_MS)) {
                throw IOException("The refresh token can't be sent again yet.")
            }
            var sentAt = elapsedMs()
            val onSent = { sentAt = elapsedMs() }
            try {
                val grant = if (attempt++ == 0) server.refresh(token, onSent)
                else withContext(io) { server.refresh(token, onSent) }
                lostAnswer = null
                return grant
            } catch (e: IOException) {
                val mayHaveReached = e !is RefreshNotSentException
                if (lost != null && mayHaveReached) lost.sentAgain = true
                if (e is RefreshHttpException) throw e
                // Nothing has reached Clerk, so the saved token is unspent and there is nothing to recover.
                if (lost == null && !mayHaveReached) throw e
                // Another attempt that may have reached Clerk would be reuse and end the sign-in.
                if (lost != null && mayHaveReached) throw e
                val first = lost ?: LostAnswer(token, sentAt).also { lostAnswer = it }
                if (elapsedMs() - first.sentAt + RETRY_WAIT_MS >= RETRY_WINDOW_MS) throw e
                delay(RETRY_WAIT_MS)
                if (elapsedMs() - first.sentAt >= RETRY_WINDOW_MS) throw e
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
        login = account?.let { Login(it.personId, it.mainCollectionId, it.leaving.keys) }
        changed(login)
        publishName()
    }

    private fun publishName() {
        mutableState.value = account?.let { AccountState.SignedIn(it.name, it.email) } ?: AccountState.SignedOut(ended)
    }

    companion object {
        // Counted from when the token was first sent. An answer is waited for in 10 seconds, so there is
        // time for one more. That one connects within 8 seconds, which is still inside Clerk's grace
        // period of 30 seconds.
        private const val RETRY_WINDOW_MS = 21_000L
        // The grace period, and a little more for the time the token was on its way.
        private const val GRACE_MS = 35_000L
        // Long enough for a network switch to finish, short enough for several tries in the window.
        private const val RETRY_WAIT_MS = 2_000L
        const val REFRESH_MARGIN_MS = 5 * 60_000L
        // Longer than a request to leave can still be on its way or waiting for the server to start.
        const val LEAVE_DOUBT_MS = 10 * 60_000L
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

    internal val client by lazy {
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
