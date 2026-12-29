package app.stikling.tags

import android.os.Parcel
import androidx.activity.compose.setContent
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.LocalSaveableStateRegistry
import androidx.compose.runtime.saveable.SaveableStateRegistry
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isRoot
import androidx.compose.ui.test.isToggleable
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.unit.dp
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import app.stikling.CollectionView
import app.stikling.MainActivity
import app.stikling.RecordsPage
import app.stikling.StiklingApplication
import app.stikling.StiklingTheme
import app.stikling.core.storage.MainSpaces
import app.stikling.core.storage.RawRecord
import app.stikling.core.storage.RecordStore
import app.stikling.storage.contract.MemoryRecordStore
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RuntimeEnvironment
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "en-rGB-w412dp-h907dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class TagsScreenTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()
    private val app get() = ui.activity.application as StiklingApplication
    private val active get() = runBlocking { app.sync.active() }
    private val memory = MemoryRecordStore()
    private val writes = AtomicInteger()
    private var gate: CompletableDeferred<Unit>? = null
    private var fails = false
    private var failOpen = false
    private val store = object : RecordStore by memory {
        override suspend fun saveLocal(records: List<RawRecord>) {
            writes.incrementAndGet()
            gate?.await()
            if (fails) error("synthetic refusal")
            memory.saveLocal(records)
        }
    }
    private fun vm() = TagsViewModel(app).also { m ->
        m.openStore = { if (failOpen) error("synthetic opening failure"); store }
    }
    private fun show(vararg rows: RawRecord) {
        runBlocking { memory.saveLocal(rows.toList()) }
        val model = vm()
        val owner = active
        ui.activityRule.scenario.onActivity { a -> a.setContent {
            StiklingTheme { RecordsPage(owner) { TagsScreen(CollectionView(owner.space),owner,{},model) } }
        } }
        ui.waitUntil(20_000) { pump(); model.data(owner) != null || model.failed(owner) }
        ui.waitForIdle()
    }
    // Reading semantics services the paused Robolectric main looper while a coroutine loads records.
    private fun pump() { ui.onAllNodes(isRoot()).fetchSemanticsNodes() }
    private fun waitFor(text: String) = ui.waitUntil(20_000) {
        ui.onAllNodesWithText(text, substring = false).fetchSemanticsNodes().isNotEmpty()
    }
    private fun click(text: String) = ui.onNodeWithText(text).performScrollTo().performClick()
    private fun type(value: String) = ui.onNode(hasSetTextAction() and hasText("Tag")).performScrollTo().performTextReplacement(value)
    @After fun close() = runBlocking { app.records.close() }

    @Test fun moreLeadsToEmptyTagsAndBack() {
        ui.onNodeWithText("More").performClick()
        waitFor("Tags")
        click("Tags")
        waitFor("No tags yet.")
        ui.onNode(hasText("More") and SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button)).performClick()
        waitFor("Rooms")
    }

    @Test fun rotatingTheRealRouteKeepsTheNameAndPlantChoice() {
        runBlocking { app.records.open().saveLocal(listOf(tagPlant(6))) }
        app.collectionView.value = CollectionView(MainSpaces.collection, System.nanoTime())
        ui.onNodeWithText("More").performClick(); waitFor("Tags"); click("Tags")
        waitFor("New tag"); click("New tag"); type("Window"); click("Plant 6")
        ui.activityRule.scenario.recreate()
        waitFor("Plant 6")
        ui.onNodeWithText("Plant 6").assertIsOn()
        click("Save"); waitFor("Tagged 1 plant.")
        val record = runBlocking { app.records.open().list(MainSpaces.collection, "plants") }.single()
        assertTrue(record.data.getValue("tags").toString().contains("Window"))
    }

    @Test
    @Config(qualifiers = "da-rDK-w740dp-h360dp-land")
    fun aDanishTagCanBeAddedAtDoubleTextSizeInLandscape() {
        RuntimeEnvironment.setFontScale(2f)
        show(tagPlant(1))
        waitFor("Tags")
        val page = ui.onNodeWithTag("tags-page")
        page.performScrollToNode(hasText("Nyt tag")); click("Nyt tag")
        val form = ui.onNodeWithTag("tags-form")
        form.performScrollToNode(hasSetTextAction())
        ui.onNode(hasSetTextAction() and hasText("Tag")).performTextReplacement("Vindue")
        form.performScrollToNode(hasText("Plant 1"))
        ui.onNodeWithText("Plant 1").assertHeightIsAtLeast(48.dp).performClick()
        form.performScrollToNode(hasText("Gem"))
        ui.onNodeWithText("Gem").assertHeightIsAtLeast(48.dp).performClick()
        ui.waitUntil(20_000) { pump(); writes.get() == 1 }
        ui.waitUntil(20_000) { ui.onAllNodesWithText("Gem").fetchSemanticsNodes().isEmpty() }
        page.performScrollToNode(hasText("Vindue"))
        ui.onNodeWithText("Vindue").assertExists()
    }

    @Test fun anOpeningFailureCanBeRetriedWithoutLosingTheOwner() {
        failOpen = true
        show(tagPlant(1, ""","tags":["Existing"]"""))
        waitFor("Your tags couldn’t be read. Try again.")
        failOpen = false
        click("Try again")
        waitFor("Existing")
        ui.onNodeWithText("1 plant").assertExists()
    }

    @Test fun searchKeepsEarlierChoicesAndRenameReflectsTheResultingMerge() {
        show(*(1..11).map { if (it == 2) tagPlant(it, ""","tags":["Existing"]""") else tagPlant(it) }.toTypedArray())
        waitFor("New tag"); click("New tag"); type("Window")
        fun search(text: String) = ui.onNode(hasSetTextAction() and hasText("Search plants")).performScrollTo().performTextReplacement(text)
        search("Plant 11"); ui.onNode(hasText("Plant 11") and isToggleable()).performScrollTo().performClick()
        search("Plant 2"); ui.onNode(hasText("Plant 2") and isToggleable()).performScrollTo().performClick()
        search("Not a plant")
        waitFor("No plant matches that.")
        click("Save"); waitFor("Tagged 2 plants.")
        ui.onNodeWithContentDescription("Rename Window").performScrollTo().performClick()
        ui.onNode(hasSetTextAction() and hasText("New name for Window")).performTextReplacement("Existing")
        click("Save"); waitFor("2 plants now tagged Existing, which you were already using.")
        val changed = runBlocking { memory.list(MainSpaces.collection, "plants") }
        assertEquals(setOf(tagId(2),tagId(11)), changed.filter { it.data["tags"].toString().contains("Existing") }.map { it.key.id }.toSet())
    }

    @Test fun aRenameAtTheEndOfALongListShowsTheReceipt() {
        show(*(1..30).map { tagPlant(it, ""","tags":["Tag $it"]""") }.toTypedArray())
        ui.onNodeWithTag("tags-page").performScrollToNode(hasText("Tag 9"))
        ui.onNodeWithContentDescription("Rename Tag 9").performScrollTo().performClick()
        ui.onNode(hasSetTextAction() and hasText("New name for Tag 9")).performTextReplacement("Window")
        click("Save")
        waitFor("Renamed to Window on 1 plant.")
        ui.onNodeWithText("Renamed to Window on 1 plant.").assertIsDisplayed()
    }

    @Test fun aTagChangedElsewhereAsksBeforeRenaming() {
        show(tagPlant(1, ""","tags":["Old"]"""))
        waitFor("Old")
        ui.onNodeWithContentDescription("Rename Old").performScrollTo().performClick()
        ui.onNode(hasSetTextAction() and hasText("New name for Old")).performTextReplacement("New")
        runBlocking { memory.saveLocal(listOf(tagPlant(2, ""","tags":["Old"]"""))) }
        click("Save")
        waitFor("Rename anyway")
        click("Rename anyway")
        waitFor("New")
    }

    @Test fun failedSaveKeepsTheDraftAndTwoClicksMakeOneRetry() {
        show(tagPlant(1))
        waitFor("New tag"); click("New tag"); type("Rare"); click("Plant 1")
        fails = true
        click("Save")
        waitFor("Couldn't save that. Try again.")
        ui.onNodeWithText("Plant 1").assertIsOn()
        fails = false
        val pause = CompletableDeferred<Unit>()
        gate = pause
        val button = ui.onNodeWithText("Save").performScrollTo()
        button.performClick(); button.performClick()
        ui.waitUntil(20_000) { pump(); writes.get() >= 2 }
        assertEquals(2, writes.get())
        pause.complete(Unit)
        waitFor("Tagged 1 plant.")
        assertEquals(1, runBlocking { memory.list(MainSpaces.collection,"timeline") }.size)
    }

    @Test fun restoredSelectionAndNameCanBeDiscardedOrRetriedWithoutDuplicates() {
        runBlocking { memory.saveLocal(listOf(tagPlant(1))) }
        val owner = active
        var model = vm()
        var registry = SaveableStateRegistry(null) { true }
        val mounted = mutableStateOf(true)
        ui.activityRule.scenario.onActivity { a -> a.setContent {
            StiklingTheme { if (mounted.value) {
                CompositionLocalProvider(LocalSaveableStateRegistry provides registry) {
                    RecordsPage(owner) { TagsScreen(CollectionView(owner.space),owner,{},model) }
                }
            } }
        } }
        waitFor("New tag"); click("New tag"); type("Rare"); click("Plant 1")
        val before = ui.runOnIdle {
            // A snapshot on disk has no live references to mutable Compose states.
            val parcel = Parcel.obtain()
            try {
                parcel.writeMap(registry.performSave())
                parcel.setDataPosition(0)
                @Suppress("DEPRECATION", "UNCHECKED_CAST")
                (parcel.readHashMap(ui.activity.classLoader) as Map<String, List<Any?>>)
            } finally { parcel.recycle() }
        }
        click("Cancel"); waitFor("Leave without saving?"); ui.onNodeWithText("Keep editing").performClick()
        click("Save"); waitFor("Tagged 1 plant.")
        // Android kept the old navigation state, but the write has already reached local storage.
        // Recreate both the model and the registry as in a fresh process, not just a recomposition.
        ui.runOnIdle { mounted.value = false }
        ui.waitForIdle()
        ui.runOnIdle {
            registry = SaveableStateRegistry(before) { true }
            model = vm()
            mounted.value = true
        }
        waitFor("Plant 1")
        ui.onNodeWithText("Plant 1").assertIsOn()
        click("Save"); waitFor("1 plant already had Rare.")
        assertEquals(1, writes.get())
    }
}
