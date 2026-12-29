package app.stikling.core.shelves

import app.stikling.core.care.SubjectType
import app.stikling.core.goldenVectors
import app.stikling.core.model.Place
import app.stikling.core.photos.StoredPhoto
import app.stikling.core.storage.*
import app.stikling.core.sync.CollectionRole
import app.stikling.core.sync.PhotoSize
import app.stikling.core.sync.SyncRules
import app.stikling.core.sync.timestamp
import app.stikling.core.today.Places
import app.stikling.core.today.RecordWrite
import app.stikling.core.today.WriteContext
import kotlin.test.*
import kotlin.time.Instant
import kotlinx.coroutines.test.runTest
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.serialization.json.*

class ShelfPhotoPagesTest {
    private val space = RecordSpace(RecordOwner.Collection,"shelf-example")
    private val now = Instant.parse("2026-10-25T00:30:00Z")
    private fun id(n: Int) = "abcdef00-1234-4567-89ab-" + n.toString().padStart(12,'0')
    private fun row(kind: String, n: Int, vararg fields: Pair<String,JsonElement>) = RawRecord.read(space,kind,
        JsonObject(mapOf("id" to JsonPrimitive(id(n)),*fields)).toString())
    private fun str(s: String) = JsonPrimitive(s)
    private fun picture(n: Int, place: Int = 1) = row("photos",n,"subjectType" to str("Place"),"subjectId" to str(id(place)))
    private fun plant(n: Int) = row("plants",n,"nickname" to str("Plant $n"))
    private fun dot(n: Int, photo: Int, owner: Int, kind: String = "Plant") = row("photoMarks",n,
        "photoId" to str(id(photo)),"subjectId" to str(id(owner)),"subjectType" to str(kind))
    private fun build(photos: List<RawRecord> = emptyList(), marks: List<RawRecord> = emptyList(),
        plants: List<RawRecord> = emptyList(), batches: List<RawRecord> = emptyList(), places: List<RawRecord> = emptyList(),
        role: CollectionRole = CollectionRole.Editor, language: String = "en") =
        ShelfPhotoPageLoader.build(space,TimeZone.UTC,role,language,photos,marks,plants,batches,places)
    private val ctx get() = WriteContext(space,now,TimeZone.UTC,id(400)) { id(500) }

    @Test fun openingASyncedShelfShowsItsPreviewThenFetchesTheFullPicture() = runTest {
        val files = mutableMapOf(PhotoSize.Thumbnail to "preview")
        var fetches = 0
        val shown = mutableListOf<String?>()
        suspend fun load(size: PhotoSize, online: Boolean) = showShelfImage(size, read = { files[it] },
            fetchFull = { fetches++; if (online) files[PhotoSize.Full]="original"; online }, show = { shown.add(it) })
        load(PhotoSize.Full, online=true)
        assertEquals(listOf<String?>("preview","original"), shown)
        assertEquals(1, fetches)
        shown.clear()
        load(PhotoSize.Full, online=true)
        assertEquals(listOf<String?>("original"), shown)
        assertEquals(1, fetches)
        files.remove(PhotoSize.Thumbnail)
        shown.clear()
        load(PhotoSize.Thumbnail, online=false)
        assertEquals(listOf<String?>("original"), shown)
        assertEquals(1, fetches)
        files.remove(PhotoSize.Full)
        files[PhotoSize.Thumbnail]="offline preview"
        shown.clear()
        load(PhotoSize.Full, online=false)
        assertEquals(listOf<String?>("offline preview"), shown)
        assertEquals(2, fetches)
    }

