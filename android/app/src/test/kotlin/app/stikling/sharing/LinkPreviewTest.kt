package app.stikling.sharing

import app.stikling.core.storage.MainSpaces
import app.stikling.core.storage.RawRecord
import app.stikling.storage.contract.MemoryRecordStore
import kotlin.time.Instant
import kotlinx.coroutines.runBlocking
import kotlinx.datetime.TimeZone
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

private val space = MainSpaces.collection

private fun id(n: Int) = "abcdef00-1234-4567-89ab-${n.toString().padStart(12, '0')}"

private fun record(kind: String, json: String) = RawRecord.read(space, kind, json)

private fun plant(n: Int, json: String) = record("plants", """{"id":"${id(n)}",$json}""")

private fun propagation(n: Int, json: String) = record("propagations", """{"id":"${id(n)}",$json}""")

private fun photo(n: Int, subject: Int, json: String) =
    record("photos", """{"id":"${id(n)}","subjectId":"${id(subject)}",$json}""")

private suspend fun MemoryRecordStore.preview(
    subject: Int,
    propagation: Boolean = false,
    unnamed: String = "Unnamed plant",
) = loadLinkPreview(this, space, id(subject), propagation, TimeZone.UTC, unnamed, "Name unknown")

class LinkPreviewTest {
    private val memory = MemoryRecordStore()

