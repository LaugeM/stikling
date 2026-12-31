package app.stikling.core.plantform

import app.stikling.core.goldenVectors
import app.stikling.core.model.Place
import app.stikling.core.model.Plant
import app.stikling.core.model.RecordReader
import app.stikling.core.names.*
import app.stikling.core.propagations.PotChoice
import app.stikling.core.storage.*
import app.stikling.core.sync.*
import app.stikling.core.today.*
import kotlinx.datetime.LocalDate
import kotlinx.datetime.UtcOffset
import kotlinx.datetime.asTimeZone
import kotlinx.serialization.json.*
import app.stikling.core.edits.AskFirst
import app.stikling.core.edits.EditAnswers
import app.stikling.core.edits.EditChoice
import app.stikling.core.edits.EditQuestion
import kotlin.test.*
import kotlin.time.Instant

class PlantFormHelpersTest {
    private val space = RecordSpace(app.stikling.core.storage.RecordOwner.Collection, "synthetic")
    private val zone = UtcOffset.ZERO.asTimeZone()
    private val cases = wireJson.parseToJsonElement(goldenVectors("plant-form-helpers")).jsonObject.getValue("cases").jsonArray.map { it.jsonObject }
    private fun of(kind: String) = cases.filter { it.input["kind"] == JsonPrimitive(kind) }.also { assertTrue(it.isNotEmpty(), kind) }
    private val JsonObject.input get() = getValue("input").jsonObject
    private val JsonObject.expected get() = getValue("expected")
    private val JsonObject.name get() = getValue("name").jsonPrimitive.content
    private fun JsonObject.str(name: String) = (get(name) as? JsonPrimitive)?.contentOrNull
    private fun JsonObject.rows(name: String) = getValue(name).jsonArray.map { it.jsonObject }
    private fun JsonElement.texts() = jsonArray.map { it.jsonPrimitive.content }
    private fun raw(kind: String, data: JsonObject) = RawRecord.read(space, kind, data.toString())

    private fun records(stored: Map<String, List<RawRecord>>, settings: JsonObject? = null) = PlantFormRecords(space, zone,
        listOf("plants", "propagations", "places", "pots", "soilMixes", "soilBatches", "batchMixings", "feeds", "sellers", "ownFields", "growLights")
            .associateWith { stored[it].orEmpty() }, settings?.let { raw("settings", it) })

    @Test
    fun aRefusalSaysWhatTheWebSays() = of("problems").forEach { case ->
        val plant = PlantRow(PlantRow.defaults + case.input.getValue("plant").jsonObject)
        assertEquals(case.expected.texts(), PlantRecordRules.problems(plant, case.input.str("id"), LocalDate.parse(case.input.str("today")!!)).map { it.name }, case.name)
    }

    @Test
    fun aPotIsMuchWiderWhenTheWebSaysSo() {
        val sizes = wireJson.parseToJsonElement(goldenVectors("pot-size-change")).jsonObject.getValue("cases").jsonArray.map { it.jsonObject }
        assertTrue(sizes.isNotEmpty())
        for (case in sizes) {
            val input = case.input
            fun pot(id: String, top: String) = raw("pots", buildJsonObject {
                put("id", id)
                put("topCm", input.getValue(top))
            })
            val was = "00000000-0000-0000-0000-000000000001"
            val now = "00000000-0000-0000-0000-000000000002"
            val form = records(mapOf("pots" to listOf(pot(was, "from"), pot(now, "to"))), buildJsonObject {
                put("id", "00000000-0000-0000-0000-000000000003")
                put("potUpWarnCm", input.getValue("limit"))
            })
            assertEquals(case.expected.jsonObject.getValue("warn").jsonPrimitive.boolean, form.muchWider(now, was), case.name)
        }
    }

    @Test
    fun namesAreSuggestedInTheWebsOrder() {
        val shared = of("names").single().input
        val used = shared.rows("used").map { NameInUse(it.str("genus"), it.str("species"), it.str("cultivar")) }
        val suggester = NameSuggester(PlantDictionary.read(shared.getValue("data").toString()), used)
        of("suggest").forEach { case ->
            val wanted = case.expected.jsonArray.map { it.jsonObject }.map { NameSuggestion(it.str("genus")!!, it.str("species"), it.str("cultivar"), it.str("formerly")) }
            assertEquals(wanted, suggester.suggest(NameField.valueOf(case.input.str("field")!!), case.input.str("genus"), case.input.str("species"), case.input.str("cultivar")), case.name)
        }
    }

