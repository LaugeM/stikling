package app.stikling.core.problems

import app.stikling.core.goldenVectors
import app.stikling.core.storage.*
import app.stikling.core.sync.CollectionRole
import app.stikling.core.today.*
import kotlinx.coroutines.test.runTest
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.serialization.json.*
import kotlin.test.*
import kotlin.time.Instant

class TreatmentPlanPageTest {
    private val cases = Json.parseToJsonElement(goldenVectors("treatment-plan-screen")).jsonObject.getValue("cases").jsonArray.map { it.jsonObject }
    private fun JsonElement.ss() = jsonArray.map { it.jsonPrimitive.content }
    private fun id(n: Int) = "abcd0000-0000-0000-0000-" + n.toString().padStart(12,'0')

    @Test fun thePlanSummaryAndErrorsMatchCoreInBothLanguages() {
        for (c in cases.filter { "steps" in it.getValue("input").jsonObject }) {
            val i=c.getValue("input").jsonObject; val e=c.getValue("expected").jsonObject
            val draft=TreatmentPlanDraft.read(i); val s=draft.summary
            val da=i.getValue("lang").jsonPrimitive.content=="da"
            fun days(n: Int) = "$n " + if (da) { if (n==1) "dag" else "dage" } else if (n==1) "day" else "days"
            val summary=s.steps.toString()+" "+(if (da) "trin" else if (s.steps==1) "step" else "steps")+
                (s.days?.let { " over "+days(it) } ?: "")+(s.repeats?.let { (if (da) ", starter forfra efter " else ", starts over after ")+days(it) } ?: "")
            assertEquals(e.getValue("summary").jsonPrimitive.content,summary)
            val errors=if (da) listOf("Giv planen et navn.","En plan der starter forfra venter mindst en dag, før første trin kommer igen.","Tilføj mindst ét trin.","Der skal være mindst en dag mellem trinene.","Skriv hvad hvert trin bruger.")
                else listOf("Give the plan a name.","A plan that starts over waits at least a day before step 1 comes again.","Add at least one step.","A step after the first comes at least a day later.","Say what each step uses.")
            assertEquals(e.getValue("errors").ss(),draft.errors().map { errors[it.ordinal] })
        }
    }

    @Test fun namesKeepTheOrderUsedByTheWebInBothLanguages() {
        for (c in cases.filter { "names" in it.getValue("input").jsonObject }) {
            val i=c.getValue("input").jsonObject
            assertEquals(c.getValue("expected").ss(),i.getValue("names").ss().sortedWith(treatmentOrder(i.getValue("lang").jsonPrimitive.content)))
        }
    }

    @Test fun togglingAGroupsTicksKeepsTheHiddenPlantIds() {
        for (c in cases.filter { "before" in it.getValue("input").jsonObject }) {
            val i=c.getValue("input").jsonObject; val e=c.getValue("expected").jsonObject
            val ids=i.getValue("plants").ss()
            val out=TreatmentTicks.group(i.getValue("before").ss(),ids.take(2),i.getValue("on").jsonPrimitive.boolean)
            assertEquals(e.getValue("groupResult").ss(),out);assertEquals(e.getValue("toggled").ss(),TreatmentTicks.toggle(out,ids.first()))
        }
        assertEquals(listOf(id(1)),TreatmentTicks.toggle(null,id(1)))
        assertEquals(listOf(id(1)),TreatmentTicks.toggle(listOf(id(1),id(1)),id(1)))
    }

    @Test fun anEditorCanReorderStepsWithoutChangingTheStoredCopy() {
        val recipe=TreatmentPlanChoice(id(9)," Sample ",emptyList(),null,null)
        val start=TreatmentPlanDraft.start(id(1))
        val added=start.addStep(id(2)); val picked=added.steps.first().pick(recipe)
        assertEquals("Sample",picked.what);assertEquals(recipe.id,picked.type(" Sample",listOf(recipe)).recipeId)
        assertNull(picked.type("sample",listOf(recipe)).recipeId);assertEquals("Sample",picked.pick(recipe).what)
        assertEquals(listOf(0,7),added.steps.map { it.daysAfter });assertEquals(4,start.repeat(true).repeatAfterDays)
        assertEquals(7,added.repeat(true).repeatAfterDays);assertEquals(0,added.remove(0).steps.single().daysAfter)
        assertEquals(listOf(id(2),id(1)),added.move(1,-1).steps.map { it.id });assertEquals(7,added.move(0,1).steps.last().daysAfter)
        assertEquals(1,start.steps.size);assertEquals(7,added.repeat(true).repeatDays("no").repeatAfterDays)
    }

