package app.stikling.core.crosses

import app.stikling.core.edits.*
import app.stikling.core.storage.*
import app.stikling.core.sync.CollectionRole
import app.stikling.core.today.*
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.serialization.json.*
import kotlin.test.*
import kotlin.time.Instant

class BreedingFormRecoveryTest {
    private val id = "bd000000-0000-4000-8000-000000000001"
    private val day = LocalDate(2026, 9, 6)
    private val ctx = WriteContext(MainSpaces.collection, Instant.parse("2026-09-06T12:00:00Z"), TimeZone.UTC, null) { id }
    private val role = CollectionRole.Editor
    private val fields = buildJsonObject { put("podParentName", "Imaginary North"); put("pollenParentName", "Imaginary South"); put("pollinatedOn", day.toString()) }
    private fun pages(vararg rows: RawRecord) = BreedingPages(ctx.space, rows.toList(), ctx.zone, "da", role)
    private fun cross(data: JsonObject) = RawRecord.read(ctx.space, "crosses", JsonObject(data + ("id" to JsonPrimitive(id))).toString())

    @Test fun anInterruptedCreationWithDifferentValuesAsksAndKeepsExtensions() {
        val mine = JsonObject(fields + ("note" to JsonPrimitive("New draft")))
        val saved = (BreedingEditRules.save(SeedRecordKind.Cross, null, null, id, fields, pages(), null, ctx, day, role, EditAnswers())
            .single() as RecordWrite.New).record
        assertTrue(BreedingEditRules.resumeCreation(SeedRecordKind.Cross, saved, fields, pages(saved), null, ctx, day, role, EditAnswers()).isEmpty())
        val latest = cross(JsonObject(saved.data + mapOf("note" to JsonPrimitive("On another device"), "future" to JsonPrimitive("keep"))))
        fun resume(answers: EditAnswers) = BreedingEditRules.resumeCreation(SeedRecordKind.Cross, latest, mine, pages(latest), null, ctx, day, role, answers)
        val conflict = (assertFailsWith<AskFirst> { resume(EditAnswers()) }.question as EditQuestion.Newer).conflicts.single()
        assertEquals(listOf("note"), conflict.fields)
        assertTrue(resume(EditAnswers().pick(conflict, EditChoice.Newer)).isEmpty())
        val write = resume(EditAnswers().pick(conflict, EditChoice.Mine)).single() as RecordWrite.Edit
        val changed = latest.editToSave(write.edits)
        assertEquals(JsonPrimitive("New draft"), changed.data["note"])
        assertEquals(JsonPrimitive("keep"), changed.data["future"])
    }

    @Test fun badOldFlowerAndPodTokensNeverClearTheValueAndCanBeRepaired() {
        for (field in listOf("flowersPollinated", "podsSet")) {
            val old = cross(JsonObject(fields + mapOf(field to buildJsonObject { put("old", "?") }, "future" to JsonPrimitive(47))))
            fun save(value: JsonElement) = BreedingEditRules.save(SeedRecordKind.Cross, old, old, id,
                JsonObject(breedingFields(SeedRecordKind.Cross, old.data) + (field to value)), pages(old), null, ctx, day, role, EditAnswers())
            for (bad in listOf(old.data.getValue(field), JsonPrimitive("2,2"), JsonPrimitive("1e2"), JsonPrimitive("2147483648"))) {
                assertEquals(listOf(field), assertFailsWith<InvalidBreedingFields> { save(bad) }.keys)
            }
            val fixed = old.editToSave((save(JsonPrimitive(" +12 ")).single() as RecordWrite.Edit).edits)
            assertEquals(JsonPrimitive(12), fixed.data[field]); assertEquals(JsonPrimitive(47), fixed.data["future"])
            val cleared = old.editToSave((save(JsonNull).single() as RecordWrite.Edit).edits)
            assertEquals(JsonNull, cleared.data[field])
        }
    }

    @Test fun aTypedExponentIsNotAWebDecimalButAnUnchangedStoredOneSurvives() {
        assertFalse(BreedingEditRules.isDecimalInput("1e2"))
        assertTrue(BreedingEditRules.isDecimalInput(" +7,5 "))
        val initial = cross(JsonObject(fields + ("seedAmount" to JsonPrimitive("1e2"))))
        val other = JsonObject(breedingFields(SeedRecordKind.Cross, initial.data) + ("note" to JsonPrimitive("Still here")))
        val update = BreedingEditRules.save(SeedRecordKind.Cross, initial, initial, id, other, pages(initial), null, ctx, day, role, EditAnswers()).single() as RecordWrite.Edit
        assertEquals(JsonPrimitive("1e2"), initial.editToSave(update.edits).data["seedAmount"])
    }

