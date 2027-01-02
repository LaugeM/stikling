package app.stikling.story

import app.stikling.reachItem

import androidx.activity.compose.setContent
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import app.stikling.ActiveRecords
import app.stikling.CollectionView
import app.stikling.MainActivity
import app.stikling.R
import app.stikling.StiklingApplication
import app.stikling.StiklingTheme
import app.stikling.core.storage.RawRecord
import app.stikling.core.storage.RecordSpace
import app.stikling.core.sync.CollectionRole
import app.stikling.plants.OpenPages
import app.stikling.plants.LocalOpenCross
import app.stikling.pots.PotHelperApplication
import app.stikling.pots.PotRoleApplication
import app.stikling.pots.PotViewerApplication
import app.stikling.collectionSpace
import app.stikling.today.TodayViewer
import app.stikling.RoomsWithPages
import app.stikling.reminders.reminderScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

internal class StoryEditorApplication : PotRoleApplication(CollectionRole.Editor)

/** Use the actual stack, source screens and read-only account, not callbacks that manufacture a successful destination. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "en-rGB-w412dp-h907dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class StoryNavigationTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()
    private val app get() = ui.activity.application as StiklingApplication
    private fun id(n: Int) = "abcdef00-1234-4567-89ab-%012d".format(java.util.Locale.ROOT, n)
    private val child = "Child ?|#"
    private val mother = "Mother fern"

    @After fun close() = runBlocking {
        app.sync.hidden()
        app.account.signOut()
        withTimeout(10_000) { reminderScope.coroutineContext[Job]!!.children.toList().forEach { it.join() } }
        app.records.close()
    }

    private fun seed(role: CollectionRole, childFields: String = "", motherFields: String = ""): ActiveRecords {
        ui.waitUntil(15_000) { app.sync.state.value.active?.role == role }
        val active = requireNotNull(app.sync.state.value.active)
        fun record(kind: String, n: Int, fields: String) = RawRecord.read(active.space, kind,
            """{"id":"${id(n)}","createdAt":"2026-01-02T09:00:00Z",$fields}""")
        runBlocking {
            app.records.open().saveLocal(listOf(
                record("plants", 101, """"nickname":"$child","parentPlantId":"${id(102)}","placeId":"${id(104)}","pricePaid":987654,"leftTo":"Private recipient"""" + childFields),
                record("plants", 102, """"nickname":"$mother"""" + motherFields),
                record("places", 103, """"name":"Windowsill room""""),
                record("places", 104, """"name":"Upper shelf","roomId":"${id(103)}""""),
            ))
        }
        app.collectionView.value = CollectionView(active.space, app.collectionView.value.revision + 1)
        return active
    }

    private fun show(content: @Composable () -> Unit) {
        ui.activityRule.scenario.onActivity { it.setContent { StiklingTheme { content() } } }
    }

    private fun waitFor(matcher: SemanticsMatcher) {
        ui.waitUntil("Shows ${matcher.description}", 15_000) { ui.onAllNodes(matcher).fetchSemanticsNodes().isNotEmpty() }
    }

    private fun click(label: String) {
        val button = hasText(label) and hasClickAction()
        waitFor(button)
        ui.onNode(button).performScrollTo().performClick()
    }

    private fun back() {
        ui.runOnUiThread { ui.activity.onBackPressedDispatcher.onBackPressed() }
        ui.waitForIdle()
    }

    private fun readPlantAs(role: CollectionRole) {
        val active = seed(role)
        val view = CollectionView(active.space, 1)
        var current = emptyList<String>()
        show {
            var stack by rememberSaveable { mutableStateOf(listOf("plant:${id(101)}")) }
            OpenPages(app, view, stack, R.string.plants_back) { stack = it; current = it }
        }
        val menu = hasContentDescription("More about this plant")
        waitFor(menu)
        ui.onNode(menu).performClick()
        waitFor(hasText("Print its story"))
        // These are the two reader actions. An editor's move/edit/delete actions must not leak into this sheet.
        ui.onNodeWithText("Print a label").assertHasClickAction()
        ui.onAllNodesWithText("Move").assertCountEquals(0)
        ui.onAllNodesWithText("Delete").assertCountEquals(0)
        click("Print its story")
        waitFor(hasSetTextAction())
        assertEquals("story:${id(101)}", current.last())
        checkPrivateStoryPaper(app,active.space,id(101))
        ui.onAllNodesWithText("Private recipient", substring = true).assertCountEquals(0)
        ui.onAllNodesWithText("987654", substring = true).assertCountEquals(0)
        click(child)
        waitFor(menu)
        assertEquals(listOf("plant:${id(101)}"), current)

        click("family tree")
        waitFor(hasText("$child's family"))
        assertEquals("family:${id(101)}", current.last())
        click(mother)
        waitFor(hasText("$mother's family"))
        // Even a plant name containing ? | # must not corrupt the back label or be treated as an open form.
        click("$child's family")
        waitFor(hasText("$child's family"))
        assertEquals("family:${id(101)}", current.last())
        back()
        waitFor(menu)
        assertEquals(listOf("plant:${id(101)}"), current)
    }

    @Test @Config(application = PotViewerApplication::class)
    fun propagationCurveReadsTheBatchAndSelectsTheExactEntryNotThePinnedNote() {
        val active = seed(CollectionRole.Viewer)
        fun record(kind: String, n: Int, fields: String) = RawRecord.read(active.space, kind,
            """{"id":"${id(n)}","createdAt":"2026-03-01T10:00:00Z",$fields}""")
        runBlocking {
            app.records.open().saveLocal(buildList {
                add(record("propagations", 201, """"nickname":"Basil batch","type":"Seed","initialCount":1,"startedOn":"2026-03-01","stage":"Rooting""""))
                listOf("First reading", "Middle reading", "Newest note").forEachIndexed { index, note ->
                    val at = "2026-03-0${index + 1}T12:00:00Z"
                    add(record("timeline", 210 + index, """"subjectId":"${id(201)}","subjectType":"Propagation","kind":"Note","occurredAt":"$at","text":"$note""""))
                    add(record("measurements", 220 + index, """"subjectId":"${id(201)}","entryId":"${id(210 + index)}","kind":"Height","value":${12 + index},"measuredAt":"$at""""))
                }
            })
        }
        show {
            var stack by rememberSaveable { mutableStateOf(listOf("propagation:${id(201)}")) }
            OpenPages(app, CollectionView(active.space, 2), stack, R.string.plants_back) { stack = it }
        }
        val point = hasText("13 cm,", substring = true) and hasText("Show it in the history.", substring = true) and hasClickAction()
        waitFor(point)
        ui.onNode(point).performScrollTo().performClick()
        waitFor(isSelected() and hasAnyDescendant(hasText("Middle reading")))
        ui.onAllNodes(isSelected() and hasAnyDescendant(hasText("Newest note"))).assertCountEquals(0)
        ui.mainClock.advanceTimeBy(2_000)
        ui.onAllNodes(isSelected() and hasAnyDescendant(hasText("Middle reading"))).assertCountEquals(0)
    }

    @Test @Config(application = PotViewerApplication::class)
    fun scrollingPastThePlantCurveDoesNotReloadItFromZeroUntilTheRevisionChanges() {
        val active = seed(CollectionRole.Viewer)
        val store = runBlocking { app.records.open() }
        fun record(kind: String, n: Int, fields: String) = RawRecord.read(active.space, kind,
            """{"id":"${id(n)}","createdAt":"2026-03-01T10:00:00Z",$fields}""")
        fun point(n: Int, value: Int) = record("measurements", 400+n,
            """"subjectId":"${id(101)}","entryId":"${id(300+n)}","kind":"Height","value":$value,"measuredAt":"2026-03-0${n}T12:00:00Z"""")
        runBlocking {
            store.saveLocal(buildList {
                for (n in 1..25) {
                    val day = n.toString().padStart(2,'0')
                    add(record("timeline",300+n,""""subjectType":"Plant","subjectId":"${id(101)}","kind":"Note","occurredAt":"2026-03-${day}T12:00:00Z","text":"Day $n""""))
                    if (n <= 3) add(point(n,60+n))
                }
            })
        }
        var rev by mutableLongStateOf(1)
        show { OpenPages(app,CollectionView(active.space,rev),listOf("plant:${id(101)}"),R.string.plants_back) {} }
        waitFor(hasContentDescription("More about this plant"))
        val list = ui.onNode(hasScrollToIndexAction())
        val old = hasText("63 cm,",substring=true) and hasClickAction()
        val replaced = hasText("93 cm,",substring=true) and hasClickAction()
        fun reveal(matcher: SemanticsMatcher) {
            ui.waitUntil("Shows point on the growth chart",15_000) {
                runCatching { list.performScrollToKey("growth-curve") }.isSuccess &&
                    ui.onAllNodes(matcher).fetchSemanticsNodes().isNotEmpty()
            }
        }
        reveal(old)
        list.performScrollToKey("day-2026-03-01")
        ui.onAllNodes(old).assertCountEquals(0)
        // Change just the backing row; do not notify the profile yet. Recreating the lazy
        // item must not run a new read behind the still-displayed profile revision.
        runBlocking { store.saveLocal(listOf(point(3,93))) }
        reveal(old)
        ui.onAllNodes(replaced).assertCountEquals(0)
        ui.runOnIdle { rev++ }
        reveal(replaced)
    }

    @Test @Config(application = StoryEditorApplication::class)
    fun editorOpensSharingFromThePlantMenuAndReturnsToTheSamePlant() {
        val active = seed(CollectionRole.Editor)
        var route = ""
        show {
            var stack by rememberSaveable { mutableStateOf(listOf("plant:${id(101)}")) }
            OpenPages(app, CollectionView(active.space, 1), stack, R.string.plants_back) { stack = it; route = it.lastOrNull().orEmpty() }
        }
        val menu = hasContentDescription("More about this plant")
        waitFor(menu)
        ui.onNode(menu).performClick()
        click("Share and print")
        click("Print its story")
        waitFor(hasSetTextAction())
        assertEquals("story:${id(101)}", route)
        back()
        waitFor(menu)
        ui.onNodeWithText(child).assertExists()
    }

    private fun openStatusMenu(role: CollectionRole, childFields: String, hasStory: Boolean) {
        val active = seed(role, childFields)
        var route = ""
        show {
            var stack by rememberSaveable { mutableStateOf(listOf("plant:${id(101)}")) }
            OpenPages(app, CollectionView(active.space, 1), stack, R.string.plants_back) { stack = it; route = it.lastOrNull().orEmpty() }
        }
        val menu = hasContentDescription("More about this plant")
        waitFor(menu)
        ui.onNode(menu).performClick()
        if (hasStory) {
            waitFor(hasText("Print a label") and hasClickAction())
            ui.onNodeWithText("Print a label").assertHasClickAction()
        } else {
            // The editor's web sheet for someone else's plant offers neither print action.
            waitFor(hasText("Delete plant") and hasClickAction())
            ui.onNodeWithText("Print a label").assertDoesNotExist()
        }
        // None of these away/potted-in plants uses the active editor's nested Share and print.
        ui.onAllNodesWithText("Share and print").assertCountEquals(0)
        if (hasStory) {
            click("Print its story")
            waitFor(hasSetTextAction())
            assertEquals("story:${id(101)}", route)
            back()
            waitFor(menu)
        } else {
            ui.onAllNodesWithText("Print its story").assertCountEquals(0)
            // Back from a modal belongs to its dialog, not the underlying activity's navigation stack.
            val dismissSheet = SemanticsMatcher.keyIsDefined(androidx.compose.ui.semantics.SemanticsActions.Dismiss)
            ui.onNode(dismissSheet).performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.Dismiss)
            ui.waitUntil("The plant menu has closed",15_000) {
                ui.onAllNodes(hasText("Delete plant")).fetchSemanticsNodes().isEmpty()
            }
            waitFor(menu)
            ui.onNodeWithText("Delete plant").assertDoesNotExist()
        }
    }

    @Test @Config(application = StoryEditorApplication::class)
    fun editorDoesNotGetAStoryActionOnSomeoneElsesPlant() =
        openStatusMenu(CollectionRole.Editor, ""","livesElsewhere":true""", hasStory = false)

    @Test @Config(application = StoryEditorApplication::class)
    fun editorCanStillPrintTheStoryOfAPlantThatDied() =
        openStatusMenu(CollectionRole.Editor, ""","status":"Died"""", hasStory = true)

    @Test @Config(application = StoryEditorApplication::class)
    fun editorCanStillPrintTheStoryOfAPottedInPlant() =
        openStatusMenu(CollectionRole.Editor, ""","pottedWithPlantId":"${id(102)}"""", hasStory = true)

    @Test @Config(application = PotViewerApplication::class)
    fun viewerCanStillReadTheStoryOfSomeoneElsesPlant() =
        openStatusMenu(CollectionRole.Viewer, ""","livesElsewhere":true""", hasStory = true)

    @Test @Config(application = PotHelperApplication::class)
    fun helperCanStillReadTheStoryOfSomeoneElsesPlant() =
        openStatusMenu(CollectionRole.Helper, ""","livesElsewhere":true""", hasStory = true)

    /** The phone profile, tree and cutting each have one lazy list. Reach a row even if it is not composed yet. */
    private fun reveal(label: String, clickable: Boolean = false) {
        val match = if (clickable) hasText(label) and hasClickAction() else hasText(label)
        ui.waitUntil("Shows $label", 15_000) {
            runCatching { ui.onNode(hasScrollToIndexAction()).performScrollToNode(match) }.isSuccess
        }
        if (clickable) ui.onNode(match).performScrollTo().assertIsDisplayed().performSemanticsAction(SemanticsActions.OnClick)
        else ui.onNode(match).assertExists()
    }

    @Test @Config(application = PotViewerApplication::class)
    fun viewerSeesFamilyAndLastCuttingButTheDefaultDescriptionDoesNotCopyPrivateFields() {
        val active = seed(CollectionRole.Viewer, childFields = ""","origin":"Purchased","source":"Private nursery","tags":["Trade"]""",
            motherFields = ""","livesElsewhere":true""")
        runBlocking {
            app.records.open().saveLocal(listOf(RawRecord.read(active.space, "propagations",
                """{"id":"${id(102)}","parentPlantId":"${id(101)}","experiment":"Tray","nickname":"Twin cutting","startedOn":"2020-01-02","initialCount":1}""")))
        }
        app.collectionView.value = CollectionView(active.space, app.collectionView.value.revision + 1)
        ui.onNodeWithText("Plants").performClick()
        reveal(child, clickable = true)
        reveal("About this plant", clickable = true)
        reveal(mother)
        val list = ui.onNode(hasScrollToIndexAction())
        list.performScrollToNode(hasText("Last taken ", substring = true))
        ui.onNode(hasText("Last taken ", substring = true)).assertExists()
        list.performScrollToIndex(0)
        val menu = hasContentDescription(app.getString(R.string.plant_form_actions))
        waitFor(menu)
        ui.onNode(menu).performClick()
        ui.onAllNodesWithText("Delete").assertCountEquals(0)
        click(app.getString(R.string.plant_describe_menu))
        val expected = "$child\nGrows in: Soil"
        waitFor(hasText(expected))
        for (res in listOf(R.string.plant_describe_part_room, R.string.plant_describe_part_came_from,
            R.string.plant_describe_part_price, R.string.plant_describe_part_tags)) {
            ui.onNode(hasText(app.getString(res)) and hasClickAction()).assertIsOff()
        }
        click(app.getString(R.string.plant_describe_copy))
        val clip = ui.activity.getSystemService(android.content.ClipboardManager::class.java)!!.primaryClip
        assertEquals(expected, clip?.getItemAt(0)?.text?.toString())
    }

    @Test @Config(application = PotViewerApplication::class)
    fun viewerFollowsEitherKindWithTheSameIdFromThePlantDiaryAndBack() {
        val active = seed(CollectionRole.Viewer, childFields = ""","fromPropagationId":"${id(102)}"""", motherFields = ""","livesElsewhere":true""")
        fun record(kind: String, n: Int, fields: String) = RawRecord.read(active.space, kind, """{"id":"${id(n)}",$fields}""")
        fun entry(n: Int, source: Int, kind: String, note: String, fields: String = "", entryKind: String = "Note") = record("timeline", n,
            """"subjectId":"${id(source)}","subjectType":"$kind","kind":"$entryKind","occurredAt":"2026-03-01T10:00:00Z","text":"$note"$fields""")
        fun revision() {
            app.collectionView.value = CollectionView(active.space, app.collectionView.value.revision + 1)
        }
        runBlocking {
            app.records.open().saveLocal(listOf(
                record("propagations", 102, """"nickname":"Twin cutting","startedOn":"2026-01-02","initialCount":1"""),
                entry(151, 101, "Plant", "Mother record", ""","relatedType":"Plant","relatedId":"${id(102)}"""", "Created"),
                entry(152, 101, "Plant", "Cutting record", ""","relatedType":"Propagation","relatedId":"${id(102)}"""", "Propagated"),
                entry(153, 102, "Plant", "Mother note"),
                entry(154, 102, "Propagation", "Beside @Spire", ""","mentions":[{"kind":"Plant","id":"${id(101)}","name":"Spire"}]"""),
            ))
        }
        revision()
        ui.onNodeWithText("Plants").performClick()
        reveal(child, clickable = true)
        click("family tree")
        waitFor(hasText("$child's family"))
        click(mother)
        waitFor(hasText("$mother's family"))
        back()
        waitFor(hasText("$child's family"))
        back()
        reveal("About this plant", clickable = true)
        reveal(mother, clickable = true)
        reveal("Mother note")
        back()
        reveal("Open plant", clickable = true)
        reveal("Mother note")
        back()
        reveal("Open propagation", clickable = true)
        reveal("Beside @Spire")
        ui.onNodeWithText("Mother note").assertDoesNotExist()
        back()
        reveal("Beside @Spire", clickable = true) // Mentioned in, on the original plant.
        reveal("Beside @Spire")
        back()
        // The parent plant still exists. Its id cannot rescue a missing cutting or redirect the old entry to it.
        runBlocking {
            app.records.open().saveLocal(listOf(record("propagations", 102, """"deletedAt":"2026-04-02T10:00:00Z"""")))
        }
        revision()
        reveal("Open propagation", clickable = true)
        waitFor(hasText(app.getString(R.string.prop_det_not_found)))
        ui.onNodeWithText("Mother note").assertDoesNotExist()
        back()
        reveal("Mother record")
        ui.onAllNodes(hasContentDescription("More about this entry", substring = true)).assertCountEquals(0)
    }

    @Test @Config(application = TodayViewer::class)
    fun switchingCollectionsInsideTheTreeDropsTheOldProfileAndItsNotes() {
        val first = seed(CollectionRole.Viewer)
        val phone = app as TodayViewer
        val second = collectionSpace(phone.person.id, phone.other)
        fun note(space: RecordSpace, words: String) = RawRecord.read(space, "timeline",
            """{"id":"${id(151)}","subjectId":"${id(101)}","subjectType":"Plant","kind":"Note","occurredAt":"2026-03-01T10:00:00Z","text":"$words"}""")
        runBlocking {
            val store = app.records.open()
            store.saveLocal(listOf(note(first.space, "North note")))
            store.saveLocal(listOf(note(second, "South note"),
                RawRecord.read(second, "plants", """{"id":"${id(101)}","nickname":"South fern"}""")))
        }
        app.collectionView.value = CollectionView(first.space, app.collectionView.value.revision + 1)
        ui.onNodeWithText("Plants").performClick()
        reveal(child, clickable = true)
        reveal("North note")
        reveal("family tree", clickable = true)
        waitFor(hasText("$child's family"))
        ui.activityRule.scenario.onActivity { phone.sync.choose(first, phone.other) }
        reveal("South fern", clickable = true)
        reveal("South note")
        ui.onNodeWithText("North note").assertDoesNotExist()
        ui.onNodeWithText("$child's family").assertDoesNotExist()
        back()
        reveal("South fern")
        ui.onNodeWithText(child).assertDoesNotExist()
    }

    @Test @Config(application = PotViewerApplication::class)
    fun motherLivingElsewhereStillOpensThePlantHeaderAndItsFamilyTree() {
        val active = seed(CollectionRole.Viewer, motherFields = ""","livesElsewhere":true""")
        show {
            var stack by rememberSaveable { mutableStateOf(listOf("plant:${id(101)}")) }
            OpenPages(app, CollectionView(active.space, 1), stack, R.string.plants_back) { stack = it }
        }
        click("family tree")
        waitFor(hasText("$child's family"))
        click(mother)
        waitFor(hasText("$mother's family"))
        click("$child's family")
        waitFor(hasText("$child's family"))
    }

    @Test @Config(application = PotViewerApplication::class)
    fun familyCrossAsksItsInstalledNavigatorForTheCrossAndRetainsTheSourceTree() {
        val active = seed(CollectionRole.Viewer, childFields = ""","fromPropagationId":"${id(301)}"""")
        fun record(kind: String, n: Int, fields: String) = RawRecord.read(active.space, kind,
            """{"id":"${id(n)}","createdAt":"2025-03-01T10:00:00Z",$fields}""")
        runBlocking {
            app.records.open().saveLocal(listOf(
                record("propagations", 301, """"seedLotId":"${id(302)}","type":"Seed","initialCount":1,"startedOn":"2025-03-01","stage":"Done""""),
                record("seedLots", 302, """"crossId":"${id(303)}","name":"Synthetic lot""""),
                record("crosses", 303, """"podParentPlantId":"${id(102)}","pollenParentName":"Outside fern","pollinatedOn":"2025-01-01""""),
            ))
        }
        var requestedCross: String? = null
        var returned = false
        show {
            // The other package owns the full breeding stack and checks its return title. Exercise
            // this side of the contract without replacing the provider installed by a merged OpenPages.
            CompositionLocalProvider(LocalOpenCross provides { cross -> requestedCross = cross }) {
                PlantFamily(CollectionView(active.space, 2), id(101),
                    FamilyLinks(back = { returned = true }, family = {}, plant = {}, batch = {},
                        cross = LocalOpenCross.current, startPropagation = {}, setOrigin = {}),
                    backLabel = "$mother's family")
            }
        }
        val link = hasText("From the cross", substring = true) and hasClickAction()
        waitFor(hasText("$child's family"))
        val tree = ui.onNode(hasScrollToIndexAction())
        tree.performScrollToNode(link)
        ui.onNode(link).performClick()
        assertEquals(id(303), requestedCross)
        tree.performScrollToIndex(0)
        ui.onNodeWithText("$child's family").assertExists()
        click("$mother's family")
        assertTrue(returned)
    }

    @Test @Config(application = PotViewerApplication::class)
    fun viewerUsesReadOnlyPlantMenuAndBackRetracesBothTrees() = readPlantAs(CollectionRole.Viewer)

    @Test @Config(application = PotHelperApplication::class)
    fun helperUsesTheSameReadPathsWithoutEditorActions() = readPlantAs(CollectionRole.Helper)

    @Test @Config(application = PotViewerApplication::class)
    fun aSpotOpenedFromRoomsKeepsTheSpotAndRoomUnderItsHistory() {
        val active = seed(CollectionRole.Viewer)
        var left = false
        show { RoomsWithPages(CollectionView(active.space, 1)) { left = true } }
        waitFor(hasContentDescription("More about Windowsill room"))
        ui.reachItem("spot:"+id(104),15_000)
        click("Upper shelf")
        val place = "Windowsill room / Upper shelf"
        val menu = hasContentDescription("More about $place")
        waitFor(menu)
        ui.onNode(menu).performClick()
        waitFor(hasText("What has lived here"))
        ui.onAllNodesWithText("Rename").assertCountEquals(0)
        click("What has lived here")
        waitFor(hasText("What has lived in $place"))
        click(child)
        waitFor(hasContentDescription("More about this plant"))
        back()
        waitFor(hasText("What has lived in $place"))
        click(place)
        waitFor(menu)
        back()
        waitFor(hasContentDescription("More about Windowsill room"))
        assertFalse(left)
    }
}
