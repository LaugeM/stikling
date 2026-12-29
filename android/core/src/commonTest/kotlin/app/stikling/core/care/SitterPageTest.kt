package app.stikling.core.care

import app.stikling.core.goldenVectors
import app.stikling.core.model.*
import app.stikling.core.storage.*
import app.stikling.core.sync.CollectionRole
import app.stikling.core.sync.RecordKinds
import app.stikling.core.today.*
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.serialization.json.*
import kotlin.test.*
import kotlin.time.Instant

class SitterPageTest {
    private val zone = TimeZone.UTC
    private val date = LocalDate.parse("2026-12-18")
    private val text = object : SitterWords {
        override val language = "en"
        override val inches = false
        override fun text(resource: String, vararg args: String) = (listOf(resource) + args).joinToString("|")
        override fun count(resource: String, quantity: Int) = resource + ":" + quantity
        override fun day(date: LocalDate, long: Boolean) = date.toString()
        override fun length(cm: Double) = cm.toString()
        override fun weight(grams: Double) = grams.toString()
    }
    private fun cases(file: String) = Json.parseToJsonElement(goldenVectors(file.removeSuffix(".json"))).jsonObject.getValue("cases").jsonArray.map { it.jsonObject }
    private fun JsonObject.value(k: String) = getValue(k).jsonPrimitive.content
    private fun JsonObject.day(k: String) = LocalDate.parse(value(k))
    private fun JsonObject.dates(k: String) = getValue(k).jsonArray.map { LocalDate.parse(it.jsonPrimitive.content) }

    @Test fun allVisitPatternsMatchTheDatesAndTheCSharpCheckMapping() {
        for (c in cases("sitter-sheet-visits.json")) {
            val i = c.getValue("input").jsonObject
            val e = c.getValue("expected").jsonObject
            val dates = SitterVisits.dates(VisitPattern.valueOf(i.value("pattern")), i.day("from"), i.day("until"))
            assertEquals(e.dates("visits"), dates)
            assertEquals(e.dates("chosen"), SitterPageRules.map(dates, i.day("due"), i.value("days").toInt(), i.value("meter").toBooleanStrict()))
        }
        val visits = listOf(date.plusDays(2), date.plusDays(4))
        assertEquals(visits.takeLast(1), SitterPageRules.map(visits, date.plusDays(3), 9, true))
    }

    @Test fun theSheetKeepsItsPickerAndNeverHidesTheSafetyCheck() {
        for (c in cases("sitter-sheet-page.json")) {
            val i = c.getValue("input").jsonObject
            val e = c.getValue("expected").jsonObject
            val choices = SitterChoices.read(i.getValue("sheet").jsonObject)
            val pr = i.getValue("plant").jsonObject
            val cr = i.getValue("cutting").jsonObject
            val reader = RecordReader(zone)
            val input = SitterData(choices, null, TodayData(plants = listOf(reader.decode<Plant>(pr)!!),
                propagations = listOf(reader.decode<Propagation>(cr)!!)), mapOf(SitterSubjectId(SubjectType.Plant,pr.value("id")) to pr, SitterSubjectId(SubjectType.Propagation,cr.value("id")) to cr), emptySet())
            val s = SitterPageRules.build(input, date, zone, text)
            assertEquals(e.getValue("picks"), buildJsonArray { for (p in s.candidates) add(buildJsonObject {
                put("id", p.id); put("isPlant", p.isPlant); put("onSheet", p.onSheet)
            }) })
            assertEquals(e.getValue("subjects").jsonArray.map { it.jsonPrimitive.content }, s.groups.flatMap { it.cards }.map { it.candidate.id })
            assertEquals(e.value("sheetId"), SITTER_SHEET_ID)
            assertEquals(e.value("hasDates").toBoolean(), s.hasDates); assertEquals(e.value("showPhotos").toBoolean(), s.showPhotos)
            assertEquals(e.value("checks").toInt(), s.box.check.size); assertEquals(e.value("steps").toInt(), s.box.steps.size)
            assertContains(s.shareText(text), "Twig"); assertFalse(s.shareText(text).contains("Oak"))
            assertContains(s.box.check.first(), "Shelf"); assertFalse(s.box.check.first().contains("..."))
        }
    }

