package app.stikling.core.problems

import app.stikling.core.plants.PlantPicture
import app.stikling.core.today.TodayStore
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.time.Instant
import kotlinx.coroutines.test.runTest
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject

class CasePhotoCaptionTest {
    @Test
    fun openingACasePhotoShowsItsOwnDateAndDescriptionWithThePlantName() = runTest {
        fun id(n: Int) = "abcdef00-1234-4567-89ab-" + n.toString().padStart(12, '0')
        val photo = id(4)
        val store = TodayStore(Json.parseToJsonElement("""
            {"plants":[{"id":"${id(1)}","nickname":"Fern"}],"pestCases":[{"id":"${id(2)}","startedOn":"2026-12-01"}],
             "timeline":[{"id":"${id(3)}","subjectType":"Plant","subjectId":"${id(1)}","kind":"Change","event":"Pest",
                "pestCaseId":"${id(2)}","photoIds":["$photo"]}],
             "photos":[{"id":"$photo","takenAt":"2026-12-12T13:00:00+02:00","description":"Draft","Description":"Silvery underside"}]}
        """).jsonObject)
        val book = ProblemReader(store, store.space, store.person, TimeZone.UTC).load(LocalDate(2026, 12, 21), "en")
        val item = book.cases.single().photos.single()
        assertEquals(PlantPicture(photo, Instant.parse("2026-12-12T11:00:00Z"), "Fern · Silvery underside"),
            item.picture(requireNotNull(item.plant.nickname)))
    }
}
