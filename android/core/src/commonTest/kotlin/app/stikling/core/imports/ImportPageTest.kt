package app.stikling.core.imports

import app.stikling.core.fields.FieldKind
import app.stikling.core.goldenVectors
import app.stikling.core.measurements.text
import app.stikling.core.storage.*
import app.stikling.core.sync.CollectionRole
import app.stikling.core.today.WriteContext
import app.stikling.core.today.TodayStore
import kotlinx.coroutines.test.runTest
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.serialization.json.*
import kotlin.test.*
import kotlin.time.Instant

class ImportPageTest {
    private val today=LocalDate(2026,10,14)
    private val space=RecordSpace(RecordOwner.Collection,"synthetic-space")
    private val ctx=WriteContext(space,Instant.parse("2026-10-14T12:00:00Z"),TimeZone.UTC,null) { "a0000000-0000-4000-8000-000000000001" }
    private fun data(kind:ImportKind,plants:List<RawRecord> = emptyList(),related:List<RawRecord> = emptyList(),da:Boolean=false)=
        ImportPageLoader.snapshot(ctx,kind,listOf(if(da)"da-DK" else "en-US"),plants,related)
    private fun matches(k:ImportKind,s:ImportSheet)=ImportColumns.suggest(k,s,ImportDefinitions.Empty,DateOrder.DayFirst,today,false)
    private fun preview(k:ImportKind,s:ImportSheet)=ImportPreview.rows(data(k),s,matches(k,s),DateOrder.DayFirst,ctx)
    private fun list(e:JsonElement?)=e!!.jsonArray.map { it.jsonPrimitive.content }

    @Test
    fun aSyncedFutureQualifierDoesNotBlockImportOrHideAnExistingMatch() {
        val existing = RawRecord.read(space, "plants",
            """{"id":"12345678-0000-4000-8000-000000000022","genus":"Hoya","nameQualifier":"Sp","NameQualifier":"NewInWeb"}""")
        val plants = ImportKind.Plants
        val plantSheet = ImportSheet.read("Slægt;Pris\nHoya;7,5")
        val row = ImportPreview.rows(data(plants, listOf(existing), da = true), plantSheet,
            matches(plants, plantSheet), DateOrder.DayFirst, ctx).single()
        assertTrue(row.looksLikeYours)
        assertFalse(row.tickedByDefault)
        val cuttings = ImportKind.Propagations
        val batchSheet = ImportSheet.read("Kaldenavn;Moder\nLille;Hoya")
        val parent = ImportPreview.rows(data(cuttings, listOf(existing), da = true), batchSheet,
            matches(cuttings, batchSheet), DateOrder.DayFirst, ctx).single()
        assertEquals(ParentMatch.Found, parent.parent)
        assertEquals(existing.key.id, parent.fields.getValue("parentPlantId").jsonPrimitive.content)
    }

    @Test
    fun ambiguousSpreadsheetTimestampsOfferBothOrdersBeforeWriting() {
        for (kind in ImportKind.entries) {
            val dateColumn = if (kind == ImportKind.Plants) "Købt" else "Startdato"
            val sheet = ImportSheet.read("Nickname;$dateColumn\nÆble;03/04/2024 00:00")
            val columns = matches(kind, sheet)
            val dateKey = if (kind == ImportKind.Plants) "acquiredOn" else "startedOn"
            for ((order, day) in listOf(DateOrder.DayFirst to "2024-04-03", DateOrder.MonthFirst to "2024-03-04")) {
                val choice = ImportReview.dateChoice(sheet, columns, order, today)
                assertTrue(choice.ask, kind.name)
                val changes = ImportActions.prepare(data(kind), sheet, columns, choice.order,
                    setOf(sheet.rowId(kind, 0)), ctx, CollectionRole.Editor)
                val subject = changes.records.single { it.key.id in changes.added && it.key.kind in setOf("plants", "propagations") }
                assertEquals(day, subject.data.getValue(dateKey).jsonPrimitive.content)
            }
        }
    }

