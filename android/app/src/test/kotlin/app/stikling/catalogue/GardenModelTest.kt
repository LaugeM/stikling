package app.stikling.catalogue

import androidx.compose.ui.test.junit4.createEmptyComposeRule
import org.junit.Rule
import android.os.Looper
import app.stikling.*
import app.stikling.core.feeds.*
import app.stikling.core.storage.*
import app.stikling.storage.contract.MemoryRecordStore
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.*
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk=[34])
class GardenModelTest {
    @get:Rule val mainLoop = createEmptyComposeRule()
    private val app=RuntimeEnvironment.getApplication() as StiklingApplication
    private val model=GardenModel(app)
    private val owner=GardenOwner(ActiveRecords(),FeedCatalogue.Product)
    private val req="10101010-2222-4333-a444-555555555555"
    private val db=MemoryRecordStore()
    private fun until(f:()->Boolean) {
        mainLoop.waitUntil(12_000) {
            shadowOf(Looper.getMainLooper()).idle()
            f()
        }
        assertTrue("The requested state did not arrive",f())
    }
    private fun save() {
        model.write(owner,req) {
            commit(req,"products"){listOf(feed.saveProduct(buildJsonObject{put("name","Synthetic")},FeedNutrients(emptyList(),emptyMap()),null))}
        }
    }
    @Test fun switchedOwnerDuringOpeningCannotReadOrWriteAndNoOldPageClaimsSuccess() {
        var active:ActiveRecords?=owner.active
        val gate=CompletableDeferred<Unit>();val opened=CompletableDeferred<Unit>()
        model.activeOwner={active};model.openStore={opened.complete(Unit);gate.await();db}
        save();until{opened.isCompleted}
        active=null;gate.complete(Unit);until{!model.saving(owner)}
        assertTrue(runBlocking{db.list(owner.active.space,"products")}.isEmpty())
        assertNull(model.saved(owner));assertNull(model.trouble(owner))
    }
    @Test fun twoTapsBeforeSavingCompletesMakeOneWriteAndErrorCanBeRetried() {
        val attempts=AtomicInteger();val gate=CompletableDeferred<Unit>();var broken=true
        model.activeOwner={owner.active};model.openStore={object:RecordStore by db {
            override suspend fun saveLocal(records:List<RawRecord>){attempts.incrementAndGet();gate.await()
                if(broken) throw java.io.IOException("synthetic");db.saveLocal(records)}
        }}
        save();save();until{attempts.get()==1}
        assertTrue(model.saving(owner));gate.complete(Unit);until{!model.saving(owner)}
        assertEquals(Trouble.Save,model.trouble(owner));assertNull(model.saved(owner))
        broken=false;save();until{!model.saving(owner)}
        assertEquals(2,attempts.get());assertEquals(req,model.saved(owner)?.request)
        assertEquals(1,runBlocking{db.list(owner.active.space,"products")}.size)
    }
}