    @Test fun thePlanLoaderReadsEachStoreOnceAndAChangedStepKeepsItsExtensions() = runTest {
        val data=Json.parseToJsonElement("""{"treatmentPlans":[{"id":"${id(1)}","name":"wrong","NAME":"Z","notes":"old","steps":[{"id":"${id(2)}","what":"Go","futureStep":true}],"futurePlan":42}],"treatmentRecipes":[{"id":"${id(4)}","name":"Old","deletedAt":"2026-03-01T00:00:00Z"}]}""").jsonObject
        val memory=TodayStore(data);val page=TreatmentPlanLoader(memory,memory.space).load(CollectionRole.Helper,"da")
        assertFalse(page.canEdit);assertTrue(page.recipes.isEmpty());assertEquals(setOf("treatmentPlans","treatmentRecipes"),memory.reads)
        val e=page.plans.single();assertEquals("Z",e.draft.name)
        val ctx=WriteContext(memory.space,Instant.parse("2026-12-01T00:00:00Z"),TimeZone.UTC,null) { id(95) }
        val changed=e.draft.copy(steps=listOf(e.draft.steps.single().copy(what=" New ")))
        assertFails { changed.save(ctx,CollectionRole.Helper,e.raw) }
        val w=changed.save(ctx,CollectionRole.Editor,e.raw) as RecordWrite.Edit
        val after=e.raw.edit(w.edits).data
        assertEquals(JsonPrimitive(42),after["futurePlan"]);val s=after.getValue("steps").jsonArray.single().jsonObject
        assertEquals(JsonPrimitive(true),s["futureStep"]);assertEquals(JsonPrimitive("New"),s["what"])
    }

    @Test fun aNewRoundStaysUnsavedUntilItsFirstTickAndTheOldHistoryIsNotRewritten() = runTest {
        val c=id(1);val a=id(3);val b=id(4);val place=id(6);val tr=id(9);val recipe=id(7)
        val input=Json.parseToJsonElement("""{"pestCases":[{"id":"$c","foundOnPlantIds":["$a"]}],"plants":[{"id":"$a","nickname":"One"},{"id":"$b","nickname":"Two","placeId":"$place"}],"places":[{"id":"$place","name":"Shelf"}],"pestTreatments":[{"id":"$tr","caseId":"$c","occurredOn":"2026-02-01","what":"Past","daysBeforeEating":7}],"treatmentRecipes":[{"id":"$recipe","name":"Formula","method":" Method ","daysBeforeEating":3}]}""").jsonObject
        val memory=TodayStore(input);val ctx=WriteContext(memory.space,Instant.parse("2026-02-02T12:00:00Z"),TimeZone.UTC,null) { id(8) }
        val store=object:RecordStore by memory {
            override suspend fun find(key: RecordKey): RawRecord? = input[key.kind]?.jsonArray?.map { RawRecord.read(memory.space,key.kind,it.toString()) }?.firstOrNull { it.key==key }
        }
        val page=assertNotNull(TreatmentChecklistLoader(store,ctx).load(c,null,LocalDate(2026,2,2),"en",CollectionRole.Editor))
        assertTrue(page.round);assertEquals(listOf(null,"Shelf"),page.groups.map { it.name });assertEquals(0 to 2,page.progress)
        assertTrue(page.groups.first().foundOn);assertEquals("Past",page.entry.typedWhat);assertNull(page.entry.original)
        val chosen=page.entry.useRecipe(page.recipes.single());assertEquals("Method",chosen.fields.getValue("method").jsonPrimitive.content)
        assertEquals(3,chosen.useRecipe(null,"Other").fields.getValue("daysBeforeEating").jsonPrimitive.int)
        assertNull(chosen.note(" note ").write(ctx,CollectionRole.Editor,false))
        val ticked=chosen.withTicks(listOf(a))
        assertFails { ticked.write(ctx,CollectionRole.Helper,true) }
        val created=assertIs<RecordWrite.New>(ticked.write(ctx,CollectionRole.Editor,true))
        assertEquals(id(8),created.record.key.id);assertEquals(listOf(a),created.record.data.getValue("treatedPlantIds").ss())
    }