    @Test
    fun theOtherPlantsGiveTheSameNotes() {
        val shared = of("others").single().input
        val choices = records(mapOf("plants" to shared.rows("plants").map { raw("plants", it) },
            "propagations" to shared.rows("batches").map { raw("propagations", it) })).choices("en")
        of("number").forEach { case ->
            val expected = case.expected.jsonObject
            assertEquals(expected.str("stored"), PlantFormChecks.number(case.input.str("typed")), case.name)
            assertEquals(expected.getValue("fits").jsonPrimitive.boolean, PlantFormChecks.numberFits(case.input.str("typed")), case.name)
        }
        assertEquals(of("next").single().expected.jsonPrimitive.int, PlantFormChecks.nextNumber(choices.plants))
        of("clashes").forEach { case ->
            val wanted = case.expected.jsonArray.map { it.jsonObject }.map { NumberClash(it.str("id")!!, it.str("name")!!, it.getValue("isPropagation").jsonPrimitive.boolean) }
            assertEquals(wanted, PlantFormChecks.clashes(case.input.str("typed"), case.input.str("id")!!, choices.plants, choices.batches, "en"), case.name)
        }
        of("parents").forEach { case ->
            assertEquals(case.expected.texts(), PlantFormChecks.possibleParents(case.input.str("id")!!, choices.plants, "en").map { it.plant.id }, case.name)
        }
        of("matches").forEach { case ->
            val draft = RecordReader(zone).decode<Plant>(case.input.getValue("plant").jsonObject)!!
            val expected = case.expected.jsonObject
            fun ids(found: List<FormPlant>) = found.map { it.plant.id }
            assertEquals(expected.getValue("same").texts(), ids(PlantFormChecks.sameName(draft, choices.plants, "en")), case.name)
            assertEquals(expected.getValue("died").texts(), ids(PlantFormChecks.diedBefore(draft, choices.plants, "en")), case.name)
            assertEquals(expected.getValue("notAgain").texts(), ids(PlantFormChecks.wouldNotGetAgain(draft, choices.plants, "en")), case.name)
        }
    }

    @Test
    fun numbersAreReadAndShownInThePersonsUnits() {
        fun units(input: JsonObject) = input.getValue("other").jsonPrimitive.boolean.let { PlantFormUnits(it, it) }
        of("read").forEach { case ->
            val expected = case.expected.jsonObject
            val value = units(case.input).read(case.input.str("key")!!, case.input.str("text")!!)
            assertEquals(expected.getValue("fits").jsonPrimitive.boolean, value != null, case.name)
            if (value != null) assertEquals(expected.getValue("value").jsonPrimitive.doubleOrNull, value.jsonPrimitive.doubleOrNull, case.name)
        }
        of("shown").forEach { case ->
            assertEquals(case.expected.jsonPrimitive.content, units(case.input).shown(case.input.str("key")!!, case.input["value"]), case.name)
        }
    }

