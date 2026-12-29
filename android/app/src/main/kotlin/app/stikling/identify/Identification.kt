package app.stikling.identify

import app.stikling.BuildConfig
import app.stikling.account.AccountConfig
import app.stikling.core.names.PlantNames
import app.stikling.core.plantform.PlantFormDraft
import io.ktor.client.HttpClient
import io.ktor.client.engine.android.Android
import io.ktor.client.request.*
import io.ktor.client.request.forms.*
import io.ktor.client.statement.bodyAsText
import io.ktor.http.*
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.*

@Serializable
internal data class Suggestion(
    val genus: String, val species: String, val score: Double, val commonNames: List<String> = emptyList(),
) {
    fun fill(current: PlantFormDraft): PlantFormDraft {
        val retained = cultivar(current.text("genus"), current.text("species"), current.text("cultivar"))
        val named = current.write("genus", genus).write("species", species).write("cultivar", retained)
        // Sp. and a lost name both hide the species box. Make the guess visible.
        return if (PlantNames.showSpecies(current.choice("nameQualifier"))) named else named.pick("nameQualifier", "Cf")
    }

    fun cultivar(oldGenus: String, oldSpecies: String, cultivar: String) =
        if (oldGenus.trim().equals(genus, true) && oldSpecies.trim().equals(species, true)) cultivar else ""
}

internal enum class Problem { Account, Offline, Unavailable, Person, Total, Missing, Failed, Save }

internal data class Answer(val suggestions: List<Suggestion> = emptyList(), val problem: Problem? = null)

private val json = Json { ignoreUnknownKeys = true }

// Neither redirects nor a retry may pass the photo on or spend another identification.
private val client by lazy {
    HttpClient(Android) {
        followRedirects = false
        engine {
            connectTimeout = 15_000
            socketTimeout = 40_000
        }
    }
}

internal suspend fun identify(
    jpeg: ByteArray, language: String, http: HttpClient = client, token: suspend () -> String?,
): Answer {
    try {
        val bearer = token() ?: return Answer(problem = Problem.Account)
        val response = http.post("${AccountConfig.API_BASE}/identify") {
            bearerAuth(bearer)
            header("X-Stikling-Android", BuildConfig.VERSION_CODE)
            setBody(MultiPartFormDataContent(formData {
                append("lang", if (language == "da") "da" else "en")
                append("image", jpeg, Headers.build {
                    append(HttpHeaders.ContentType, "image/jpeg")
                    append(HttpHeaders.ContentDisposition, "filename=\"photo.jpg\"")
                })
            }))
        }
        return when (response.status.value) {
            200 -> {
                val rows = json.parseToJsonElement(response.bodyAsText()).jsonObject.getValue("suggestions")
                Answer(json.decodeFromJsonElement<List<Suggestion>>(rows).filter {
                    it.genus.isNotBlank() && it.species.isNotBlank() && it.score in 0.0..1.0
                }.take(5))
            }
            401, 403 -> Answer(problem = Problem.Account)
            429 -> {
                val reason = json.parseToJsonElement(response.bodyAsText()).jsonObject["reason"]?.jsonPrimitive?.content
                Answer(problem = if (reason == "person") Problem.Person else Problem.Total)
            }
            503 -> Answer(problem = Problem.Unavailable)
            else -> Answer(problem = Problem.Failed)
        }
    } catch (e: CancellationException) {
        throw e
    } catch (_: IOException) {
        return Answer(problem = Problem.Offline)
    } catch (_: Exception) {
        return Answer(problem = Problem.Failed)
    }
}