    @Test
    fun groupsMarksAndRankedSearchFollowTheShelfServiceInBothLanguages() {
        val cases = Json.parseToJsonElement(goldenVectors("shelf-photo-pages")).jsonObject.getValue("cases").jsonArray
        assertEquals(4,cases.size)
        for (c in cases.map { it.jsonObject }) {
            val input = c.getValue("input").jsonObject
            val expected = c.getValue("expected").jsonObject
            fun rows(k: String) = input.getValue(k).jsonArray.map { RawRecord.read(space,k,it.toString()) }
            fun JsonObject.s(k: String) = this[k]?.jsonPrimitive?.contentOrNull
            val pages = build(rows("photos"), rows("photoMarks"), rows("plants"), rows("propagations"), rows("places"),
                language = input.s("language")!!)
            val groups = pages.list().groups
            val wantGroups = expected.getValue("groups").jsonArray.map { it.jsonObject }
            assertEquals(wantGroups.map { it.s("place") }, groups.map { it.placeId })
            for ((g,w) in groups.zip(wantGroups)) {
                assertEquals(w.s("name"),g.name)
                val tiles = w.getValue("tiles").jsonArray.map { it.jsonObject }
                assertEquals(tiles.map { it.s("id") to it.getValue("count").jsonPrimitive.int },g.tiles.map { it.photo.id to it.marks })
            }
            for (w in expected.getValue("details").jsonArray.map { it.jsonObject }) {
                val photo = w.s("id")!!
                val v = pages.detail(photo)
                if (w.s("gone") == "true") { assertNull(v); continue }
                assertNotNull(v)
                assertEquals(w.s("place"),v.placeId); assertEquals(w.s("name"),v.placeName)
                val dots = w.getValue("marks").jsonArray.map { it.jsonObject }
                assertEquals(dots.map { it.s("id") },v.dots.map { it.id })
                for ((d,e) in v.dots.zip(dots)) {
                    assertEquals(e.s("subject"),d.subject.id); assertEquals(e.s("name"),d.subject.name)
                    assertEquals(e.getValue("faded").jsonPrimitive.boolean,d.faded)
                    assertEquals(ShelfPoint(e.getValue("x").jsonPrimitive.double,e.getValue("y").jsonPrimitive.double),d.point)
                }
                for (p in w.getValue("picks").jsonArray.map { it.jsonObject }) {
                    val q = p.s("q")!!
                    val want = p.getValue("items").jsonArray.map { it.jsonObject }
                    val got = pages.picks(photo,q)
                    assertEquals(want.size,got.total)
                    assertEquals(want.map { Triple(it.s("kind"),it.s("id"),it.s("name")) },
                        got.items.map { Triple(it.kind.name,it.id,it.name) }, "$photo $q")
                }
            }
        }
    }

    @Test
    fun theLoaderReadsEachStoreOnceAndEveryRoleCanReadButOnlyEditorsCanMark() = runTest {
        val store = app.stikling.core.today.TodayStore(buildJsonObject {})
        val loader = ShelfPhotoPageLoader(store,store.space,TimeZone.UTC)
        val p = loader.load(CollectionRole.Viewer,"da")
        assertTrue(p.list().groups.isEmpty())
        assertNull(p.detail(id(2)))
        assertEquals(setOf("photos","photoMarks","plants","propagations","places"),store.reads)
        for (role in CollectionRole.entries) {
            val v = build(listOf(picture(2)),plants = listOf(plant(3)),role = role)
            assertEquals(role == CollectionRole.Editor, v.detail(id(2),marking = true)!!.startMarking)
            assertEquals(role == CollectionRole.Editor, v.list().mayEdit)
            assertEquals(if (role == CollectionRole.Editor) 1 else 0,v.picks(id(2)).total)
        }
    }

    @Test
    fun aFilteredRoomIncludesItsSpotsAndMergedNamesButNotAnUnknownPlace() {
        val rooms = listOf(row("places",1,"name" to str("Room")),row("places",2,"name" to str("Spot"),"roomId" to str(id(1))),
            row("places",3,"deletedAt" to str(now.toString()),"mergedIntoId" to str(id(2))),
            row("places",4,"name" to str("Left"),"leftOn" to str("2026-10-01")))
        val p = build(listOf(picture(20,1),picture(21,3),picture(22,99)),places=rooms)
        assertEquals(listOf(id(1),id(2)),p.list(id(1).uppercase()).groups.map { it.placeId })
        assertEquals(listOf(id(2)),p.list(id(3)).groups.map { it.placeId })
        assertEquals("Room / Spot",p.list(id(3)).preset)
        assertTrue(p.list(id(99)).groups.isEmpty())
        assertEquals(listOf(id(1)),p.list().rooms.map { it.id })
        assertEquals(ShelfBack.Room(id(2),"Room / Spot"),p.detail(id(21),fromRoom=true)!!.back)
        assertEquals(ShelfBack.List,p.detail(id(22),fromRoom=true)!!.back)
    }

