package app.stikling.receiving

import app.stikling.account.AccountConfig
import app.stikling.core.receiving.ShareCopy
import app.stikling.core.sync.PhotoRules
import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.util.UUID
import kotlinx.coroutines.*

private val tokenPattern = Regex("[A-Za-z0-9_-]{22}")
// As on the web, what an app or a site puts after the code doesn't matter.
private val linkPattern = Regex("https://stikling\\.app/received/([A-Za-z0-9_-]{22})/?(?:[?#].*)?",
    setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))

internal fun receivedToken(link: String): String? = linkPattern.matchEntire(link)?.groupValues?.get(1)

internal enum class LinkError { Gone, NotFound, Offline, Unreadable }
internal class LinkFailure(val problem: LinkError) : Exception()

/** Public GETs use no account session. Neither the paste nor the response can supply an address. */
internal class SharedCopies(
    private val connect: (URL) -> HttpURLConnection = { it.openConnection() as HttpURLConnection },
) {
    suspend fun copy(token: String) = withContext(Dispatchers.IO) {
        val bytes = get(token, null, 8 * 1024 * 1024)
        try {
            ShareCopy.read(bytes.decodeToString(throwOnInvalidSequence = true))
        } catch (_: Exception) {
            // The server answered, so this is a kind of copy a newer version makes.
            throw LinkFailure(LinkError.Unreadable)
        }
    }

    suspend fun photo(token: String, id: String) = withContext(Dispatchers.IO) {
        repeat(5) { attempt ->
            try {
                return@withContext get(token, id, PhotoRules.MAX_IMAGE_BYTES).also { require(PhotoRules.reads(it)) }
            } catch (e: RateLimited) {
                if (attempt == 4) throw e
                delay(e.seconds * 1000L)
            }
        }
        throw LinkFailure(LinkError.Offline)
    }

    private class RateLimited(val seconds: Int) : Exception()

    private suspend fun get(token: String, photo: String?, limit: Int): ByteArray {
        require(tokenPattern.matches(token))
        val path = if (photo == null) "copy" else {
            require(UUID.fromString(photo).toString() == photo)
            "photos/$photo/full"
        }
        val url = URL("${AccountConfig.API_BASE}/s/$token/$path")
        val http = connect(url)
        return coroutineScope {
            // Reading blocks, so only closing the connection stops it at once when the person cancels.
            val closing = launch(start = CoroutineStart.UNDISPATCHED) {
                try { awaitCancellation() } finally { http.disconnect() }
            }
            try { read(http, limit) } finally { closing.cancel() }
        }
    }

    private suspend fun read(http: HttpURLConnection, limit: Int): ByteArray {
        http.instanceFollowRedirects = false
        http.useCaches = false
        http.connectTimeout = 10_000
        http.readTimeout = 20_000
        when (http.responseCode) {
            404 -> throw LinkFailure(LinkError.NotFound)
            429 -> throw RateLimited(http.getHeaderFieldInt("Retry-After", 1).coerceIn(1, 10))
            410 -> throw LinkFailure(LinkError.Gone)
            200 -> Unit
            else -> throw LinkFailure(LinkError.Offline)
        }
        return http.inputStream.use { input ->
            val result = ByteArrayOutputStream()
            val buffer = ByteArray(8192)
            while (true) {
                currentCoroutineContext().ensureActive()
                val count = input.read(buffer)
                if (count < 0) break
                require(result.size() + count <= limit)
                result.write(buffer, 0, count)
            }
            result.toByteArray()
        }
    }
}