    @Test
    fun malformedPriceSeparatorsStayInNotesRatherThanBecomingADifferentAmount() {
        val sheet = ImportSheet.read("Kaldenavn;Pris\nÆble;7,5,,\nØre;1,,23\nÅkande;1.234,50 kr")
        val kind = ImportKind.Plants
        val columns = matches(kind, sheet)
        val snapshot = data(kind, da = true)
        val rows = ImportPreview.rows(snapshot, sheet, columns, DateOrder.DayFirst, ctx)
        for ((row, raw) in rows.take(2).zip(listOf("7,5,,", "1,,23"))) {
            assertEquals(listOf("ProblemPrice"), row.problems.map { it.resource })
            assertNull(row.fields["pricePaid"])
            assertEquals("Pris: $raw", row.fields["notes"]?.jsonPrimitive?.content)
        }
        val added = ImportActions.prepare(snapshot, sheet, columns, DateOrder.DayFirst, ImportActions.tickAll(rows), ctx, CollectionRole.Editor)
        val subjects = added.records.filter { it.key.kind == "plants" }.associateBy { it.data.text("nickname") }
        assertNull(subjects.getValue("Æble").data["pricePaid"]?.jsonPrimitive?.contentOrNull)
        assertEquals("Pris: 1,,23", subjects.getValue("Øre").data.text("notes"))
        assertEquals(1234.5, subjects.getValue("Åkande").data.getValue("pricePaid").jsonPrimitive.double)
    }

    @Test
    fun aNewTextColumnCannotWriteIntoANumberFieldThatArrivedDuringImport() {
        val kind = ImportKind.Plants
        val sheet = ImportSheet.read("Kaldenavn;Mærke\nÆble;Blå")
        val original = ImportColumns.suggest(kind, sheet, ImportDefinitions.Empty, DateOrder.DayFirst, today, true)
        val synced = RawRecord.read(space, "ownFields",
            """{"id":"12345678-0000-4000-8000-000000000033","name":"Mærke","kind":"Number"}""")
        val latest = data(kind, related = listOf(synced), da = true)
        val selected = setOf(sheet.rowId(kind, 0))

        assertFailsWith<IllegalArgumentException> {
            ImportActions.prepare(latest, sheet, original, DateOrder.DayFirst, selected, ctx, CollectionRole.Editor)
        }
        // A fresh review uses the synced definition, not the old text mapping.
        val checked = ImportColumns.currentTargets(original, latest.definitions, true)
        assertEquals(ImportColumns.suggest(kind, sheet, latest.definitions, DateOrder.DayFirst, today, true), checked)
        assertEquals(synced.key.id, checked[1].own?.existingId)
        val newRow = ImportPreview.rows(latest, sheet, checked, DateOrder.DayFirst, ctx).single()
        assertTrue(newRow.own.isEmpty())
        assertEquals(listOf("ProblemOwnNumber"), newRow.problems.map { it.resource })
        val change = ImportActions.prepare(latest, sheet, checked, DateOrder.DayFirst, selected, ctx, CollectionRole.Editor)
        assertEquals("Mærke: Blå", change.records.single { it.key.kind == "plants" }.data.text("notes"))
        assertTrue(change.records.none { it.key == synced.key })
    }

