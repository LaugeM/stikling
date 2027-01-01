package app.stikling.speciesfacts

import app.stikling.account.AccountConfig
import app.stikling.core.speciesfacts.FactName
import app.stikling.core.speciesfacts.SpeciesFacts
import io.ktor.client.HttpClient
import io.ktor.client.engine.android.Android
import io.ktor.client.request.get
import io.ktor.client.request.parameter
import io.ktor.client.statement.bodyAsText
import java.io.IOException
import java.net.URI
import java.net.URISyntaxException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

internal sealed interface FactsAnswer {
    data object Offline : FactsAnswer
    data object Failed : FactsAnswer
    data class Found(val body: SpeciesFacts) : FactsAnswer
}

// No token, collection, analytics, redirect, disk cache, or vendor service in this client.
private val publicClient by lazy {
    HttpClient(Android) {
        followRedirects = false
        engine { connectTimeout = 12_000; socketTimeout = 15_000 }
    }
}

internal suspend fun fetchSpeciesFacts(name: FactName, language: String, http: HttpClient = publicClient): FactsAnswer =
    try {
        val response = http.get("${AccountConfig.API_BASE}/plant-facts") {
            parameter("genus", name.genus)
            name.species?.let { parameter("species", it) }
            parameter("language", if (language == "da") "da" else "en")
        }
        if (response.status.value != 200) FactsAnswer.Failed
        else FactsAnswer.Found(SpeciesFacts.read(response.bodyAsText()))
    } catch (e: CancellationException) {
        throw e
    } catch (_: IOException) {
        currentCoroutineContext().ensureActive()
        FactsAnswer.Offline
    } catch (_: Exception) {
        currentCoroutineContext().ensureActive()
        FactsAnswer.Failed
    }

/** Never hand an intent/file/custom scheme to Android. A bad source link is still credited in text. */
internal fun creditAddress(text: String?, wikipedia: Boolean): String? {
    if (text.isNullOrBlank()) return null
    return try {
        val uri = URI(text)
        val host = uri.host ?: return null
        val scheme = uri.scheme?.lowercase()
        text.takeIf {
            uri.rawUserInfo == null && (scheme == "https" || scheme == "http") &&
                (!wikipedia || (scheme == "https" && host.endsWith(".wikipedia.org", ignoreCase = true)))
        }
    } catch (_: URISyntaxException) { null }
}
