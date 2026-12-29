package app.stikling.core.imports

import app.stikling.core.fields.FieldKind
import app.stikling.core.measurements.text
import app.stikling.core.storage.*
import app.stikling.core.sync.CollectionRole
import app.stikling.core.sync.RecordStamp
import app.stikling.core.today.WriteContext
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.serialization.json.*
import kotlin.test.*
import kotlin.time.Instant

class ImportBoundariesTest {
    private val plants = ImportKind.Plants
    private val order = DateOrder.DayFirst
    private val today = LocalDate(2026, 10, 14)
    private val space = RecordSpace(RecordOwner.Collection, "test-collection")
    private val ctx = WriteContext(space, Instant.parse("2026-10-14T12:00:00Z"), TimeZone.UTC, null) {
        "a0000000-0000-4000-8000-000000000001"
    }

    private fun snapshot(kind: ImportKind, vararg related: RawRecord) =
        ImportPageLoader.snapshot(ctx, kind, listOf("da-DK"), emptyList(), related.toList())
    private fun columns(data: ImportData, sheet: ImportSheet) =
        ImportColumns.suggest(data.kind, sheet, data.definitions, order, today, true)
    private fun add(data: ImportData, sheet: ImportSheet, columns: List<ColumnMatch>, chosen: DateOrder = order) =
        ImportActions.prepare(data, sheet, columns, chosen,
            ImportActions.tickAll(ImportPreview.rows(data, sheet, columns, chosen, ctx)), ctx, CollectionRole.Editor)

    private val markId = "12345678-0000-4000-8000-000000000033"
    private val at = "2026-10-14T11:59:00Z"
    private fun mark(exact: String?, web: String?) = RawRecord.read(space, "ownFields", buildJsonObject {
        put("id", markId); put("name", "Mærke"); put("kind", "Choice")
        put("choices", buildJsonArray { add("Rød"); add("Grøn") })
        put("oplysning", buildJsonObject { put("ø", 7.5) })
        put("updatedAt", at); put("deletedAt", JsonPrimitive(exact)); put("DeletedAt", JsonPrimitive(web))
    }.toString())

    @Test
    fun aOneSidedDeletionCannotBeClearedByAnOldAddOrByUndo() {
        val sheet = ImportSheet.read("Kaldenavn;Mærke\nÆble;Blå")
        val approved = columns(snapshot(plants, mark(null, null)), sheet)
        assertEquals(markId, approved.last().own?.existingId)
        for ((exact, web) in listOf(at to null, null to at)) {
            val mixed = mark(exact, web)
            val data = snapshot(plants, mixed)
            assertEquals(exact?.let(Instant::parse), RecordStamp.read(mixed.json, ctx.zone)!!.deletedAt)
            assertEquals(web, mixed.data.text("deletedAt"))
            assertFailsWith<IllegalArgumentException> { add(data, sheet, approved) }

            // Both the old saved mapping and a fresh automatic suggestion keep the ambiguous field out.
            val checked = ImportColumns.currentTargets(approved, data.definitions, true)
            assertEquals(ColumnMatch(Column.AboutLine), checked.last())
            assertEquals(checked, columns(data, sheet))
            val saved = add(data, sheet, checked)
            assertTrue(saved.records.none { it.key == mixed.key })
            assertEquals("Mærke: Blå", saved.records.single { it.key.kind == "plants" }.data.text("notes"))
            val now = saved.records + mixed
            val recovered = ImportReceipt.decode(space, ImportReceipt.encode(saved))
            val undo = ImportReview.undo(recovered, now, ctx.copy(now = Instant.parse("2026-10-14T13:00:00Z")), CollectionRole.Editor, true)
            val stored = (now + undo.records).associateBy { it.key }
            assertTrue(undo.records.none { it.key == mixed.key })
            assertEquals(mixed, stored[mixed.key])
        }
    }

