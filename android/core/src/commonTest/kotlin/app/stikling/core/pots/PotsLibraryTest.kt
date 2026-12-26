package app.stikling.core.pots

import app.stikling.core.edits.AskFirst
import app.stikling.core.edits.EditAnswers
import app.stikling.core.edits.EditChoice
import app.stikling.core.edits.EditQuestion
import app.stikling.core.storage.*
import app.stikling.core.sync.CollectionRole
import app.stikling.core.sync.SyncRules
import app.stikling.core.today.*
import kotlinx.coroutines.test.runTest
import kotlinx.datetime.TimeZone
import kotlinx.serialization.json.*
import kotlin.test.*
import kotlin.time.Instant

class PotsLibraryTest {
    private val space = RecordSpace(RecordOwner.Collection,"garden")
    private fun id(n: Int) = "abcdef00-1234-4567-89ab-" + n.toString().padStart(12,'0')
    private val ctx = WriteContext(space, Instant.parse("2026-03-05T05:10:00Z"), TimeZone.UTC,null) { id(95) }
    private val editor = CollectionRole.Editor
    private fun row(kind: String, n: Int, fields: String) = RawRecord.read(space,kind,"""{"id":"${id(n)}",$fields}""")

    @Test fun theLoaderReadsEachKindOnceAndUsesPersonalUnits() = runTest {
        val store = TodayStore(buildJsonObject {
            put("settings",buildJsonObject {
                put("id",app.stikling.core.model.SETTINGS_ID)
                put("LengthS","Inches")
            })
        })
        val data = PotsLibraryLoader.load(store,ctx.copy(space=store.space),editor,"en",null,null,store.person) { "Synthetic pot" }
        assertTrue(assertNotNull(data).inches)
        assertEquals(LibraryKind.Inner,data.tab)
        assertEquals(setOf("pots","plants","propagations","photos","shoppingItems","settings"),store.reads)
    }

    @Test fun tabsAndFormDefaultsFollowThePage() {
        assertEquals(LibraryKind.entries, PotsLibraryForm.kinds(null))
        val outer = PotsLibraryForm.newPot(LibraryKind.Outer)
        assertEquals(LibraryMaterial.Ceramic, outer.material)
        val chosen = outer.copy(material = LibraryMaterial.Glass, rimMm = "2", watering = LibraryWatering.Wick)
        val box = chosen.pickKind(LibraryKind.Propagation,false,true)
        assertEquals(LibraryMaterial.Glass, box.material); assertNull(box.rimMm); assertFalse(box.showWateringOptions)
        assertEquals(listOf(LibraryKind.Propagation),PotsLibraryForm.kinds(box.kind))
        assertFailsWith<IllegalArgumentException> { box.pickKind(LibraryKind.Inner,true,false) }
        assertFalse(outer.hasDetails); assertTrue(outer.copy(notes = " rough ").hasDetails)
        assertNull(outer.toggleColour(LibraryColour.Blue).toggleColour(LibraryColour.Blue).colour)
        assertEquals(LibraryWatering.Wick, outer.selfWatering(true).watering)
        val measured = chosen.copy(topCm = "15",bottomCm = "11",heightCm = "8")
        assertEquals(chosen, measured.anotherSize())
        // What was typed for the pot just saved doesn't count as unsaved in the form for the next size
        val next = PotFormDraft.new("first", chosen).number("owned", "5", false).number("topCm", "13", false).anotherSize("second")
        assertEquals(next.opened, next.values)
        assertEquals(emptyMap<String, String>(), next.typed)
        assertEquals(5, next.owned)
    }

    @Test fun measurementsAreCheckedBeforeRoundingForDisplay() {
        val invalid = LibraryPot(kind = LibraryKind.Propagation,name = " ",owned = 0,topCm = "2",
            bottomCm = "2.000000000000000000000000001",heightCm = "-0.1",rimMm = "10")
        assertEquals(listOf("PotNeedsNameContainer","PotNeedsOne","PotMeasurement","PotBottomWider","PotRimTooWide"),
            PotsLibraryForm.errors(invalid))
        assertTrue(PotsLibraryForm.errors(LibraryPot(topCm="2.000000000000000000000000001",rimMm="10")).isEmpty())
    }

