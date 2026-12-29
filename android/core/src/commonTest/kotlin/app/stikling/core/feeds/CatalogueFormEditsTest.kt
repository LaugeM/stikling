package app.stikling.core.feeds

import app.stikling.core.edits.*
import app.stikling.core.storage.*
import app.stikling.core.sync.CollectionRole
import app.stikling.core.today.*
import kotlinx.datetime.TimeZone
import kotlinx.serialization.json.*
import kotlin.test.*
import kotlin.time.Instant

class CatalogueFormEditsTest {
    private val space = RecordSpace(RecordOwner.Collection,"synthetic-garden")
    private val id = "77777777-7777-4777-a777-777777777777"
    private val ctx = WriteContext(space, Instant.parse("2026-12-29T11:00:00Z"), TimeZone.UTC, createdBy = null, newId = { id })
    private val role = CollectionRole.Editor
    private fun obj(s: String) = Json.parseToJsonElement(s).jsonObject
    private fun raw(page: FeedCatalogue, fields: String) = RawRecord.read(space,page.kind,"""{"id":"$id",$fields}""")
    private fun save(page: FeedCatalogue, opened: RawRecord, latest: RawRecord?, changes: JsonObject, answers: EditAnswers = EditAnswers()) =
        CatalogueFormEdits.save(page, opened, latest, answers, ctx, role) { old -> FeedWrites(ctx, role).save(page,changes,old) }

    @Test fun nonOverlappingEditKeepsRemoteNoteExactNutrientsAliasesAndFutureFields() {
        val page = FeedCatalogue.Product
        val opened = raw(page,""" "Name":"First","Notes":"before" """)
        val latest = raw(page,""" "Name":"First","Notes":"remote","nutrients":[{"nutrient":42,"Percent":"1.23450","extra":true}],"future":{"x":7} """)
        val w = save(page,opened,latest,obj("""{"name":"Local"}""")).single() as RecordWrite.Edit
        val result = latest.editToSave(w.edits).data
        assertEquals(JsonPrimitive("Local"),result.webField("name"))
        for(k in listOf("Notes","nutrients","future")) assertEquals(latest.data[k], result[k])
        assertTrue(save(page,opened,latest,obj("{}")).isEmpty())
    }

    @Test fun changingNutrientsKeepsCurrentExtensionsOnlyOnTheSameNutrient() {
        val page = FeedCatalogue.Product
        val opened = raw(page, """ "name":"A","nutrients":[null,{"nutrient":"Iron","percent":2,"ironOnly":true},{"nutrient":"Zinc","percent":3}] """)
        val current = raw(page, """ "name":"A","nutrients":[null,{"nutrient":"Iron","percent":2,"ironOnly":true},{"Nutrient":"Zinc","Percent":"3.000","newReaderFlag":47}] """)
        val mine = obj("""{"nutrients":[{"nutrient":"Calcium","percent":2},{"nutrient":"Zinc","percent":3}]}""")
        val edit = save(page, opened, current, mine).single() as RecordWrite.Edit
        val rows = current.editToSave(edit.edits).data.webField("nutrients")!!.jsonArray
        assertEquals(2, rows.size)
        assertNull(rows[0].jsonObject["ironOnly"])
        assertEquals(JsonPrimitive("Calcium"), rows[0].jsonObject.webField("nutrient"))
        assertEquals(current.data.webField("nutrients")!!.jsonArray.last(), rows.last())
    }

    @Test fun newerIngredientExtensionFollowsItsOriginThroughRenameAndReorderButNotReplacement() {
        val page = FeedCatalogue.TreatmentRecipe
        val opened = raw(page, """ "name":"Mix","ingredients":[{"name":"A","amount":2},{"name":"B","amount":1}] """)
        val current = raw(page, """ "name":"Mix","ingredients":[null,{"Name":"A","Amount":"2.00","addedLater":17},{"name":"B","amount":1,"droppedWithB":true}] """)
        val mine = obj("""{"ingredients":[{"name":"Fresh","amount":4},{"name":"Renamed","amount":2}]}""")
        val candidate = CatalogueFormEdits.save(page, opened, current, EditAnswers(), ctx, role,
            ingredientOrigins = listOf(null, 0)) { old -> FeedWrites(ctx, role).save(page, mine, old) }
        val rows = current.editToSave((candidate.single() as RecordWrite.Edit).edits).data.webField("ingredients")!!.jsonArray
        assertEquals(2, rows.size)
        assertNull(rows[0].jsonObject["droppedWithB"])
        assertNull(rows[0].jsonObject["addedLater"])
        val kept = rows[1].jsonObject
        assertEquals(JsonPrimitive("Renamed"), kept["Name"])
        assertEquals(JsonPrimitive("2.00"), kept["Amount"])
        assertEquals(JsonPrimitive(17), kept["addedLater"])
    }

