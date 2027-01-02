package app.stikling.calendar

import app.stikling.*
import app.stikling.account.*
import app.stikling.core.model.SETTINGS_ID
import app.stikling.core.storage.*
import app.stikling.core.sync.*
import app.stikling.storage.contract.MemoryMediaStore
import app.stikling.storage.contract.MemoryRecordStore
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.*
import io.ktor.http.*
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.datetime.TimeZone
import kotlin.time.Clock
import kotlin.time.Instant
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Actual foreground sync -> calendar service -> existing HTTP endpoint, with both API and auth replaced. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], manifest = Config.NONE)
class CalendarSyncTest {
    @get:Rule val folder = TemporaryFolder()

    @Test fun refusedMediaInAnotherCollectionStillSendsUpdatedDaysButAnInterruptedActivePullDoesNot() = runBlocking {
        withTimeout(20_000) {
            fun id(n: Int) = "00000000-0000-4000-8000-" + n.toString().padStart(12, '0')
            val person = id(1); val home = id(2); val other = id(3)
            val a = collectionSpace(person, home); val b = collectionSpace(person, other)
            val time = object : Clock { override fun now() = Instant.parse("2026-04-20T12:00:00Z") }
            val db = MemoryRecordStore()
            val files = MemoryMediaStore(time::now)
            val account = AccountSession(FakeTokenStore(StoredAccount("sample", Long.MAX_VALUE, "test", null, null, person, home)), FakeAuthServer())
            val refused = AtomicBoolean(); val interrupted = AtomicBoolean()
            val stopped = CompletableDeferred<Unit>()
            val mediaFailure = AtomicBoolean(); val serverFull = AtomicBoolean()
            val activeMediaRefused = CompletableDeferred<Unit>()
            val days = CopyOnWriteArrayList<String>()
            val receipts = Channel<String?>(Channel.UNLIMITED)
            val device = CalendarDevice(folder.root)
            val http = HttpClient(MockEngine { req ->
                val path = req.url.encodedPath
                when {
                    path == "/me" -> respond("""{"personId":"$person","collections":[{"id":"$home","name":"A","role":"editor","isOwner":true},{"id":"$other","name":"B","role":"editor","isOwner":true}]}""")
                    path == "/me/settings" -> respond("""{"id":"$SETTINGS_ID","calendarFeed":true,"updatedAt":"2026-04-01T10:00:00Z"}""")
                    path == "/collections/$home/records" && interrupted.get() -> {
                        stopped.complete(Unit); respond("", HttpStatusCode.ServiceUnavailable)
                    }
                    path.endsWith("/records") && req.method == HttpMethod.Get -> respond("""{"records":[],"next":1,"more":false}""")
                    path.endsWith("/records") -> respond("""{"newer":[],"refused":[]}""")
                    path.endsWith("/photos/stored") -> respond("""{"photos":[]}""")
                    path == "/collections/$home/files/stored" && mediaFailure.get() -> {
                        activeMediaRefused.complete(Unit); respond("", HttpStatusCode.ServiceUnavailable)
                    }
                    path.endsWith("/files/stored") -> respond("""{"files":[]}""")
                    req.method == HttpMethod.Put && path.startsWith("/collections/$home/files/") ->
                        respond("", if (serverFull.get()) HttpStatusCode.InsufficientStorage else HttpStatusCode.NoContent)
                    path == "/collections/$other/files/${id(4)}" -> {
                        refused.set(true); respond("", HttpStatusCode.UnsupportedMediaType)
                    }
                    path == "/collections/$home/calendar" -> {
                        days += req.body.toByteArray().decodeToString(); respond("", HttpStatusCode.NoContent)
                    }
                    else -> respond("", HttpStatusCode.NotFound)
                }
            })
            try {
                db.saveDirectory(CollectionDirectory(person, listOf(Membership(home, "A", CollectionRole.Editor, isOwner = true),
                    Membership(other, "B", CollectionRole.Editor, isOwner = true))))
                suspend fun plant(name: String) {
                    db.saveLocal(listOf(RawRecord.read(a, "plants",
                        """{"id":"${id(5)}","nickname":"$name","quarantinedSince":"2026-03-01","updatedAt":"2026-04-19T10:00:00Z"}""")))
                }
                plant("Fern")
                db.saveLocal(listOf(RawRecord.read(b, "files", """{"id":"${id(4)}","updatedAt":"2026-04-01T10:00:00Z"}""")))
                files.putFile(b, id(4), byteArrayOf(2))
                lateinit var feed: CalendarService
                val sync = AppSync(this, account, { db }, { files }, { Accounts.api(account, it, http) }, MutableStateFlow(CollectionView()),
                    { null }, { _, _ -> }, {}, {}, jobs = object : SyncJobs { override fun cancel() {}; override fun queue() {} },
                    refreshWidgets = {}, sendCalendar = { who -> feed.afterSync(who); receipts.send(device.stamp(person)) })
                feed = CalendarService({ db }, { Accounts.api(account, it, http).calendar }, device,
                    { sync.state.value.calendarRecords }, sync::calendarReady, sync::ifCalendarPerson, sync::ifCurrent,
                    sync::readCalendarSettings, sync::localWrite, { "en" }, { error("No local secret in this fixture") }, time, { TimeZone.UTC })
                sync.shown()
                val first = receipts.receive()
                assertNotNull(first); assertTrue(refused.get()); assertTrue(sync.state.value.refusedMedia > 0)
                assertTrue(days.single().contains("Fern"))
                plant("Ficus")
                sync.refresh()
                val second = receipts.receive()
                assertNotNull(second); assertNotEquals(first, second)
                assertEquals(2, days.size); assertTrue(days.last().contains("Ficus"))
                sync.refresh()
                assertEquals(second, receipts.receive()); assertEquals(2, days.size)
                suspend fun attach(n: Int) {
                    db.saveLocal(listOf(RawRecord.read(a, "files", """{"id":"${id(n)}","updatedAt":"2026-04-19T10:00:00Z"}""")))
                    files.putFile(a, id(n), byteArrayOf(3))
                }
                attach(6)
                plant("After media retry")
                mediaFailure.set(true)
                sync.refresh()
                activeMediaRefused.await()
                sync.state.first { !it.running && it.failed }
                assertNull(withTimeoutOrNull(250) { receipts.receive() })
                assertEquals(2, days.size); assertEquals(second, device.stamp(person))
                mediaFailure.set(false)
                sync.refresh()
                val third = receipts.receive()
                assertNotNull(third); assertNotEquals(second, third)
                assertEquals(3, days.size); assertTrue(days.last().contains("After media retry"))

                attach(7)
                serverFull.set(true)
                plant("Full collection")
                sync.refresh()
                val fourth = receipts.receive()
                assertNotNull(fourth); assertNotEquals(third, fourth)
                assertEquals(4, days.size); assertTrue(days.last().contains("Full collection"))
                plant("Not sent")
                interrupted.set(true)
                sync.refresh()
                stopped.await()
                sync.state.first { !it.running && it.failed }
                assertNull(withTimeoutOrNull(250) { receipts.receive() })
                assertEquals(4, days.size); assertEquals(fourth, device.stamp(person))
            } finally { coroutineContext.cancelChildren(); http.close() }
        }
        Unit
    }
}