    @Test fun hidingPlacesKeepsRoomAndSpotOutOfEveryPublicLayoutAndVisit() {
        val room = Place("room", name = "PRIVATE-NURSERY")
        val spot = Place("spot", name = "PRIVATE-SHELF", roomId = room.id)
        val plant = Plant("p1", nickname = "Fern", placeId = spot.id)
        val trip = AwayStretch("trip", from = date.plusDays(1), until = date.plusDays(4))
        val collection = TodayData(plants = listOf(plant), places = Places(listOf(room, spot)), stretches = listOf(trip))
        for (layout in SitterLayout.entries) {
            fun build(hidden: Boolean) = SitterPageRules.build(
                SitterData(SitterChoices(layout = layout, visits = VisitPattern.EveryDay, hidePlaces = hidden),
                    null, collection, emptyMap(), emptySet()), date, zone, text)
            val shown = build(false)
            assertContains(shown.shareText(text), room.name)
            assertContains(shown.shareText(text), spot.name)
            val editor = build(true)
            val hidden = editor.forSitter(text)
            // The editor can still recognise the plant by place. That picker is not part of the export.
            assertContains(editor.candidates.single().place.orEmpty(), spot.name)
            assertTrue(hidden.candidates.isEmpty())
            assertTrue(hidden.byVisit.any { it.count > 0 })
            val publicGroups = hidden.groups + hidden.byVisit.flatMap { it.groups }
            for (g in publicGroups) {
                assertFalse(g.heading.contains(room.name), "private room in $layout heading")
                for (card in g.cards) {
                    assertNull(card.candidate.place)
                    assertNull(card.room)
                    assertNull(card.spot)
                    assertNull(card.place)
                }
            }
            val shared = editor.shareText(text)
            assertContains(shared, "Fern")
            assertFalse(shared.contains(room.name, ignoreCase = true))
            assertFalse(shared.contains(spot.name, ignoreCase = true))
        }
    }

    @Test fun onlyAnEditorCanSaveAndOtherPropertiesKeepTheirWireValues() {
        val space = RecordSpace(RecordOwner.Collection, "garden")
        val context = WriteContext(space, Instant.parse("2026-12-18T12:00:00Z"), zone, null) { error("The singleton has its own id.") }
        val before = RawRecord.read(space, RecordKinds.sitterSheets.name, buildJsonObject {
            put("id", SITTER_SHEET_ID); put("LAYOUT", 113); put("future", "unchanged"); put("HasMeter", false)
        }.toString())
        val choices = SitterChoices.read(before.data)
        assertNull(choices.layout)
        assertFailsWith<IllegalArgumentException> { choices.save(before, context, CollectionRole.Helper) }
        assertFailsWith<IllegalArgumentException> { choices.save(null, context, CollectionRole.Viewer) }
        val command = choices.copy(hasMeter = true).save(before, context, CollectionRole.Editor) as RecordWrite.Edit
        val paths = command.edits.map { it.toString() }
        assertTrue(paths.any { it.contains("HasMeter") }); assertFalse(paths.any { it.contains("LAYOUT") || it.contains("future") })
        val new = SitterChoices().save(null,context, CollectionRole.Editor) as RecordWrite.New
        assertEquals(SITTER_SHEET_ID, new.record.key.id)
        assertEquals("TwiceAWeek", new.record.data.value("visits"))
    }

    @Test fun changingOneSheetMatchesTheSharedRepositoryExample() {
        val c = cases("sitter-sheet-save.json").single()
        val i = c.getValue("input").jsonObject
        val e = c.getValue("expected").jsonObject
        val context = WriteContext(RecordSpace(RecordOwner.Collection,"synthetic"), Instant.parse("2026-01-02T10:00:00Z"),
            zone, null) { error("The singleton must not generate an id.") }
        val raw = RawRecord.read(context.space, RecordKinds.sitterSheets.name, i.getValue("before").toString())
        val choices = SitterChoices.read(raw.data).copy(hasMeter = true).withSubject(i.value("plantId"), false)
        val change = choices.save(raw,context,CollectionRole.Editor) as RecordWrite.Edit
        val saved = raw.edit(change.edits).data
        val stamped = setOf("createdAt","updatedAt")
        assertEquals(e.getValue("after").jsonObject.filterKeys { it !in stamped }, saved.filterKeys { it !in stamped })
        val new = SitterChoices().save(null,context,CollectionRole.Editor) as RecordWrite.New
        assertEquals(e.getValue("defaults").jsonObject.filterKeys { it !in stamped }, new.record.data.filterKeys { it !in stamped })
        assertEquals("1",e.value("count"))
    }
}