    @Test
    fun aWholeFormSavesTheSamePlant() {
        val shared = of("forms").single().input
        val now = Instant.parse(shared.str("now")!!)
        val today = LocalDate(2026, 11, 1)
        val before = shared.getValue("plant").jsonObject
        val stored = mapOf("plants" to listOf(raw("plants", before))) +
            listOf("places", "pots", "sellers", "ownFields", "feeds").associateWith { kind -> shared.rows(kind).map { raw(kind, it) } }
        for (case in of("form")) {
            val input = case.input
            val days = input.getValue("quarantineDays").jsonPrimitive.int
            val quarantineNew = input.getValue("quarantineNew").jsonPrimitive.boolean
            val all = records(stored, buildJsonObject {
                put("id", "abcdef00-1234-4567-89ab-000000000099"); put("quarantineNewPlants", quarantineNew); put("quarantineDays", days)
            })
            val newId = "abcdef00-1234-4567-89ab-000000000500"
            val edits = input.getValue("edits").jsonPrimitive.boolean
            var draft = if (edits) all.edit(input.str("plantId")!!)!! else all.new(newId, input.str("plantId"), now)
            for (step in input.getValue("steps").jsonArray.map { it.texts() }.filter { it[0] != "edit" }) {
                val value = step.last()
                val picked = value.ifEmpty { null }
                val units = all.settings.units
                draft = when (step[0]) {
                    "set" -> draft.write(step[1], value)
                    "origin" -> draft.pickOrigin(value, today, quarantineNew, days)
                    "quarantine" -> draft.quarantine(value.toBoolean(), today, days)
                    "medium" -> draft.pickMedium(value)
                    "inner" -> draft.pickInnerPot(picked, picked?.let(all::selfWatering) == true)
                    "outer" -> draft.pickOuterPot(picked)
                    "feed" -> draft.pickFeed(picked)
                    "dry" -> draft.number("dryWeightGrams", value, units)
                    "wet" -> draft.number("wateredWeightGrams", value, units)
                    "place" -> {
                        val room = all.places.currentRooms.firstOrNull { it.name == value.substringBefore(" / ") }
                        val spot = room?.let { all.places.spotsIn(it.id).firstOrNull { spot -> spot.name == value.substringAfter(" / ", "") } }
                        when {
                            picked == null -> draft.pickPlace(null)
                            room == null -> draft.typeRoom(value)
                            " / " !in value -> draft.pickPlace(room.id)
                            spot != null -> draft.pickPlace(spot.id)
                            else -> draft.typeSpot(room.id, value.substringAfter(" / "))
                        }
                    }
                    "seller" -> draft.copy(seller = picked)
                    "field" -> draft.ownField(step[1], value)
                    "track" -> draft.copy(trackTransition = value.toBoolean())
                    "back" -> draft.copy(backQuarantine = true, backChecked = true)
                    else -> fail(step[0])
                }
            }
            val expected = case.expected.jsonObject
            assertEquals(expected.getValue("cameInside").jsonPrimitive.boolean, draft.cameInside(all.places), case.name)
            assertEquals(expected.getValue("offers").jsonPrimitive.boolean, draft.offersTransition, case.name)
            var next = 600
            val ctx = WriteContext(space, now, zone, null) { "abcdef00-1234-4567-89ab-000000000${next++}" }
            val outcome = PlantFormSave.plan(draft, all, emptyList(), CollectionRole.Editor, ctx, false) { it.name ?: "" }
            if ("errors" in expected) {
                assertEquals(expected.getValue("errors").texts().sorted(), assertIs<PlantFormOutcome.Refused>(outcome, case.name).errors.map { it.problem.toString() }.sorted(), case.name)
                continue
            }
            val saved = assertIs<PlantFormOutcome.Save>(outcome, case.name).records
            assertEquals(saved.size, saved.map { it.key }.distinct().size, case.name)
            val after = (stored.values.flatten() + saved).associateBy { it.key }.values
            val plant = after.single { it.key.kind == "plants" && it.key.id == draft.id }.data
            val left = setOf("id", "placeId", "sellerId", "createdAt", "updatedAt")
            assertEquals(expected.getValue("plant").jsonObject.toMap(), plant.filterKeys { it !in left }, case.name)
            val places = Places(after.filter { it.key.kind == "places" }.map { RecordReader(zone).decode<Place>(it.data)!! })
            assertEquals(expected.str("place"), places.nameOf(plant.str("placeId")), case.name)
            assertEquals(expected.str("seller"), after.firstOrNull { it.key.kind == "sellers" && it.key.id == plant.str("sellerId") }?.data?.str("name"), case.name)
            assertEquals(expected.getValue("places").jsonPrimitive.int, after.count { it.key.kind == "places" }, case.name)
            assertEquals(expected.getValue("sellers").jsonPrimitive.int, after.count { it.key.kind == "sellers" }, case.name)
            assertEquals(expected.rows("history").map { it.toMap() }, saved.filter { it.key.kind == "timeline" }
                .map { entry -> entry.data.filterKeys { it !in setOf("id", "subjectId", "createdAt", "updatedAt") } }, case.name)
            assertEquals(expected.getValue("isChecked").jsonPrimitive.int, saved.count { it.key.kind == "pestTreatments" }, case.name)
        }
    }

    private val plantId = "abcdef00-1234-4567-89ab-000000000001"
    private val ctx = WriteContext(space, Instant.parse("2026-11-01T12:00:00Z"), zone, null) { kotlin.uuid.Uuid.random().toString() }
    private fun plant(json: String) = raw("plants", wireJson.parseToJsonElement("""{"id":"$plantId","createdAt":"2026-01-01T00:00:00+00:00","updatedAt":"2026-01-01T00:00:00+00:00",$json}""").jsonObject)
    private fun all(vararg rows: RawRecord) = records(rows.groupBy { it.key.kind })
    private fun plan(draft: PlantFormDraft, now: PlantFormRecords, role: CollectionRole = CollectionRole.Editor) = PlantFormSave.plan(draft, now, emptyList(), role, ctx, false) { "" }
    private fun saved(draft: PlantFormDraft, now: PlantFormRecords) = assertIs<PlantFormOutcome.Save>(plan(draft, now)).records
        .single { it.key.kind == "plants" }.data