    @Test fun aChangedSellerOnARetriedLotIsNotCreatedUntilChosen() {
        val initial = buildJsonObject { put("genus", "Hoya"); put("source", "Imaginary orchard") }
        val fresh = BreedingEditRules.save(SeedRecordKind.Lot, null, null, id, initial, pages(), null, ctx, day, role, EditAnswers())
            .filterIsInstance<RecordWrite.New>().map { it.record }
        val lot = fresh.single { it.key.kind == "seedLots" }
        val page = pages(*fresh.toTypedArray())
        val retyped = JsonObject(initial + ("source" to JsonPrimitive("Other imaginary orchard")))
        fun resume(answers: EditAnswers) = BreedingEditRules.resumeCreation(SeedRecordKind.Lot, lot, retyped, page, null, ctx, day, role, answers)
        val conflict = (assertFailsWith<AskFirst> { resume(EditAnswers()) }.question as EditQuestion.Newer).conflicts.single()
        assertTrue(resume(EditAnswers().pick(conflict, EditChoice.Newer)).isEmpty())
        val writes = resume(EditAnswers().pick(conflict, EditChoice.Mine))
        val seller = writes.filterIsInstance<RecordWrite.New>().single().record
        val edited = lot.editToSave(writes.filterIsInstance<RecordWrite.Edit>().single().edits)
        assertEquals("sellers", seller.key.kind)
        assertEquals(JsonPrimitive(seller.key.id), edited.data.webField("sellerId"))
    }

    @Test fun sameSourceTextCanReplaceItsDeletedSellerWhenMineIsExplicitlyChosen() {
        val draft = buildJsonObject { put("source", "Trial stand") }
        val created = BreedingEditRules.save(SeedRecordKind.Lot, null, null, id, draft, pages(), null, ctx, day, role, EditAnswers())
            .filterIsInstance<RecordWrite.New>().map { it.record }
        val lot = created.single { it.key.kind == "seedLots" }
        val priorSeller = created.single { it.key.kind == "sellers" }
        val gone = priorSeller.edit(priorSeller.data.setEdits("deletedAt", JsonPrimitive("2026-09-07T12:00:00Z")))
        val book = pages(lot, gone)
        // The collision with the deleted deterministic seller ID forces a fresh seller ID every try.
        var n = 100
        val clock = ctx.copy { "bd000000-0000-4000-8000-" + (n++).toString().padStart(12, '0') }
        fun submit(answer: EditAnswers) = BreedingEditRules.resumeCreation(SeedRecordKind.Lot, lot, draft, book, null, clock, day, role, answer)
        val conflict = (assertFailsWith<AskFirst> { submit(EditAnswers()) }.question as EditQuestion.Newer).conflicts.single()
        assertEquals(setOf("source", "sellerId"), conflict.unit.fields.toSet())
        assertEquals(listOf("sellerId"), conflict.fields)
        assertTrue(submit(EditAnswers().pick(conflict, EditChoice.Newer)).isEmpty())
        val writes = submit(EditAnswers().pick(conflict, EditChoice.Mine))
        val seller = (writes.first() as RecordWrite.New).record
        assertEquals("sellers", seller.key.kind); assertNotEquals(priorSeller.key.id, seller.key.id)
        val latest = lot.editToSave((writes.last() as RecordWrite.Edit).edits)
        assertEquals(JsonPrimitive(seller.key.id), latest.data.webField("sellerId"))
        assertEquals(JsonPrimitive("Trial stand"), latest.data.webField("source"))
        assertTrue(gone.isDeleted())
        assertFalse(writes.any { it is RecordWrite.Edit && it.key == gone.key || it is RecordWrite.New && it.record.key == gone.key })
    }

    @Test fun groupingFollowsTheSpellingOnOpeningNotTheNumericValue() {
        for ((kind, key) in listOf(SeedRecordKind.Cross to "seedAmount", SeedRecordKind.Lot to "amount")) {
            val defaults = if (kind == SeedRecordKind.Cross) fields else buildJsonObject { put("genus", "Trialia") }
            fun submit(n: JsonElement, text: String, unit: String, language: String): List<RecordWrite> {
                val row = RawRecord.read(ctx.space, kind.wire, JsonObject(defaults + mapOf("id" to JsonPrimitive(id),
                    key to n, (key + "Unit") to JsonPrimitive(unit))).toString())
                val draft = JsonObject(breedingFields(kind, row.data) + (key to JsonPrimitive(text)))
                val book = BreedingPages(ctx.space, listOf(row), ctx.zone, language, role)
                return BreedingEditRules.save(kind, row, row, id, draft, book, null, ctx, day, role, EditAnswers())
            }
            for (language in listOf("da", "en")) {
                for (text in listOf("12.000", "12,000", "1.000.000", "1,000,000")) {
                    val reason = assertFailsWith<InvalidBreedingFields> { submit(JsonPrimitive(12), text, "Seeds", language) }
                    assertEquals(listOf("amount_grouped"), reason.keys, "$kind $text")
                }
                val shown = if (language == "da") "1,125" else "1.125"
                assertTrue(submit(JsonPrimitive(1.125), shown, "Seeds", language).isEmpty())
                assertTrue(submit(JsonPrimitive(12), "12.000", "Grams", language).isEmpty())
                assertEquals(1, submit(JsonPrimitive(12), "7,5", "Seeds", language).size)
            }
        }
    }