    @Test fun anOlderTreatmentAndTodaysRoundUseTheCoreExamples() = runTest {
        val examples = cases.filter { "scenario" in it.getValue("input").jsonObject }
        assertEquals(6,examples.size)
        for (c in examples) {
            val i=c.getValue("input").jsonObject
            val collection=buildJsonObject {
                for (k in listOf("pestTreatments","treatmentRecipes","plants","places")) put(k,i.getValue(k))
                put("pestCases",JsonArray(listOf(i.getValue("pestCase"))))
            }
            val memory=TodayStore(collection)
            val store=object:RecordStore by memory {
                override suspend fun find(key: RecordKey) = collection[key.kind]?.jsonArray?.map { RawRecord.read(memory.space,key.kind,it.toString()) }?.firstOrNull { it.key==key }
            }
            val ctx=WriteContext(memory.space,Instant.parse("2026-11-01T12:00:00Z"),TimeZone.UTC,null) { id(97) }
            val p=TreatmentChecklistLoader(store,ctx).load(i.getValue("caseId").jsonPrimitive.content,i.getValue("target").jsonPrimitive.contentOrNull,LocalDate.parse(i.getValue("day").jsonPrimitive.content),"en",CollectionRole.Helper)
            val expected=c.getValue("expected")
            if (expected==JsonNull) { assertNull(p); continue }
            val e=expected.jsonObject
            val page=assertNotNull(p); val entry=page.entry
            assertFalse(page.canEdit);assertFalse(page.showWhatInput);assertTrue(page.groups.none(page::showGroupButton))
            assertEquals(e.getValue("persisted").jsonPrimitive.boolean,entry.original!=null)
            for (k in listOf("recipeId","what","notes","planStepId","planRound","daysBeforeEating")) assertEquals(e[k],entry.fields[k],i["scenario"].toString()+":"+k)
            assertEquals(e["ticks"],entry.fields["treatedPlantIds"])
            assertEquals(e.getValue("groups").jsonArray.map { it.ss() },page.groups.map { g->g.rows.map { it.id } })
            assertEquals(e.getValue("ticked").jsonPrimitive.int to e.getValue("total").jsonPrimitive.int,page.progress)
        }
    }