    @Test
    fun dotsKeepBothSubjectTypesWhileTheSideListAndDeepLinkUseTheFirstMatchingId() {
        val p = build(listOf(picture(2)),listOf(dot(20,2,4,"Propagation"),dot(21,2,4),dot(22,2,4)),
            listOf(plant(4)),listOf(row("propagations",4,"nickname" to str("Batch"),"stage" to str("failed"))))
        val v = p.detail(id(2),markSubject=id(4).uppercase(),fromRoom=true)!!
        assertEquals(3,v.dots.size); assertEquals(listOf(id(20)),v.listed.map { it.id })
        assertTrue(v.dots.first().faded); assertFalse(v.dots[1].faded)
        assertEquals(SubjectType.Propagation,(v.back as ShelfBack.Subject).item.kind); assertEquals(id(20),v.openMarkId)
        assertEquals(0,p.picks(id(2)).total)
    }

    @Test
    fun thePickerCountsBeforeTruncatingAndDoesNotSearchCuttingCollectionNumbers() {
        val many = (10..80).map(::plant)
        val p = build(listOf(picture(2)),plants=many,batches=listOf(row("propagations",81,"collectionNumber" to str("ZX123"))))
        assertEquals(72,p.picks(id(2)).total); assertEquals(60,p.picks(id(2)).items.size)
        assertTrue(p.picks(id(2)).hasMore); assertEquals(0,p.picks(id(2),"ZX123").total)
    }

    @Test
    fun selectorsAndTimestampsUseTheWinningSpellingAndReadQuotedNumbers() {
        val pic = row("photos",2,"subjectType" to str("Wish"),"SUBJECTTYPE" to str("pLaCe"),
            "subjectId" to str(id(4).uppercase()),"Width" to str("+9"),"height" to str("3"),
            "takenAt" to str("2026-12-01T23:59:59.9999999-02:00"),"DESCRIPTION" to str("Shelf at dusk"))
        val mark = row("photoMarks",8,"photoId" to str(id(2)),"subjectId" to str(id(3)),"x" to str("0.04"),"X" to str(".5001"))
        val plant = row("plants",3,"nickname" to str("Old"),"NickName" to str("Actual"),"STATUS" to str("0"))
        val v = build(listOf(pic),listOf(mark),listOf(plant)).detail(id(2))!!
        assertEquals(LocalDate(2026,12,2),v.photo.day); assertEquals(3.0,v.photo.aspect)
        assertEquals("Shelf at dusk",v.photo.description); assertEquals("Actual",v.listed.single().subject.name)
        assertEquals(.5001,v.dots.single().point.x)
        assertFailsWith<IllegalArgumentException> { build(listOf(row("photos",2,"subjectType" to str("Place"),"width" to str(" 3")))) }
        val foreign = RawRecord.read(RecordSpace(RecordOwner.Collection,"another"),"photos",pic.json)
        assertFailsWith<IllegalArgumentException> { build(listOf(foreign)) }
    }

    @Test
    fun tappingAndKeyboardMovementUseThePhotoBoxAndClampAtItsEdges() {
        assertNull(ShelfPoint.fromTap(10.0,12.0,0.0,0.0,0.0,1.0))
        assertEquals(ShelfPoint(1.0,.25),ShelfPoint.fromTap(400.0,70.0,-100.0,20.0,200.0,200.0))
        assertEquals(ShelfPoint(.52,.4),ShelfPoint.center.moved(ShelfArrow.Right,false).moved(ShelfArrow.Up,true))
        assertEquals(ShelfPoint(0.0,1.0),ShelfPoint(0.0,1.0).moved(ShelfArrow.Left,true).moved(ShelfArrow.Down,true))
        assertFalse(ShelfPoint(.55,.1).labelToLeft); assertNull(ShelfPoint(.55,.9).labelEdge)
        assertEquals(ShelfEdge.Top,ShelfPoint(.56,.09).labelEdge); assertEquals(ShelfEdge.Bottom,ShelfPoint(.56,.91).labelEdge)
        assertEquals(4.0/3.0,build(listOf(picture(2))).detail(id(2))!!.photo.aspect)
    }