    @Test
    fun sheetsColumnsDatesAndPricesAgreeWithTheRealImportServices() {
        for(entry in Json.parseToJsonElement(goldenVectors("import-rows")).jsonObject.getValue("cases").jsonArray) {
            val input=entry.jsonObject.getValue("input").jsonObject
            val out=entry.jsonObject.getValue("expected").jsonObject
            val title=entry.jsonObject.getValue("name").jsonPrimitive.content
            when(input.getValue("kind").jsonPrimitive.content) {
                "sheet"->{
                    val s=ImportSheet.read(input.getValue("csv").jsonPrimitive.content,input.getValue("headers").jsonPrimitive.boolean)
                    assertEquals(list(out["headings"]),s.headings,title);assertEquals(out.getValue("rows").jsonArray.map(::list),s.rows,title)
                    assertEquals(list(out["rowNumbers"]).map(String::toInt),s.rowNumbers,title)
                    assertEquals(out["delimiter"]?.jsonPrimitive?.contentOrNull,s.separator?.toString(),title)
                    assertEquals(list(out["plant"]),ImportColumns.base(ImportKind.Plants,s.headings).map { it.name },title)
                    assertEquals(list(out["propagation"]),ImportColumns.base(ImportKind.Propagations,s.headings).map { it.name },title)
                }
                "value"->{
                    val v=input.getValue("value").jsonPrimitive.content
                    assertEquals(out["dayFirst"]?.jsonPrimitive?.contentOrNull,ImportCells.date(v,DateOrder.DayFirst,today),title)
                    assertEquals(out["monthFirst"]?.jsonPrimitive?.contentOrNull,ImportCells.date(v,DateOrder.MonthFirst,today),title)
                    assertEquals(out["price"]?.jsonPrimitive?.contentOrNull,ImportCells.price(v),title)
                }
                "plantRows","batchRows"->{
                    val k=if(input.getValue("kind").jsonPrimitive.content=="plantRows") ImportKind.Plants else ImportKind.Propagations
                    val s=ImportSheet.read(input.getValue("csv").jsonPrimitive.content)
                    val rows=ImportPreview.rows(data(k),s,ImportColumns.base(k,s.headings).map(::ColumnMatch),DateOrder.DayFirst,ctx)
                    val ref=out.getValue("rows").jsonArray
                    assertEquals(ref.size,rows.size,title)
                    for((i,r) in rows.withIndex()) {
                        val e=ref[i].jsonObject
                        assertEquals(e.getValue("line").jsonPrimitive.int,r.line,title)
                        assertEquals(e.getValue("display").jsonPrimitive.content,r.name,title)
                        assertEquals(e["notes"]?.jsonPrimitive?.contentOrNull,r.fields["notes"]?.jsonPrimitive?.contentOrNull,title)
                        assertEquals(e.getValue("ready").jsonPrimitive.boolean,r.tickedByDefault,title)
                        assertEquals(e.getValue("problemCount").jsonPrimitive.int,r.problems.size,title)
                        if(k==ImportKind.Plants) assertEquals(list(e["care"]),r.care.map { it.first.name+":"+it.second },title)
                        else { assertEquals(e.getValue("day").jsonPrimitive.content,r.fields.getValue("startedOn").jsonPrimitive.content,title)
                            assertEquals(e.getValue("parent").jsonPrimitive.content,r.parent.name,title) }
                    }
                }
                "save","batchSave"->{
                    val k=if(input.getValue("kind").jsonPrimitive.content=="save") ImportKind.Plants else ImportKind.Propagations
                    val s=ImportSheet.read(input.getValue("csv").jsonPrimitive.content);val d=data(k);val m=matches(k,s)
                    val rows=ImportPreview.rows(d,s,m,DateOrder.DayFirst,ctx)
                    val selected=rows.filter(ImportRow::tickedByDefault).mapTo(mutableSetOf(),ImportRow::id)
                    assertEquals(out.getValue("first").jsonPrimitive.int,selected.size,title)
                    val changes=ImportActions.prepare(d,s,m,DateOrder.DayFirst,selected,ctx,CollectionRole.Editor)
                    assertEquals(out.getValue("added").jsonPrimitive.int,changes.added.size,title)
                    val plants=changes.records.filter { it.key.kind=="plants" }
                    val batches=changes.records.filter { it.key.kind=="propagations" }
                    val reopened=data(k,plants,batches)
                    val second=ImportPreview.rows(reopened,s,m,DateOrder.DayFirst,ctx)
                    assertEquals(out.getValue("second").jsonPrimitive.int,second.count(ImportRow::tickedByDefault),title)
                    assertTrue(ImportActions.prepare(reopened,s,m,DateOrder.DayFirst,selected,ctx,CollectionRole.Editor).records.isEmpty(),title)

                    val later=ctx.copy(now=Instant.parse("2026-10-14T13:00:00Z"))
                    val undone=ImportReview.undo(changes,changes.records,later,CollectionRole.Editor,false)
                    val stored=(changes.records+undone.records).associateBy { it.key }.values
                    val after=data(k,stored.filter { it.key.kind=="plants" },stored.filter { it.key.kind=="propagations" })
                    val free=ImportPreview.rows(after,s,m,DateOrder.DayFirst,later).filter(ImportRow::tickedByDefault)
                    assertEquals(out.getValue("afterUndo").jsonPrimitive.int,free.size,title)
                }
                "problemOrder"->{
                    val k=if(input.getValue("batch").jsonPrimitive.boolean) ImportKind.Propagations else ImportKind.Plants
                    val s=ImportSheet.read(input.getValue("csv").jsonPrimitive.content)
                    val row=ImportPreview.rows(data(k),s,ImportColumns.base(k,s.headings).map(::ColumnMatch),DateOrder.DayFirst,ctx).single()
                    assertEquals(list(out["values"]),row.problems.map { it.value },title)
                }
                "linkColumns"->{
                    val s=ImportSheet.read(input.getValue("csv").jsonPrimitive.content)
                    val suggested=matches(ImportKind.Plants,s).mapNotNull { it.own }
                    assertEquals(out.getValue("fields").jsonArray.map { e->e.jsonObject.let { Triple(it.getValue("name").jsonPrimitive.content,
                        it.getValue("kind").jsonPrimitive.content,it.getValue("isLink").jsonPrimitive.boolean) } },
                        suggested.map { Triple(it.name,it.kind.name,it.link) },title)
                }
                else->fail(title)
            }
        }
    }

