package app.stikling.core.plants

import app.stikling.core.problems.LightFit
import app.stikling.core.storage.RecordSpace
import app.stikling.core.storage.RecordStore
import app.stikling.core.storedRecord
import app.stikling.core.sync.CollectionRole
import app.stikling.core.today.TodayStore
import kotlinx.coroutines.test.runTest
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.serialization.json.JsonObject
import kotlin.test.Test
import kotlin.test.assertEquals

/** Actual synthetic records through the profile loader, including the .NET enum's numeric fallback. */
class ProfileLightFactsTest {
    private val id = "00000000-0000-4000-8000-000000000001"
    private suspend fun read(fields: String, role: CollectionRole = CollectionRole.Viewer, language: String = "en"): ProfileLightFacts {
        val empty = TodayStore(JsonObject(emptyMap()))
        val store = object : RecordStore by empty {
            override suspend fun list(space: RecordSpace, kind: String) =
                if (kind == "plants") listOf(storedRecord(space, kind, """{"id":"$id","nickname":"Fern"$fields}""", false))
                else emptyList()
            override suspend fun findMany(space: RecordSpace, kind: String, ids: Collection<String>) =
                list(space, kind).filter { it.key.id in ids }
        }
        return PlantReader(store, empty.space, TimeZone.UTC)
            .page(id, language, null, role, LocalDate(2026, 12, 31))!!.profileLight
    }

    @Test fun anUnknownDesiredLightIsNotTreatedAsUnset() = runTest {
        val value = read(""","light":1,"likesLight":91""")
        assertEquals(ProfileLightFacts(1, 91), value)
        assertEquals(LightFit.Darker, value.fit)
    }

    @Test fun anUnknownStandingLightIsNotTreatedAsUnset() = runTest {
        val value = read(""","light":91,"likesLight":1""")
        assertEquals(ProfileLightFacts(91, 1), value)
        assertEquals(LightFit.Brighter, value.fit)
    }

    @Test fun knownAndMissingValuesRetainTheirMeaningForAllRoles() = runTest {
        for (role in CollectionRole.entries) for (language in listOf("da", "en")) {
            assertEquals(ProfileLightFacts(null, null), read("", role, language))
            assertEquals(ProfileLightFacts(1, null), read(""","light":"Medium","likesLight":null""", role, language))
            assertEquals(ProfileLightFacts(null, 2), read(""","likesLight":"BrightIndirect" """, role, language))
            val known = read(""","light":"Medium","likesLight":"DirectSun" """, role, language)
            assertEquals(ProfileLightFacts(1, 3), known)
            assertEquals(LightFit.Darker, known.fit)
            assertEquals(null, read(""","light":2,"likesLight":"BrightIndirect" """, role, language).fit)
        }
    }

    @Test fun signedNumericAndDifferentlyCasedFieldsKeepWebValues() = runTest {
        val value = read(""","Light":-1,"LikesLight":"91" """)
        assertEquals(ProfileLightFacts(-1, 91), value)
        assertEquals(LightFit.Darker, value.fit)
    }
}