    @Test fun choicesKeepBothKindsAndAnAmbiguousOldAddressNeverSelectsTwo() {
        val other = "bd000000-0000-4000-8000-000000000002"
        val common = "bd000000-0000-4000-8000-000000000003"
        val unique = "bd000000-0000-4000-8000-000000000004"
        fun row(kind: String, rid: String, vararg fields: Pair<String, String>) = RawRecord.read(ctx.space, kind,
            buildJsonObject { put("id", rid); fields.forEach { (k, v) -> put(k, v) } }.toString())
        val rows = listOf(cross(fields), row("seedLots", other, "crossId" to id),
            row("propagations", common, "seedLotId" to other, "type" to "Seed", "nickname" to "Trial sowing"),
            row("plants", common, "fromPropagationId" to common, "nickname" to "Trial plant"),
            row("plants", unique, "fromPropagationId" to common, "nickname" to "Other trial"))
        val book = app.stikling.core.compare.CrossComparison(ctx.space, rows, ctx.zone, "en", role)
        fun see(q: String) = book.seedlings(id, q, day)
        assertTrue(see(common).columns.isEmpty()); assertTrue(see("$common,$common").needTwo)
        assertEquals(listOf("plants/$unique"), see("$common,$unique").columns.map { it.href })
        assertTrue(see("plants~$common,plants~$common").needTwo)
        assertTrue(see("crosses~$common").columns.isEmpty())
        assertEquals(listOf("propagations/$common", "plants/$common"),
            see("plants~$common,propagations~$common,plants~$common").columns.map { it.href })
    }

    @Test fun collidingChildrenNeverBorrowEachOthersPhotosLeavesOrMeasurements() {
        fun rid(n: Int) = "be000000-0000-4000-8000-" + n.toString().padStart(12, '0')
        fun row(kind: String, n: Int, vararg values: Pair<String, JsonElement>) =
            RawRecord.read(ctx.space, kind, JsonObject(values.toMap() + ("id" to JsonPrimitive(rid(n)))).toString())
        fun p(value: String) = JsonPrimitive(value)
        val owner = "subjectId" to p(rid(3))
        fun photo(n: Int, type: JsonElement, on: String) = row("photos", n, owner, "subjectType" to type,
            "takenAt" to p(on + "T08:00:00Z"))
        fun leaf(n: Int, type: JsonElement, on: String) = row("leaves", n, owner, "subjectType" to type, "on" to p(on))
        fun entry(n: Int, type: JsonElement) = row("timeline", n, owner, "subjectType" to type)
        fun reading(n: Int, type: JsonElement, entry: Int, amount: Int, on: String) = row("measurements", n, owner,
            "subjectType" to type, "entryId" to p(rid(entry)), "kind" to p("Height"), "value" to JsonPrimitive(amount),
            "measuredAt" to p(on + "T08:00:00Z"))
        val base = listOf(row("crosses", 1, "podParentName" to p("Trial A"), "pollenParentName" to p("Trial B")),
            row("seedLots", 2, "crossId" to p(rid(1))),
            row("propagations", 3, "seedLotId" to p(rid(2)), "type" to p("Seed"), "nickname" to p("Trial sowing")),
            row("plants", 3, "fromPropagationId" to p(rid(3)), "nickname" to p("Trial plant"), "acquiredOn" to p("2026-02")))
        val plant = p("Plant"); val batch = p("Propagation")
        fun columns(vararg history: RawRecord) =
            app.stikling.core.compare.CrossComparison(ctx.space, base + history, ctx.zone, "da", role)
                .seedlings(rid(1), "plants~" + rid(3) + ",propagations~" + rid(3), day).columns
        val (sowing, child) = columns(photo(10, plant, "2026-03-02"), leaf(11, plant, "2026-03-02"),
            entry(12, plant), reading(13, plant, 12, 17, "2026-03-02"),
            entry(14, batch), reading(15, plant, 14, 71, "2026-03-03"), reading(16, batch, 12, 72, "2026-03-03"),
            photo(17, JsonNull, "2026-04-01"), leaf(18, p("Unknown future kind"), "2026-04-01"))
        assertNull(sowing.photoId); assertNull(sowing.leaf); assertTrue(sowing.measurements.isEmpty())
        assertEquals(rid(10), child.photoId); assertEquals(LocalDate(2026, 3, 2), child.leaf?.on)
        assertEquals(listOf("17"), child.measurements.map { it.value })

        // The plant's ancestor has the *same* GUID. Its 1 March leaf belongs only to the sowing;
        // its 28 February leaf can also be inherited, through the partial acquisition date.
        val (source, inherited) = columns(photo(20, batch, "2026-03-01"),
            leaf(21, JsonPrimitive(1), "2026-02-28"), leaf(22, batch, "2026-03-01"),
            entry(23, batch), reading(24, batch, 23, 9, "2026-02-28"))
        assertEquals(rid(20), source.photoId); assertNull(inherited.photoId)
        assertEquals(LocalDate(2026, 3, 1), source.leaf?.on); assertEquals(LocalDate(2026, 2, 28), inherited.leaf?.on)
        assertEquals(listOf("9"), source.measurements.map { it.value }); assertTrue(inherited.measurements.isEmpty())
    }

