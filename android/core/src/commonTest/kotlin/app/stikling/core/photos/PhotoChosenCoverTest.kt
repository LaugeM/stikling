package app.stikling.core.photos

import app.stikling.core.sync.wireJson
import app.stikling.core.today.TodayStore
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.jsonObject

class PhotoChosenCoverTest {
    @Test
    fun theChosenCoverIsShownEvenWhenItsFieldWasSavedWithAnotherSpelling() = runTest {
        val plant = "abcdef00-1234-4567-89ab-000000000001"
        val chosen = "abcdef00-1234-4567-89ab-000000000011"
        val recent = "abcdef00-1234-4567-89ab-000000000022"
        val store = TodayStore(wireJson.parseToJsonElement("""
            {"plants":[{"id":"$plant","nickname":"A","coverPhotoId":null,"CoverPhotoId":"$chosen"}],"photos":[
              {"id":"$chosen","subjectId":"$plant","takenAt":"2026-01-01T10:00:00Z"},
              {"id":"$recent","subjectId":"$plant","takenAt":"2026-02-01T10:00:00Z"}]}
        """).jsonObject)
        val choice = PhotoDestinations.load(store, store.space, vectorZone, "en").all.single()
        assertEquals(chosen, choice.coverId, "A deliberate cover must take precedence over recency.")
    }
}