    @Test
    fun aFileAndPastedTextHaveTheSameRowIdsAcrossSupportedEncodings() {
        val text="Name\nÆble"
        val utf16=listOf(0xff.toByte(),0xfe.toByte())+text.flatMap { listOf(it.code.toByte(),0.toByte()) }
        val win=text.map { it.code.toByte() }.toByteArray()
        val s=ImportSheet.read(text)
        for(bytes in listOf(text.encodeToByteArray(),byteArrayOf(-17,-69,-65)+text.encodeToByteArray(),utf16.toByteArray(),win)) {
            val decoded=ImportSheet.read(ImportSheet.decode(bytes));assertEquals(s,decoded)
            assertEquals(s.rowId(ImportKind.Plants,0),decoded.rowId(ImportKind.Plants,0))
        }
        assertNotEquals(s.rowId(ImportKind.Plants,0),s.rowId(ImportKind.Propagations,0))
        assertFailsWith<IllegalArgumentException>{ImportSheet.decode(ByteArray(ImportSheet.maxBytes+1))}
    }

    @Test
    fun legacyExcelBytesAndPastedCellsPreserveLongQuotedNotesAndRetryIds() {
        val note = "Før; \"vækst\",\n" + "å".repeat(12000)
        val quotedNote = "\"" + note.replace("\"", "\"\"") + "\""
        val source = "Kaldenavn;Købt;Pris;Noter\r\n\"Stue; ØÅ\";3. maj 2024;€1.234,50;$quotedNote\r\n\r\nÆble"
        val windows = source.map { if (it == '€') 0x80.toByte() else it.code.toByte() }.toByteArray()
        val bigEndian = byteArrayOf(0xfe.toByte(), 0xff.toByte()) +
            source.flatMap { listOf((it.code shr 8).toByte(), it.code.toByte()) }.toByteArray()
        val pasted = ImportSheet.read(source)
        val kind = ImportKind.Plants
        for (bytes in listOf(windows, bigEndian)) {
            val file = ImportSheet.read(ImportSheet.decode(bytes), maxRows = 2000, maxColumns = 100)
            assertEquals(pasted, file)
            assertEquals(listOf(2, 4), file.rowNumbers)
            val columns = matches(kind, file)
            val fresh = data(kind, da = true)
            val rows = ImportPreview.rows(fresh, file, columns, DateOrder.DayFirst, ctx)
            val added = ImportActions.prepare(fresh, file, columns, DateOrder.DayFirst, ImportActions.tickAll(rows), ctx, CollectionRole.Editor)
            val plants = added.records.filter { it.key.kind == "plants" }
            val first = plants.single { it.data.text("nickname") == "Stue; ØÅ" }
            assertEquals("2024-05-03", first.data.text("acquiredOn"))
            assertEquals(1234.5, first.data.getValue("pricePaid").jsonPrimitive.double)
            assertEquals(note, first.data.text("notes"))
            assertTrue(plants.any { it.data.text("nickname") == "Æble" })
            val second = ImportPreview.rows(data(kind, plants, da = true), pasted, columns, DateOrder.DayFirst, ctx)
            assertTrue(second.all { it.alreadyAdded && !it.canChoose })
        }
    }

    @Test
    fun oneWideRowAtThePhoneLimitKeepsShortRowsAlignedAndNeverImportsAPrefixOverTheLimit() {
        val source = "Kaldenavn;Note\n" + "Æble\n".repeat(1998) + "Sidste" + ";".repeat(99) + "Slut"
        fun read(value: String) = ImportSheet.read(value, maxRows = 2000, maxColumns = 100)
        val sheet = read(source)
        assertEquals(1999, sheet.rows.size)
        assertEquals(100, sheet.headings.size)
        assertEquals("", sheet.rows.first().last())
        assertEquals("Slut", sheet.rows.last().last())
        assertEquals("SheetLimit", assertFailsWith<IllegalArgumentException> { read("$source\nEn mere") }.message)
        assertEquals("SheetLimit", assertFailsWith<IllegalArgumentException> { read("$source;Et felt mere") }.message)
    }

