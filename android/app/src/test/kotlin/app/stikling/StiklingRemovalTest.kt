package app.stikling

import app.stikling.core.storage.MainSpaces
import app.stikling.core.storage.RecordOwner
import app.stikling.core.storage.RecordSpace
import app.stikling.core.sync.CollectionDirectory
import app.stikling.today.TodayRecords.id
import app.stikling.today.TodayRecords.record
import java.io.File
import kotlinx.coroutines.runBlocking
import kotlinx.datetime.LocalDate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class StiklingRemovalTest {
    @Test
    fun openingTheDatabaseFinishesARemovalTheLastProcessBegan() = runBlocking {
        val app = RuntimeEnvironment.getApplication() as StiklingApplication
        val home = collectionSpace(id(1), id(3))
        val person = RecordSpace(RecordOwner.Person, id(1))
        val day = LocalDate(2026, 12, 1)
        val other = collectionSpace(id(2), id(3))
        for (space in listOf(home, other, MainSpaces.collection)) {
            app.media.putFetchedFile(space, id(5), byteArrayOf(1))
            app.backupDays.save(space, day)
        }
        app.getSharedPreferences("sync", 0).edit().putLong(id(1), 5).putLong(id(2), 6).commit()
        app.getSharedPreferences("open-collection", 0).edit().putString(id(1), id(3)).commit()
        val left = File(app.cacheDir, "backup-left").apply { mkdirs() }
        File(left, "stikling.zip").writeText("x")
        left.setLastModified(1)
        val current = File(app.cacheDir, "backup-now").apply { mkdirs() }

        val store = app.records.open()
        store.saveDirectory(CollectionDirectory(id(1), emptyList()))
        store.saveLocal(listOf(record("plants", """{"id":"${id(7)}"}""", other)))
        assertTrue(store.removePerson(id(1), setOf(home)))
        app.records.close()

        val again = app.records.open()
        assertTrue(again.removals().isEmpty())
        assertFalse(app.media.hasFile(home, id(5)))
        assertNull(app.backupDays.read(home))
        assertFalse(app.getSharedPreferences("sync", 0).contains(person.id))
        assertFalse(app.getSharedPreferences("open-collection", 0).contains(person.id))
        assertFalse(left.exists())

        assertTrue(current.exists())
        assertTrue(app.media.hasFile(other, id(5)))
        assertTrue(app.media.hasFile(MainSpaces.collection, id(5)))
        assertEquals(day, app.backupDays.read(other))
        assertEquals(6, app.getSharedPreferences("sync", 0).getLong(id(2), 0))
        assertEquals(1, again.list(other, "plants").size)
        app.records.close()
    }
}