    @Test
    fun onlyExistingPlacesOfferTheirLightAndTypingTheirNameWorksLikePickingThem() {
        val room = "abcdef00-1234-4567-89ab-000000000050"
        val spot = "abcdef00-1234-4567-89ab-000000000051"
        fun place(id: String, fields: String) = raw("places", wireJson.parseToJsonElement("""{"id":"$id",$fields}""").jsonObject)
        val kitchen = place(room, """"name":"Kitchen","sunHours":"OverFour","fromWindow":"AtWindow","inTheWay":"Nothing" """)
        fun records(answer: String) = all(kitchen, place(spot, """"name":"Sill","roomId":"$room"$answer"""))
        val here = records(""","sunHours":"None" """)
        val draft = here.new(plantId, null, ctx.now).write("genus", "Hoya")
        assertNull(here.lightOffer(draft))
        assertNull(here.lightOffer(draft.typeRoom("Hall")))
        assertNull(here.lightOffer(draft.typeSpot(room, "New shelf")))
        val roomOffer = assertNotNull(here.lightOffer(draft.pickPlace(room)))
        assertEquals(roomOffer, here.lightOffer(draft.typeRoom(" kitchen ")))
        assertEquals(roomOffer, here.lightOffer(draft.typeSpot(room, "")))
        val offer = assertNotNull(here.lightOffer(draft.pickPlace(spot)))
        assertEquals("Kitchen / Sill", offer.name)
        assertEquals(spot, offer.id)
        assertEquals("DirectSun", offer.guess?.name) // Incomplete spot answers: its room's guess, not a combination
        assertEquals(offer, here.lightOffer(draft.typeSpot(room, " sill ")))
        assertEquals(offer, here.lightOffer(draft.typeRoom(" Kitchen / SILL ")))
        val own = records(""","sunHours":"None","fromWindow":"OverTwoMetres","inTheWay":"Lots" """)
        assertEquals("Low", own.lightOffer(draft.pickPlace(spot))?.guess?.name)
        val unanswered = all(place(room, """"name":"Kitchen" """))
        assertNull(assertNotNull(unanswered.lightOffer(draft.pickPlace(room))).guess)
    }

    @Test
    fun aLocalRefreshCanRemoveTheOfferOrGiveItAnotherIdWithoutThePersonPickingAnotherRoom() {
        val kitchen = "abcdef00-1234-4567-89ab-000000000050"
        val hall = "abcdef00-1234-4567-89ab-000000000051"
        fun room(id: String, name: String, extra: String = "") = raw("places", wireJson.parseToJsonElement(
            """{"id":"$id","name":"$name"$extra}"""
        ).jsonObject)
        val other = room(hall, "Hall")
        val current = all(room(kitchen, "Kitchen"), other)
        val picked = current.new(plantId, null, ctx.now).write("genus", "Hoya").pickPlace(kitchen)
        val opened = assertNotNull(current.lightOffer(picked))
        val deleted = ""","deletedAt":"2026-10-25T10:00:00Z" """
        assertNull(all(room(kitchen, "Kitchen", deleted), other).lightOffer(picked))
        val afterMerge = all(room(kitchen, "Kitchen", """$deleted,"mergedIntoId":"$hall" """), other)
        assertEquals(hall, afterMerge.lightOffer(picked)?.id)
        assertEquals(kitchen, opened.id)
        assertEquals("Kitchen", opened.name)
        assertEquals(kitchen, picked.placeId)
    }

    @Test
    fun ignoringUsingOrOverridingTheOfferKeepsOnlyTheExplicitPlantChoiceAfterRestoringTheDraft() {
        val room = "abcdef00-1234-4567-89ab-000000000050"
        val kitchen = raw("places", wireJson.parseToJsonElement(
            """{"id":"$room","name":"Kitchen","sunHours":"OverFour","fromWindow":"AtWindow","inTheWay":"Nothing","future":"keep"}"""
        ).jsonObject)
        val here = all(kitchen)
        val blank = here.new(plantId, null, ctx.now).write("genus", "Hoya").pickPlace(room)
        val own = blank.pick("light", "Low")
        val accepted = own.pick("light", assertNotNull(here.lightOffer(own)?.guess).name)
        for ((draft, wanted) in listOf(blank to null, own to "Low", accepted to "DirectSun", accepted.pick("light", "Medium") to "Medium")) {
            val restored = Json.decodeFromString(PlantFormDraft.serializer(), Json.encodeToString(PlantFormDraft.serializer(), draft))
            assertEquals("DirectSun", here.lightOffer(restored)?.guess?.name)
            for (danish in listOf(false, true)) {
                val writes = assertIs<PlantFormOutcome.Save>(
                    PlantFormSave.plan(restored, here, emptyList(), CollectionRole.Editor, ctx, danish) { "" }
                ).records
                val plant = writes.single { it.key.kind == "plants" }.data
                assertEquals(wanted, plant.str("light"))
                assertEquals("Hoya", plant.str("genus"))
                assertEquals(room, plant.str("placeId"))
                assertTrue(writes.none { it.key.kind == "places" })
            }
            for (role in listOf(CollectionRole.Helper, CollectionRole.Viewer)) {
                assertFailsWith<IllegalArgumentException> { plan(restored, here, role) }
            }
        }
        assertFalse(here.isStored(plantId))
    }