    @Test
    fun editingTheHeadingSelectionDoesNotThrowAwayTheDisplacedColumn() {
        val s=ImportSheet.read("Name;Nickname;Extra;Extra;Density\nA;Original;X;Y;2.50\nB;Second;X;Z;4")
        val m=matches(ImportKind.Plants,s)
        assertEquals(Column.OwnField,m[2].field);assertEquals(FieldKind.Choice,m[2].own?.kind)
        assertEquals(Column.AboutLine,m[3].field);assertEquals(FieldKind.Number,m[4].own?.kind)
        val changed=ImportActions.change(m,0,ColumnMatch(Column.Nickname))
        assertEquals(Column.AboutLine,changed[1].field)
        assertTrue(ImportPreview.rows(data(ImportKind.Plants),s,changed,DateOrder.DayFirst,ctx)[0].fields["notes"]!!.jsonPrimitive.content.contains("Nickname: Original"))
    }

    @Test
    fun invalidCellsAreShownAndPreservedWhileNamelessRowsCannotBeAdded() {
        val s=ImportSheet.read("Kaldenavn;Dato;Metode;Antal;Moder\nA;31/02/2024;bogus;0;Lost\n;2024;frø;1;")
        val r=preview(ImportKind.Propagations,s)
        assertEquals(ParentMatch.NotFound,r[0].parent);assertEquals(3,r[0].problems.size)
        assertTrue(r[0].fields["notes"]!!.jsonPrimitive.content.contains("Metode: bogus"))
        assertEquals("CantAddNoName",r[1].cantAdd);assertEquals(setOf(r[0].id),ImportActions.tickAll(r))
        assertEquals(emptySet(),ImportActions.toggle(r,emptySet(),r[1].id))
    }

    @Test
    fun aRemovedRowIsAddedAgainAsANewRecordAndUndoTakesOnlyThat() {
        for(k in ImportKind.entries) {
            val s=ImportSheet.read("Nickname\nSynthetic");val m=matches(k,s)
            fun at(hour:Int)=ctx.copy(now=Instant.parse("2026-10-15T$hour:00:00Z"))
            fun reopened(rows:Collection<RawRecord>)=data(k,rows.filter { it.key.kind=="plants" },rows.filter { it.key.kind=="propagations" })
            fun add(stored:Map<RecordKey,RawRecord>,hour:Int):ImportChanges {
                val d=reopened(stored.values)
                val row=ImportPreview.rows(d,s,m,DateOrder.DayFirst,at(hour)).single()
                assertTrue(row.tickedByDefault,k.name)
                return ImportActions.prepare(d,s,m,DateOrder.DayFirst,setOf(row.id),at(hour),CollectionRole.Editor)
            }
            val stored=mutableMapOf<RecordKey,RawRecord>()
            fun save(rows:List<RawRecord>)=rows.forEach { stored[it.key]=it }
            val ids=mutableListOf<String>()
            // Imported, undone, imported and undone again, then imported a third time
            for(round in 0..2) {
                val before=stored.toMap()
                val change=add(stored,10+round*2);save(change.records);ids+=change.added.single()
                assertTrue(change.records.none { it.key in before },"A removed record was written again")
                assertEquals(1,stored.values.count { it.key.kind in setOf("plants","propagations") && it.data.text("deletedAt")==null })
                assertTrue(ImportPreview.rows(reopened(stored.values),s,m,DateOrder.DayFirst,at(11+round*2)).single().alreadyAdded)
                assertTrue(ImportActions.prepare(reopened(stored.values),s,m,DateOrder.DayFirst,setOf(ids.last()),at(11+round*2),
                    CollectionRole.Editor).records.isEmpty())
                if(round==2) break
                val undo=ImportReview.undo(change,stored.values.toList(),at(11+round*2),CollectionRole.Editor,false)
                assertEquals(listOf(ids.last()),undo.records.filter { it.key.kind in setOf("plants","propagations") }.map { it.key.id })
                save(undo.records)
            }
            assertEquals(3,ids.distinct().size)
            assertEquals(s.rowId(k,0),ids.first())
        }
    }