    @Test
    fun anOlderReceiptRestoresTheDeletionThatSyncActuallySawWithoutOverwritingOtherPlantValues() {
        val sheet = ImportSheet.read("Kaldenavn;Mærke\nÆble;Blå")
        val data = snapshot(plants, mark(null, null))
        val saved = add(data, sheet, columns(data, sheet))
        val after = saved.records.single { it.key.kind == "ownFields" }
        val later = ctx.copy(now = Instant.parse("2026-10-14T13:00:00Z"))
        for ((exact, web) in listOf(at to null, null to at)) {
            // Stored by the previous importer: its choice edit made both deletion spellings null.
            val before = mark(exact, web)
            val old = ImportChanges(saved.records, saved.originals + (before.key to before), saved.added, emptyList())
            val receipt = ImportJournal.decode(space, ImportJournal(old, ImportPhase.Imported).encode()).receipt
            val unrelated = RawRecord.read(space, "plants",
                """{"id":"12345678-0000-4000-8000-000000000099","nickname":"Figen","ownFields":{"$markId":"Blå"}}""")
            assertFalse(ImportJournal.mayUndo(receipt, saved.records + unrelated, ctx.zone))
            assertFailsWith<IllegalArgumentException> {
                ImportReview.undo(receipt, saved.records + unrelated, later, CollectionRole.Editor, true)
            }
            val restored = ImportReview.undo(receipt, saved.records, later, CollectionRole.Editor, true)
                .records.single { it.key == before.key }
            // Keep each reader's original view and every original setting. Only the edit stamp must advance.
            assertEquals(before.data - "updatedAt", restored.data - "updatedAt")
            val stamp = RecordStamp.read(restored.json, ctx.zone)!!
            assertEquals(exact?.let(Instant::parse), stamp.deletedAt)
            assertTrue(stamp.updatedAt > RecordStamp.read(after.json, ctx.zone)!!.updatedAt)
        }
    }

    @Test
    fun aDanishWholeKronerSuffixIsNotANegativeOrASecondDecimal() {
        val good = mapOf("250,-" to 250.0, "kr. 1.250,-" to 1250.0, "1 250,- kr" to 1250.0, "0,-" to 0.0,
            "50.-" to 50.0, "50:-" to 50.0, "50,–" to 50.0, "1.250.- kr" to 1250.0, "ca.50" to 50.0, "ca. 50 kr" to 50.0,
            "12,50 kr/stk" to 12.5, "50 kr (brugt)" to 50.0, "50,-/stk" to 50.0)
        val bad = listOf("-250,-", "−€250,-", "250-", "250,--", "250,,-", "7,5,-", "1.25,-",
            "1,234,-", "250,-,-", "250,-5", "-€7,50", "7,5,0",
            "7,50.-", "250.--", "50 kr-", "50 -", "(50)")
        val values = good.keys + bad
        val sheet = ImportSheet.read("Kaldenavn;Pris\n" + values.mapIndexed { i, value -> "Plante$i;$value" }.joinToString("\n"))
        val data = snapshot(plants)
        val cols = columns(data, sheet)
        val rows = ImportPreview.rows(data, sheet, cols, order, ctx)
        val stored = add(data, sheet, cols).records.filter { it.key.kind == "plants" }.associateBy { it.key.id }
        for ((value, row) in values.zip(rows)) {
            val plant = stored.getValue(row.id)
            val amount = plant.data["pricePaid"]?.takeUnless { it == JsonNull }?.jsonPrimitive?.double
            if (value in good) {
                assertEquals(good.getValue(value), amount, value)
                assertTrue(row.problems.isEmpty(), value)
                assertNull(plant.data.text("notes"), value)
            } else {
                assertNull(amount, value)
                assertEquals(listOf(CellProblem("ProblemPrice", value)), row.problems, value)
                assertEquals("Pris: $value", plant.data.text("notes"))
            }
        }
    }

    @Test
    fun aDeletedChoiceFieldArrivingAfterTheReviewIsNotPermissionToChangeIt() {
        val sheet = ImportSheet.read("Kaldenavn;Mærke\nÆble;Blå")
        val approved = columns(snapshot(plants), sheet)
        val gone = RawRecord.read(space, "ownFields",
            """{"id":"12345678-0000-4000-8000-000000000033","name":"Mærke","kind":"Choice","choices":["Rød","Grøn"],"deletedAt":"2026-10-12T12:00:00Z","other":"urørt"}""")
        assertFailsWith<IllegalArgumentException> { add(snapshot(plants, gone), sheet, approved) }
    }

