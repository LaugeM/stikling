package app.stikling.today

import android.app.Activity
import android.net.Uri
import android.provider.MediaStore
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import app.stikling.MainActivity
import app.stikling.R
import app.stikling.StiklingApplication
import app.stikling.core.model.SETTINGS_ID
import app.stikling.core.today.PutOffs
import app.stikling.core.storage.RecordKey
import app.stikling.core.storage.MainSpaces
import app.stikling.core.storage.RawRecord
import app.stikling.core.storage.webField
import app.stikling.core.sync.RecordKinds
import app.stikling.photos.TestPhotos
import app.stikling.photos.forgetFileProviderFolders
import kotlinx.coroutines.runBlocking
import kotlinx.datetime.DateTimeUnit
import kotlinx.datetime.TimeZone
import kotlinx.datetime.minus
import kotlinx.datetime.plus
import kotlinx.datetime.toLocalDateTime
import kotlinx.serialization.json.JsonPrimitive
import org.junit.After
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import kotlin.time.Clock

/** No replacement content or callback: launch the real signed-out app, tap Today and read the queued SQLite row. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "en-rGB-w412dp-h907dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class TodayButtonLaunchTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()
    private val app = RuntimeEnvironment.getApplication() as StiklingApplication
    @After fun close() = runBlocking { app.records.close() }

    @Test fun eachWaterDelayStaysInItsOwnListThroughAnotherActionAndActivityRecreation() {
        val today = Clock.System.now().toLocalDateTime(TimeZone.currentSystemDefault()).date
        fun offset(days: Int) = today.plus(days, DateTimeUnit.DAY)
        val plantA = TodayRecords.id(381)
        val plantB = TodayRecords.id(382)
        val store = runBlocking {
            app.records.open().also { db ->
                val rows = mutableListOf(
                    RawRecord.read(MainSpaces.person, "settings", """{"id":"$SETTINGS_ID","wateringReminder":true}"""),
                    RawRecord.read(MainSpaces.collection, "propagations",
                        """{"id":"${TodayRecords.id(383)}","nickname":"Blue glass","medium":"Water","waterChangeDays":3,"startedOn":"${offset(-15)}"}"""),
                )
                for ((i, plant) in listOf(plantA, plantB).withIndex()) {
                    rows += RawRecord.read(MainSpaces.collection, "plants",
                        """{"id":"$plant","nickname":"${if (i == 0) "Fern A" else "Fern B"}"}""")
                    for (week in 1..9) rows += RawRecord.read(MainSpaces.collection, "careLogs",
                        """{"id":"${TodayRecords.id(400+i*10+week)}","plantId":"$plant","kind":"Watered","occurredOn":"${offset(i - 7*week)}"}""")
                }
                for (one in rows.groupBy { it.key.space }.values) db.saveLocal(one)
                app.sync.localWrite(app.sync.active())
            }
        }
        val list = ui.onNode(hasScrollToIndexAction())
        fun reach(label: String) {
            ui.waitUntil(20_000) { runCatching { list.performScrollToNode(hasContentDescription(label)) }.isSuccess }
        }
        fun tap(name: String, resource: Int) {
            val label = "$name: ${app.getString(resource)}"
            reach(label)
            ui.onNodeWithContentDescription(label).performClick()
        }
        fun delay(name: String, whenId: Int) {
            tap(name, R.string.td_button_today_row_put_off)
            val word = app.getString(whenId)
            list.performScrollToNode(hasText(word))
            ui.onNodeWithText(word).performClick()
            reach("$name: ${app.getString(R.string.td_button_undo)}")
        }
        fun end(id: String, ago: Int) = runBlocking {
            val key = PutOffs.water(id, offset(-ago))
            store.find(RecordKey(MainSpaces.collection, RecordKinds.putOffs.name, PutOffs.id(key)))?.data?.webField("until")
        }
        delay("Fern A", R.string.td_button_today_row_tomorrow)
        delay("Fern B", R.string.td_button_today_row_week)
        fun screenButton(id: Int) {
            val label = app.getString(id)
            ui.waitUntil(20_000) { runCatching { list.performScrollToNode(hasText(label)) }.isSuccess }
            ui.onNodeWithText(label).performClick()
        }
        screenButton(R.string.synced_settings_today_easy_day)
        val everything = app.getString(R.string.synced_settings_today_show_everything)
        ui.waitUntil(20_000) { runCatching { list.performScrollToNode(hasText(everything)) }.isSuccess }
        assertFalse(runCatching { list.performScrollToKey("water:$plantA") }.isSuccess)
        assertFalse(runCatching { list.performScrollToKey("water:coming:$plantB") }.isSuccess)
        assertEquals(JsonPrimitive(offset(1).toString()), end(plantA, 7))
        assertEquals(JsonPrimitive(offset(7).toString()), end(plantB, 6))
        screenButton(R.string.synced_settings_today_show_everything)
        reach("Fern A: ${app.getString(R.string.td_button_undo)}")
        reach("Fern B: ${app.getString(R.string.td_button_undo)}")
        tap("Blue glass", R.string.td_button_today_water_changed)
        ui.waitUntil(20_000) { runBlocking { store.list(MainSpaces.collection, RecordKinds.propagationCareLogs.name).size == 1 } }
        ui.activityRule.scenario.recreate()
        reach("Fern A: ${app.getString(R.string.td_button_undo)}")
        list.performScrollToKey("water:$plantA")
        reach("Fern B: ${app.getString(R.string.td_button_undo)}")
        list.performScrollToKey("water:coming:$plantB")
        tap("Fern A", R.string.td_button_undo)
        reach("Fern A: ${app.getString(R.string.td_button_today_row_put_off)}")
        reach("Fern B: ${app.getString(R.string.td_button_undo)}")
        assertEquals(JsonPrimitive(today.toString()), end(plantA, 7))
        assertEquals(JsonPrimitive(offset(7).toString()), end(plantB, 6))
        assertEquals(18, runBlocking { store.list(MainSpaces.collection, RecordKinds.careLogs.name).size })
    }

    @Test fun cameraReturnsToTheChosenPlantAndShowsTheResultOnTodayAfterRecreation() {
        val plant = TodayRecords.id(377)
        val store = runBlocking {
            app.records.open().also {
                it.saveLocal(listOf(RawRecord.read(MainSpaces.person, "settings", """{"id":"$SETTINGS_ID","photoReminder":true}""")))
                it.saveLocal(listOf(
                    RawRecord.read(MainSpaces.collection, "plants", """{"id":"$plant","nickname":"Paper"}"""),
                    RawRecord.read(MainSpaces.collection, "propagations", """{"id":"${TodayRecords.id(378)}","nickname":"Glass"}"""),
                ))
                app.sync.localWrite(app.sync.active())
            }
        }
        val list = ui.onNode(hasScrollToIndexAction())
        ui.waitUntil(20_000) { runCatching { list.performScrollToKey("photoRound:start") }.isSuccess }
        ui.onNodeWithText(app.getString(R.string.td_button_water_start)).performClick()
        val take = app.getString(R.string.td_button_photo_row_take_photo_of, "Paper")
        list.performScrollToNode(hasText(take))
        forgetFileProviderFolders()
        ui.activityRule.scenario.onActivity {
            if (File.separatorChar == '\\') it.photoLaunchers.addressOf = { file -> Uri.parse("content://camera.test/${file.name}") }
            shadowOf(app).grantPermissions(android.Manifest.permission.CAMERA)
        }
        ui.onNodeWithText(take).performClick()
        lateinit var camera: org.robolectric.shadows.ShadowActivity.IntentForResult
        ui.activityRule.scenario.onActivity { camera = shadowOf(it).nextStartedActivityForResult }
        assertEquals(MediaStore.ACTION_IMAGE_CAPTURE, camera.intent.action)
        ui.activityRule.scenario.recreate()
        File(app.filesDir, "photo-camera").listFiles()!!.single().writeBytes(TestPhotos.jpeg())
        ui.activityRule.scenario.onActivity { it.activityResultRegistry.dispatchResult(camera.requestCode, Activity.RESULT_OK, null) }
        val result = app.resources.getQuantityString(R.plurals.photos_added, 1, 1, "Paper")
        ui.waitUntil(20_000) { ui.onAllNodesWithText(result).fetchSemanticsNodes().isNotEmpty() }
        val photos = runBlocking { store.list(MainSpaces.collection, RecordKinds.photos.name) }
        assertEquals(JsonPrimitive(plant), photos.single().data.webField("subjectId"))
    }

    @Test fun changeWaterIsSavedOnceAndTheDueRowLeavesAfterReopeningToday() {
        val today = Clock.System.now().toLocalDateTime(TimeZone.currentSystemDefault()).date
        val id = TodayRecords.id(376)
        val store = runBlocking {
            val store = app.records.open()
            store.saveLocal(listOf(RawRecord.read(MainSpaces.collection, "propagations",
                """{"id":"$id","nickname":"Blue glass","medium":"Water","waterChangeDays":3,"startedOn":"${today.minus(12, DateTimeUnit.DAY)}"}""")))
            app.sync.localWrite(app.sync.active())
            store
        }
        val list = ui.onNode(hasScrollToIndexAction())
        val name = "Blue glass: " + app.getString(R.string.td_button_today_water_changed)
        ui.waitUntil(20_000) {
            runCatching { list.performScrollToNode(hasContentDescription(name)) }.isSuccess
        }
        ui.onNodeWithContentDescription(name).performClick()
        ui.waitUntil(20_000) { runBlocking { store.list(MainSpaces.collection, RecordKinds.propagationCareLogs.name).isNotEmpty() } }
        ui.activityRule.scenario.recreate()
        // Today can still show its previous snapshot while it reads the saved change.
        ui.waitUntil("The saved water change leaves the due list", 20_000) {
            val index = ui.onAllNodes(hasScrollToIndexAction()).fetchSemanticsNodes().singleOrNull()
                ?.config?.get(SemanticsProperties.IndexForKey)
            index != null && index("counts") >= 0 && index("changeWater:$id") == -1
        }
        val rows = runBlocking { store.list(MainSpaces.collection, RecordKinds.propagationCareLogs.name) }
        assertEquals(1, rows.size)
        assertEquals(JsonPrimitive("ChangedWater"), rows.single().data.webField("kind"))
        assertEquals(JsonPrimitive(id), rows.single().data.webField("propagationId"))
        assertEquals(JsonPrimitive(today.toString()), rows.single().data.webField("occurredOn"))
        ui.onAllNodesWithContentDescription(name).assertCountEquals(0)
    }
}
