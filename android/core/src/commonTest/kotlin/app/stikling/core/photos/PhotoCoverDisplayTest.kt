package app.stikling.core.photos

import app.stikling.core.sync.wireJson
import app.stikling.core.today.TodayStore
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.jsonObject

class PhotoCoverDisplayTest {
    private val subject = "abcdef00-1234-4567-89ab-000000000001"
    private val chosen = "abcdef00-1234-4567-89ab-000000000011"
    private val other = "abcdef00-1234-4567-89ab-000000000022"

    private suspend fun shown(cover: String?, metadata: String? = null, kind: String = "plants"): String? {
        val extra = metadata?.let { """,{"id":"$chosen",$it}""" }.orEmpty()
        val field = cover?.let { ""","coverPhotoId":"$it"""" }.orEmpty()
        val store = TodayStore(wireJson.parseToJsonElement("""
            {"$kind":[{"id":"$subject","nickname":"A"$field}],"photos":[
              {"id":"$other","subjectId":"$subject","takenAt":"2026-02-01T10:00:00Z"}$extra]}
        """).jsonObject)
        return PhotoDestinations.load(store, store.space, vectorZone, "en").all.single().coverId
    }

    @Test
    fun aChosenCoverIsShownWhileItsRecordIsStillOnTheWay() = runTest {
        for (kind in listOf("plants", "propagations")) assertEquals(chosen, shown(chosen, kind = kind))
    }

    @Test
    fun noCoverIsInferredFromLocalPhotos() = runTest {
        for (kind in listOf("plants", "propagations")) assertNull(shown(null, kind = kind))
    }

    @Test
    fun aKnownReferenceOrDeletedCoverIsNotReplacedByAnotherPhoto() = runTest {
        assertNull(shown(chosen, """"SubjectId":"$subject","subjectType":"Plant","isReference":true"""))
        assertNull(shown(chosen, """"deletedAt":"2026-02-03T00:00:00Z""""))
    }

    @Test
    fun theLastWebFieldSpellingDecidesWhetherAPhotoIsHidden() = runTest {
        assertNull(shown(chosen, """"subjectId":"$subject","subjectType":"Pot","SubjectType":1,"isReference":false,"IsReference":true"""))
        assertNull(shown(chosen, """"deletedAt":null,"DeletedAt":"2026-02-03T00:00:00Z""""))
        assertEquals(chosen, shown(chosen, """"isReference":true,"IsReference":false,"deletedAt":"2026-02-03T00:00:00Z","DeletedAt":null"""))
    }

    @Test
    fun aReferenceOfAnotherSubjectKindIsNotInTheWebsHiddenSet() = runTest {
        assertEquals(chosen, shown(chosen, """"SubjectType":"Wish","IsReference":true"""))
    }

    @Test
    fun thePhotoOwnerAndCaptureTimeDoNotDecideWhatAChosenCoverShows() = runTest {
        assertEquals(chosen, shown(chosen, """"SubjectId":"$subject","TakenAt":"2026-01-01T00:00:00Z""""))
    }
}
