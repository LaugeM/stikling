package app.stikling.core.stats

import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.serialization.json.*
import kotlin.test.*

class YearDeckMediaTest {
    private fun id(n: Int) = "00000000-0000-4000-8000-" + n.toString().padStart(12, '0')
    private fun plant(n: Int, cover: Int? = null, dead: Boolean = false) = buildJsonObject {
        put("id", id(n)); put("nickname", "Fixture $n"); put("acquiredOn", "2024")
        if (cover != null) put("coverPhotoId", id(cover))
        if (dead) { put("status", "Died"); put("causeOfDeath", "PRIVATE"); put("statusSince", "2024-06-01") }
    }
    private fun photo(n: Int, subject: Int, date: String, kind: String = "Plant", reference: Boolean = false,
        received: Boolean = false) = buildJsonObject {
        put("id", id(n)); put("subjectId", id(subject)); put("subjectType", kind); put("takenAt", date+"T12:00:00Z")
        if (reference) put("isReference", true)
        if (received) put("receivedHistoryId", id(998))
        if (n==101) putJsonObject("Frame") { put("X", .2); put("Y", .7); put("Zoom", 1.5) }
    }
    @Test fun chosenCoverAndGrowthEndpointsMatchYearCardsAndPrivatePhotosStayOut() {
        val plants = listOf(plant(1,101),plant(2),plant(3),plant(4),plant(5,501,true))
        val batch = buildJsonObject { put("id",id(6)); put("nickname","Cutting"); put("startedOn","2024-01-01")
            put("rootedOn","2024-01-04"); put("coverPhotoId",id(601)) }
        val photos = listOf(photo(100,1,"2024-01-01"),photo(101,1,"2024-04-01"),photo(102,1,"2024-06-01"),
            photo(201,2,"2024-06-04"),photo(301,3,"2024-06-05"),photo(401,4,"2024-06-06"),photo(501,5,"2024-07-07"),
            photo(601,6,"2023-12-30","Propagation"), photo(602,6,"2024-01-09","Propagation"),
            photo(800,1,"2024-12-01",reference=true), photo(801,1,"2024-12-02",received=true))
        val y = year(2024, LocalDate(2025,1,1),"en",setOf("Died"),plants,listOf(batch),photos,emptyList(),TimeZone.UTC)
        assertEquals(YearPhoto(id(101), .2,.7,1.5), y.media.title)
        assertEquals(y.media.title,y.media.most)
        assertEquals(id(601),y.media.quickest?.id)
        assertEquals(id(100),y.media.before?.id);assertEquals(id(102),y.media.after?.id)
        assertEquals(listOf(102,401,301,201,602).map(::id),y.media.collage.map { it.id })
        assertEquals(id(5), y.lost.single().subject.id)
        assertTrue(y.cards.flatMap { y.media.forCard(it,y.media.collage.map(YearPhoto::id)) }.none { it.id in setOf(id(501),id(800),id(801)) })
        assertTrue(y.media.forCard("lost",emptyList()).isEmpty())
    }

    @Test fun swappingCollagePreservesOrderAndCannotDuplicateOrRestoreInvalidPhotos() {
        val candidates=(1..14).map(::id);val initial=yearCollage(candidates,emptyList(),YearCardFormat.Square)
        assertEquals(9,initial.size);val swapped=swapYearPhoto(candidates,initial,0)
        assertEquals(candidates[9],swapped[0]);assertEquals(initial.drop(1),swapped.drop(1))
        assertEquals(swapped,yearCollage(candidates,swapped,YearCardFormat.Square))
        assertEquals(candidates.take(12),yearCollage(candidates,swapped,YearCardFormat.Story))
        assertEquals(candidates.drop(1).take(9),yearCollage(candidates.drop(1),initial,YearCardFormat.Square))
        assertEquals(initial,swapYearPhoto(initial,initial,0))
    }
    @Test fun onlyIncludedCardsAreExportedInPresentationOrderAndVideoHasWebTiming() {
        val selected = includedYearCards(listOf("title","plants-added","collage"),setOf("plants-added","lost"))
        assertEquals(listOf("title","collage"),selected)
        assertEquals(listOf(YearVideoShot("title",0,3000), YearVideoShot("collage",3000,4500)),yearVideoShots(selected))
        assertEquals(400L,YEAR_VIDEO_FADE_MILLIS)
        assertTrue(yearVideoShots(emptyList()).isEmpty())
    }
}
