package app.stikling.account

import android.content.Intent
import kotlinx.coroutines.test.runTest
import net.openid.appauth.AuthorizationException
import net.openid.appauth.AuthorizationRequest
import net.openid.appauth.AuthorizationResponse
import net.openid.appauth.TokenRequest
import net.openid.appauth.TokenResponse
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.IOException
import java.security.MessageDigest
import java.util.Base64

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class AppAuthServerTest {
    private val tokenRequests = mutableListOf<TokenRequest>()
    private var answer: (TokenRequest) -> TokenResponse = { request ->
        TokenResponse.Builder(request)
            .setAccessToken("access")
            .setAccessTokenExpirationTime(123_000L)
            .setRefreshToken("refresh")
            .build()
    }

    private val posts = mutableListOf<Pair<String, Map<String, String>>>()
    private var postAnswer = HttpAnswer(
        200,
        """{"access_token":"access-2","expires_in":86400,"refresh_token":"refresh-2","id_token":"a.b.c"}""",
    )

    private val server = AppAuthServer(
        RuntimeEnvironment.getApplication(),
        now = { 1_000L },
        tokenCall = { request ->
            tokenRequests += request
            answer(request)
        },
        post = { url, form, _ ->
            posts += url to form
            postAnswer
        },
    )

    private fun response(
        request: AuthorizationRequest = server.authorizationRequest(),
        state: String? = request.state,
        code: String? = "code",
        issuer: String? = null,
    ): AuthorizationResponse {
        val builder = AuthorizationResponse.Builder(request).setState(state).setAuthorizationCode(code)
        if (issuer != null) builder.setAdditionalParameters(mapOf("iss" to issuer))
        return builder.build()
    }

    private suspend fun exchangeError(result: Intent?): SignInFailedException =
        runCatching { server.exchange(result) }.exceptionOrNull() as SignInFailedException

    @Test
    fun theSignInRequestIsForThisAppWithPkce() {
        val request = server.authorizationRequest()

        assertEquals("TcYGbFJsvYa9VLEW", request.clientId)
        assertEquals("https://stikling.app/auth/android-callback", request.redirectUri.toString())
        assertEquals("openid profile email offline_access", request.scope)
        assertEquals("https://api.stikling.app/app", request.additionalParameters["resource"])
        assertNotNull(request.state)
        assertNotNull(request.nonce)
        assertEquals("S256", request.codeVerifierChallengeMethod)
        val hash = MessageDigest.getInstance("SHA-256").digest(request.codeVerifier!!.toByteArray(Charsets.US_ASCII))
        assertEquals(Base64.getUrlEncoder().withoutPadding().encodeToString(hash), request.codeVerifierChallenge)
    }

    @Test
    fun anAnswerThatMatchesTheRequestPasses() {
        server.checkResponse(response())
        server.checkResponse(response(issuer = "https://clerk.stikling.app"))
    }

    @Test
    fun anAnswerThatDoesNotMatchIsRefused() {
        for (bad in listOf(
            response(state = "someone else's"),
            response(code = null),
            response(issuer = "https://clerk.example.com"),
        )) {
            assertThrows(SignInFailedException::class.java) { server.checkResponse(bad) }
        }
    }

    @Test
    fun theCodeIsSwappedWithTheRequestsVerifier() = runTest {
        val request = server.authorizationRequest()

        val grant = server.exchange(response(request).toIntent())

        val sent = tokenRequests.single()
        assertEquals("authorization_code", sent.grantType)
        assertEquals("code", sent.authorizationCode)
        assertEquals(request.codeVerifier, sent.codeVerifier)
        assertEquals("https://api.stikling.app/app", sent.additionalParameters["resource"])
        assertEquals("access", grant.accessToken)
        assertEquals("refresh", grant.refreshToken)
        assertEquals(123_000L, grant.accessExpiresAt)
    }

    @Test
    fun anAnswerWithAnotherStateNeverReachesTheTokenEndpoint() = runTest {
        val error = exchangeError(response(state = "someone else's").toIntent())

        assertTrue(!error.cancelled)
        assertTrue(tokenRequests.isEmpty())
    }

    @Test
    fun closingTheSignInPageCountsAsCancelled() = runTest {
        assertTrue(exchangeError(null).cancelled)
        assertTrue(exchangeError(AuthorizationException.GeneralErrors.USER_CANCELED_AUTH_FLOW.toIntent()).cancelled)
    }

    @Test
    fun anErrorFromTheSignInPageIsNotACancel() = runTest {
        val denied = AuthorizationException.AuthorizationRequestErrors.ACCESS_DENIED.toIntent()

        assertTrue(!exchangeError(denied).cancelled)
    }

    @Test
    fun aRefreshPostsTheTokenWithTheSameResource() = runTest {
        val grant = server.refresh("old")

        assertTrue(tokenRequests.isEmpty())
        val (url, form) = posts.single()
        assertEquals("https://clerk.stikling.app/oauth/token", url)
        assertEquals(
            mapOf(
                "grant_type" to "refresh_token",
                "refresh_token" to "old",
                "client_id" to "TcYGbFJsvYa9VLEW",
                "resource" to "https://api.stikling.app/app",
            ),
            form,
        )
        assertEquals("access-2", grant.accessToken)
        assertEquals("refresh-2", grant.refreshToken)
        assertEquals(1_000L + 86_400_000L, grant.accessExpiresAt)
    }

    @Test
    fun aRefreshWithoutANewRefreshTokenKeepsNone() = runTest {
        postAnswer = HttpAnswer(200, """{"access_token":"access-2","expires_in":60}""")

        assertEquals(null, server.refresh("old").refreshToken)
    }

    @Test
    fun aDeadRefreshTokenIsRefused() = runTest {
        postAnswer = HttpAnswer(400, """{"error":"invalid_grant","error_description":"already used"}""")

        assertTrue(runCatching { server.refresh("old") }.exceptionOrNull() is RefreshRefusedException)
    }

    @Test
    fun aSpentTokenWithoutAnAccessTokenInTheAnswerIsRefused() = runTest {
        postAnswer = HttpAnswer(200, """{"token_type":"bearer"}""")

        assertTrue(runCatching { server.refresh("old") }.exceptionOrNull() is RefreshRefusedException)
    }

    @Test
    fun anAnswerThatWasCutOffCountsAsLostSoTheTokenIsSentOnceMore() = runTest {
        for (cut in listOf("", """{"access_token":"new","refr""")) {
            postAnswer = HttpAnswer(200, cut)

            val error = runCatching { server.refresh("old") }.exceptionOrNull()

            assertTrue(error is IOException)
            assertFalse(error is RefreshHttpException || error is RefreshNotSentException)
        }
    }

    @Test
    fun aServerErrorKeepsTheToken() = runTest {
        postAnswer = HttpAnswer(503, "")

        assertTrue(runCatching { server.refresh("old") }.exceptionOrNull() is IOException)
    }

    @Test
    fun aRefreshThatCannotReachClerkIsAnIoError() = runTest {
        val offline = AppAuthServer(RuntimeEnvironment.getApplication(), post = { _, _, _ -> throw IOException("offline") })

        assertTrue(runCatching { offline.refresh("old") }.exceptionOrNull() is IOException)
    }

    @Test
    fun revokingPostsTheRefreshToken() = runTest {
        server.revoke("old")

        val (url, form) = posts.single()
        assertEquals("https://clerk.stikling.app/oauth/token/revoke", url)
        assertEquals("old", form["token"])
        assertEquals("refresh_token", form["token_type_hint"])
        assertEquals("TcYGbFJsvYa9VLEW", form["client_id"])
    }

    @Test
    fun aRefusedRevokeIsAnError() = runTest {
        postAnswer = HttpAnswer(500, "")

        assertTrue(runCatching { server.revoke("old") }.exceptionOrNull() is IOException)
    }
}
