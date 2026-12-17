package app.stikling.account

/**
 * Clerk's production instance and the app's public OAuth client. The client id is public: it is
 * also in the API's Bicep parameters, and a public client has no secret.
 */
internal object AccountConfig {
    const val ISSUER = "https://clerk.stikling.app"
    const val AUTHORIZATION_ENDPOINT = "$ISSUER/oauth/authorize"
    const val TOKEN_ENDPOINT = "$ISSUER/oauth/token"
    const val REVOCATION_ENDPOINT = "$ISSUER/oauth/token/revoke"
    const val JWKS_URI = "$ISSUER/.well-known/jwks.json"

    const val CLIENT_ID = "TcYGbFJsvYa9VLEW"

    /** A verified App Link. It has to match the redirect saved for the client in Clerk exactly. */
    const val REDIRECT_URI = "https://stikling.app/auth/android-callback"
    const val SCOPES = "openid profile email offline_access"

    /** Asked for on every token request, so the access token carries the API's app audience. */
    const val RESOURCE = "https://api.stikling.app/app"

    const val API_BASE = "https://api.stikling.app"
}
