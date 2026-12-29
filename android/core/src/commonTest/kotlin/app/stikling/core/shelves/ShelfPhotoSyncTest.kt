package app.stikling.core.shelves

import app.stikling.core.care.SubjectType
import app.stikling.core.lights.RoomScreenEdits
import app.stikling.core.photos.StoredPhoto
import app.stikling.core.storage.*
import app.stikling.core.sync.CollectionRole
import app.stikling.core.today.RecordWrite
import app.stikling.core.today.WriteContext
import kotlinx.datetime.TimeZone
import kotlinx.serialization.json.*
import kotlin.test.*
import kotlin.time.Instant

class ShelfPhotoSyncTest {
    private val space = RecordSpace(RecordOwner.Collection,"shelf-sync")
    private val now = Instant.parse("2026-01-02T10:00:00Z")
    private val stamp = "2026-01-01T10:00:00Z"
    private val role = CollectionRole.Editor
    private fun id(n: Int) = "abcd0000-0000-4000-8000-" + n.toString().padStart(12,'0')
    private val ctx = WriteContext(space,now,TimeZone.UTC,null) { id(90) }
    private fun row(kind: String, n: Int, body: JsonObjectBuilder.() -> Unit = {}) =
        RawRecord.read(space,kind,buildJsonObject { put("id",id(n)); body() }.toString())
    private fun hidden(row: RawRecord) = RawRecord.read(space,row.key.kind,JsonObject(row.data +
        mapOf("deletedAt" to JsonPrimitive(stamp),"DeletedAt" to JsonNull)).toString())
    private fun room(n: Int, merged: Int? = null) = row("places",n) {
        put("name","Shelf $n"); merged?.let { put("mergedIntoId",id(it)) }
    }
    private fun photo(n: Int) = row("photos",n) { put("subjectType","Place"); put("subjectId",id(1)) }
    private val plant = row("plants",3) { put("nickname","Blue") }
    private val batch = row("propagations",3) { put("nickname","Fern") }
    private fun dot(n: Int, picture: Int, type: SubjectType = SubjectType.Plant, body: JsonObjectBuilder.() -> Unit = {}) =
        row("photoMarks",n) { put("photoId",id(picture)); put("subjectId",id(3)); put("subjectType",type.name); body() }
    private fun shelf(photo: RawRecord, plants: List<RawRecord> = listOf(plant), batches: List<RawRecord> = emptyList(),
        marks: List<RawRecord> = emptyList(), places: List<RawRecord> = listOf(room(1))) =
        ShelfPhotoPageLoader.build(space,ctx.zone,role,"en",listOf(photo),marks,plants,batches,places)

    @Test fun aPickedPlaceMustStillExistForSyncWhenTheWaitingPhotoIsSaved() {
        val picked = room(1)
        val label = assertNotNull(shelf(photo(2)).list(picked.key.id).preset)
        val waiting = StoredPhoto(id(70),120,80,null,null,now)
        fun save(places: List<RawRecord>, pickedId: String): List<RecordWrite> {
            val current = RoomScreenEdits.places(places,ctx)
            val chosen = ShelfPhotoRules.placeForAdd(label,current,role,ctx,pickedId)
            return chosen.writes + ShelfPhotoRules.recordPhotos(requireNotNull(chosen.id),listOf(waiting),emptyList(),role,ctx)
        }
        val removed = hidden(picked)
        assertFailsWith<IllegalArgumentException> { save(listOf(removed,room(4)),picked.key.id) }
        assertNull(shelf(photo(2),places=listOf(removed)).placeName(picked.key.id))
        // Same reserved file, explicitly reassigned to a different room: only its metadata is created.
        val made = (save(listOf(removed,room(4)),id(4)).single() as RecordWrite.New).record
        assertEquals(waiting.id,made.key.id); assertEquals(JsonPrimitive(id(4)),made.data["subjectId"])
        assertTrue(removed.data.isDeletedByNameOnly())
    }

    @Test fun aRealMergeMayLeadThroughAMixedTombstoneButMustEndAtALivingPlace() {
        val link = hidden(room(1,4))
        val end = room(4)
        val label = assertNotNull(shelf(photo(2)).list(id(1)).preset)
        fun chosen(places: List<RawRecord>) = ShelfPhotoRules.placeForAdd(label,RoomScreenEdits.places(places,ctx),role,ctx,id(1))
        val moved = chosen(listOf(link,end))
        assertEquals(end.key.id,moved.id); assertTrue(moved.writes.isEmpty())
        assertFailsWith<IllegalArgumentException> { chosen(listOf(link,hidden(end))) }
    }

    @Test fun anOldMarkChoiceCannotAttachToAPhotoOrSubjectDeletedOnlyForSync() {
        val picture = photo(2)
        val failures = mutableListOf<String>()
        for (person in listOf(plant,batch)) {
            val choice = shelf(picture,batches=listOf(batch)).picks(id(2)).items.single { it.name == person.data["nickname"]!!.jsonPrimitive.content }
            for ((p,s) in listOf(hidden(picture) to person,picture to hidden(person))) {
                // Read-only access is separate from linking: the local photo need not disappear.
                val fresh = if (choice.kind == SubjectType.Plant) shelf(p,plants=listOf(s)) else shelf(p,plants=emptyList(),batches=listOf(s))
                assertTrue(fresh.picks(id(2)).items.isEmpty())
                assertEquals(p.isLiveForLinks(),assertNotNull(fresh.detail(id(2))).mayMark)
                val writes = try { ShelfPhotoRules.confirmMark(id(8),null,p,s,choice,id(2),ShelfPoint.center,role,ctx,emptyList(),null) }
                    catch (_: IllegalArgumentException) { continue }
                failures += "${if (p === picture) person.key.kind else "photo"}: ${writes.size} unexpected write(s)"
            }
        }
        assertTrue(failures.isEmpty(),failures.joinToString())
    }