    @Test
    fun aRowThatIsStillThereIsNotAddedTwiceOnAnotherDay() {
        val s=ImportSheet.read("Nickname\nSynthetic")
        val k=ImportKind.Propagations;val d=data(k);val m=matches(k,s);val id=s.rowId(k,0)
        val change=ImportActions.prepare(d,s,m,DateOrder.DayFirst,setOf(id),ctx,CollectionRole.Editor)
        val record=change.records.single { it.key.kind=="propagations" }
        val tomorrow=ctx.copy(now=Instant.parse("2026-10-15T12:00:00Z"))
        val reopened=data(k,related=listOf(record))
        assertTrue(ImportPreview.rows(reopened,s,m,DateOrder.DayFirst,tomorrow).single().alreadyAdded)
        assertTrue(ImportActions.prepare(reopened,s,m,DateOrder.DayFirst,setOf(id),tomorrow,CollectionRole.Editor).records.isEmpty())
    }

    @Test
    fun detectionUsesAllDateColumnsAndFallsBackToTheFirstLanguageOnConflictingDates() {
        assertEquals(DateOrder.MonthFirst,ImportCells.defaultOrder(listOf("en-US","da-DK")))
        assertEquals(DateOrder.DayFirst,ImportCells.defaultOrder(listOf("da-DK","en-US")))
        assertNull(ImportCells.inferOrder(sequenceOf("12/30/24","30/12/24"),today))
        assertEquals(DateOrder.DayFirst,ImportCells.inferOrder(sequenceOf("14/04/24","2024-12-01"),today))
    }

    @Test
    fun editorAccessAndTheActiveCollectionAreCheckedBeforePlanningAnImport() {
        val s=ImportSheet.read("Name\nNew");val k=ImportKind.Plants;val d=data(k)
        assertFailsWith<IllegalArgumentException>{ImportActions.prepare(d,s,matches(k,s),DateOrder.DayFirst,setOf(s.rowId(k,0)),ctx,CollectionRole.Helper)}
        assertFailsWith<IllegalArgumentException>{ImportActions.prepare(d,s,matches(k,s),DateOrder.DayFirst,setOf(s.rowId(k,0)),ctx.copy(space=RecordSpace(RecordOwner.Collection,"other")),CollectionRole.Editor)}
        val bad=RawRecord.read(space,"plants","""{"id":"12345678-0000-4000-8000-000000000001","status":"not a status"}""")
        assertFailsWith<IllegalArgumentException>{data(k,listOf(bad))}
    }

    @Test
    fun eachScreenReadsOnlyItsTwoListsAndAHelperReadsNothing() = runTest {
        for(k in ImportKind.entries) {
            val store=TodayStore(JsonObject(emptyMap()))
            val loader=ImportPageLoader(store,ctx.copy(space=store.space))
            assertFailsWith<IllegalArgumentException>{ loader.load(k,CollectionRole.Helper,listOf("da-DK")) }
            assertTrue(store.reads.isEmpty())
            loader.load(k,CollectionRole.Editor,listOf("da-DK"))
            assertEquals(setOf("plants",if(k==ImportKind.Plants)"ownFields" else "propagations"),store.reads)
        }
    }

    @Test
    fun theLastFieldSpellingWinsAndParentNamesUseTheCurrentCulture() {
        val id="abcdefab-0000-4000-8000-000000000001"
        val plant=RawRecord.read(space,"plants","""{"id":"$id","nickname":"old","Nickname":"Ål","Status":101,"STATUS":"0"}""")
        val s=ImportSheet.read("Nickname;Parent\nSynthetic;Aal")
        val k=ImportKind.Propagations
        val row=ImportPreview.rows(data(k,listOf(plant),da=true),s,matches(k,s),DateOrder.DayFirst,ctx).single()
        assertEquals(ParentMatch.Found,row.parent);assertEquals(id,row.fields.getValue("parentPlantId").jsonPrimitive.content)
        assertEquals(ParentMatch.NotFound,ImportPreview.rows(data(k,listOf(plant)),s,matches(k,s),DateOrder.DayFirst,ctx).single().parent)
        val gone=RawRecord.read(space,"plants","""{"id":"$id","nickname":"Ål","status":"101"}""")
        assertEquals(ParentMatch.NotFound,ImportPreview.rows(data(k,listOf(gone),da=true),s,matches(k,s),DateOrder.DayFirst,ctx).single().parent)
        val flagged=RawRecord.read(space,"plants","""{"id":"$id","nickname":"Ål","status":"Active, Died"}""")
        assertEquals(ParentMatch.NotFound,ImportPreview.rows(data(k,listOf(flagged),da=true),s,matches(k,s),DateOrder.DayFirst,ctx).single().parent)
    }