    @Test fun openingTheLibraryCountsPlantsAndContainersAndShowsTheRequestedTab() {
        val pots = listOf(row("pots",1,""""name":"Box","owned":3,"TopCm":"4.000","coverPhotoId":"${id(9)}""""),
            row("pots",2,""""name":"BOX","topCm":2"""), row("pots",3,""""name":"Jar  A","group":"Standalone","forPropagation":true"""))
        val plants = listOf(row("plants",4,""""innerPotId":"${id(1)}""""),row("plants",5,""""outerPotId":"${id(1)}","status":"Sold","potsTaken":"All""""),
            row("plants",6,""""outerPotId":"${id(1)}","pottedWithPlantId":"${id(4)}""""))
        val batches = listOf(row("propagations",7,""""container":"jar a""""), row("propagations",8,""""containerPotId":"${id(3)}","stage":"Done""""))
        val photos = listOf(row("photos",9,""""subjectType":"Pot","subjectId":"${id(1)}","takenAt":"2020-01-01T00:00:00Z""""),
            row("photos",10,""""subjectType":"Pot","subjectId":"${id(1)}","takenAt":"2024-01-01T00:00:00Z""""))
        val shopping = listOf(row("shoppingItems",11,""""potId":"${id(1)}","boughtAt":null"""))
        val library = PotsLibraryLoader.read(pots,plants,batches,photos,shopping,ctx,editor,"da","Outer",id(3),true) { error("Named pots.") }!!
        val inner = library.families.getValue(LibraryKind.Inner)
        assertEquals(1,inner.size,inner.map { it.name to it.rows.map { r -> r.potId } }.toString())
        val family = inner.single()
        assertEquals(listOf(id(2),id(1)), family.rows.map { it.potId })
        assertEquals("BOX",family.name)
        val box = family.rows.last()
        assertEquals(listOf(1,1,1,2,3), listOf(box.inUse,box.gone,box.free,box.here,box.linkedPlants))
        assertTrue(box.onShoppingList); assertTrue(box.offersFit); assertEquals(1,box.viewerStart)
        assertEquals(id(9),box.coverId); assertTrue(library.anyTiles(LibraryKind.Inner))
        val jar = library.families.getValue(LibraryKind.Propagation).single().rows.single()
        assertEquals(1,jar.inUse); assertEquals(1,jar.linkedBatches)
        assertEquals(LibraryKind.Propagation,library.tab); assertEquals(listOf("Box"),library.names[LibraryKind.Inner])
        assertFalse(library.offersFit); assertTrue(library.inches)
    }

    @Test fun aPersonsContainerGetsTextBasedPropagationCountsBeforeAnInferredContainer() {
        val inferred = row("pots",1,""""name":"Jar","group":"Standalone","forPropagation":true,"createdAt":"1970-01-01T00:00:00Z","updatedAt":"1970-01-01T00:00:00Z"""")
        val person = row("pots",2,""""name":"Jar","group":"Standalone","forPropagation":true,"createdAt":"1970-01-02T00:00:00Z","updatedAt":"1970-01-01T00:00:00.0000001Z"""")
        val batch = row("propagations",3,""""container":"Jar","stage":"Started"""")

        val library = PotsLibraryLoader.read(listOf(inferred,person),emptyList(),listOf(batch),emptyList(),emptyList(),
            ctx,editor,"en","Propagation",null,false) { "Jar" }!!

        val counts = library.families.getValue(LibraryKind.Propagation).flatMap { it.rows }.associate { it.potId to it.inUse }
        assertEquals(0, counts[id(1)])
        assertEquals(1, counts[id(2)])
    }

    @Test fun theRimAndThePhotoRemovalDecisionsDoNotUseRoundedDisplayValues() {
        assertEquals("3.4",LibraryPot(topCm="4",rimMm="3").insideWidthCm())
        assertNull(LibraryPot(topCm="3",rimMm="15").insideWidthCm())
        assertEquals("0.000000000000000000000000001",LibraryPot(topCm="4.000000000000000000000000001",rimMm="20").insideWidthCm())
        assertEquals(PotPhotoRemoval.DeleteNewPhotoNow,potPhotoRemoval(id(8).uppercase(),listOf(id(8))))
        assertEquals(PotPhotoRemoval.DeleteOldPhotoAfterSave,potPhotoRemoval(id(9),listOf(id(8))))
        val row = LibraryRow(id(1),LibraryPot(), "Box",0,0,listOf(id(8)),id(8),false,2,0)
        assertEquals(PotDeleteMessage.UsedByPlants,row.deletePrompt().message)
        assertTrue(row.deletePrompt().appendPhotoWarning)
        assertEquals(PotDeleteMessage.PotAndPhotos,row.copy(linkedPlants=0).deletePrompt().message)
    }

    @Test fun helpersCannotSeeTheLibraryOrWriteFromItsForm() {
        for (role in listOf(CollectionRole.Helper,CollectionRole.Viewer)) {
            assertNull(PotsLibraryLoader.read(emptyList(),emptyList(),emptyList(),emptyList(),emptyList(),
                ctx,role,"da",null,null,false) { "" })
            assertFailsWith<IllegalArgumentException> { PotsLibraryForm.save(id(1),LibraryPot(),null,null,emptySet(),ctx,role) }
        }
    }

    @Test fun anOpenFormAsksBeforeItBringsBackADeletedPot() {
        val old = savedOriginal()
        val removed = row("pots",1,""""deletedAt":"2025-01-03T00:00:00Z"""")
        val draft = LibraryPot.from(old.data).copy(notes="Edited")
        fun save(answers: EditAnswers = EditAnswers()) =
            PotsLibraryForm.save(id(1),draft,old,removed,emptySet(),ctx,editor,answers = answers)
        assertEquals(EditQuestion.Deleted,assertFailsWith<AskFirst> { save() }.question)
        val back = (save(EditAnswers(bringBack = true)) as RecordWrite.New).record.data
        assertEquals(JsonNull,back["deletedAt"])
        assertEquals(JsonPrimitive("Edited"),back["notes"])
    }

    private fun savedOriginal() = row("pots",1,
        """"name":"Jar","owned":4,"createdAt":"2023-01-02T00:00:00Z","coverPhotoId":"${id(9)}","future":true""")

    @Test fun aRestoredPotKeepsTheCreationDateOfTheOpenForm() {
        val old = savedOriginal()
        val latest = row("pots",1,""""name":"Jar","owned":4,"deletedAt":null,"futureColour":15""")
        val edited = LibraryPot.from(old.data).copy(notes="Restored")
        val write = PotsLibraryForm.save(id(1),edited,old,latest,emptySet(),ctx,editor) as RecordWrite.Edit
        val saved = latest.edit(write.edits).data
        assertEquals(old.data["createdAt"],saved["createdAt"])
        assertEquals(JsonPrimitive(15),saved["futureColour"])
        assertEquals(edited,LibraryPot.from(saved))
    }

    @Test fun aMergeThatBreaksTheRulesSavesNothing() {
        val original = row("pots",1,""""name":"Box","topCm":"13","bottomCm":"10"""")
        // Another device widens the bottom while the form is open.
        val latest = row("pots",1,""""name":"Box","topCm":"13","bottomCm":"15","updatedAt":"2026-01-01T00:00:00Z"""")
        // The form only changes the name, so the merged pot has a bottom wider than the top.
        val draft = LibraryPot.from(original.data).copy(name = "New name")
        val question = assertFailsWith<AskFirst> {
            PotsLibraryForm.save(id(1),draft,original,latest,emptySet(),ctx,editor)
        }.question as EditQuestion.Newer
        assertEquals(listOf("bottomCm"),question.conflicts.map { it.unit.name })
        assertEquals(listOf<Any>("PotBottomWider"),question.reasons)

        // The form's own value puts it right, and the name goes in with it
        val answers = EditAnswers().pick(question.conflicts.single(),EditChoice.Mine)
        val write = PotsLibraryForm.save(id(1),draft,original,latest,emptySet(),ctx,editor,answers = answers) as RecordWrite.Edit
        val saved = latest.edit(write.edits).data
        assertEquals(JsonPrimitive("New name"),saved["name"])
        assertEquals(LibraryPot.from(original.data).bottomCm,LibraryPot.from(saved).bottomCm)
    }

    @Test fun aMergeThatStaysWithinTheRulesSaves() {
        val original = row("pots",1,""""name":"Box","topCm":"13","bottomCm":"10"""")
        // Another device changes the name while the form changes the bottom.
        val latest = row("pots",1,""""name":"From elsewhere","topCm":"13","bottomCm":"10","updatedAt":"2026-01-01T00:00:00Z"""")
        val draft = LibraryPot.from(original.data).copy(bottomCm = "12")
        val write = PotsLibraryForm.save(id(1),draft,original,latest,emptySet(),ctx,editor) as RecordWrite.Edit
        val saved = latest.edit(write.edits).data
        assertEquals(JsonPrimitive("From elsewhere"),saved["name"])
        assertEquals("12",saved.webField("bottomCm")?.jsonPrimitive?.content)
    }

    @Test fun anOpenFormCannotRecreateAMissingPot() {
        val old = savedOriginal()
        fun save(answers: EditAnswers = EditAnswers()) =
            PotsLibraryForm.save(id(1),LibraryPot.from(old.data),old,null,emptySet(),ctx,editor,answers = answers)
        assertEquals(EditQuestion.Deleted,assertFailsWith<AskFirst> { save() }.question)
        val back = save(EditAnswers(bringBack = true)) as RecordWrite.New
        assertEquals(LibraryPot.from(old.data),LibraryPot.from(back.record.data))
    }

    @Test fun futurePotEnumsDoNotHideTheLibraryOrChangeOnANoteEdit() {
        val future = row("pots",1,""""name":"Jar","group":99,"material":99,"future":true""")
        val usual = row("pots",2,""""name":"Box","group":"Inner","material":"Plastic"""")
        val library = PotsLibraryLoader.read(listOf(future,usual),emptyList(),emptyList(),emptyList(),emptyList(),
            ctx,editor,"da",null,null,false) { error("Named pot") }!!
        val edited = library.families.getValue(LibraryKind.Standalone).single().rows.single().pot.copy(notes="Seen")
        assertEquals(id(2),library.families.getValue(LibraryKind.Inner).single().rows.single().potId)
        val write = PotsLibraryForm.save(id(1),edited,future,future,emptySet(),ctx,editor) as RecordWrite.Edit
        val saved = future.edit(write.edits).data
        assertEquals(JsonPrimitive(99),saved["group"])
        assertEquals(JsonPrimitive(99),saved["material"])
        assertEquals(JsonPrimitive("Seen"),saved["notes"])
        assertEquals(JsonPrimitive(true),saved["future"])
        val changed = edited.pickKind(LibraryKind.Standalone,true,true).pickMaterial(LibraryMaterial.Ceramic)
        val change = PotsLibraryForm.save(id(1),changed,future,future,emptySet(),ctx,editor) as RecordWrite.Edit
        val chosen = future.edit(change.edits).data
        assertEquals(JsonPrimitive("Standalone"),chosen["group"])
        assertEquals(JsonPrimitive("Ceramic"),chosen["material"])
        assertFailsWith<IllegalArgumentException> { LibraryPot.from(row("pots",3,""""group":"bogus"""").data) }
    }

    private fun assertPunctuationOrder(language: String) {
        val pots = listOf("PotB","Pot-A","Pot A","PotA","Pot B","Pot-B").mapIndexed { i,n -> row("pots",i+1,""""name":"$n"""") }
        val library = PotsLibraryLoader.read(pots,emptyList(),emptyList(),emptyList(),emptyList(),ctx,editor,
            language,null,null,false) { error("Named pot") }!!
        val expected = listOf("Pot A","Pot B","Pot-A","Pot-B","PotA","PotB")
        assertEquals(expected,library.names.getValue(LibraryKind.Inner))
        assertEquals(expected,library.families.getValue(LibraryKind.Inner).map { it.name })
    }

    @Test fun danishPunctuationKeepsNamesInWebOrder() = assertPunctuationOrder("da-DK")
    @Test fun englishPunctuationKeepsNamesInWebOrder() = assertPunctuationOrder("en")

    @Test fun anEditPreservesUnknownFieldsDecimalTextAndTheLatestCover() {
        val original = row("pots",1,""""future":"kept","TopCm":"2.50","NaMe":"Old","coverPhotoId":"${id(4)}"""")
        val latest = row("pots",1,""""future":"kept","TopCm":"2.50","NaMe":"Old","coverPhotoId":"${id(5)}"""")
        val draft = LibraryPot.from(original.data).copy(name="New")
        val write = PotsLibraryForm.save(id(1),draft,original,latest,setOf(id(4)),ctx,editor) as RecordWrite.Edit
        val saved = latest.edit(write.edits).data
        assertEquals(JsonPrimitive("kept"),saved["future"]); assertEquals(JsonPrimitive("New"),saved["NaMe"])
        assertEquals(JsonPrimitive("2.50"),saved["TopCm"]); assertEquals(JsonPrimitive(id(5)),saved.webField("coverPhotoId"))
        val removed = PotsLibraryForm.save(id(1),draft,original,latest,setOf(id(5)),ctx,editor) as RecordWrite.Edit
        assertEquals(JsonNull,latest.edit(removed.edits).data["coverPhotoId"])
    }

    @Test fun anEditKeepsAKnownChangeFromAnotherDevice() {
        val original = row("pots",1,""""name":"Box","notes":"Original","owned":3,"topCm":"13"""")
        val latest = row("pots",1,""""name":"Box","notes":"From elsewhere","owned":3,"topCm":"13"""")
        val draft = LibraryPot.from(original.data).copy(owned = 5)
        val write = PotsLibraryForm.save(id(1),draft,original,latest,emptySet(),ctx,editor) as RecordWrite.Edit
        val saved = latest.edit(write.edits).data
        assertEquals(JsonPrimitive(5),saved["owned"])
        assertEquals(JsonPrimitive("From elsewhere"),saved["notes"])
    }

    @Test fun numberBoxesKeepEveryKeyInEnglishAndDanishAndConvertExactly() {
        fun typed(keys: List<String>, inches: Boolean): PotFormDraft {
            var draft = PotFormDraft.new(id(1),LibraryPot())
            for (key in keys) {
                draft = draft.number("topCm",key,inches)
                assertEquals(key,draft.shown("topCm",inches))
            }
            return draft
        }

        assertEquals("12.5",typed(listOf("1","12","12.","12.5"),false).values.topCm)
        assertEquals("12.5",typed(listOf("1","12","12,","12,5"),false).values.topCm)
        assertEquals("3.175",typed(listOf("1","1.","1.2","1.25"),true).values.topCm)
        assertEquals("3.175",typed(listOf("1","1,","1,2","1,25"),true).values.topCm)
        assertEquals("0.5",typed(listOf("0","0.","0.5"),false).values.topCm)
        assertEquals("12.7",potLengthFromInput("5",true))
        assertEquals("31.75",potLengthFromInput("1.25",true,millimetres = true))
    }

    @Test fun aWrongNumberStopsTheSaveAndAnEmptyCountCanBeTypedAgain() {
        val wrong = PotFormDraft.new(id(1),LibraryPot()).number("topCm","twelve",false)
        assertEquals("twelve",wrong.shown("topCm",false))
        assertEquals(listOf(PotFormIssue("topCm","NotANumber")),wrong.errors(false))

        val empty = wrong.number("topCm","12",false).number("owned","",false)
        assertTrue(PotFormIssue("owned","PotNeedsOne") in empty.errors(false))
        val retyped = empty.number("owned","2",false)
        assertEquals(2,retyped.values.owned)
        assertFalse(retyped.errors(false).any { it.field == "owned" })
    }

    @Test fun everyNonPositiveMeasurementBelongsToItsOwnBox() {
        val draft = PotFormDraft.new(id(1),LibraryPot(topCm = "0",bottomCm = "-1",heightCm = "0",rimMm = "-2"))
        assertEquals(listOf(
            PotFormIssue("topCm","PotMeasurement"),
            PotFormIssue("bottomCm","PotMeasurement"),
            PotFormIssue("heightCm","PotMeasurement"),
            PotFormIssue("rimMm","PotMeasurement"),
        ),draft.errors(false))
    }

    @Test fun aNewFormWhosePotWasStoredGoesOnAsAnEdit() {
        val draft = LibraryPot(name = "Box",topCm = "13")
        val first = PotsLibraryForm.save(id(1),draft,null,null,emptySet(),ctx,editor) as RecordWrite.New
        val latest = first.record
        val second = PotsLibraryForm.save(id(1),draft.copy(notes = "Retry"),null,latest,emptySet(),ctx,editor) as RecordWrite.Edit
        val saved = latest.edit(second.edits).data
        assertEquals(id(1),latest.key.id)
        assertEquals(JsonPrimitive("Retry"),saved["notes"])
        assertEquals("13",saved["topCm"]?.jsonPrimitive?.content)
    }
    @Test fun retryingAnIdenticalCreationKeepsTheNewerCountFromAnotherDevice() {
        val draft = LibraryPot(name = "Seed tray", owned = 2)
        val first = PotsLibraryForm.save(id(1), draft, null, null, emptySet(), ctx, editor) as RecordWrite.New
        val earlier = first.record
        val remote = row("pots", 1, """"name":"Seed tray","owned":6,"updatedAt":"2026-03-05T05:11:00Z"""")
        val later = ctx.copy(now = Instant.parse("2026-03-05T05:12:00Z"))
        val replay = PotsLibraryForm.save(id(1), draft, null, earlier, emptySet(), later, editor) as RecordWrite.Edit
        val after = earlier.edit(replay.edits)
        assertTrue(SyncRules.shouldApplyPull(remote.json, earlier.json, ctx.zone))
        assertTrue(SyncRules.shouldApplyPull(remote.json, after.json, ctx.zone))
        assertEquals(earlier.json, after.json)
        assertTrue(replay.edits.isEmpty())
    }

    @Test fun aCreationRetryStillRemovesTheCoverTheUserDiscarded() {
        val draft = LibraryPot(name = "Seed tray", owned = 2)
        val coverId = id(9)
        val covered = row("pots", 1, """"name":"Seed tray","owned":2,"coverPhotoId":"$coverId",
            "createdAt":"2026-03-05T05:10:00Z","updatedAt":"2026-03-05T05:11:00Z"""")
        val later = ctx.copy(now = Instant.parse("2026-03-05T05:12:00Z"))
        val write = PotsLibraryForm.save(id(1), draft, null, covered, setOf(coverId), later, editor) as RecordWrite.Edit
        val after = covered.edit(write.edits)
        assertEquals(JsonNull, after.data["coverPhotoId"])
        assertEquals(JsonPrimitive(2), after.data["owned"])
    }

    @Test fun retryingACreationCannotBringBackAPotDeletedAfterTheFirstSave() {
        val draft = LibraryPot(name = "Seed tray", owned = 2)
        val first = PotsLibraryForm.save(id(1), draft, null, null, emptySet(), ctx, editor) as RecordWrite.New
        val gone = row("pots",1, """"createdAt":"2026-03-05T05:10:00Z","updatedAt":"2026-03-06T09:00:00Z","deletedAt":"2026-03-06T09:00:00Z"""")
        assertFailsWith<PotGoneException> {
            PotsLibraryForm.save(first.record.key.id, draft, null, gone, emptySet(), ctx, editor)
        }
    }

    @Test fun aThirdTryAfterTwoThatWereStoredButReportedAsFailedIsNotAnotherDevicesChange() {
        val draft = LibraryPot(name = "Seed tray", owned = 2)
        val first = (PotsLibraryForm.save(id(1), draft, null, null, emptySet(), ctx, editor) as RecordWrite.New).record
        val later = ctx.copy(now = Instant.parse("2026-03-05T05:11:00Z"))
        val second = PotsLibraryForm.save(id(1), draft.copy(owned = 3), null, first, emptySet(), later, editor,
            listOf(first)) as RecordWrite.Edit
        val stored = first.edit(second.edits)
        val third = draft.copy(owned = 4, kind = LibraryKind.Propagation)

        val write = PotsLibraryForm.save(id(1), third, null, stored, emptySet(), later, editor,
            listOf(first, stored)) as RecordWrite.Edit

        val saved = stored.edit(write.edits).data
        assertEquals(JsonPrimitive(4), saved["owned"])
        assertEquals(JsonPrimitive(true), saved["forPropagation"])
        assertEquals(first.data["createdAt"], saved["createdAt"])
        // Changed on another device since, it is that device's change again
        val elsewhere = row("pots",1, """"name":"Seed tray","owned":6,"createdAt":"2026-03-05T05:10:00Z","updatedAt":"2026-03-06T09:00:00Z"""")
        assertFailsWith<AskFirst> {
            PotsLibraryForm.save(id(1), third, null, elsewhere, emptySet(), later, editor, listOf(first, stored))
        }
    }

    @Test fun retryingACreationDoesNotOverwriteStockCountedOnAnotherDevice() {
        val draft = LibraryPot(name = "Seed tray", owned = 2)
        val first = PotsLibraryForm.save(id(1), draft, null, null, emptySet(), ctx, editor) as RecordWrite.New
        val newer = row("pots",1, """"name":"Seed tray","owned":6,"createdAt":"2026-03-05T05:10:00Z","updatedAt":"2026-03-06T09:00:00Z"""")
        val question = assertFailsWith<AskFirst> {
            PotsLibraryForm.save(first.record.key.id, draft, null, newer, emptySet(), ctx, editor)
        }.question as EditQuestion.Newer
        assertEquals(listOf("owned"), question.conflicts.map { it.unit.name })
        // What the first try held is known until the app is stopped, and nothing was typed since
        val again = PotsLibraryForm.save(first.record.key.id, draft, null, newer, emptySet(), ctx, editor, listOf(first.record))
        assertEquals(emptyList(), (again as RecordWrite.Edit).edits)
    }

    @Test fun aPlantUsingTheSamePotAsInnerAndOuterIsCountedOnce() {
        val pot = row("pots", 1, """"name":"Clay","owned":4""")
        val activeBoth = row("plants", 2, """"innerPotId":"${id(1)}","outerPotId":"${id(1)}"""")
        val soldBoth = row("plants", 3, """"innerPotId":"${id(1)}","outerPotId":"${id(1)}","status":"Sold","potsTaken":"All"""")
        val soldInner = row("plants", 4, """"innerPotId":"${id(1)}","outerPotId":"${id(1)}","status":"GivenAway","potsTaken":"Inner"""")

        val library = PotsLibraryLoader.read(
            listOf(pot), listOf(activeBoth, soldBoth, soldInner), emptyList(), emptyList(), emptyList(),
            ctx, editor, "en", null, null, false,
        ) { "Pot" }!!

        val row = library.families.getValue(LibraryKind.Inner).single().rows.single()
        assertEquals(3, row.linkedPlants)
        assertEquals(1, row.inUse)
        assertEquals(2, row.gone)
        assertEquals(2, row.here)
        assertEquals(1, row.free)
    }

}
