package app.stikling.core.problems

import app.stikling.core.storage.*
import app.stikling.core.sync.CollectionRole
import app.stikling.core.today.*
import kotlinx.coroutines.test.runTest
import kotlinx.datetime.TimeZone
import kotlinx.serialization.json.*
import kotlin.test.*
import kotlin.time.Instant

/** Synthetic stored rows through the page loader, not a reconstruction of its JSON rules. */
class TreatmentStoredListsTest {
    private val plan = "abcd0000-0000-0000-0000-000000000001"
    private val other = "abcd0000-0000-0000-0000-000000000002"
    private val step = "abcd0000-0000-0000-0000-000000000003"
    private fun store(rows: String) = TodayStore(Json.parseToJsonElement(rows).jsonObject)
    private fun ctx(store: TodayStore) = WriteContext(store.space, Instant.parse("2026-12-29T11:00:00Z"),
        TimeZone.UTC, null) { step }

    @Test fun anOlderPlanWithNullStepsDoesNotHideTheCatalogueAndCanBeRepaired() = runTest {
        val db = store("""{"treatmentPlans":[{"id":"$plan","name":"First","Steps":null,"future":7},{"id":"$other","name":"Second"}]}""")
        val page = TreatmentPlanLoader(db, db.space).load(CollectionRole.Editor, "da")
        assertEquals(listOf("First", "Second"), page.plans.map { it.draft.name })
        val first = page.plans.first()
        assertTrue(first.draft.steps.isEmpty())
        val edited = first.draft.copy(steps = listOf(TreatmentStep(step, 0, "Inspect", null, null)))
        val write = assertIs<RecordWrite.Edit>(edited.save(ctx(db), CollectionRole.Editor, first.raw))
        val saved = first.raw.editToSave(write.edits)
        assertEquals("Inspect", TreatmentPlanDraft.read(saved.data).steps.single().what)
        assertEquals(JsonPrimitive(7), saved.data["future"])
    }

    @Test fun aNullSlotInPlanStepsDoesNotDiscardTheOtherStepsOrTheirExtensions() = runTest {
        val db = store("""{"treatmentPlans":[{"id":"$plan","name":"First","steps":[null,{"id":"$step","what":"Inspect","later":5},null]}]}""")
        val entry = TreatmentPlanLoader(db, db.space).load(CollectionRole.Editor, "en").plans.single()
        val loaded = entry.draft.steps.single()
        val changed = entry.draft.copy(steps = listOf(loaded.copy(what = "Check")))
        val write = assertIs<RecordWrite.Edit>(changed.save(ctx(db), CollectionRole.Editor, entry.raw))
        val saved = TreatmentPlanDraft.read(entry.raw.editToSave(write.edits).data).steps.single()
        assertEquals("Check", saved.what)
        assertEquals(step, saved.id)
        assertEquals(JsonPrimitive(5), saved.original["later"])
    }

    @Test fun nullRecipeIngredientsDoNotHidePlansAndOnlyAbsentIngredientsAreSkipped() = runTest {
        val db = store("""{"treatmentPlans":[{"id":"$plan","name":"Inspect"}],"treatmentRecipes":[{"id":"$plan","name":"Alpha","ingredients":null},{"id":"$other","name":"Beta","ingredients":[null,{"name":"Sample","future":7},null]}]}""")
        val page = TreatmentPlanLoader(db, db.space).load(CollectionRole.Viewer, "en")
        assertEquals("Inspect", page.plans.single().draft.name)
        assertTrue(page.recipes[0].ingredients.isEmpty())
        val ingredient = page.recipes[1].ingredients.single()
        assertEquals(JsonPrimitive("Sample"), ingredient["name"])
        assertEquals(JsonPrimitive(7), ingredient["future"])
    }

    @Test fun malformedNonNullStepsAreNotSilentlyDropped() {
        for (wire in listOf("""{"steps":[3]}""", """{"steps":"no"}"""))
            assertFails { TreatmentPlanDraft.read(Json.parseToJsonElement(wire).jsonObject) }
    }
}