    @Test
    fun importingOwnFieldsRoomsAndCareUsesNormalWritesAndUndoKeepsTheHistory() {
        val k=ImportKind.Plants
        val s=ImportSheet.read("Nickname;Room;Last watered;Batch note\nSeedling;Bench / Left;2026-10-12;Window")
        val d=data(k);val m=matches(k,s)
        var serial=0
        val context=ctx.copy(newId={ "a0000000-0000-4000-8000-"+(++serial).toString().padStart(12,'0') })
        val change=ImportActions.prepare(d,s,m,DateOrder.DayFirst,setOf(s.rowId(k,0)),context,CollectionRole.Editor)
        assertEquals(mapOf("plants" to 1,"places" to 2,"ownFields" to 1,"careLogs" to 1,"timeline" to 1),change.records.groupingBy { it.key.kind }.eachCount())
        val plant=change.records.single { it.key.kind=="plants" }
        assertEquals("Window",plant.data.getValue("ownFields").jsonObject.values.single().jsonPrimitive.content)
        val undo=ImportReview.undo(change,change.records,context.copy(now=Instant.parse("2026-10-14T13:00:00Z")),CollectionRole.Editor,false)
        assertFalse(undo.records.any { it.key.kind=="timeline" })
        assertTrue(undo.records.any { it.key.kind=="plants" && it.data["deletedAt"]!=JsonNull })
        assertEquals(2,undo.records.count { it.key.kind=="places" && it.data["deletedAt"]!=JsonNull })
        assertTrue(undo.records.any { it.key.kind=="careLogs" && it.data["deletedAt"]!=JsonNull })
    }

    @Test
    fun aFieldStoredUnderTwoSpellingsIsChangedInBothByAnImportAndItsUndo() {
        val k=ImportKind.Plants
        val s=ImportSheet.read("Name,Clone,Sun\nBasil,Pink,Part\nMint,Red,Shade")
        val at="2026-10-12T12:00:00Z"
        val removed=RawRecord.read(space,"ownFields","""{"id":"12345678-0000-4000-8000-000000000033","name":"Clone","kind":"Text","deletedAt":"$at","DeletedAt":"$at"}""")
        val active=RawRecord.read(space,"ownFields","""{"id":"12345678-0000-4000-8000-000000000034","name":"Sun","kind":"Choice","choices":["Full"],"Choices":["Full"]}""")
        val d=data(k,related=listOf(removed,active))
        val m=ImportColumns.suggest(k,s,d.definitions,DateOrder.DayFirst,today,false)
        val change=ImportActions.prepare(d,s,m,DateOrder.DayFirst,setOf(s.rowId(k,0),s.rowId(k,1)),ctx,CollectionRole.Editor)
        val after=change.records.associateBy { it.key }
        assertEquals(JsonNull,after.getValue(removed.key).data.webField("deletedAt"))
        assertEquals(listOf("Full","Part","Shade"),list(after.getValue(active.key).data.webField("choices")))

        val undo=ImportReview.undo(change,after.values.toList(),ctx.copy(now=Instant.parse("2026-10-14T13:00:00Z")),CollectionRole.Editor,false)
        val again=undo.records.single { it.key==removed.key }
        assertNotNull(again.data.webField("deletedAt")?.jsonPrimitive?.contentOrNull)
    }