    @Test
    fun aReactivatedFieldRetainsItsFormerChoicesWhenTheImportIsUndone() {
        val sheet = ImportSheet.read("Kaldenavn;Mærke\nÆble;Blå")
        val gone = RawRecord.read(space, "ownFields",
            """{"id":"12345678-0000-4000-8000-000000000033","name":"Mærke","kind":"Choice","choices":["Rød","Grøn"],"deletedAt":"2026-10-12T12:00:00Z","other":"urørt"}""")
        val data = snapshot(plants, gone)
        val saved = add(data, sheet, columns(data, sheet))
        val field = saved.records.single { it.key == gone.key }
        assertFalse(field.isDeleted())
        assertEquals(listOf("Rød", "Grøn", "Blå"), field.data.getValue("choices").jsonArray.map { it.jsonPrimitive.content })
        val restarted = ImportReceipt.decode(space, ImportReceipt.encode(saved))
        val undone = ImportReview.undo(restarted, saved.records,
            ctx.copy(now = Instant.parse("2026-10-14T13:00:00Z")), CollectionRole.Editor, true)
        val removed = undone.records.single { it.key == gone.key }
        assertTrue(removed.isDeleted())
        for (key in listOf("kind", "choices", "other"))
            assertEquals(gone.data.webField(key), removed.data.webField(key), key)
    }

    @Test
    fun aHeadingTwoRemovedFieldsShareIsNotOfferedAsAField() {
        fun gone(n: Int, kind: String = "Text") = RawRecord.read(space, "ownFields",
            """{"id":"12345678-0000-4000-8000-0000000000$n","name":"Mærke","kind":"$kind","deletedAt":"2026-10-12T12:00:00Z"}""")
        assertTrue(snapshot(plants).definitions.offersNewField(" Mærke ", true))
        assertTrue(snapshot(plants, gone(33)).definitions.offersNewField("Mærke", true))
        assertFalse(snapshot(plants, gone(33), gone(34)).definitions.offersNewField("mærke", true))
        assertFalse(snapshot(plants, gone(33, "Later")).definitions.offersNewField("Mærke", true))
        assertTrue(snapshot(plants, gone(33), gone(34)).definitions.offersNewField("Farve", true))
    }

    @Test
    fun aBareSyncedTombstoneAlsoNeedsAReviewedDestination() {
        val sheet = ImportSheet.read("Kaldenavn;Mærke\nÆble;Blå")
        val id = app.stikling.core.fields.fieldId("Mærke")
        val whenRemoved = "2026-10-12T12:00:00Z"
        val gone = RawRecord.read(space, "ownFields", """{"id":"$id","deletedAt":"$whenRemoved"}""")
        val last = snapshot(plants, gone)
        val first = columns(snapshot(plants), sheet)
        assertFailsWith<IllegalArgumentException> { add(last, sheet, first) }
        val checked = ImportColumns.currentTargets(first, last.definitions, true)
        assertEquals(id, checked.last().own?.restoring?.id)
        assertEquals(columns(last, sheet), checked)
        val changed = RawRecord.read(space, "ownFields",
            """{"id":"$id","deletedAt":"$whenRemoved","other":"arrived since"}""")
        assertFailsWith<IllegalArgumentException> { add(snapshot(plants, changed), sheet, checked) }
        val added = add(last, sheet, checked)
        assertFalse(added.records.single { it.key == gone.key }.isDeleted())
        val undone = ImportReview.undo(added, added.records, ctx.copy(now = Instant.parse("2026-10-14T13:00:00Z")),
            CollectionRole.Editor, true).records.single { it.key == gone.key }
        assertTrue(undone.isDeleted())
        assertNull(undone.data.webField("name"), "A bare sync tombstone must not retain the imported field settings.")
    }

    @Test
    fun aRemovedFieldWithoutAKindGetsTheKindThatWasChosen() {
        val sheet = ImportSheet.read("Kaldenavn;Mærke\nÆble;Blå")
        val id = app.stikling.core.fields.fieldId("Mærke")
        fun gone(more: String) = RawRecord.read(space, "ownFields", """{"id":"$id",$more"deletedAt":"2026-10-12T12:00:00Z"}""")
        val data = snapshot(plants, gone(""))
        val match = columns(data, sheet).last()
        val own = assertNotNull(match.own)
        assertTrue(data.definitions.mayChooseKind(own))
        val chosen = columns(data, sheet).dropLast(1) + match.copy(own = own.copy(kind = FieldKind.Choice))
        assertEquals(chosen, ImportColumns.currentTargets(chosen, data.definitions, true))
        val field = add(data, sheet, chosen).records.single { it.key.id == id }
        assertFalse(field.isDeleted())
        assertEquals("Choice", field.data.text("kind"))
        assertEquals(listOf("Blå"), field.data.getValue("choices").jsonArray.map { it.jsonPrimitive.content })

        val whole = snapshot(plants, gone(""""name":"Mærke","kind":"Choice","choices":["Rød"],"""))
        assertFalse(whole.definitions.mayChooseKind(assertNotNull(columns(whole, sheet).last().own)))
    }

