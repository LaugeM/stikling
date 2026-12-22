package app.stikling.account

import android.content.Context
import android.content.Intent
import androidx.core.net.toUri
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import net.openid.appauth.AuthorizationException
import net.openid.appauth.AuthorizationRequest
import net.openid.appauth.AuthorizationResponse
import net.openid.appauth.AuthorizationService
import net.openid.appauth.AuthorizationServiceConfiguration
import net.openid.appauth.AuthorizationServiceDiscovery
import net.openid.appauth.CodeVerifierUtil
import net.openid.appauth.NoClientAuthentication
import net.openid.appauth.ResponseTypeValues
import net.openid.appauth.TokenRequest
import net.openid.appauth.TokenResponse
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/** A status and body from Clerk. */
internal class HttpAnswer(val status: Int, val body: String) {
    override fun toString() = "HttpAnswer($status)"
}

/** Tokens from one answer of Clerk's token endpoint. */
internal class TokenGrant(
    val accessToken: String,
    val accessExpiresAt: Long,
    val refreshToken: String?,
    val idToken: String?,
) {
    override fun toString() = "TokenGrant(expiresAt=$accessExpiresAt)"
}

/** The sign-in didn't finish. [cancelled] is true when the person closed the page themselves. */
internal class SignInFailedException(val cancelled: Boolean, message: String, cause: Throwable? = null) :
    Exception(message, cause)

/** Clerk refused the refresh token: the sign-in is over and only a new one helps. */
internal class RefreshRefusedException(cause: Throwable? = null) : Exception("The refresh token was refused.", cause)

/** An HTTP failure is an answer, so it does not call for a token rotation retry. */
internal class RefreshHttpException(status: Int) : IOException("The refresh answered $status.")

/** The connection failed before any of the request was sent, so Clerk can't have seen it. */
internal class RefreshNotSentException(cause: IOException) : IOException("The request was not sent.", cause)

/** Everything the app asks of Clerk. [AccountSession] is the only caller. */
internal interface AuthServer {
    fun signInIntent(): Intent

    /** Checks the result of the sign-in page and swaps its code for tokens. */
    suspend fun exchange(result: Intent?): TokenGrant

    /**
     * Throws [RefreshRefusedException] when the token is no longer good. Throws an IOException when
     * Clerk can't be reached or its answer was cut off. [onSent] is called when the connection is
     * made, right before the token goes out.
     */
    suspend fun refresh(refreshToken: String, onSent: () -> Unit = {}): TokenGrant

    suspend fun revoke(refreshToken: String)
}

/**
 * Clerk through AppAuth: the sign-in page in a Custom Tab, PKCE with S256, and `state` and
 * `nonce` checked by AppAuth. [tokenCall] and [post] are seams for tests, which can't reach Clerk.
 */