    @Test fun propagationPhotosFromANumericWebBackupReachTheShareSheet() = runBlocking {
        memory.saveLocal(listOf(
            propagation(2, """"nickname":"Mint""""),
            photo(10, 2, """"subjectType":1,"takenAt":"2026-03-04T09:00:00Z""""),
            photo(11, 2, """"subjectType":"1","takenAt":"2026-03-05T09:00:00Z""""),
            photo(12, 2, """"subjectType":2,"takenAt":"2026-03-06T09:00:00Z""""),
        ))
        assertEquals(listOf(id(10), id(11)), memory.preview(2, propagation = true)!!.photos.map { it.id })
    }

    @Test fun rootingPhotosStopOnPottingDay() = runBlocking {
        memory.saveLocal(listOf(
            plant(1, """"fromPropagationId":"${id(2)}","acquiredOn":"2026-03-04""""),
            propagation(2, """"nickname":"Cutting""""),
            photo(3, 2, """"subjectType":"Propagation","takenAt":"2026-03-04T22:00:00Z""""),
            photo(4, 2, """"subjectType":"Propagation","takenAt":"2026-03-05T00:00:00Z""""),
        ))
        val preview = memory.preview(1)!!
        assertEquals(listOf(id(3)), preview.photos.map { it.id })
        assertNull(preview.coverPhoto(setOf(id(3))))
    }

    @Test
    fun ownPhotosOldestFirst() = runBlocking {
        memory.saveLocal(listOf(
            plant(1, """"nickname":"Monstera""""),
            photo(10, 1, """"subjectType":"Plant","takenAt":"2024-03-01T12:00:00Z""""),
            photo(11, 1, """"subjectType":"Plant","takenAt":"2024-01-15T12:00:00Z""""),
            photo(12, 1, """"subjectType":"Plant","takenAt":"2024-02-01T12:00:00Z","isReference":true"""),
            photo(13, 1, """"subjectType":"Plant","takenAt":"2024-02-01T12:00:00Z","deletedAt":"2024-02-02T12:00:00Z""""),
            photo(14, 2, """"subjectType":"Plant","takenAt":"2024-02-01T12:00:00Z""""),
        ))

        val preview = memory.preview(1)!!
        assertEquals(listOf(id(11), id(10)), preview.photos.map { it.id })
        assertEquals(Instant.parse("2024-01-15T12:00:00Z"), preview.photos[0].takenAt)
    }

    @Test
    fun missingDeletedOrBadSubjectIsNull() = runBlocking {
        memory.saveLocal(listOf(
            plant(1, """"nickname":"Monstera","deletedAt":"2024-02-02T12:00:00Z""""),
        ))
        assertNull(memory.preview(1))
        assertNull(memory.preview(2))
        assertNull(loadLinkPreview(memory, space, "not a guid", false, TimeZone.UTC, "Unnamed plant", "Name unknown"))
    }

    @Test
    fun nicknameWinsAndLatinFollows() = runBlocking {
        memory.saveLocal(listOf(
            plant(1, """"nickname":"Monstera","genus":"monstera","species":"DELICIOSA","cultivar":"\"Thai Constellation\"""""),
        ))

        val preview = memory.preview(1)!!
        assertEquals("Monstera", preview.name)
        assertEquals("Monstera deliciosa", preview.latin)
        assertEquals("Thai Constellation", preview.cultivar)
    }

    @Test
    fun botanicalNameWithoutNickname() = runBlocking {
        memory.saveLocal(listOf(
            plant(1, """"genus":"monstera","species":"deliciosa","cultivar":"Thai","nameNote":"Variegated""""),
        ))

        val preview = memory.preview(1)!!
        assertEquals("Monstera deliciosa 'Thai' Variegated", preview.name)
        assertNull(preview.latin)
        assertNull(preview.cultivar)
    }

    @Test
    fun qualifierWordsAndFallbacks() = runBlocking {
        memory.saveLocal(listOf(
            plant(1, """"genus":"monstera","species":"deliciosa","nameQualifier":"Cf""""),
            plant(2, """"genus":"monstera","nameQualifier":"Sp""""),
            plant(3, """"nameQualifier":"Unknown""""),
            plant(4, """"genus":"  """"),
            propagation(5, """"genus":"  """"),
        ))

        assertEquals("Monstera cf. deliciosa", memory.preview(1)!!.name)
        assertEquals("Monstera sp.", memory.preview(2)!!.name)
        assertEquals("Name unknown", memory.preview(3)!!.name)
        assertEquals("Unnamed plant", memory.preview(4)!!.name)
        assertEquals("Unnamed propagation", memory.preview(5, propagation = true, unnamed = "Unnamed propagation")!!.name)
    }

    @Test
    fun coverIsTheChosenPhotoThenTheNewest() = runBlocking {
        memory.saveLocal(listOf(
            plant(1, """"nickname":"Monstera","coverPhotoId":"${id(11)}""""),
            photo(10, 1, """"subjectType":"Plant","takenAt":"2024-03-01T12:00:00Z""""),
            photo(11, 1, """"subjectType":"Plant","takenAt":"2024-01-15T12:00:00Z""""),
        ))

        val preview = memory.preview(1)!!
        assertEquals(id(11), preview.coverPhotoId)
        assertEquals(id(11), preview.coverPhoto(emptySet())?.id)
        assertEquals(id(10), preview.coverPhoto(setOf(id(11)))?.id)
        assertNull(preview.coverPhoto(setOf(id(10), id(11))))
        assertEquals(listOf(id(10)), preview.shownPhotos(setOf(id(11))).map { it.id })
    }

    @Test
    fun unparseableTakenAtSortsLast() = runBlocking {
        memory.saveLocal(listOf(
            plant(1, """"nickname":"Monstera""""),
            photo(10, 1, """"subjectType":"Plant","takenAt":"not a date""""),
            photo(11, 1, """"subjectType":"Plant","takenAt":"2024-01-15T12:00:00Z""""),
        ))

        val preview = memory.preview(1)!!
        assertEquals(listOf(id(11), id(10)), preview.photos.map { it.id })
        assertNull(preview.photos[1].takenAt)
    }

    @Test
    fun propagationReadsOnlyPropagationPhotos() = runBlocking {
        memory.saveLocal(listOf(
            propagation(2, """"nickname":"Stikling""""),
            photo(10, 2, """"subjectType":"Propagation","takenAt":"2024-01-15T12:00:00Z""""),
            photo(11, 2, """"subjectType":"Plant","takenAt":"2024-01-15T12:00:00Z""""),
            photo(12, 2, """"takenAt":"2024-01-15T12:00:00Z""""),
        ))

        val preview = memory.preview(2, propagation = true)!!
        assertEquals(listOf(id(10)), preview.photos.map { it.id })
    }

    @Test
    fun plantReadsAPhotoWithoutSubjectTypeAsItsOwn() = runBlocking {
        memory.saveLocal(listOf(
            plant(1, """"nickname":"Monstera""""),
            photo(10, 1, """"takenAt":"2024-01-15T12:00:00Z""""),
        ))

        val preview = memory.preview(1)!!
        assertEquals(listOf(id(10)), preview.photos.map { it.id })
    }

    @Test
    fun cleanLinkTextTrimsAndEmptiesToNull() {
        assertEquals("Monstera", cleanLinkText("  Monstera  "))
        assertNull(cleanLinkText("   "))
        assertNull(cleanLinkText(null))
    }

    @Test
    fun ownLinkWordsSavesOnlyWordsThatDiffer() {
        assertEquals("My words", ownLinkWords("My words", "App words"))
        assertNull(ownLinkWords("App words", "App words"))
        assertNull(ownLinkWords("  App words  ", "App words"))
        assertNull(ownLinkWords(null, "App words"))
        assertNull(ownLinkWords("   ", "App words"))
    }

    @Test
    fun toggleLeftOutAddsAndRemoves() {
        assertEquals(listOf(id(1)), toggleLeftOut(emptyList(), id(1)))
        assertEquals(emptyList<String>(), toggleLeftOut(listOf(id(1)), id(1)))
        assertEquals(listOf(id(1), id(2)), toggleLeftOut(listOf(id(1)), id(2)))
    }
}