    @Test
    fun addingOnePhotoOpensItButMultipleOrPartlyFailedImportsOnlyReloadTheList() {
        val r = ShelfPhotoRules
        assertFalse(r.canAdd(" \u0085",false,CollectionRole.Editor))
        assertFalse(r.canAdd("Room",true,CollectionRole.Editor)); assertFalse(r.canAdd("Room",false,CollectionRole.Helper))
        assertTrue(r.canAdd("Room",false,CollectionRole.Editor))
        assertEquals(ShelfAddResult.OpenForMarking(id(9)),r.afterAdd(listOf(id(9)),0))
        assertEquals(ShelfAddResult.StayOnSheet,r.afterAdd(emptyList(),2))
        assertEquals(ShelfAddResult.ReloadList,r.afterAdd(listOf(id(9)),1))
        assertEquals(ShelfAddResult.ReloadList,r.afterAdd(listOf(id(9),id(10)),0))
    }

    @Test
    fun creatingDotsAndDeletingPhotosUsesTheExistingWritersAndKeepsUnrelatedData() {
        val photo = row("photos",2,"subjectType" to str("Place"),"future" to str("keep"))
        val plant = plant(3)
        val d = dot(8,2,3)
        val r = ShelfPhotoRules
        val choice = build(listOf(photo),plants=listOf(plant)).picks(id(2)).items.single()
        val made = r.mark(photo,plant,choice,id(2),ShelfPoint(-1.0,2.0),CollectionRole.Editor,ctx)
        assertEquals("0",made.record.data.getValue("x").jsonPrimitive.content)
        assertEquals("1",made.record.data.getValue("y").jsonPrimitive.content)
        assertFailsWith<IllegalArgumentException> { r.removeMark(id(9),id(8),d,CollectionRole.Editor,ctx) }
        assertEquals(listOf(d.key),r.removeMark(id(2),id(8),d,CollectionRole.Editor,ctx).map { (it as RecordWrite.Edit).key })
        val edits = r.deletePhoto(id(2),photo,listOf(d,dot(9,99,3)),CollectionRole.Editor,ctx).map { it as RecordWrite.Edit }
        assertEquals(listOf(d.key,photo.key),edits.map { it.key })
        assertEquals(str("keep"),photo.edit(edits.last().edits).data["future"])
        assertFailsWith<IllegalArgumentException> { r.mark(photo,plant,choice,id(2),ShelfPoint.center,CollectionRole.Helper,ctx) }
        assertFailsWith<IllegalArgumentException> { r.deletePhoto(id(2),photo,listOf(d),CollectionRole.Viewer,ctx) }
    }

    @Test
    fun placePhotosDoNotChangePlantsOrAddDuplicateMetadataOnRetry() {
        val rule = ShelfPhotoRules
        val picked = Places(listOf(Place(id(1),name="Room")))
        val place = rule.placeForAdd("Room",picked,CollectionRole.Editor,ctx)
        assertEquals(id(1),place.id); assertTrue(place.writes.isEmpty())
        val file = StoredPhoto(id(9),512,256,null,null,now)
        val made = rule.recordPhotos(id(1),listOf(file),emptyList(),CollectionRole.Editor,ctx).single().record
        assertEquals(id(1),made.data["subjectId"]!!.jsonPrimitive.content)
        assertEquals("Place",made.data["subjectType"]!!.jsonPrimitive.content); assertEquals(512,made.data["width"]!!.jsonPrimitive.int)
        assertTrue(rule.recordPhotos(id(1),listOf(file),listOf(made),CollectionRole.Editor,ctx).isEmpty())
        assertFailsWith<IllegalArgumentException> { rule.recordPhotos(id(2),listOf(file),listOf(made),CollectionRole.Editor,ctx) }
        assertFailsWith<IllegalArgumentException> { rule.recordPhotos(id(1),listOf(file),emptyList(),CollectionRole.Helper,ctx) }
    }
    @Test
    fun retryingACommittedMarkDoesNotAddItAgainOrBringBackARemovedDot() {
        val photo = picture(9)
        val plant = plant(3)
        val choice = build(listOf(photo),plants=listOf(plant)).picks(id(9)).items.single()
        fun confirm(previous: RawRecord?, target: String = id(9)) =
            ShelfPhotoRules.confirmMark(id(8),previous,photo,plant,choice,target,ShelfPoint.center,CollectionRole.Editor,ctx,emptyList(),null)
        val made = (confirm(null).single() as RecordWrite.New).record
        assertEquals(id(8),made.key.id)
        assertTrue(confirm(made).isEmpty())
        assertFailsWith<IllegalArgumentException> { confirm(made,id(99)) }
        val removed = row("photoMarks",8,"deletedAt" to str(now.toString()))
        assertTrue(confirm(removed).isEmpty())
    }