    @Test fun deletingAPhotoReadsCoordinatesOnlyForItsOwnLivingDots() {
        val picture = photo(2)
        val own = dot(8,2)
        val goneElsewhere = dot(9,7) { put("x",JsonNull); put("deletedAt",stamp) }
        val goneHere = dot(10,2) { put("y",JsonNull); put("deletedAt",stamp) }
        val elsewhere = dot(11,7) { put("x",JsonNull) }
        val removed = ShelfPhotoRules.deletePhoto(id(2),picture,listOf(goneElsewhere,own,goneHere,elsewhere),role,ctx)
        val edits = removed.map { it as RecordWrite.Edit }
        assertEquals(listOf(own.key,picture.key),edits.map { it.key })
        for ((original,edit) in listOf(own,picture).zip(edits)) assertTrue(original.edit(edit.edits).data.isDeletedToAll())
    }

    @Test fun anOldPickUsesVisibleIdsAcrossBothSubjectTablesJustLikeTheFreshPicker() {
        val picture = photo(2)
        val choices = shelf(picture,batches=listOf(batch)).picks(id(2)).items
        val mismatches = mutableListOf<String>()
        for (choice in choices) {
            val isPlant = choice.kind == SubjectType.Plant
            val picked = if (isPlant) plant else batch
            val other = if (isPlant) batch else plant
            val otherType = if (isPlant) SubjectType.Propagation else SubjectType.Plant
            val opposite = dot(8,2,otherType)
            val faded = if (isPlant) row("propagations",3){put("stage","Failed")} else row("plants",3){put("status","GivenAway")}
            for ((counterpart,mark) in listOf(other to opposite, faded to opposite,
                null to opposite, row(other.key.kind,3){put("deletedAt",stamp)} to opposite,
                other to dot(9,7,otherType), other to dot(9,2,otherType){put("deletedAt",stamp)})) {
                val plants = if (isPlant) listOf(plant) else listOfNotNull(counterpart)
                val batches = if (isPlant) listOfNotNull(counterpart) else listOf(batch)
                val offered = shelf(picture,plants,batches,listOf(mark)).picks(id(2)).items.any { it.kind == choice.kind && it.id == choice.id }
                val accepted = try { ShelfPhotoRules.confirmMark(id(10),null,picture,picked,choice,id(2),ShelfPoint.center,role,ctx,
                    listOf(mark),counterpart).isNotEmpty() } catch (_: IllegalArgumentException) { false }
                if (accepted != offered) mismatches += "${choice.kind}, ${counterpart?.data}, ${mark.data}: picker=$offered, save=$accepted"
            }
        }
        assertTrue(mismatches.isEmpty(),mismatches.joinToString("\n"))
    }

    @Test fun theShelfButtonPresetAndTypedNameAllSaveOnTheRoomKeptFromOppositeMerges() {
        fun link(n: Int, other: Int, day: Int, mixed: Boolean) = row("places",n) {
            put("name","Shelf $n"); put("createdAt","2025-01-0${day}T10:00:00Z")
            put("mergedIntoId",id(other)); put("deletedAt",stamp)
            if (mixed) put("DeletedAt",JsonNull)
        }
        val file = StoredPhoto(id(70),120,80,null,null,now)
        // The older room has the larger id; one device merged it into the other and one did the opposite.
        for (mixed in listOf(false,true)) {
            val first = link(4,1,1,false)
            val second = link(1,4,2,mixed)
            val rooms = listOf(second,first)
            val current = RoomScreenEdits.places(rooms,ctx)
            val page = shelf(photo(2),places=rooms)
            val offered = page.list().rooms.single()
            val preset = assertNotNull(page.list(second.key.id).preset)
            assertEquals(first.key.id,offered.id); assertEquals(offered.name,preset)
            for ((name,picked) in listOf(preset to null, offered.name to offered.id, preset to second.key.id)) {
                val selected = ShelfPhotoRules.placeForAdd(name,current,role,ctx,picked)
                val writes = selected.writes + ShelfPhotoRules.recordPhotos(assertNotNull(selected.id),listOf(file),emptyList(),role,ctx)
                val saved = writes.single().record
                assertEquals(RecordKey(space,"photos",file.id),saved.key)
                assertEquals(first.key.id,saved.data.getValue("subjectId").jsonPrimitive.content)
            }
            // There is no survivor if a device has only received the first link, or if its end is simply deleted.
            val deleted = row("places",1) { put("deletedAt",stamp) }
            for (broken in listOf(listOf(first),listOf(first,deleted))) {
                assertFailsWith<IllegalArgumentException> {
                    ShelfPhotoRules.placeForAdd(offered.name,RoomScreenEdits.places(broken,ctx),role,ctx,offered.id)
                }
            }
        }
    }
}
