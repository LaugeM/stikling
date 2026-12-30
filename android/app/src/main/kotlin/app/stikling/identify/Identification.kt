package app.stikling.identify

import app.stikling.BuildConfig
import app.stikling.account.AccountConfig
import app.stikling.account.Login
import app.stikling.core.names.PlantNames
import app.stikling.core.plantform.PlantFormDraft
import io.ktor.client.HttpClient
import io.ktor.client.engine.android.Android
import io.ktor.client.request.*
import io.ktor.client.request.forms.*
import io.ktor.client.statement.bodyAsText
import io.ktor.http.*
import java.io.IOException
import kotlin.time.Clock
import kotlinx.coroutines.CancellationException
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime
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

// A redirect may not pass the photo on.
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
    jpeg: ByteArray, language: String, http: HttpClient = client,
    /** What to go on with after a token was refused, as for sync: a new one the first time, and a sign-out the second. */
    unauthorized: suspend (rejected: String, retried: Boolean) -> String? = { _, _ -> null },
    token: suspend () -> String?,
): Answer {
    suspend fun send(bearer: String) =
        http.post("${AccountConfig.API_BASE}/identify") {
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
    try {
        val bearer = token() ?: return Answer(problem = Problem.Account)
        var response = send(bearer)
        // A refused token is turned away before anything is counted, so asking again costs no identification
        if (response.status == HttpStatusCode.Unauthorized) {
            val renewed = unauthorized(bearer, false) ?: return Answer(problem = Problem.Account)
            response = send(renewed)
            if (response.status == HttpStatusCode.Unauthorized) {
                val _ = unauthorized(renewed, true)
            }
        }
        return when (response.status.value) {
            200 -> {
                val rows = json.parseToJsonElement(response.bodyAsText()).jsonObject.getValue("suggestions")
                Answer(json.decodeFromJsonElement<List<Suggestion>>(rows).filter {
                    it.genus.isNotBlank() && it.species.isNotBlank() && it.score in 0.0..1.0
                }.take(5))
            }
            401 -> Answer(problem = Problem.Account)
            429 -> {
                val reason = json.parseToJsonElement(response.bodyAsText()).jsonObject["reason"]?.jsonPrimitive?.content
                Answer(problem = when (reason) {
                    "person" -> Problem.Person
                    "total" -> Problem.Total
                    // Too many requests at once, which says nothing about the day
                    else -> Problem.Failed
                })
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

/** Remembers a limit the server gave, so no photo is sent in vain for the rest of its day, which is in UTC. */
internal class IdentificationLimits(private val clock: Clock = Clock.System) {
    private class Hit(val login: Login, val day: LocalDate, val problem: Problem)

    @Volatile private var hit: Hit? = null

    private fun today() = clock.now().toLocalDateTime(TimeZone.UTC).date

    fun reached(login: Login): Problem? =
        hit?.takeIf { it.day == today() && (it.problem == Problem.Total || it.login === login) }?.problem

    fun note(login: Login, answer: Answer) {
        val problem = answer.problem
        if (problem == Problem.Person || problem == Problem.Total) hit = Hit(login, today(), problem)
    }
}

internal val identificationLimits = IdentificationLimits()