    @Test
    fun aPriceIsNeverMadePositiveOrMultipliedByStrippingPunctuation() {
        val bad = listOf("-€7,50", "7,5,0", "− DKK 12,50", "7,5,,", "1,,23", "1,23.45", "1 2,50")
        val good = mapOf(",50 kr" to 0.5, "1.234,50 kr" to 1234.5, "1,234,567" to 1234567.0,
            "1,234.50" to 1234.5, "1 234,50 kr" to 1234.5, "kr. 150" to 150.0,
            "kr.50" to 50.0, "kr.7,50" to 7.5, "+€7,50" to 7.5)
        val values = bad + good.keys
        val sheet = ImportSheet.read("Kaldenavn;Pris\n" + values.mapIndexed { i, cell -> "Plante$i;$cell" }.joinToString("\n"))
        val data = snapshot(plants)
        val columns = columns(data, sheet)
        val rows = ImportPreview.rows(data, sheet, columns, order, ctx)
        val saved = add(data, sheet, columns).records.filter { it.key.kind == "plants" }.associateBy { it.key.id }
        for ((cell, row) in values.zip(rows)) {
            val plant = saved.getValue(row.id)
            if (cell in bad) {
                assertEquals(listOf(CellProblem("ProblemPrice", cell)), row.problems, cell)
                assertNull(plant.data["pricePaid"]?.jsonPrimitive?.contentOrNull, cell)
                assertEquals("Pris: $cell", plant.data.text("notes"), cell)
            } else {
                assertTrue(row.problems.isEmpty(), cell)
                assertEquals(good.getValue(cell), plant.data["pricePaid"]?.jsonPrimitive?.double, cell)
            }
        }
    }

    @Test
    fun anImpossibleDateCannotHideTheChooserOrChangeAnotherPlantsDate() {
        for (kind in ImportKind.entries) {
            val heading = if (kind == plants) "Købt" else "Startdato"
            val key = if (kind == plants) "acquiredOn" else "startedOn"
            val sheet = ImportSheet.read("Kaldenavn;$heading\nA;03/04/2024 00:00\nB;02/31/2024")
            val data = snapshot(kind)
            val columns = columns(data, sheet)
            for ((chosen, expected) in listOf(order to "2024-04-03", DateOrder.MonthFirst to "2024-03-04")) {
                val dates = ImportReview.dateChoice(sheet, columns, chosen, today)
                assertEquals(DateChoice(chosen, true), dates)
                val rows = ImportPreview.rows(data, sheet, columns, dates.order, ctx)
                assertEquals(listOf(CellProblem("ProblemDate", "02/31/2024")), rows.last().problems)
                val subjects = add(data, sheet, columns, dates.order).records.filter { it.key.id in rows.map(ImportRow::id) }
                assertEquals(expected, subjects.single { it.key.id == rows.first().id }.data.text(key))
                assertEquals("$heading: 02/31/2024", subjects.single { it.key.id == rows.last().id }.data.text("notes"))
            }
        }
    }

    @Test
    fun aMissingClosingQuoteRejectsTheWholeSheetInsteadOfSwallowingTheNextPlant() {
        val text = "Kaldenavn;Noter\nMynte;\"mangler sluttegn\nBasilikum;intakt"
        for (source in listOf(text, ImportSheet.decode(text.encodeToByteArray()))) {
            assertFailsWith<IllegalArgumentException> { ImportSheet.read(source, maxRows = 2000, maxColumns = 100) }
        }
        val fixed = ImportSheet.read("Kaldenavn;Noter\nMynte;\"lang\nmed \"\"citat\"\"\"\nBasilikum;intakt")
        val data = snapshot(plants)
        val saved = add(data, fixed, columns(data, fixed)).records.filter { it.key.kind == "plants" }
        assertEquals(mapOf("Mynte" to "lang\nmed \"citat\"", "Basilikum" to "intakt"),
            saved.associate { it.data.getValue("nickname").jsonPrimitive.content to it.data.getValue("notes").jsonPrimitive.content })
    }
}