    @Test
    fun undoRemovesReactivatedFieldsButKeepsDefinitionsThatWereAlreadyLive() {
        val k=ImportKind.Plants
        val s=ImportSheet.read("Name,Clone,Sun,New field\nBasil,Pink,Part,One")
        val removed=RawRecord.read(space,"ownFields","""{"id":"12345678-0000-4000-8000-000000000033","name":"Clone","kind":"Text","deletedAt":"2026-10-12T12:00:00Z"}""")
        val active=RawRecord.read(space,"ownFields","""{"id":"12345678-0000-4000-8000-000000000034","name":"Sun","kind":"Choice","choices":["Full"]}""")
        val d=data(k,related=listOf(removed,active))
        val m=ImportColumns.suggest(k,s,d.definitions,DateOrder.DayFirst,today,false)
        assertNull(m[1].own?.existingId)
        assertEquals(active.key.id,m[2].own?.existingId)
        val change=ImportActions.prepare(d,s,m,DateOrder.DayFirst,setOf(s.rowId(k,0)),ctx,CollectionRole.Editor)
        val fields=change.records.filter { it.key.kind=="ownFields" }.associateBy { it.data.getValue("name").jsonPrimitive.content }
        assertEquals(removed.key,fields.getValue("Clone").key)
        assertEquals(JsonNull,fields.getValue("Clone").data["deletedAt"])
        assertEquals(listOf("Full","Part"),list(fields.getValue("Sun").data["choices"]))
        val plant=change.records.single { it.key.kind=="plants" }
        assertEquals("Pink",plant.data.getValue("ownFields").jsonObject.getValue(removed.key.id).jsonPrimitive.content)
        val after=change.records.associateBy { it.key }
        val undo=ImportReview.undo(change,after.values.toList(),ctx.copy(now=Instant.parse("2026-10-14T13:00:00Z")),CollectionRole.Editor,false)
        val final=after+undo.records.associateBy { it.key }
        val restored=final.getValue(removed.key)
        assertNotNull(restored.data["deletedAt"]?.jsonPrimitive?.contentOrNull,"The same reactivated field must be deleted again")
        assertNotNull(final.getValue(fields.getValue("New field").key).data["deletedAt"]?.jsonPrimitive?.contentOrNull)
        assertNull(final.getValue(active.key).data["deletedAt"]?.jsonPrimitive?.contentOrNull)
        assertEquals(listOf("Full","Part"),list(final.getValue(active.key).data["choices"]))
        assertNotNull(final.getValue(plant.key).data["deletedAt"]?.jsonPrimitive?.contentOrNull)
        assertFalse(undo.records.any { it.key.kind=="timeline" || it.key==active.key })
    }

    @Test
    fun aLostSpeciesQualifierIsShownAsAnErrorBeforeSaving() {
        for(k in ImportKind.entries) {
            val s=ImportSheet.read("Nickname;Name sure\nSynthetic;cf.")
            assertEquals("ErrQualifierNeedsSpecies",preview(k,s).single().cantAdd)
        }
    }

    @Test
    fun aDateChoiceIsShownOnlyWhenTheDatesCannotSettleIt() {
        val ambiguous=ImportSheet.read("Nickname;Started\nSynthetic;03/04/24")
        assertEquals(DateChoice(DateOrder.MonthFirst,true),ImportReview.dateChoice(ambiguous,matches(ImportKind.Propagations,ambiguous),DateOrder.MonthFirst,today))
        val certain=ImportSheet.read("Nickname;Started\nSynthetic;30/04/24")
        assertEquals(DateChoice(DateOrder.DayFirst,false),ImportReview.dateChoice(certain,matches(ImportKind.Propagations,certain),DateOrder.MonthFirst,today))
    }

    @Test
    fun aLookAlikeThatAppearedSinceThePreviewNeedsAnExplicitNewTick() {
        val k=ImportKind.Plants
        val s=ImportSheet.read("Nickname\nSynthetic")
        val fresh=data(k,listOf(RawRecord.read(space,"plants","""{"id":"12345678-0000-4000-8000-000000000022","nickname":"Synthetic"}""")))
        val id=s.rowId(k,0)
        val rows=ImportPreview.rows(fresh,s,matches(k,s),DateOrder.DayFirst,ctx)
        assertFalse(rows.single().tickedByDefault)
        val guarded=ImportActions.prepare(fresh,s,matches(k,s),DateOrder.DayFirst,setOf(id),ctx,CollectionRole.Editor)
        assertTrue(guarded.records.isEmpty());assertEquals(listOf(2),guarded.skippedLines)
        val shownAndConfirmed=ImportActions.prepare(fresh,s,matches(k,s),DateOrder.DayFirst,setOf(id),ctx,CollectionRole.Editor,confirmedSimilar=setOf(id))
        assertEquals(listOf(id),shownAndConfirmed.added)
    }
}
