package app.stikling.core.crosses

import app.stikling.core.edits.EditAnswers
import app.stikling.core.storage.*
import app.stikling.core.sync.CollectionRole
import app.stikling.core.today.*
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.serialization.json.*
import kotlin.test.*
import kotlin.time.Instant

class BreedingQuantityInputTest {
    private val id = "ba000000-0000-4000-8000-000000000001"
    private val day = LocalDate(2026, 12, 21)
    private val ctx = WriteContext(MainSpaces.collection, Instant.parse("2026-12-21T11:00:00Z"), TimeZone.UTC, null) { id }
    private val kinds = mapOf(SeedRecordKind.Cross to "seedAmount", SeedRecordKind.Lot to "amount")
    private fun opened(kind: SeedRecordKind, field: String) = RawRecord.read(ctx.space, kind.wire, buildJsonObject {
        put("id", id); put(field, 3); put(field + "Unit", "Grams")
        if (kind == SeedRecordKind.Cross) {
            put("podParentName", "Fern"); put("pollenParentName", "North"); put("pollinatedOn", day.toString())
        } else put("genus", "Hoya")
        put("futureField", "kept")
    }.toString())
    private fun save(kind: SeedRecordKind, field: String, input: JsonElement, lang: String): RawRecord {
        val old = opened(kind, field)
        val fields = JsonObject(breedingFields(kind, old.data) + (field to input))
        val pages = BreedingPages(ctx.space, listOf(old), ctx.zone, lang, CollectionRole.Editor)
        val edit = BreedingEditRules.save(kind, old, old, id, fields, pages, null, ctx, day,
            CollectionRole.Editor, EditAnswers()).single() as RecordWrite.Edit
        return old.editToSave(edit.edits)
    }

    @Test fun eitherDecimalSeparatorSavesTheSameNumberInBothFormsAndLanguages() {
        for ((kind, field) in kinds) for (lang in listOf("da", "en")) for (text in listOf("7,5", "7.5")) {
            val result = save(kind, field, JsonPrimitive(text), lang)
            assertEquals(JsonPrimitive(7.5), result.data[field], "$kind $lang $text")
            assertEquals(JsonPrimitive("Grams"), result.data[field + "Unit"])
            assertEquals(JsonPrimitive("kept"), result.data["futureField"])
        }
    }

    @Test fun malformedOrNegativeTextGetsAQuantityErrorRatherThanAnEmptyAmount() {
        for ((kind, field) in kinds) for (text in listOf("7,5,,", "-", "-1", "1.2,3")) {
            val e = assertFailsWith<InvalidBreedingFields>("$kind $text") {
                save(kind, field, JsonPrimitive(text), "da")
            }
            assertEquals(listOf("amount"), e.keys)
        }
    }

    @Test fun aCountThatMayBeThousandsIsAskedAboutButAWeightOrAnAmountLeftAsItWasIsNot() {
        for ((kind, field) in kinds) {
            fun save(from: JsonElement, typed: String, unit: JsonElement): RawRecord {
                val row = opened(kind, field)
                val old = RawRecord.read(ctx.space, kind.wire,
                    JsonObject(row.data + mapOf(field to from, field + "Unit" to JsonPrimitive("Seeds"))).toString())
                val fields = JsonObject(breedingFields(kind, old.data) +
                    mapOf(field to JsonPrimitive(typed), field + "Unit" to unit))
                val pages = BreedingPages(ctx.space, listOf(old), ctx.zone, "da", CollectionRole.Editor)
                val write = BreedingEditRules.save(kind, old, old, id, fields, pages, null, ctx, day,
                    CollectionRole.Editor, EditAnswers()).singleOrNull() as RecordWrite.Edit?
                return write?.let { old.editToSave(it.edits) } ?: old
            }
            for (typed in listOf("1,125", "1.125", "12.000")) for (unit in listOf(JsonPrimitive("Seeds"), JsonNull)) {
                val e = assertFailsWith<InvalidBreedingFields>("$kind $typed") { save(JsonPrimitive(3), typed, unit) }
                assertEquals(listOf("amount_grouped"), e.keys)
            }
            assertEquals(JsonPrimitive(1.125), save(JsonPrimitive(3), "1,125", JsonPrimitive("Grams")).data[field])
            assertEquals(JsonPrimitive(1.125), save(JsonPrimitive(1.125), "1,125", JsonPrimitive("Seeds")).data[field])
        }
    }

    @Test fun retypingTheOriginalNumberDoesNotOverwriteANewerRemoteAmount() {
        for ((kind, field) in kinds) {
            val old = opened(kind, field)
            val latest = RawRecord.read(ctx.space, kind.wire,
                JsonObject(old.data + (field to JsonPrimitive(9))).toString())
            val fields = JsonObject(breedingFields(kind, old.data) + (field to JsonPrimitive("3,00")))
            val pages = BreedingPages(ctx.space, listOf(latest), ctx.zone, "da", CollectionRole.Editor)
            assertTrue(BreedingEditRules.save(kind, old, latest, id, fields, pages, null, ctx, day,
                CollectionRole.Editor, EditAnswers()).isEmpty())
        }
    }

    @Test fun pollenAmountRemainsThePersonsOwnWords() {
        val pages = BreedingPages(ctx.space, emptyList(), ctx.zone, "da", CollectionRole.Editor)
        val fields = buildJsonObject { put("fromName", "Fern"); put("amount", "7,5 mm in one tube"); put("collectedOn", day.toString()) }
        val record = (BreedingEditRules.save(SeedRecordKind.Pollen, null, null, id, fields, pages, null, ctx, day,
            CollectionRole.Editor, EditAnswers()).single() as RecordWrite.New).record
        assertEquals(fields["amount"], record.data["amount"])
    }

    @Test fun clearingTheBoxIsStillAnExplicitClear() {
        for ((kind, field) in kinds) assertEquals(JsonNull, save(kind, field, JsonNull, "da").data[field])
    }
}