    @Test
    fun aTypedSpotAndItsPhotoMetadataCanBeAppliedAsOneAction() {
        val places = Places(listOf(Place(id(1),name="Room")))
        val file = StoredPhoto(id(70),120,80,null,null,now)
        val writes = ShelfPhotoRules.addPhotos("Room / Window",places,listOf(file),emptyList(),CollectionRole.Editor,ctx)
            .map { (it as RecordWrite.New).record }
        assertEquals(listOf("places","photos"),writes.map { it.key.kind })
        assertEquals(writes[0].key.id,writes[1].data["subjectId"]!!.jsonPrimitive.content)
        assertTrue(ShelfPhotoRules.addPhotos("Room / New",places,emptyList(),emptyList(),CollectionRole.Editor,ctx).isEmpty())
    }

    @Test
    fun fadedRowsKeepTheStatusDetailsAndCoversShownOnTheWeb() {
        val p = row("plants",3,"livesElsewhere" to JsonPrimitive(true),"livesWith" to str("  Sam  "),"coverPhotoId" to str(id(70)))
        val potted = row("plants",4,"pottedWithPlantId" to str(id(3)),"coverPhotoId" to str(id(72)))
        val ref = row("photos",70,"subjectId" to str(id(3)),"IsReference" to JsonPrimitive(true))
        val page = build(listOf(picture(9),ref),listOf(dot(10,9,3),dot(11,9,4)),plants=listOf(p,potted)).detail(id(9))!!
        assertEquals("Sam",page.dots[0].subject.livesWith); assertTrue(page.dots[0].subject.livesElsewhere)
        assertNull(page.dots[0].subject.coverId)
        assertEquals(id(3),page.dots[1].subject.pottedWithPlantId); assertTrue(page.dots[1].faded)
        assertEquals(id(72),page.dots[1].subject.coverId)
    }

    @Test
    fun deletingAMarkKeepsExactAndAliasedTimestampsTogether() {
        val mark = row("photoMarks",4,"photoId" to str(id(2)),"subjectId" to str(id(1)),
            "updatedAt" to str("2026-01-01T00:00:00Z"),"UpdatedAt" to str("2026-02-01T00:00:00Z"),
            "DELETEDAT" to JsonNull,"futureExtra" to str("keep"))
        val edit = ShelfPhotoRules.removeMark(id(2),id(4),mark,CollectionRole.Editor,ctx).single() as RecordWrite.Edit
        val after = mark.edit(edit.edits).data
        assertEquals(str("keep"),after["futureExtra"])
        val stamp = assertNotNull(after["deletedAt"])
        assertNotEquals(JsonNull,stamp)
        assertEquals(stamp,after["DELETEDAT"]); assertEquals(stamp,after["updatedAt"]); assertEquals(stamp,after["UpdatedAt"])
    }

    @Test
    fun anImportedCoordinateCannotMoveADotOutsideThePhotoOrProduceANonFiniteLayout() {
        val mark = row("photoMarks",4,"photoId" to str(id(2)),"subjectId" to str(id(1)),
            "x" to str("NaN"),"y" to str("1.2"))
        val p = build(listOf(picture(2)),listOf(mark),listOf(plant(1)))
        assertEquals(ShelfPoint(.5,1.0),p.detail(id(2))!!.dots.single().point)
        assertEquals(str("NaN"),mark.data["x"])
    }

    private fun subjectMedia(check: (kind: String, raw: RawRecord, accepted: Boolean) -> Unit) {
        val cases = Json.parseToJsonElement(goldenVectors("shelf-photo-subject-media")).jsonObject.getValue("cases").jsonArray
        assertEquals(116,cases.size)
        val mismatches = mutableListOf<String>()
        for (c in cases.map { it.jsonObject }) {
            val input = c.getValue("input").jsonObject
            val kind = input.getValue("kind").jsonPrimitive.content
            val row = RawRecord.read(space,kind,input.getValue("row").toString())
            val accepted = c.getValue("expected").jsonPrimitive.boolean
            try {
                check(kind,row,accepted)
            } catch (e: AssertionError) {
                mismatches += "$kind ${row.data["medium"]} (C# accepted=$accepted): ${e.message?.take(100)}"
            } catch (e: IllegalArgumentException) {
                mismatches += "$kind ${row.data["medium"]} (C# accepted=$accepted): ${e.message}"
            }
        }
        assertTrue(mismatches.isEmpty(),mismatches.joinToString("\n"))
    }

