package app.stikling.account

import android.content.Intent
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.IOException

private const val NOW = 1_000_000_000L
private const val HOUR = 3_600_000L

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class AccountSessionTest {
    private val store = FakeTokenStore()
    private val server = FakeAuthServer()

    private fun TestScope.session(authServer: AuthServer = server) =
        AccountSession(
            store, authServer, now = { NOW }, io = StandardTestDispatcher(testScheduler),
            elapsedMs = { testScheduler.currentTime },
        )

    private fun stored(expiresAt: Long = NOW - 1) =
        StoredAccount("access-1", expiresAt, "refresh-1", "Sam", "sam@example.com")

    private fun grant(access: String = "access-2", refresh: String? = "refresh-2", idToken: String? = null) =
        TokenGrant(access, NOW + HOUR, refresh, idToken)

    @Test
    fun concurrent401sForOneTokenRotateOnceAndOldFailuresCannotSignOutAnotherLogin() = runTest {
        store.saved = stored(NOW + HOUR)
        server.onRefresh = { grant() }
        val session = session()
        var login: Login? = null
        session.observe { login = it }
        val original = checkNotNull(login)
        val results = List(6) { async { session.unauthorized(original, "access-1", false) } }
        for (result in results) assertEquals("access-2", result.await())
        assertEquals(listOf("refresh-1"), server.refreshed)
        session.signOut()
        server.onExchange = { grant(access = "next") }
        session.finishSignIn(null)
        assertTrue(runCatching { session.unauthorized(original, "access-2", true) }.isFailure)
        assertEquals("next", session.accessToken())
    }

    @Test
    fun twoCallersShareOneRefresh() = runTest {
        store.saved = stored()
        val answer = CompletableDeferred<TokenGrant>()
        server.onRefresh = { answer.await() }
        val session = session()

        val first = async { session.accessToken() }
        val second = async { session.accessToken() }
        runCurrent()
        assertEquals(listOf("refresh-1"), server.refreshed)
        answer.complete(grant())

        assertEquals("access-2", first.await())
        assertEquals("access-2", second.await())
        assertEquals(listOf("refresh-1"), server.refreshed)
    }

    @Test
    fun aTokenWithTimeLeftIsNotRefreshed() = runTest {
        store.saved = stored(expiresAt = NOW + AccountSession.REFRESH_MARGIN_MS + 1)

        assertEquals("access-1", session().accessToken())
        assertEquals(emptyList<String>(), server.refreshed)
    }

    @Test
    fun aTokenCloseToExpiryIsRefreshed() = runTest {
        store.saved = stored(expiresAt = NOW + AccountSession.REFRESH_MARGIN_MS)
        server.onRefresh = { grant() }

        assertEquals("access-2", session().accessToken())
        assertEquals(listOf("refresh-1"), server.refreshed)
    }

    @Test
    fun theNewRefreshTokenIsSavedBeforeTheAccessTokenIsHandedOut() = runTest {
        store.saved = stored()
        server.onRefresh = { grant() }

        assertEquals("access-2", session().accessToken())
        store.events += "returned"

        assertEquals(listOf("load", "save:refresh-2", "returned"), store.events)
        assertEquals("refresh-2", store.saved?.refreshToken)
        assertEquals("access-2", store.saved?.accessToken)
        assertEquals("Sam", store.saved?.name)
    }

    @Test
    fun theOldRefreshTokenIsKeptWhenClerkSendsNoNewOne() = runTest {
        store.saved = stored()
        server.onRefresh = { grant(refresh = null) }

        session().accessToken()

        assertEquals("refresh-1", store.saved?.refreshToken)
        assertEquals("access-2", store.saved?.accessToken)
    }

    @Test
    fun aFailedSaveSignsOutInsteadOfHandingOutTheToken() = runTest {
        store.saved = stored()
        store.failSave = true
        server.onRefresh = { grant() }
        val session = session()

        val result = runCatching { session.accessToken() }

        assertTrue(result.exceptionOrNull() is AccountStorageException)
        assertEquals(AccountState.SignedOut(ended = true), session.state.value)
        assertEquals(listOf("load", "save failed", "ended", "clear"), store.events)
        assertNull(session.accessToken())
    }

    @Test
    fun aRefusedRefreshSignsOut() = runTest {
        store.saved = stored()
        server.onRefresh = { throw RefreshRefusedException() }
        val session = session()

        assertNull(session.accessToken())

        assertEquals(AccountState.SignedOut(ended = true), session.state.value)
        assertNull(store.saved)
        assertNull(session.accessToken())
        assertEquals(listOf("refresh-1"), server.refreshed)
    }

    @Test
    fun lostAnswerRetriesOnceAndSavesTheRotationBeforeReturning() = runTest {
        store.saved = stored()
        server.onRefresh = {
            if (server.refreshed.size == 1) throw java.net.SocketTimeoutException()
            grant()
        }
        val session = session()
        assertEquals("access-2", session.accessToken())
        store.events += "returned"
        assertEquals(listOf("load", "save:refresh-2", "returned"), store.events)
        assertEquals("access-2", session.accessToken())
        assertEquals(listOf("refresh-1", "refresh-1"), server.refreshed)
        assertEquals(2_000L, testScheduler.currentTime)
    }

    @Test
    fun aRecoveredGrantThatCannotBeSavedAlsoSignsOut() = runTest {
        store.saved = stored()
        store.failSave = true
        server.onRefresh = {
            if (server.refreshed.size == 1) throw IOException()
            grant()
        }
        val session = session()
        assertTrue(runCatching { session.accessToken() }.exceptionOrNull() is AccountStorageException)
        assertEquals(listOf("refresh-1", "refresh-1"), server.refreshed)
        assertEquals(AccountState.SignedOut(ended = true), session.state.value)
        assertNull(store.saved)
        assertNull(session.accessToken())
    }

    @Test
    fun refusalAfterALostAnswerSignsOut() = runTest {
        store.saved = stored()
        server.onRefresh = {
            if (server.refreshed.size == 1) throw IOException()
            throw RefreshRefusedException()
        }
        val session = session()
        assertNull(session.accessToken())
        assertNull(store.saved)
        assertEquals(AccountState.SignedOut(ended = true), session.state.value)
        assertEquals(listOf("refresh-1", "refresh-1"), server.refreshed)
    }

    @Test
    fun anAnswerThatTimesOutIsAskedForAgainInsideTheGracePeriod() = runTest {
        store.saved = stored()
        // The slowest first attempt: the connection just makes it, then the answer never comes.
        val slowest = AppAuthServer.CONNECT_TIMEOUT_MS + AppAuthServer.READ_TIMEOUT_MS
        server.onRefresh = {
            if (server.refreshed.size == 1) {
                delay(slowest.toLong())
                throw java.net.SocketTimeoutException()
            }
            grant()
        }
        assertEquals("access-2", session().accessToken())
        assertEquals(listOf("refresh-1", "refresh-1"), server.refreshed)
        // Even when that one also needs its whole connect timeout, it arrives within 30 seconds.
        assertTrue(testScheduler.currentTime + AppAuthServer.CONNECT_TIMEOUT_MS < 30_000L)
    }

    @Test
    fun callersThatWaitedDoNotSendATokenAgainWhenBothAnswersWereLost() = runTest {
        store.saved = stored()
        // Like Clerk: a token sent a third time ends the sign-in.
        server.onRefresh = {
            delay(1_000)
            if (server.refreshed.size > 2) throw RefreshRefusedException()
            throw java.net.SocketTimeoutException()
        }
        val session = session()
        val results = List(6) { async { runCatching { session.accessToken() }.exceptionOrNull() } }
        for (result in results) assertTrue(result.await() is IOException)
        assertTrue(runCatching { session.accessToken() }.exceptionOrNull() is IOException)
        assertEquals(listOf("refresh-1", "refresh-1"), server.refreshed)
        assertEquals(AccountState.SignedIn("Sam", "sam@example.com"), session.state.value)

        // Neither may have reached Clerk, so the token gets another chance once the grace period is over.
        delay(35_000)
        server.onRefresh = { grant() }
        assertEquals("access-2", session.accessToken())
    }

    @Test
    fun aCallerAfterOneLostAnswerSharesItsSecondTry() = runTest {
        store.saved = stored()
        // Too late for the first caller to try again, but not for the next one.
        server.onRefresh = { delay(if (server.refreshed.size == 1) 19_500 else 1_000); throw IOException() }
        val session = session()
        val results = List(3) { async { runCatching { session.accessToken() }.exceptionOrNull() } }
        for (result in results) assertTrue(result.await() is IOException)
        assertEquals(listOf("refresh-1", "refresh-1"), server.refreshed)
    }

    @Test
    fun aServerErrorAfterALostAnswerCountsAsTheSecondTry() = runTest {
        store.saved = stored()
        server.onRefresh = { throw if (server.refreshed.size == 1) IOException() else RefreshHttpException(503) }
        val session = session()
        repeat(2) { assertTrue(runCatching { session.accessToken() }.exceptionOrNull() is IOException) }
        assertEquals(listOf("refresh-1", "refresh-1"), server.refreshed)
    }

    @Test
    fun aSlowConnectionDoesNotUseUpTheTimeForAnotherTry() = runTest {
        store.saved = stored()
        // Clerk's grace period starts when it gets the token, not when the phone starts to look for it.
        server.connecting = { if (server.refreshed.size == 1) delay(12_000) }
        server.onRefresh = {
            if (server.refreshed.size == 1) {
                delay(AppAuthServer.READ_TIMEOUT_MS.toLong())
                throw java.net.SocketTimeoutException()
            }
            grant()
        }
        assertEquals("access-2", session().accessToken())
        assertEquals(listOf("refresh-1", "refresh-1"), server.refreshed)
    }

    @Test
    fun aRetryThatWouldStartOutsideTheWindowIsSkipped() = runTest {
        store.saved = stored()
        server.onRefresh = { delay(19_500); throw IOException() }
        val session = session()
        assertTrue(runCatching { session.accessToken() }.exceptionOrNull() is IOException)
        assertEquals(listOf("refresh-1"), server.refreshed)
        assertEquals("refresh-1", store.saved?.refreshToken)
    }

    @Test
    fun aRequestThatNeverConnectedIsNotRetried() = runTest {
        store.saved = stored()
        server.onRefresh = { throw RefreshNotSentException(java.net.UnknownHostException()) }
        val session = session()
        assertTrue(runCatching { session.accessToken() }.exceptionOrNull() is IOException)
        assertEquals(listOf("refresh-1"), server.refreshed)
        assertEquals("refresh-1", store.saved?.refreshToken)
        assertEquals(AccountState.SignedIn("Sam", "sam@example.com"), session.state.value)
    }

    @Test
    fun afterALostAnswerRetriesThatNeverConnectKeepTryingUntilOneArrives() = runTest {
        store.saved = stored()
        server.onRefresh = {
            when (server.refreshed.size) {
                1 -> throw java.net.SocketTimeoutException()
                2, 3 -> throw RefreshNotSentException(java.net.ConnectException())
                else -> grant()
            }
        }
        assertEquals("access-2", session().accessToken())
        assertEquals(List(4) { "refresh-1" }, server.refreshed)
        assertEquals("refresh-2", store.saved?.refreshToken)
    }

    @Test
    fun aSecondAttemptThatMayHaveReachedClerkEndsTheRetriesEvenAfterOneThatNeverConnected() = runTest {
        store.saved = stored()
        server.onRefresh = {
            when (server.refreshed.size) {
                1, 3 -> throw IOException()
                else -> throw RefreshNotSentException(java.net.ConnectException())
            }
        }
        val session = session()
        assertTrue(runCatching { session.accessToken() }.exceptionOrNull() is IOException)
        assertEquals(List(3) { "refresh-1" }, server.refreshed)
        assertEquals("refresh-1", store.saved?.refreshToken)
    }

    @Test
    fun retriesThatNeverConnectStopWhileTheyCanStillArriveInTheGracePeriod() = runTest {
        store.saved = stored()
        val started = mutableListOf<Long>()
        server.onRefresh = {
            started += testScheduler.currentTime
            if (server.refreshed.size == 1) throw IOException()
            throw RefreshNotSentException(java.net.ConnectException())
        }
        val session = session()
        assertTrue(runCatching { session.accessToken() }.exceptionOrNull() is IOException)
        assertTrue(started.size > 2)
        assertTrue(started.last() < 21_000L)
        assertEquals("refresh-1", store.saved?.refreshToken)
        assertEquals(AccountState.SignedIn("Sam", "sam@example.com"), session.state.value)
    }

    @Test
    fun anHttpFailureDoesNotReplayTheRefreshToken() = runTest {
        store.saved = stored()
        server.onRefresh = { throw RefreshHttpException(503) }
        assertTrue(runCatching { session().accessToken() }.exceptionOrNull() is IOException)
        assertEquals(listOf("refresh-1"), server.refreshed)
    }

    @Test
    fun aNetworkFailureKeepsTheSignInForTheNextTry() = runTest {
        store.saved = stored()
        server.onRefresh = { throw IOException("Offline.") }
        val session = session()

        assertTrue(runCatching { session.accessToken() }.exceptionOrNull() is IOException)
        assertEquals(AccountState.SignedIn("Sam", "sam@example.com"), session.state.value)
        assertEquals("refresh-1", store.saved?.refreshToken)

        assertEquals(listOf("refresh-1", "refresh-1"), server.refreshed)
        assertEquals(listOf("load"), store.events)
        delay(35_000)
        server.onRefresh = { grant() }
        assertEquals("access-2", session.accessToken())
        assertEquals(3, server.refreshed.size)
    }

    @Test
    fun aRefreshIsSavedEvenWhenTheCallerIsCancelled() = runTest {
        store.saved = stored()
        val answer = CompletableDeferred<TokenGrant>()
        server.onRefresh = { answer.await() }
        val session = session()

        val caller = launch { session.accessToken() }
        runCurrent()
        caller.cancel()
        runCurrent()
        answer.complete(grant())
        advanceUntilIdle()

        assertTrue(caller.isCancelled)
        assertEquals("refresh-2", store.saved?.refreshToken)
        assertEquals("access-2", session.accessToken())
        assertEquals(listOf("refresh-1"), server.refreshed)
    }

    @Test
    fun signingOutForgetsTheTokensAndRevokesTheCurrentOne() = runTest {
        store.saved = stored()
        server.onRefresh = { grant() }
        val session = session()
        session.accessToken()

        session.signOut()

        assertEquals(AccountState.SignedOut(), session.state.value)
        assertNull(store.saved)
        assertEquals(listOf("refresh-2"), server.revoked)
    }

    @Test
    fun signingOutOfflineStillSignsOut() = runTest {
        store.saved = stored()
        server.onRevoke = { throw IOException("Offline.") }
        val session = session()

        session.signOut()

        assertEquals(AccountState.SignedOut(), session.state.value)
        assertNull(store.saved)
        assertEquals(listOf("refresh-1"), server.revoked)
    }

    @Test
    fun signingOutWhenSignedOutRevokesNothing() = runTest {
        val session = session()

        session.signOut()

        assertEquals(AccountState.SignedOut(), session.state.value)
        assertEquals(emptyList<String>(), server.revoked)
    }

    @Test
    fun finishingSignInSavesTheAccountWithTheNameAndAddress() = runTest {
        server.onExchange = { grant(idToken = idToken("""{"name":"Sam","email":"sam@example.com"}""")) }
        val session = session()
        assertEquals(AccountState.Loading, session.state.value)

        session.finishSignIn(Intent())

        assertEquals(AccountState.SignedIn("Sam", "sam@example.com"), session.state.value)
        assertEquals("refresh-2", store.saved?.refreshToken)
        assertEquals("sam@example.com", store.saved?.email)
        assertEquals("access-2", session.accessToken())
    }

    @Test
    fun aGrantWithoutARefreshTokenDoesNotSignIn() = runTest {
        server.onExchange = { grant(refresh = null) }
        val session = session()
        session.load()

        val error = runCatching { session.finishSignIn(Intent()) }.exceptionOrNull()

        assertTrue(error is SignInFailedException && !error.cancelled)
        assertEquals(AccountState.SignedOut(), session.state.value)
        assertNull(store.saved)
    }

    @Test
    fun aFailedExchangeSavesNothing() = runTest {
        server.onExchange = { throw SignInFailedException(cancelled = false, "No.") }
        val session = session()
        session.load()

        assertTrue(runCatching { session.finishSignIn(Intent()) }.exceptionOrNull() is SignInFailedException)

        assertEquals(AccountState.SignedOut(), session.state.value)
        assertEquals(listOf("load"), store.events)
    }

    @Test
    fun aSignInThatCannotBeSavedLeavesThePersonSignedOut() = runTest {
        server.onExchange = { grant() }
        store.failSave = true
        val session = session()
        session.load()

        assertTrue(runCatching { session.finishSignIn(Intent()) }.exceptionOrNull() is AccountStorageException)

        assertEquals(AccountState.SignedOut(), session.state.value)
        assertNull(session.accessToken())
    }

    @Test
    fun theMainCollectionSurvivesRefreshAndRestartButNotAnotherSignIn() = runTest {
        store.saved = stored()
        val session = session()
        lateinit var login: Login
        session.observe { login = checkNotNull(it) }
        assertNull(session.identify(login, "person", null))
        session.rememberMain(login, "home")
        server.onRefresh = { grant() }
        session.accessToken(login)
        store.saved = StoredAccount.fromJson(store.saved!!.toJson())
        val restarted = this.session()
        restarted.observe { login = checkNotNull(it) }
        assertEquals("home", login.savedMain)
        server.onExchange = { grant() }
        restarted.finishSignIn(Intent())
        assertNull(login.savedMain)
    }

    @Test
    fun theNameFromTheApiIsSavedAndShown() = runTest {
        store.saved = stored()
        val session = session()
        session.load()

        lateinit var login: Login
        session.observe { login = checkNotNull(it) }
        session.identify(login, "person", "Sam Jensen")
        assertEquals("person", StoredAccount.fromJson(store.saved!!.toJson()).personId)

        assertEquals(AccountState.SignedIn("Sam Jensen", "sam@example.com"), session.state.value)
        assertEquals("Sam Jensen", store.saved?.name)
        assertEquals("refresh-1", store.saved?.refreshToken)
    }

    @Test
    fun aSignInThatCannotBeSavedBeforeLoadingLeavesThePersonSignedOut() = runTest {
        server.onExchange = { grant() }
        store.failSave = true
        val session = session()

        assertTrue(runCatching { session.finishSignIn(Intent()) }.isFailure)
        session.load()

        assertEquals(AccountState.SignedOut(), session.state.value)
    }

    @Test
    fun aRefreshAnswerWithAnIdTokenIsUsedWithoutAppAuthsChecks() = runTest {
        store.saved = stored()
        val session = session(
            AppAuthServer(
                RuntimeEnvironment.getApplication(),
                now = { NOW },
                tokenCall = { error("A refresh must not go through AppAuth.") },
                post = { _, form, _ ->
                    server.refreshed += form.getValue("refresh_token")
                    HttpAnswer(200, """{"access_token":"access-2","expires_in":86400,"refresh_token":"refresh-2","id_token":"x.y.z"}""")
                },
            ),
        )

        assertEquals("access-2", session.accessToken())
        assertEquals("refresh-2", store.saved?.refreshToken)
        assertEquals(listOf("refresh-1"), server.refreshed)
    }

    @Test
    fun anEndedSignInIsWrittenDownBeforeItIsForgottenAndSurvivesARestart() = runTest {
        store.saved = stored()
        server.onRefresh = { throw RefreshRefusedException() }
        session().accessToken()
        assertTrue(store.events.indexOf("ended") in 0 until store.events.indexOf("clear"))

        val restarted = session()
        restarted.load()
        assertEquals(AccountState.SignedOut(ended = true), restarted.state.value)
    }

    @Test
    fun twoRejectionsAndAnotherPersonBothEndTheSignIn() = runTest {
        for (step in listOf<suspend (AccountSession, Login) -> Unit>(
            { session, login -> session.unauthorized(login, "access-1", retried = true) },
            { session, login -> assertTrue(runCatching { session.identify(login, "someone else", null) }.isFailure) },
        )) {
            store.saved = stored(NOW + HOUR).copy(personId = "person")
            store.ended = false
            val session = session()
            var login: Login? = null
            session.observe { login = it }
            step(session, login!!)
            assertEquals(AccountState.SignedOut(ended = true), session.state.value)
            assertTrue(store.ended)
            assertNull(login)
        }
    }

    @Test
    fun signingOutByHandNeverSaysTheSignInEndedEvenRightAfterItDid() = runTest {
        store.saved = stored()
        server.onRefresh = { throw RefreshRefusedException() }
        val session = session()
        session.accessToken()
        session.signOut()
        assertEquals(AccountState.SignedOut(), session.state.value)
        assertTrue(!store.ended)
    }

    @Test
    fun signingInClearsTheEndedSignIn() = runTest {
        store.ended = true
        server.onExchange = { grant() }
        val session = session()
        session.load()
        assertEquals(AccountState.SignedOut(ended = true), session.state.value)
        session.finishSignIn(Intent())
        assertTrue(session.state.value is AccountState.SignedIn)
        assertTrue(!store.ended)
        session.signOut()
        assertEquals(AccountState.SignedOut(), session.state.value)
    }
}