internal class AppAuthServer(
    context: Context,
    private val now: () -> Long = System::currentTimeMillis,
    tokenCall: (suspend (TokenRequest) -> TokenResponse)? = null,
    post: (suspend (url: String, form: Map<String, String>, onSent: () -> Unit) -> HttpAnswer)? = null,
) : AuthServer {
    private val context = context.applicationContext
    private val service by lazy { AuthorizationService(this.context) }
    private val tokenCall = tokenCall ?: ::performTokenRequest
    private val post = post ?: ::postForm

    override fun signInIntent(): Intent = service.getAuthorizationRequestIntent(authorizationRequest())

    override suspend fun exchange(result: Intent?): TokenGrant {
        val data = result ?: throw SignInFailedException(cancelled = true, "No result from the sign-in page.")
        val response = AuthorizationResponse.fromIntent(data)
        if (response == null) {
            val error = AuthorizationException.fromIntent(data)
            val cancelled = error == null || error == AuthorizationException.GeneralErrors.USER_CANCELED_AUTH_FLOW
            throw SignInFailedException(cancelled, "The sign-in page returned an error.", error)
        }
        checkResponse(response)
        try {
            return grant(tokenCall(response.createTokenExchangeRequest(resource)))
        } catch (e: AuthorizationException) {
            throw SignInFailedException(cancelled = false, "Clerk didn't take the code.", e)
        }
    }

    /**
     * Posted here rather than through AppAuth. AppAuth checks an ID token in the answer and drops
     * the whole answer when that check fails, a phone clock more than 10 minutes off for one. By
     * then Clerk has rotated the refresh token, and the app would send the spent one again.
     */
    override suspend fun refresh(refreshToken: String, onSent: () -> Unit): TokenGrant {
        val answer = post(
            AccountConfig.TOKEN_ENDPOINT,
            mapOf(
                "grant_type" to "refresh_token",
                "refresh_token" to refreshToken,
                "client_id" to AccountConfig.CLIENT_ID,
                "resource" to AccountConfig.RESOURCE,
            ),
            onSent,
        )
        val json = runCatching { JSONObject(answer.body) }.getOrNull()
        if (answer.status !in 200..299) {
            val error = json?.optString("error")
            if (answer.status in 400..401 && error in finalErrors) throw RefreshRefusedException()
            throw RefreshHttpException(answer.status)
        }
        // Cut off on the way. Clerk took the token, and gives the same answer once more if asked soon.
        if (json == null) throw IOException("The answer from Clerk can't be read.")
        // Clerk took the token, so it is spent. Without a usable answer only a new sign-in helps.
        val access = json.optString("access_token")
        if (access.isEmpty()) throw RefreshRefusedException()
        val expiresIn = json.optLong("expires_in", 0L)
        return TokenGrant(
            accessToken = access,
            accessExpiresAt = now() + if (expiresIn > 0) expiresIn * 1000 else FALLBACK_LIFETIME_MS,
            refreshToken = json.optString("refresh_token").ifEmpty { null },
            idToken = null,
        )
    }

    override suspend fun revoke(refreshToken: String) {
        val answer = post(
            AccountConfig.REVOCATION_ENDPOINT,
            mapOf(
                "token" to refreshToken,
                "token_type_hint" to "refresh_token",
                "client_id" to AccountConfig.CLIENT_ID,
            ),
            {},
        )
        if (answer.status !in 200..299) throw IOException("Revoking answered ${answer.status}.")
    }

    internal fun authorizationRequest(): AuthorizationRequest =
        AuthorizationRequest.Builder(
            configuration,
            AccountConfig.CLIENT_ID,
            ResponseTypeValues.CODE,
            AccountConfig.REDIRECT_URI.toUri(),
        )
            .setScope(AccountConfig.SCOPES)
            // The builder already makes a verifier with S256, a state and a nonce. Set the
            // verifier explicitly so a change of default in AppAuth can't drop PKCE.
            .setCodeVerifier(CodeVerifierUtil.generateRandomCodeVerifier())
            .setAdditionalParameters(resource)
            .build()

    /** AppAuth has already compared `state`. These checks make sure nothing else slipped through. */
    internal fun checkResponse(response: AuthorizationResponse) {
        val request = response.request
        fun refuse(why: String): Nothing = throw SignInFailedException(cancelled = false, why)
        if (request.state == null || response.state != request.state) refuse("The state doesn't match.")
        if (request.codeVerifier == null || request.codeVerifierChallengeMethod != "S256") {
            refuse("The request had no S256 code challenge.")
        }
        if (request.clientId != AccountConfig.CLIENT_ID || request.redirectUri.toString() != AccountConfig.REDIRECT_URI) {
            refuse("The request was not this app's.")
        }
        if (response.authorizationCode.isNullOrEmpty()) refuse("No code in the answer.")
        // RFC 9207: Clerk names itself in the callback. AppAuth doesn't read it.
        val issuer = response.additionalParameters["iss"]
        if (issuer != null && issuer != AccountConfig.ISSUER) refuse("The answer came from another issuer.")
    }

    private fun grant(response: TokenResponse): TokenGrant {
        val access = response.accessToken
        if (access.isNullOrEmpty()) throw IOException("No access token in the answer.")
        return TokenGrant(
            accessToken = access,
            accessExpiresAt = response.accessTokenExpirationTime ?: (now() + FALLBACK_LIFETIME_MS),
            refreshToken = response.refreshToken,
            idToken = response.idToken,
        )
    }

    private suspend fun performTokenRequest(request: TokenRequest): TokenResponse =
        suspendCancellableCoroutine { continuation ->
            service.performTokenRequest(request, NoClientAuthentication.INSTANCE) { response, error ->
                when {
                    response != null -> continuation.resume(response)
                    else -> continuation.resumeWithException(
                        error ?: AuthorizationException.GeneralErrors.SERVER_ERROR,
                    )
                }
            }
        }

    private suspend fun postForm(
        url: String, form: Map<String, String>, onSent: () -> Unit,
    ): HttpAnswer = withContext(Dispatchers.IO) {
        val body = form.entries.joinToString("&") { (k, v) ->
            "${URLEncoder.encode(k, "UTF-8")}=${URLEncoder.encode(v, "UTF-8")}"
        }.encodeToByteArray()
        val connection = URL(url).openConnection() as HttpURLConnection
        try {
            connection.requestMethod = "POST"
            connection.connectTimeout = CONNECT_TIMEOUT_MS
            connection.readTimeout = READ_TIMEOUT_MS
            connection.doOutput = true
            connection.setRequestProperty("Content-Type", "application/x-www-form-urlencoded")
            connection.setRequestProperty("Accept", "application/json")
            // A fixed-length body can't be sent again by the HTTP stack on its own, which would
            // spend Clerk's one replay of a rotated refresh token without the app knowing.
            connection.setFixedLengthStreamingMode(body.size)
            try {
                connection.connect()
            } catch (e: IOException) {
                throw RefreshNotSentException(e)
            }
            onSent()
            connection.outputStream.use { it.write(body) }
            val status = connection.responseCode
            val stream = if (status in 200..299) connection.inputStream else connection.errorStream
            HttpAnswer(status, stream?.use { it.readBytes().decodeToString() }.orEmpty())
        } finally {
            connection.disconnect()
        }
    }

    companion object {
        // Short enough that an attempt which waits out both can be made again inside the 30 seconds
        // where Clerk takes the same token once more. See the retry in AccountSession.
        const val CONNECT_TIMEOUT_MS = 8_000
        const val READ_TIMEOUT_MS = 10_000
        private const val FALLBACK_LIFETIME_MS = 5 * 60_000L
        private val resource = mapOf("resource" to AccountConfig.RESOURCE)

        /** The errors that mean the refresh token itself won't work again (RFC 6749 5.2). */
        private val finalErrors = setOf("invalid_grant", "invalid_client", "unauthorized_client")

        /**
         * Built from constants rather than fetched, so sign-in needs one request less. With a
         * discovery document AppAuth also checks the ID token's issuer.
         */
        val configuration: AuthorizationServiceConfiguration by lazy {
            AuthorizationServiceConfiguration(
                AuthorizationServiceDiscovery(
                    JSONObject()
                        .put("issuer", AccountConfig.ISSUER)
                        .put("authorization_endpoint", AccountConfig.AUTHORIZATION_ENDPOINT)
                        .put("token_endpoint", AccountConfig.TOKEN_ENDPOINT)
                        .put("revocation_endpoint", AccountConfig.REVOCATION_ENDPOINT)
                        .put("jwks_uri", AccountConfig.JWKS_URI)
                        .put("response_types_supported", JSONArray(listOf("code")))
                        .put("subject_types_supported", JSONArray(listOf("public")))
                        .put("id_token_signing_alg_values_supported", JSONArray(listOf("RS256"))),
                ),
            )
        }
    }
}