    @Test
    fun unreadableMediaAreNotOfferedForMarkingButFutureInt32ValuesCanBeRead() {
        subjectMedia { kind,raw,accepted ->
            fun picks() = if (kind == "plants") build(listOf(picture(80)),plants=listOf(raw)).picks(id(80))
                else build(listOf(picture(80)),batches=listOf(raw)).picks(id(80))
            if (accepted) assertEquals(raw.key.id,picks().items.single().id)
            else assertFailsWith<IllegalArgumentException>(raw.json) { picks() }
        }
    }

    @Test
    fun aStalePickerChecksTheCurrentMediumBeforeCreatingAMark() {
        subjectMedia { kind,raw,accepted ->
            val photo = picture(80)
            val shown = if (kind == "plants") build(listOf(photo),plants=listOf(plant(2)))
                else build(listOf(photo),batches=listOf(row("propagations",2)))
            val choice = shown.picks(id(80)).items.single()
            fun save() = ShelfPhotoRules.confirmMark(id(81),null,photo,raw,choice,id(80),ShelfPoint.center,CollectionRole.Editor,ctx,emptyList(),null)
            if (accepted) assertEquals(1,save().size)
            else assertFailsWith<IllegalArgumentException>(raw.json) { save() }
        }
    }

    @Test fun anOldShelfChoiceCannotMarkASubjectThatHasLeftOrAddADuplicateAfterSync() {
        val photo = picture(9)
        val unexpected = mutableListOf<String>()
        for (kind in listOf("plants","propagations")) {
            val isPlant = kind == "plants"
            val raw = row(kind,3,"nickname" to str("Picked"))
            fun choices(item: RawRecord, marks: List<RawRecord> = emptyList()) =
                build(listOf(photo),marks,plants=if (isPlant) listOf(item) else emptyList(),
                    batches=if (isPlant) emptyList() else listOf(item)).picks(id(9)).items
            val choice = choices(raw).single()
            fun confirm(item: RawRecord, marks: List<RawRecord> = emptyList()) =
                ShelfPhotoRules.confirmMark(id(8),null,photo,item,choice,id(9),ShelfPoint.center,CollectionRole.Editor,ctx,marks,null)
            val former = if (isPlant) listOf(row(kind,3,"status" to str("GivenAway")),
                row(kind,3,"pottedWithPlantId" to str(id(4))),row(kind,3,"livesElsewhere" to JsonPrimitive(true)))
                else listOf(row(kind,3,"stage" to str("Done")),row(kind,3,"stage" to str("Failed")))
            for (gone in former) {
                assertTrue(choices(gone).isEmpty())
                try { confirm(gone); unexpected += "$kind: ${gone.data}" } catch (_: IllegalArgumentException) { }
            }
            val synced = dot(7,9,3,choice.kind.name)
            assertTrue(choices(raw,listOf(synced)).isEmpty())
            try { confirm(raw,listOf(synced)); unexpected += "duplicate $kind" } catch (_: IllegalArgumentException) { }
            assertEquals(1,confirm(raw,listOf(dot(6,10,3,choice.kind.name))).size) // a mark on another photo is allowed
        }
        assertTrue(unexpected.isEmpty(), "An obsolete pick was accepted: $unexpected")
    }