    @Test fun aBlankLegacyRowCannotShiftTheOriginsOfLaterIngredients() {
        val form = obj("""{"ingredients":[{"name":"\u0085","amount":null},{"name":"A"},{"name":" ","amount":1}]}""")
        assertEquals(listOf(1,2), CatalogueFormEdits.retainedIngredientPositions(form))
    }

    @Test fun cannotAttachAnUnseenExtensionToTheWrongOneOfTwoIdenticalIngredients() {
        val page = FeedCatalogue.TreatmentRecipe
        fun mix(first: Int, second: Int) = raw(page, """ "name":"Mix","ingredients":[{"name":"A","extension":$first},{"name":"A","extension":$second}] """)
        val edited = obj("""{"ingredients":[{"name":"Renamed"},{"name":"A"}]}""")
        val changed = assertFailsWith<EditsDontFit> {
            CatalogueFormEdits.save(page,mix(1,2),mix(2,1),EditAnswers(),ctx,role,ingredientOrigins=listOf(0,1)) { old ->
                FeedWrites(ctx, role).save(page,edited,old)
            }
        }
        assertEquals(listOf("RowsChanged"),changed.reasons)
    }

    @Test fun productDoseConflictsAsAGroupAndAChangedAnswerIsAskedAgain() {
        val page = FeedCatalogue.Product
        val opened = raw(page,""" "name":"A","defaultDose":1,"per":1 """)
        val newer = raw(page,""" "name":"A","defaultDose":1,"per":5 """)
        val mine = obj("""{"defaultDose":2}""")
        val q = assertFailsWith<AskFirst>{save(page,opened,newer,mine)}.question as EditQuestion.Newer
        assertEquals(listOf("defaultDose","unit","per","perUnit"),q.conflicts.single().unit.fields)
        val newerPick = EditAnswers().pick(q.conflicts.single(), EditChoice.Newer)
        assertTrue(save(page,opened,newer,mine,newerPick).isEmpty())
        val minePick = EditAnswers().pick(q.conflicts.single(), EditChoice.Mine)
        val result = newer.editToSave((save(page,opened,newer,mine,minePick).single() as RecordWrite.Edit).edits)
        assertEquals("2",result.data.webField("defaultDose")?.jsonPrimitive?.content)
        assertEquals("1",result.data.webField("per")?.jsonPrimitive?.content)
        val newerAgain = raw(page,""" "name":"A","defaultDose":1,"per":7 """)
        assertFailsWith<AskFirst>{save(page,opened,newerAgain,mine,minePick)}
    }

    @Test fun soilAndTreatmentNeverSplitAmountsAndSafetyDelay() {
        val soil=FeedCatalogue.SoilMix
        val initial=raw(soil,""" "name":"Mix","unit":"Parts","ingredients":[{"name":"Bark","amount":2}] """)
        val new=raw(soil,""" "name":"Mix","unit":"Percent","ingredients":[{"name":"Bark","amount":2}] """)
        val e=assertFailsWith<AskFirst>{save(soil,initial,new,obj("""{"ingredients":[{"name":"Bark","amount":3}]}"""))}
        assertEquals(listOf("ingredients","unit"),(e.question as EditQuestion.Newer).conflicts.single().unit.fields)
        val recipe=FeedCatalogue.TreatmentRecipe
        val old=raw(recipe,""" "name":"Mix","ingredients":[{"name":"Soap","amount":2}],"daysBeforeEating":3 """)
        val now=raw(recipe,""" "name":"Mix","ingredients":[{"name":"Other","amount":2}],"daysBeforeEating":3 """)
        val ex=assertFailsWith<AskFirst>{save(recipe,old,now,obj("""{"daysBeforeEating":7}"""))}
        assertEquals(listOf("ingredients","daysBeforeEating"),(ex.question as EditQuestion.Newer).conflicts.single().unit.fields)
    }