    @Test fun oldStepsReceiveAnIdOnlyWhenTheFieldIsAbsent() = runTest {
        val examples = cases.filter { "planWire" in it.getValue("input").jsonObject }
        assertEquals(5, examples.size)
        for (c in examples) {
            val i = c.getValue("input").jsonObject
            val expected = c.getValue("expected").jsonObject
            val plan = Json.parseToJsonElement(i.getValue("planWire").jsonPrimitive.content).jsonObject
            val pest = Json.parseToJsonElement(i.getValue("caseWire").jsonPrimitive.content).jsonObject
            val memory = TodayStore(buildJsonObject {
                put("treatmentPlans", JsonArray(listOf(plan)))
                put("pestCases", JsonArray(listOf(pest)))
            })
            val ctx = WriteContext(memory.space, Instant.parse("2026-11-01T12:00:00Z"), TimeZone.UTC, null) { id(97) }
            val store = object : RecordStore by memory {
                override suspend fun find(key: RecordKey) = memory.list(memory.space,key.kind).firstOrNull { it.key == key }
            }
            val expectedPlan = expected.getValue("plan").jsonObject
            val expectedChecklist = expected.getValue("checklist").jsonObject
            val description = c.getValue("name").jsonPrimitive.content
            if (!expectedPlan.getValue("readable").jsonPrimitive.boolean) {
                assertFailsWith<IllegalArgumentException>(description) { TreatmentPlanLoader(store,memory.space).load(CollectionRole.Editor,"en") }
            } else {
                val entry = TreatmentPlanLoader(store,memory.space).load(CollectionRole.Editor,"en").plans.single()
                val draft = entry.draft
                val ids = draft.steps.map { it.id }
                assertEquals(expectedPlan.getValue("count").jsonPrimitive.int,ids.size,description)
                assertEquals(expectedPlan.getValue("distinct").jsonPrimitive.boolean,ids.distinct().size == ids.size,description)
                assertTrue(ids.all { app.stikling.core.sync.guid(it) == it })
                assertEquals(expectedPlan.getValue("nonEmpty").jsonPrimitive.boolean,ids.none { it == "00000000-0000-0000-0000-000000000000" },description)
                val supplied = expectedPlan["supplied"]
                if (supplied != null && supplied != JsonNull) assertEquals(supplied.ss(),ids,description)
                else {
                    // Even saving an otherwise unchanged legacy form must persist the generated ids,
                    // without changing the opened snapshot, its unknown fields or the existing write rules.
                    val w = assertIs<RecordWrite.Edit>(draft.save(ctx,CollectionRole.Editor,entry.raw))
                    val stored = entry.raw.edit(w.edits).data
                    assertEquals(JsonPrimitive(42),stored["futurePlan"])
                    assertEquals(JsonPrimitive(true),stored.getValue("steps").jsonArray.first().jsonObject["futureStep"])
                    assertEquals(ids,TreatmentPlanDraft.read(stored).steps.map { it.id })
                    assertEquals(plan,entry.raw.data)
                    assertEquals(ids.reversed(),draft.move(0,1).steps.map { it.id })
                }
            }
            // Each page gets one read per store. Opening the checklist starts a separate load.
            memory.reads.clear()
            val load: suspend () -> TreatmentChecklistPage? = {
                TreatmentChecklistLoader(store,ctx).load(pest.getValue("id").jsonPrimitive.content,null,
                    LocalDate.parse(i.getValue("day").jsonPrimitive.content),"en",CollectionRole.Editor)
            }
            if (!expectedChecklist.getValue("readable").jsonPrimitive.boolean) {
                assertFailsWith<IllegalArgumentException>(description) { load() }
            } else {
                val page = assertNotNull(load(),description)
                assertEquals(expectedChecklist.getValue("count").jsonPrimitive.int,page.totalSteps,description)
                val stepId = assertNotNull(page.step,description).id
                assertEquals(stepId,page.entry.fields.getValue("planStepId").jsonPrimitive.content)
                assertEquals(expectedChecklist.getValue("nonEmpty").jsonPrimitive.boolean,
                    stepId != "00000000-0000-0000-0000-000000000000",description)
                val supplied = expectedChecklist["supplied"]
                if (supplied != null && supplied != JsonNull) assertEquals(supplied.ss().first(),stepId,description)
            }
        }
    }

    @Test fun integerInputsFollowTheFormAndWireReadersSeparately() {
        val form = cases.filter { "formNumber" in it.getValue("input").jsonObject }
        val wire = cases.filter { "repeatWire" in it.getValue("input").jsonObject }
        assertEquals(15,form.size)
        assertEquals(17,wire.size)
        val draft = TreatmentPlanDraft.start(id(1)).addStep(id(2)).repeat(true).repeatDays("4")
        for (c in form) {
            val input = c.getValue("input").jsonObject.getValue("formNumber").jsonPrimitive.contentOrNull
            val e = c.getValue("expected").jsonObject
            val name = c.getValue("name").jsonPrimitive.content
            assertEquals(e.getValue("repeat").jsonPrimitive.int,draft.repeatDays(input).repeatAfterDays,name)
            assertEquals(e.getValue("step").jsonPrimitive.int,draft.steps.last().days(input).daysAfter,name)
        }
        for (c in wire) {
            val i = c.getValue("input").jsonObject
            val e = c.getValue("expected").jsonObject
            val name = c.getValue("name").jsonPrimitive.content
            for ((field,reader) in listOf<Pair<String,(TreatmentPlanDraft)->Int?>>("repeat" to { it.repeatAfterDays },"step" to { it.steps.single().daysAfter })) {
                val raw = i.getValue(if (field == "repeat") "repeatWire" else "dayWire").jsonPrimitive.content
                val expected = e.getValue(field).jsonObject
                val data = Json.parseToJsonElement(raw).jsonObject
                if (expected.getValue("readable").jsonPrimitive.boolean) {
                    assertEquals(expected.getValue("value").jsonPrimitive.intOrNull,reader(TreatmentPlanDraft.read(data)),name)
                } else assertFailsWith<IllegalArgumentException>(name) { TreatmentPlanDraft.read(data) }
            }
        }
    }

}