    @Test
    fun ownNumberSavesOnlyAReadableValueOrAnExplicitClearInEitherLanguage() {
        val fid = "abcdef00-1234-4567-89ab-000000000070"
        val definition = raw("ownFields", buildJsonObject { put("id", fid); put("name", "Synthetic"); put("kind", "Number") })
        val old = plant(""""nickname":"Fern","ownFields":{"$fid":"8.5"},"future":"keep"""")
        val data = all(old, definition)
        val field = data.fields.single()
        for (danish in listOf(true, false)) for (typed in listOf("7,5", "7.5", "7,5,,", "", "-")) {
            val draft = data.edit(plantId)!!.typeOwnField(field, typed, danish)
            val outcome = PlantFormSave.plan(draft, data, emptyList(), CollectionRole.Editor, ctx, danish) { "" }
            if (typed == "7,5,," || typed == "-") {
                assertTrue(assertIs<PlantFormOutcome.Refused>(outcome).errors.any {
                    it.problem == PlantFormProblem.NotANumber && it.field == fid
                })
            } else {
                val row = assertIs<PlantFormOutcome.Save>(outcome).records.single { it.key.kind == "plants" }
                val value = row.data["ownFields"]?.jsonObject?.get(fid)?.jsonPrimitive?.content
                assertEquals(if (typed.isEmpty()) null else "7.5", value)
                assertEquals("keep", row.data.str("future"))
                val reopened = all(row, definition).edit(plantId)!!
                assertEquals(if (typed.isEmpty()) "" else if (danish) "7,5" else "7.5", reopened.ownFieldBox(field, danish))
            }
            assertEquals("8.5", old.data.getValue("ownFields").jsonObject.getValue(fid).jsonPrimitive.content)
        }
    }

    @Test
    fun whatChangedElsewhereWhileTheFormWasOpenStays() {
        val draft = all(plant(""""nickname":"Fern","tags":["Old","Both"],"goodMonths":{"Pruning":[3],"Later":[1]},"ownFields":{"$plantId":"x"},"notes":"First","future":{"a":1}""")).edit(plantId)!!
            .write("nickname", "Fern two").toggle("tags", "old").toggle("tags", "New").toggleMonth(GoodMonthKind.Cuttings, 5)
        val synced = plant(""""nickname":"Fern","tags":["Old","Both","Synced"],"goodMonths":{"Pruning":[4],"Later":[1]},"ownFields":{"$plantId":"y"},"notes":"From another phone","favourite":true,"waterType":"Pond","future":{"a":2}""")
        val after = saved(draft, all(synced))
        assertEquals(synced.data.filterKeys { it !in setOf("nickname", "tags", "goodMonths", "updatedAt") },
            after.filterKeys { it !in setOf("nickname", "tags", "goodMonths", "updatedAt") })
        assertEquals("Fern two", after.str("nickname"))
        assertEquals(listOf("Both", "Synced", "New"), after.getValue("tags").texts())
        assertEquals(wireJson.parseToJsonElement("""{"Pruning":[4],"Later":[1],"Cuttings":[5]}"""), after["goodMonths"])
    }

    private val garden = "abcdef00-1234-4567-89ab-000000000011"
    private val living = "abcdef00-1234-4567-89ab-000000000012"
    private val hall = "abcdef00-1234-4567-89ab-000000000013"
    private fun withRooms(plant: RawRecord) = all(plant, raw("places", wireJson.parseToJsonElement("""{"id":"$garden","name":"Garden","outdoors":true}""").jsonObject),
        raw("places", wireJson.parseToJsonElement("""{"id":"$living","name":"Living room"}""").jsonObject),
        raw("places", wireJson.parseToJsonElement("""{"id":"$hall","name":"Hall"}""").jsonObject))
    private fun at(place: String, more: String = "") = withRooms(plant(""""nickname":"Fern","placeId":"$place"$more"""))
    private fun records(draft: PlantFormDraft, now: PlantFormRecords, answers: EditAnswers = EditAnswers()) =
        assertIs<PlantFormOutcome.Save>(PlantFormSave.plan(draft, now, emptyList(), CollectionRole.Editor, ctx, false, answers) { "" }).records
    private fun List<RawRecord>.plantRow() = single { it.key.kind == "plants" }.data
    private fun List<RawRecord>.checks() = count { it.key.kind == "pestTreatments" }

    @Test
    fun theTicksForComingInsideAreSavedWhenThePlantWasMovedInElsewhereToo() {
        val draft = at(garden).edit(plantId)!!.pickPlace(living).write("notes", "x").copy(backQuarantine = true, backChecked = true)
        assertTrue(draft.cameInside(at(garden).places))
        // The same room was picked on another device, so there is nothing to ask
        val same = records(draft, at(living))
        assertEquals("2026-11-01", same.plantRow().str("quarantinedSince"))
        assertEquals(1, same.checks())

        // Another room was picked there, and either one is indoors
        val asked = assertIs<EditQuestion.Newer>(assertFailsWith<AskFirst> { plan(draft, at(hall)) }.question).conflicts.single()
        for ((choice, room) in listOf(EditChoice.Mine to living, EditChoice.Newer to hall)) {
            val after = records(draft, at(hall), EditAnswers().pick(asked, choice))
            assertEquals(room, after.plantRow().str("placeId"))
            assertEquals("2026-11-01", after.plantRow().str("quarantinedSince"))
            assertEquals(1, after.checks())
        }

        // Ticks that were left behind when the plant was put outdoors again are not on the form any more
        val out = records(draft.pickPlace(garden), at(living))
        assertNull(out.plantRow().str("quarantinedSince"))
        assertEquals(0, out.checks())
    }

    @Test
    fun aQuarantineSetElsewhereIsNotWrittenOverWhenThePlantComesInside() {
        val draft = at(garden).edit(plantId)!!.pickPlace(living).write("notes", "x").copy(backQuarantine = true, backChecked = true)
        val after = records(draft, at(living, ""","quarantinedSince":"2026-10-20","quarantineDays":30"""))
        assertEquals("2026-10-20", after.plantRow().str("quarantinedSince"))
        assertEquals("30", after.plantRow().str("quarantineDays"))
        assertEquals(1, after.checks())
    }

    @Test
    fun aMoveToSemiHydroIsFollowedWhenTheMediumWasAlsoChangedElsewhere() {
        fun medium(name: String, more: String = "") = all(plant(""""nickname":"Fern","medium":"$name"$more"""))
        val draft = medium("Soil").edit(plantId)!!.pickMedium("Leca").write("notes", "x")
        assertTrue(draft.offersTransition && draft.trackTransition)
        val after = records(draft, medium("Leca")).plantRow()
        assertEquals("2026-11-01" to "Leca", after.str("transitionSince") to after.str("transitionTo"))

        // Not when it is followed there already, when it was turned off here, or when the other medium was kept
        assertEquals("2026-10-20", records(draft, medium("Leca", ""","transitionSince":"2026-10-20","transitionTo":"Leca"""")).plantRow().str("transitionSince"))
        assertNull(records(draft.copy(trackTransition = false), medium("Leca")).plantRow().str("transitionSince"))
        val asked = assertIs<EditQuestion.Newer>(assertFailsWith<AskFirst> { plan(draft, medium("Pon")) }.question).conflicts.single()
        val kept = records(draft, medium("Pon"), EditAnswers().pick(asked, EditChoice.Newer)).plantRow()
        assertEquals("Pon" to null, kept.str("medium") to kept.str("transitionSince"))
    }

    @Test
    fun aPlantOrPlaceThatWentAwayIsNotBroughtBack() {
        val here = all(plant(""""nickname":"Fern""""))
        val draft = here.edit(plantId)!!.write("notes", "x")
        for (gone in listOf(all(), all(plant(""""nickname":"Fern","deletedAt":"2026-10-01T00:00:00+00:00""""))))
            assertEquals(EditQuestion.Deleted, assertFailsWith<AskFirst> { plan(draft, gone) }.question)
        assertNull(all(plant(""""nickname":"Fern","deletedAt":"2026-10-01T00:00:00+00:00"""")).edit(plantId))
        val moved = draft.pickPlace("abcdef00-1234-4567-89ab-000000000077")
        assertEquals(listOf(PlantFormError(PlantFormProblem.PlaceGone, "placeId")), assertIs<PlantFormOutcome.Refused>(plan(moved, here)).errors)
    }

    @Test
    fun aNewPlantIsMadeOnceAndOnlyByAnEditor() {
        val draft = all().new(plantId, null, ctx.now).write("nickname", " Fern ")
        val first = assertIs<PlantFormOutcome.Save>(plan(draft, all()))
        assertEquals("Fern", first.records.single { it.key.kind == "plants" }.data.str("nickname"))
        assertEquals(plantId, first.records.single { it.key.kind == "plants" }.key.id)
        assertEquals(PlantFormOutcome.SavedBefore, plan(draft, all(first.records.first { it.key.kind == "plants" })))
        for (role in listOf(CollectionRole.Helper, CollectionRole.Viewer)) assertFailsWith<IllegalArgumentException> { plan(draft, all(), role) }
    }

    @Test
    fun aNewFormWhosePlantIsStoredGoesOnAsAnEditOfIt() {
        val units = PlantFormUnits()
        val sent = all().new(plantId, null, ctx.now).write("nickname", "Fern").write("notes", "First").toggle("tags", "Old")
            .toggleMonth(GoodMonthKind.Pruning, 3).number("count", "2", units).typeRoom("Kitchen").copy(seller = "Market")
        val first = assertIs<PlantFormOutcome.Save>(plan(sent, all())).records
        // Another phone has changed it since, and the same form comes back with a little more typed in it
        val now = all(*first.map { record ->
            if (record.key.kind != "plants") record else raw("plants", JsonObject(record.data + mapOf("notes" to JsonPrimitive("Theirs"),
                "tags" to JsonArray(listOf("Old", "Synced").map(::JsonPrimitive)), "count" to JsonPrimitive(4))))
        }.toTypedArray())
        val stored = now.edit(plantId)!!

        val same = sent.continued(stored, sent)
        assertFalse(same.changed)
        assertEquals(stored.values, same.values)

        val more = sent.write("nickname", "Fred").toggle("tags", "Mine").toggleMonth(GoodMonthKind.Dividing, 4).continued(stored, sent)
        assertTrue(more.changed && !more.isNew)
        val after = saved(more, now)
        assertEquals("Fred", after.str("nickname"))
        assertEquals("Theirs", after.str("notes"))
        assertEquals("4", after["count"].toString())
        assertEquals(listOf("Old", "Synced", "Mine"), after.getValue("tags").texts())
        assertEquals(wireJson.parseToJsonElement("""{"Pruning":[3],"Dividing":[4]}"""), after["goodMonths"])
        assertEquals(stored.values["placeId"], after["placeId"])
        assertEquals(stored.values["sellerId"], after["sellerId"])
        // A box that was emptied, and a number that can't be read, are changes too
        val wrong = sent.write("nickname", "").number("count", "2x", units).continued(stored, sent)
        assertEquals("" to "2x", wrong.text("nickname") to wrong.shown("count", units))
    }

    @Test
    fun aNewPlantThatIsStoredWithoutTheNewestTextIsNotTakenForSaved() {
        val draft = all().new(plantId, null, ctx.now).write("nickname", "Fern")
        val stored = assertIs<PlantFormOutcome.Save>(plan(draft, all())).records.single { it.key.kind == "plants" }
        val after = saved(draft.write("species", "exaltata").write("genus", "Nephrolepis"), all(stored))
        assertEquals("Fern" to "exaltata", after.str("nickname") to after.str("species"))
        val deleted = raw("plants", JsonObject(stored.data + ("deletedAt" to JsonPrimitive("2026-10-01T00:00:00+00:00"))))
        assertEquals(PlantFormOutcome.Gone, plan(draft, all(deleted)))
    }

    @Test
    fun aWrongNumberInABoxThatIsNotShownKeepsTheLastOneAndStopsNothing() {
        val units = PlantFormUnits()
        val today = LocalDate(2026, 11, 1)
        val here = all(plant(""""nickname":"Fern","origin":"Purchased","pricePaid":10,"waterAt":3"""))
        val draft = here.edit(plantId)!!.number("pricePaid", "12 kr", units).number("waterAt", "x", units)
        assertEquals(setOf("pricePaid", "waterAt"), assertIs<PlantFormOutcome.Refused>(plan(draft, here)).errors.map { it.field }.toSet())
        val after = saved(draft.pickOrigin("Gift", today, false, 14).pickMedium("Leca"), here)
        assertEquals(listOf("Gift", "10", "3"), listOf(after.str("origin"), after["pricePaid"].toString(), after["waterAt"].toString()))

        val leca = all(plant(""""nickname":"Fern","medium":"Leca","reservoirFillCm":4"""))
        val fill = leca.edit(plantId)!!.number("reservoirFillCm", "y", units)
        assertEquals("reservoirFillCm", assertIs<PlantFormOutcome.Refused>(plan(fill, leca)).errors.single().field)
        assertEquals("4", saved(fill.pickMedium("Soil"), leca)["reservoirFillCm"].toString())
    }

    @Test
    fun traitsAreTidiedLikeTagsWhenTheyAreChanged() {
        val here = all(plant(""""nickname":"Fern","traits":[" Dark  leaves ","Silver"]"""))
        val opened = here.edit(plantId)!!
        assertEquals(listOf("Dark leaves", "Silver", "New one"),
            saved(opened.list("traits", opened.names("traits") + " New  one "), here).getValue("traits").texts())
        assertEquals(listOf("Silver"), saved(opened.toggle("traits", "dark leaves"), here).getValue("traits").texts())
        // Taken off under another spelling than the one a sync brought
        val synced = all(plant(""""nickname":"Fern","traits":["Dark leaves","Silver"]"""))
        assertEquals(listOf("Silver"), saved(opened.list("traits", listOf("Silver")), synced).getValue("traits").texts())
        // Traits nobody touched stay as they are stored
        assertEquals(here.edit(plantId)!!.values["traits"], saved(opened.write("notes", "x"), here)["traits"])
        val new = all().new(plantId, null, ctx.now).write("nickname", "Fern").list("traits", listOf(" Dark  leaves ", "dark leaves"))
        assertEquals(listOf("Dark leaves"), saved(new, all()).getValue("traits").texts())
    }

    @Test
    fun aNumberThatCannotBeReadIsRefusedAndKeptAsTyped() {
        val here = all(plant(""""nickname":"Fern","origin":"Purchased","pricePaid":10.5"""))
        val units = PlantFormUnits()
        val draft = here.edit(plantId)!!.number("pricePaid", "ten", units)
        assertEquals("ten", draft.shown("pricePaid", units))
        assertEquals(listOf(PlantFormError(PlantFormProblem.NotANumber, "pricePaid")), assertIs<PlantFormOutcome.Refused>(plan(draft, here)).errors)
        assertFalse(draft.number("pricePaid", "10.5", units).changed)
        assertEquals(draft, wireJson.decodeFromString<PlantFormDraft>(wireJson.encodeToString(draft)))
    }

    @Test
    fun aNumberBoxIsUntouchedOnlyWhenItSaysWhatItShowedInThePersonsLanguage() {
        val here = all(plant(""""nickname":"Fern","origin":"Purchased","pricePaid":1.500"""))
        val danish = PlantFormUnits(danish = true)
        val opened = here.edit(plantId)!!
        assertFalse(opened.number("pricePaid", "1,500", danish).changed)
        val typed = opened.number("pricePaid", "1.500", danish)
        assertEquals("1500", typed.values.getValue("pricePaid").jsonPrimitive.content)
        assertEquals("1.500", typed.shown("pricePaid", danish))
        assertFalse(typed.number("pricePaid", "1,500", danish).changed)
    }

    @Test
    fun aContinuedPlantFormKeepsRawEntriesInEveryChangedList() {
        for (key in PlantFormSave.lists) {
            val opened = JsonObject(mapOf(key to JsonArray(listOf(JsonPrimitive("Old")))))
            val sent = PlantFormDraft(plantId, true, opened, opened)
            val storedValues = JsonObject(mapOf(key to JsonArray(listOf(JsonPrimitive("Old"), JsonPrimitive("Synced"), JsonPrimitive(99)))))
            val stored = PlantFormDraft(plantId, false, storedValues, storedValues)

            val continued = sent.toggle(key, "Mine").continued(stored, sent)

            assertEquals(JsonArray(listOf(JsonPrimitive("Old"), JsonPrimitive("Synced"), JsonPrimitive(99), JsonPrimitive("Mine"))),
                continued.values[key], key)
        }
    }

    @Test
    fun aStoredEntryThisVersionDoesNotKnowIsSavedWithAChangedList() {
        for (key in PlantFormSave.lists - "rootingAids") {
            val (old, mine) = if (key == "arrivalProblems") "Pests" to "RootRot" else "Old" to "Mine"
            val now = all(plant(""""nickname":"Fern","$key":["$old","Frostbite",99]"""))
            assertEquals(wireJson.parseToJsonElement("""["$old","Frostbite",99,"$mine"]"""),
                saved(now.edit(plantId)!!.toggle(key, mine), now)[key], key)
            assertEquals(wireJson.parseToJsonElement("""["Frostbite",99]"""),
                saved(now.edit(plantId)!!.toggle(key, old), now)[key], key)
            assertEquals(now.edit(plantId)!!.values[key], saved(now.edit(plantId)!!.write("notes", "x"), now)[key], key)
        }
        val months = all(plant(""""nickname":"Fern","goodMonths":{"Pruning":[3],"Later":["Spring"]}"""))
        assertEquals(wireJson.parseToJsonElement("""{"Pruning":[3,4],"Later":["Spring"]}"""),
            saved(months.edit(plantId)!!.toggleMonth(GoodMonthKind.Pruning, 4), months)["goodMonths"])
    }

    @Test
    fun aNewArrivalProblemMustBeAKnownOne() {
        val now = all(plant(""""nickname":"Fern","arrivalProblems":["Frostbite"]"""))
        for (unknown in listOf(JsonPrimitive("Mould"), JsonPrimitive(99))) {
            val draft = now.edit(plantId)!!
            val changed = draft.copy(values = JsonObject(draft.values + ("arrivalProblems" to JsonArray(listOf(JsonPrimitive("Frostbite"), unknown)))))
            assertFailsWith<IllegalArgumentException> { plan(changed, now) }
        }
    }

    @Test
    fun aRecordThisVersionCannotReadIsLeftOutOfTheChoicesAndNotEdited() {
        val broken = all(plant(""""nickname":"Fern","medium":"Cloud""""))
        assertFailsWith<IllegalArgumentException> { broken.edit(plantId) }
        val other = all(plant(""""nickname":4"""), raw("feeds", wireJson.parseToJsonElement("""{"id":"abcdef00-1234-4567-89ab-000000000009","name":"Leaf"}""").jsonObject))
        assertEquals(listOf("Leaf"), other.choices("en").feeds.map { it.name })
        assertTrue(other.choices("en").plants.isEmpty())
    }
}
