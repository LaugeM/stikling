package app.stikling.catalogue

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import app.stikling.R
import app.stikling.CatalogueDestination
import app.stikling.core.settings.DateStyle
import app.stikling.core.storage.RawRecord
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk=[34],qualifiers="en-rGB-w412dp-h907dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class GardenCorrectionsTest : GardenUiHarness() {
    private val id = "22222222-2222-4222-a222-222222222222"
    private val other = "33333333-3333-4333-a333-333333333333"
    private fun records(kind: String) = runBlocking { app.records.open().list(space,kind) }
    private fun click(label: String) {
        rule.onNode(hasClickAction() and hasText(label)).performScrollTo().performClick()
    }
    private fun enter(label: String, text: String) {
        val field = hasSetTextAction() and hasText(label)
        rule.waitUntil(15000) { rule.onAllNodes(field).fetchSemanticsNodes().size == 1 }
        rule.onNode(field).performScrollTo().performTextReplacement(text)
    }
    private fun announced(label: String) {
        waitFor(label)
        rule.onNodeWithText(label).assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion,LiveRegionMode.Polite))
    }
    private fun namedRemove(label: String) = rule.onNode(hasClickAction() and hasContentDescription(label))

    @Test fun savingAnInUseMixAsNewKeepsItsExtensionsAndDoesNotTouchTheOriginal() {
        add("soilMixes","Synthetic original", ""","future":{"fields":[1,2]},"unit":"Parts","ingredients":[{"name":"Bark","amount":1,"futureRow":3,"per":"007,50"}]""")
        add("plants","Synthetic plant", ""","soilMixId":"$id" """)
        val original = records("soilMixes").single()
        show { SoilScreen(it,{}) }; waitFor("Synthetic original"); click("Edit")
        enter("Name","Synthetic copy")
        namedRemove("Remove Bark").performScrollTo().assertIsDisplayed()
        click("Save as a new mix")
        rule.waitUntil(15000) { records("soilMixes").size == 2 }
        val copy = records("soilMixes").single { it.key != original.key }.data
        assertEquals(original.data, records("soilMixes").single { it.key == original.key }.data)
        assertTrue(copy.txt("name").startsWith("Synthetic copy ("))
        assertEquals(original.data["future"],copy["future"])
        assertEquals("3",copy.rows("ingredients").single().txt("futureRow"))
        assertEquals(JsonPrimitive("007,50"),copy.rows("ingredients").single()["per"])
        assertNotEquals(original.data.txt("createdAt"),copy.txt("createdAt"))
        assertNotEquals(original.data.txt("updatedAt"),copy.txt("updatedAt"))
    }

    @Test fun soilListsActiveAndRetiredMixesUnderTheirOwnHeadingsWithTheRetiredDay() {
        add("soilMixes","Synthetic active")
        val retired = RawRecord.read(space,"soilMixes","""{"id":"$other","name":"Synthetic retired","retiredOn":"2026-03-14"}""")
        runBlocking { app.records.open().saveLocal(listOf(retired)) }
        show { SoilScreen(it,{}) }; waitFor("Synthetic active")
        val heading = SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading)
        rule.onNode(hasText("Your mixes") and heading).assertExists()
        rule.onNode(hasText("No longer mixed") and heading).assertExists()
        rule.onNodeWithText("Last mixed 14 Mar 2026").performScrollTo().assertIsDisplayed()
    }

    @Test fun soilBatchDayIsPickedInTheCalendarAndTheSavedMixingCanBeIdentifiedByItsDay() {
        add("soilMixes","Synthetic bark", ""","ingredients":[{"name":"Bark"}]""")
        show { SoilScreen(it,{}) }; waitFor("Synthetic bark"); click("Mix a batch")
        enter("Volume","0.25")
        rule.onNode(hasSetTextAction() and hasText("Mixed on")).assertDoesNotExist()
        fun pick(day: LocalDate) {
            click("Mixed on")
            rule.onNodeWithContentDescription("Switch to text input mode").performClick()
            rule.onNode(hasSetTextAction() and hasAnyAncestor(isDialog()) and !hasText("Volume"))
                .performTextReplacement(day.format(DateTimeFormatter.ofPattern("ddMMyyyy")))
            rule.onNodeWithText("Choose date").performClick()
        }
        val today = LocalDate.now()
        pick(today.plusDays(2))
        rule.onNode(hasText("Mixed on") and hasClickAction())
            .assertTextContains(dayText(today.toString(),"en",DateStyle.DayFirst))
        val picked = today.minusDays(3)
        pick(picked)
        click("Save the batch")
        val stamp = dayText(picked.toString(),"en",DateStyle.DayFirst)
        val line = "$stamp · 250 ml"
        waitFor(line); click(line)
        namedRemove("Remove, $stamp").performScrollTo().assertIsDisplayed()
        assertEquals(picked.toString(),records("batchMixings").single().data.txt("mixedOn"))
    }

    @Test fun feedEditorUsesCurrentNameAndFixedDoseUnitButStillLetsMeChangeTheWater() {
        add("products","New product", ""","unit":"Millilitres" """)
        add("feeds","Synthetic feed", ""","products":[{"productId":"$id","name":"Old product","amount":2,"unit":"Millilitres","per":1}]""")
        show { FeedsScreen(it,{},{}) }; waitFor("Synthetic feed")
        rule.onNodeWithText("New product · 2 ml/L").assertExists()
        click("Edit"); waitFor("Edit feed")
        rule.onNodeWithText("New product").performScrollTo().assertIsDisplayed()
        namedRemove("Remove New product").assertExists()
        rule.onNode(hasClickAction() and hasText("g")).assertDoesNotExist()
        rule.onNode(hasClickAction() and hasText("drops")).assertDoesNotExist()
        enter("Dose","3"); enter("How much water the dose is for","250"); click("ml")
        click("Save changes"); waitFor("New product · 3 ml per 250 ml")
        val dose=records("feeds").single().data.rows("products").single()
        assertEquals("Millilitres",dose.txt("unit")); assertEquals("Millilitres",dose.txt("perUnit"))
    }

    @Test fun changedFeedCanBeReviewedWithoutRetypingWaterAndSavingAnnouncesTheCanIncludingInStockCheck() {
        add("products","Synthetic A")
        add("supplies","Synthetic stock", ""","productId":"$id","unit":"Millilitres","kind":"Mixing" """)
        fun feed(rate: Int) = add("feeds","Synthetic feed", ""","products":[{"productId":"$id","name":"Synthetic A","amount":$rate,"unit":"Millilitres"}]""")
        feed(2)
        var revision by mutableLongStateOf(1L)
        show { FeedsScreen(it.copy(revision=revision),{},{}) }; waitFor("Synthetic feed"); click("Mix a batch")
        enter("Water","250"); click("ml"); feed(4); rule.runOnUiThread { revision++ }
        waitFor("Review updated mix")
        rule.onNode(hasClickAction() and hasText("Save")).assertIsNotEnabled()
        assertTrue(records("feedMixings").isEmpty())
        click("Review updated mix")
        rule.onNode(hasSetTextAction() and hasText("250")).assertExists()
        waitFor("Synthetic A · 1 ml"); click("Save")
        waitFor("Take it off the stock?")
        announced("Saved a can of Synthetic feed with 250 ml of water.")
        click("Leave the stock as it is")
        val saved=records("feedMixings").single().data
        assertEquals("0.25",saved.txt("litres")); assertEquals("4",saved.rows("doses").single().txt("amount"))
        assertTrue(records("supplyEntries").isEmpty())
        val day=dayText(saved.txt("mixedOn"),"en",DateStyle.DayFirst)
        waitFor("Last mixed $day"); click("Last mixed $day")
        rule.onNodeWithText("$day · 250 ml").assertExists()
        namedRemove("Remove, $day").assertExists()
    }

    @Test fun aRemovalThatWinsTheSaveLockLetsMeUseTheSameSizeForAnotherRecipe() {
        add("treatmentRecipes","Original recipe", ""","keepsMonths":2""")
        show { RecipesScreen(it,back={}) }; waitFor("Original recipe"); click("Mix a batch")
        enter("Bottle","375"); click("ml")
        // Keep the displayed revision unchanged: the write must discover the removal itself.
        val removed = records("treatmentRecipes").single().data.with("deletedAt",JsonPrimitive("2026-03-14T12:00:00Z"))
        val replacement = RawRecord.read(space,"treatmentRecipes","""{"id":"$other","name":"Another recipe","keepsMonths":1}""")
        runBlocking { app.records.open().saveLocal(listOf(RawRecord.read(space,"treatmentRecipes",removed.toString()),replacement)) }
        click("Mixed a bottle"); waitFor("Choose another mix")
        assertTrue(records("feedMixings").isEmpty())
        click("Choose another mix"); waitFor("Another recipe"); click("Mix a batch")
        rule.onNode(hasSetTextAction() and hasText("375")).assertExists()
        waitFor("Then fill up to 375 ml.")
        click("Mixed a bottle")
        announced("Saved a 375 ml bottle of Another recipe.")
        assertEquals(other,records("feedMixings").single().data.txt("recipeId"))
    }

    @Test fun aRecipeCanStillChooseItsUnitAndSavingABottleIsAnnounced() {
        add("treatmentRecipes","Synthetic recipe", ""","ingredients":[{"name":"Soap","amount":1,"unit":"Drops"}]""")
        show { RecipesScreen(it,back={}) }; waitFor("Synthetic recipe"); click("Edit")
        waitFor("Edit recipe")
        namedRemove("Remove Soap").assertExists()
        rule.onNode(hasClickAction() and hasText("g")).assertExists()
        click("Cancel"); click("Mix a batch"); enter("Bottle","1.5"); click("Mixed a bottle")
        announced("Saved a 1.5 L bottle of Synthetic recipe.")
        assertEquals("1.5",records("feedMixings").single().data.txt("litres"))
    }

    @Test @Config(sdk=[34],qualifiers="da-rDK-w412dp-h907dp")
    fun danishFeedCardShowsCompactRatesLocaleDecimalsAndAnExplicitMissingDose() {
        add("feeds","Blanding", ""","products":[{"name":"A","amount":2.5},{"name":"B","amount":1.5,"unit":"Grams","per":2.5},{"name":"C","amount":null}]""")
        add("feedMixings","Portion", ""","feedId":"$id","feedName":"Blanding","mixedOn":"2026-03-14","litres":1.75""")
        show { FeedsScreen(it,{},{}) }; waitFor("Blanding")
        rule.onNodeWithText("A · 2,5 ml/L").assertExists()
        rule.onNodeWithText("B · 1,5 g pr. 2,5 L").assertExists()
        rule.onNodeWithText("C · ingen dosis").assertExists()
        val day=dayText("2026-03-14","da",DateStyle.DayFirst)
        click(app.getString(R.string.feeds_can_last_mixed,day))
        rule.onNodeWithText("$day · 1,75 L").assertExists()
        namedRemove("Fjern, $day").assertExists()
    }

    @Test fun anOpenStockCheckDoesNotReplaceAnAmountAlreadyRecordedForTheCan() {
        add("products","Test product")
        add("supplies","Test stock", ""","productId":"$id","unit":"Millilitres" """)
        add("feeds","Test feed", ""","products":[{"productId":"$id","name":"Test product","amount":2}]""")
        show { FeedsScreen(it,{},{}) }; waitFor("Test feed"); click("Mix a batch")
        enter("Water","1"); click("Save"); waitFor("Take it off the stock?")
        val can = records("feedMixings").single()
        val stock = RawRecord.read(space,"supplyEntries","""{"id":"$other","usedForId":"${can.key.id}","supplyId":"$id","kind":"Used","amount":1.25}""")
        runBlocking { app.records.open().saveLocal(listOf(stock)) }
        click("Take off the stock")
        waitFor(app.getString(R.string.garden_stock_recorded))
        assertEquals(listOf(stock),records("supplyEntries"))
        assertEquals(listOf(can),records("feedMixings"))
    }

    @Test fun aDeletedBatchCannotBeChargedThroughItsStillOpenCheckSheet() {
        add("supplies","Bark", ""","unit":"Litres" """)
        add("soilMixes","Test potting mix", ""","unit":"Parts","ingredients":[{"name":"Bark","amount":1,"supplyId":"$id"}]""")
        show { SoilScreen(it,{}) }; waitFor("Test potting mix"); click("Mix a batch")
        enter("Volume","0,75"); click("Save the batch"); waitFor("Take it off the stock?")
        val batch = records("soilBatches").single()
        val removed = batch.data.with("deletedAt",JsonPrimitive("2026-12-03T10:00:00Z"))
        runBlocking { app.records.open().saveLocal(listOf(RawRecord.read(space,"soilBatches",removed.toString()))) }
        click("Take off the stock"); waitFor(app.getString(R.string.garden_gone))
        assertTrue(records("supplyEntries").isEmpty())
        assertEquals("0.75",records("batchMixings").single().data.txt("litres"))
    }

    @Test fun anUnreadableDoseShowsRetryAndAnEmptyLegacyIngredientDoesNotBlockSavingTheMethod() {
        add("treatmentRecipes","Test recipe", ""","ingredients":[{"name":"A","amount":{}}]""")
        show { RecipesScreen(it,back={}) }
        waitFor(app.getString(R.string.problems_app_read_failed))
        add("treatmentRecipes","Test recipe", ""","ingredients":[null,{"name":null},{"name":"A","amount":0.75,"future":17}]""")
        click(app.getString(R.string.plants_retry))
        waitFor("Test recipe"); click("Edit")
        enter(app.getString(R.string.feeds_recipes_how_to_use),"Updated")
        click("Save changes")
        rule.waitUntil(15000) { records("treatmentRecipes").single().data.txt("method") == "Updated" }
        assertEquals("17",records("treatmentRecipes").single().data.rows("ingredients").single().txt("future"))
    }

    @Test fun visitingProductsAndReturningToTheFeedDraftKeepsTheCommaDoseAndTheDeletedProductsName() {
        add("products","Test bottle")
        var revision by mutableLongStateOf(1)
        show { CatalogueDestination.Feeds.Open(it.copy(revision=revision),R.string.more,null,{}) }
        waitFor("No feeds yet."); click("+ Add a feed")
        enter("Name","Test draft"); click("Test bottle"); enter("Dose","7,5")
        val link = hasClickAction() and hasText(app.getString(R.string.feeds_products_link))
        rule.onAllNodes(link).onLast().performScrollTo().performClick()
        waitFor(app.getString(R.string.feeds_products_intro))
        val product = records("products").single()
        val gone = product.data.with("deletedAt",JsonPrimitive("2026-12-03T10:00:00Z"))
        runBlocking { app.records.open().saveLocal(listOf(RawRecord.read(space,"products",gone.toString()))) }
        rule.runOnUiThread { revision++ }
        click(app.getString(R.string.feeds_feeds_title))
        waitFor("Test draft")
        rule.onNode(hasSetTextAction() and hasText("7,5")).assertExists()
        namedRemove("Remove Test bottle").assertExists()
        rule.onAllNodes(hasText(app.getString(R.string.feeds_feeds_submit_add)) and hasClickAction()).onLast().performScrollTo().performClick()
        rule.waitUntil(15000) { records("feeds").size == 1 }
        val saved = records("feeds").single().data.rows("products").single()
        assertEquals(id,saved.txt("productId")); assertEquals("Test bottle",saved.txt("name"))
        assertEquals("7.5",saved.txt("amount"))
    }

    @Test fun deleteFromTheExpandedBatchMustNotRemoveATopUpThatArrivesInsideTheConfirmation() {
        add("soilMixes","Test mix", ""","ingredients":[{"name":"Bark"}]""")
        add("soilBatches","Batch", ""","soilMixId":"$id","mixedOn":"2026-03-14" """)
        add("batchMixings","First", ""","batchId":"$id","mixedOn":"2026-03-14","litres":1""")
        val day = dayText("2026-03-14","en",DateStyle.DayFirst)
        show { SoilScreen(it,{}) }; waitFor("Test mix"); click("$day · 1 L")
        val delete = hasClickAction() and hasText(app.getString(R.string.ci_delete))
        // In the expanded card the batch's Delete precedes the mixture's Delete.
        rule.onAllNodes(delete).onFirst().performScrollTo().performClick()
        waitFor(app.getString(R.string.soil_mixes_batch_delete_confirm,day))
        val added = RawRecord.read(space,"batchMixings","""{"id":"$other","batchId":"$id","mixedOn":"2026-03-15","litres":1.5}""")
        runBlocking { app.records.open().saveLocal(listOf(added)) }
        rule.onAllNodes(delete).onLast().performScrollTo().performClick()
        waitFor(app.getString(R.string.garden_changed))
        assertEquals(2,records("batchMixings").count { it.data.txt("deletedAt").isEmpty() })
        assertTrue(records("soilBatches").single().data.txt("deletedAt").isEmpty())
        click(app.getString(R.string.cancel))
        waitFor("$day · 2.5 L")
    }
    @Test fun anExistingFeedKeepsTheDisplayedNameWhenItsProductDisappearsDuringEditing() {
        add("products","Label at opening")
        add("feeds","Existing feed", ""","products":[{"productId":"$id","name":"Earlier label","amount":2,"extra":42}]""")
        var revision by mutableLongStateOf(1)
        show { FeedsScreen(it.copy(revision=revision),{},{}) }
        waitFor("Existing feed"); click("Edit")
        namedRemove("Remove Label at opening").assertExists()
        enter(app.getString(R.string.plant_page_notes),"Only edit")
        val p = records("products").single()
        val gone = p.data.with("deletedAt",JsonPrimitive("2026-12-03T10:00:00Z"))
        runBlocking { app.records.open().saveLocal(listOf(RawRecord.read(space,"products",gone.toString()))) }
        rule.runOnUiThread { revision++ }
        click("Save changes")
        rule.waitUntil(15000) { records("feeds").single().data.txt("notes") == "Only edit" }
        val saved = records("feeds").single().data.rows("products").single()
        assertEquals("Label at opening",saved.txt("name")); assertEquals("2",saved.txt("amount"))
        assertEquals(id,saved.txt("productId")); assertEquals(JsonPrimitive(42),saved["extra"])
    }

}