    @Test fun derivedProductNameIsNotAUserEditAgainstANewerDose() {
        val page=FeedCatalogue.Feed
        val product=raw(FeedCatalogue.Product,""" "name":"New bottle" """)
        fun record(amount:Int)=raw(page,""" "name":"Feed","products":[{"productId":"$id","name":"Old bottle","amount":$amount}] """)
        val opened=record(1);val latest=record(7)
        val writes=CatalogueFormEdits.save(page,opened,latest,EditAnswers(),ctx,role,listOf(product.data)) { before ->
            FeedWrites(ctx,role).save(page,obj("""{"notes":"My note"}"""),before,listOf(product))
        }
        val result=latest.editToSave((writes.single() as RecordWrite.Edit).edits).data
        val dose=result.getValue("products").jsonArray.single().jsonObject
        assertEquals(JsonPrimitive("New bottle"),dose["name"]);assertEquals(JsonPrimitive(7),dose["amount"])
        assertEquals(JsonPrimitive("My note"),result["notes"])
    }

    @Test fun trimmingSoilIngredientsIsNotATypedChangeAgainstANewerAmount() {
        val page=FeedCatalogue.SoilMix
        fun mix(n:Int)=raw(page,""" "name":"Mix","unit":"Parts","ingredients":[{"name":" Bark ","amount":$n},{"name":" "}] """)
        val opened=mix(1);val latest=mix(4)
        val writes=save(page,opened,latest,obj("""{"notes":"My note"}"""))
        val result=latest.editToSave((writes.single() as RecordWrite.Edit).edits).data
        val only=result.getValue("ingredients").jsonArray.single().jsonObject
        assertEquals(JsonPrimitive("Bark"),only["name"]);assertEquals(JsonPrimitive(4),only["amount"])
        assertEquals(JsonPrimitive("My note"),result["notes"])
    }

    @Test fun aRecordOnlyTheServerHasAsDeletedAsksBeforeItComesBack() {
        val page = FeedCatalogue.Product
        val opened = raw(page,""" "name":"First","notes":"before" """)
        val gone = raw(page,""" "name":"First","notes":"before","future":42,"updatedAt":"2026-12-28T10:00:00Z","deletedAt":"2026-12-28T10:00:00Z","DeletedAt":null """)
        val change = obj("""{"name":"Local"}""")
        assertEquals(EditQuestion.Deleted,assertFailsWith<AskFirst>{ save(page,opened,gone,change) }.question)
        val back = (save(page,opened,gone,change,EditAnswers(bringBack=true)).single() as RecordWrite.New).record
        assertTrue(back.isLiveForLinks())
        assertEquals("Local",(back.data.webField("name") as JsonPrimitive).content)
        assertEquals(JsonPrimitive(42),back.data["future"])
    }

    @Test fun tombstoneAsksBeforeRestoringAndKeepsExtensionsAndNewerClock() {
        val page=FeedCatalogue.Product
        val old=raw(page,""" "name":"Can","future":42 """)
        val gone=raw(page,""" "deletedAt":"2026-12-29T11:03:00Z","updatedAt":"2026-12-29T11:03:00Z" """)
        val change=obj("""{"notes":"new note"}""")
        assertEquals(EditQuestion.Deleted,assertFailsWith<AskFirst>{save(page,old,gone,change)}.question)
        val result=(save(page,old,gone,change,EditAnswers(bringBack=true)).single() as RecordWrite.New).record
        assertFalse(result.isDeleted()); assertEquals(JsonPrimitive(42),result.data["future"])
        assertEquals(JsonPrimitive("new note"),result.data.webField("notes"))
        assertTrue(result.data.webField("updatedAt") != gone.data.webField("updatedAt"))
    }
}