    @Test fun anExplicitCoverMayStillBelongToThePlantsOwnSowingButIsNeverAnAutomaticChoice() {
        fun rid(n: Int) = "bf000000-0000-4000-8000-" + n.toString().padStart(12, '0')
        fun row(kind: String, n: Int, vararg values: Pair<String, JsonElement>) =
            RawRecord.read(ctx.space, kind, JsonObject(values.toMap() + ("id" to JsonPrimitive(rid(n)))).toString())
        fun p(value: String) = JsonPrimitive(value)
        val cross = row("crosses", 1, "podParentName" to p("Trial North"), "pollenParentName" to p("Trial South"))
        val lot = row("seedLots", 2, "crossId" to p(rid(1)))
        val batch = row("propagations", 3, "seedLotId" to p(rid(2)), "type" to p("Seed"))
        fun photo(n: Int, subject: Int, type: String, day: Int) = row("photos", n, "subjectId" to p(rid(subject)),
            "subjectType" to p(type), "takenAt" to p("2026-03-0" + day + "T08:00:00Z"))
        for (plantId in listOf(4, 3)) {
            val plain = row("plants", plantId, "fromPropagationId" to p(rid(3)), "nickname" to p("Trial plant"))
            val chosen = plain.edit(plain.data.setEdits("coverPhotoId", p(rid(6))))
            val picked = photo(6, 3, "Propagation", 2)
            val newer = photo(7, 3, "Propagation", 3)
            val own = photo(8, plantId, "Plant", 4)
            fun shown(plant: RawRecord, vararg photos: RawRecord): Pair<String?, String?> {
                val family = listOf(cross, lot, batch, plant)
                val book = BreedingPages(ctx.space, family, ctx.zone, "da", role, photos.toList())
                val comparison = app.stikling.core.compare.CrossComparison(ctx.space, family + photos, ctx.zone, "da", role)
                val column = comparison.seedlings(rid(1), "plants~" + rid(plantId) + ",propagations~" + rid(3), day)
                    .columns.single { !it.propagation }
                return book.childCard(plant).photo to column.photoId
            }
            // The same explicit choice before and after its metadata arrives, regardless of the newer picture.
            assertEquals(rid(6) to rid(6), shown(chosen))
            assertEquals(rid(6) to rid(6), shown(chosen, picked, newer, own))
            assertEquals(null to null, shown(plain, picked, newer))
            assertEquals(null to rid(8), shown(plain, picked, newer, own))
            // A different kind can share this GUID even when the sowing and plant do not.
            // Neither an explicit but invalid cover nor the newest-photo fallback may borrow it.
            val wrongKinds = listOf("Pot", "2", "Wish", "Place", "FuturePhotoKind") +
                if (plantId != 3) listOf("Propagation") else emptyList()
            for (kind in wrongKinds) {
                val foreign = photo(6, plantId, kind, 5) // Newer than its own real photo (4 March).
                for (plant in listOf(chosen, plain)) {
                    assertEquals(null to null, shown(plant, foreign), kind)
                    assertEquals(null to rid(8), shown(plant, foreign, own), kind)
                }
            }
            // A selected photo from an unrelated propagation, a reference, and a deletion are not covers.
            for (invalid in listOf(photo(6, 9, "Propagation", 2),
                picked.edit(picked.data.setEdits("isReference", JsonPrimitive(true))),
                picked.edit(picked.data.setEdits("deletedAt", p("2026-04-01T00:00:00Z"))))) {
                assertEquals(null to null, shown(chosen, invalid))
                assertEquals(null to rid(8), shown(chosen, invalid, own))
            }
        }
    }
}