    private fun checkDeletionClocks(single: Boolean, photoFirst: Boolean) {
        val old = "2026-10-25T00:29:00Z"
        val small = "2026-10-25T00:32:00Z"
        // Current Entity.cs:41 and SyncRecord.cs:79 accept leads up to one day (R5 used five minutes).
        val justOverFive = "2026-10-25T00:35:00.0000001Z"
        val overFiveTick = Instant.parse("2026-10-25T00:35:00.0000002Z")
        val tooFar = "2026-10-26T00:30:00.0000001Z"
        val clock = now.toString()
        val tick = Instant.parse("2026-10-25T00:32:00.0000001Z")
        val cases = listOf(Triple(justOverFive,small,overFiveTick),Triple(small,justOverFive,overFiveTick),
            Triple("2026-10-26T00:30:00Z",old,Instant.parse("2026-10-26T00:30:00.0000001Z")),
            Triple(small,old,tick),Triple(old,small,tick),Triple(small,tooFar,tick),
            Triple(tooFar,small,tick),Triple(tooFar,old,now),Triple(old,tooFar,now),
            Triple(clock,old,Instant.parse("2026-10-25T00:30:00.0000001Z")),
            Triple("2026-10-25T00:35:00Z",old,Instant.parse("2026-10-25T00:35:00.0000001Z")))
        for ((canonical,web,expected) in cases) {
            val times = arrayOf("updatedAt" to str(canonical),"UpdatedAt" to str(web),
                "DeletedAt" to JsonNull,"futureExtra" to str("keep me"))
            val photo = row("photos",9,"subjectType" to str("Place"),"subjectId" to str(id(1)),*times)
            val dot = row("photoMarks",8,"photoId" to str(id(9)),"subjectId" to str(id(3)),*times)
            val original = if (photoFirst) photo else dot
            val edits = if (single) ShelfPhotoRules.removeMark(id(9),id(8),dot,CollectionRole.Editor,ctx)
                else ShelfPhotoRules.deletePhoto(id(9),photo,listOf(dot),CollectionRole.Editor,ctx)
            val applied = original.edit(edits.filterIsInstance<RecordWrite.Edit>().single { it.key == original.key }.edits)
            for (field in listOf("updatedAt","UpdatedAt","deletedAt","DeletedAt"))
                assertEquals(expected,timestamp(applied.data[field]?.jsonPrimitive?.content,ctx.zone),"$field of $canonical / $web")
            assertEquals(str("keep me"),applied.data["futureExtra"])
            if (canonical != tooFar) {
                assertTrue(SyncRules.replaces(applied.json,original.json,ctx.zone))
                assertFalse(SyncRules.shouldApplyPull(original.json,applied.json,ctx.zone))
            }
        }
    }

    @Test
    fun deletingOneMarkWinsOverTheOlderLiveCopyInSync() = checkDeletionClocks(single=true,photoFirst=false)

    @Test
    fun deletingAPhotoAdvancesItsExactAndWebTimestampIndependently() = checkDeletionClocks(single=false,photoFirst=true)

    @Test
    fun deletingAPhotoAlsoAdvancesEachDotsOwnSyncTimestamp() = checkDeletionClocks(single=false,photoFirst=false)


    @Test fun pickingARoomByIdMustNotCreateANewRoomAfterARenameOrUseItsNamesake() {
        val originalId = id(6)
        val old = Places(listOf(Place(id=originalId, name="East shelf")))
        val buttonText = old.nameOf(originalId)!!
        val renamed = Places(listOf(Place(id=originalId, name="Fern shelf"), Place(id=id(7), name=buttonText)))
        val destination = ShelfPhotoRules.placeForAdd(buttonText, renamed, CollectionRole.Editor, ctx, pickedId=originalId)
        assertEquals(originalId, destination.id)
        assertTrue(destination.writes.isEmpty())
        val removed = Places(emptyList())
        assertFailsWith<IllegalArgumentException> {
            ShelfPhotoRules.placeForAdd(buttonText, removed, CollectionRole.Editor, ctx, pickedId=originalId)
        }
        val fresh = ShelfPhotoRules.placeForAdd(buttonText, removed, CollectionRole.Editor, ctx)
        assertEquals(1, fresh.writes.size) // deliberately typed new room
        val merged = Places(listOf(Place(id=originalId, mergedIntoId=id(7), deletedAt=now), Place(id=id(7), name="West shelf")))
        assertEquals(id(7), ShelfPhotoRules.placeForAdd(buttonText, merged, CollectionRole.Editor, ctx, originalId).id)
        for (role in listOf(CollectionRole.Helper,CollectionRole.Viewer)) assertFailsWith<IllegalArgumentException> {
            ShelfPhotoRules.placeForAdd(buttonText, renamed, role, ctx, originalId)
        }
    }
}
