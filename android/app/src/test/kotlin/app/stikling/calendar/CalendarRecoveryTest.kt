package app.stikling.calendar

import android.content.Intent
import app.stikling.ActiveRecords
import app.stikling.account.AccountConfig
import app.stikling.account.AccountSession
import app.stikling.account.Accounts
import app.stikling.account.FakeAuthServer
import app.stikling.account.FakeTokenStore
import app.stikling.account.Login
import app.stikling.account.RefreshHttpException
import app.stikling.account.RefreshNotSentException
import app.stikling.account.StoredAccount
import app.stikling.account.TokenGrant
import app.stikling.core.calendar.CalendarApi
import app.stikling.core.calendar.CalendarAddress
import app.stikling.core.model.SETTINGS_ID
import app.stikling.core.settings.SettingsReader
import app.stikling.core.settings.readPersonalSettings
import app.stikling.core.storage.*
import app.stikling.core.sync.*
import app.stikling.storage.contract.MemoryRecordStore
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.*
import io.ktor.http.*
import java.io.IOException
import kotlinx.coroutines.*
import kotlinx.datetime.TimeZone
import kotlin.time.Clock
import kotlin.time.Instant
import org.junit.After
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], manifest = Config.NONE)
class CalendarRecoveryTest {
    @get:Rule val folder = TemporaryFolder()
    private val id = "550e8400-e29b-41d4-a716-446655440000"
    private val one = "550e8400-e29b-41d4-a716-446655440001"
    private val two = "550e8400-e29b-41d4-a716-446655440002"
    private val login = Login(id)
    private val a = ActiveRecords(login, id, one, CollectionRole.Viewer)
    private var current: ActiveRecords? = a
    private val device by lazy { CalendarDevice(folder.root) }
    private val db = MemoryRecordStore()
    private var posts = 0
    private var deletes = 0
    private val puts = mutableListOf<String>()
    private var on = false
    private var rejectPost: HttpStatusCode? = null
    private var rejectDelete: HttpStatusCode? = null
    private var recheckFails = false
    private var validLink = true
    private var refuseDays = false
    private var settingsReply: String? = null
    private var reads = 0
    private var answer: suspend () -> Unit = {}
    private var afterDelete: suspend () -> Unit = {}
    private val http = HttpClient(MockEngine { req ->
        if (req.url.encodedPath == "/me/settings") {
            reads++
            return@MockEngine if (recheckFails) respond("", HttpStatusCode.ServiceUnavailable)
            else respond(checkNotNull(settingsReply))
        }
        when (req.method) {
            HttpMethod.Get -> respond("""{"on":$on}""")
            HttpMethod.Post -> {
                val n = ++posts
                rejectPost?.let { return@MockEngine respond("", it) }
                on = true
                answer()
                respond("""{"token":"${n.toString().padStart(43, 'x')}"}""")
            }
            HttpMethod.Delete -> {
                deletes++
                rejectDelete?.let { return@MockEngine respond("", it) }
                on = false
                afterDelete()
                respond("", HttpStatusCode.NoContent)
            }
            HttpMethod.Put -> { puts += req.url.encodedPath; respond("", if (refuseDays) HttpStatusCode.NotFound else HttpStatusCode.NoContent) }
            else -> error("Unexpected calendar request")
        }
    })
    private val time = object : Clock { override fun now() = Instant.parse("2026-04-20T12:00:00Z") }
    private fun service(
        transport: (Login) -> CalendarApi = { HttpSyncServer(http, AccountConfig.API_BASE) { "synthetic" }.calendar },
        local: CalendarDevice = device,
        refresh: suspend (ActiveRecords) -> RawRecord? = { if (recheckFails) throw IOException(); db.latestSettings(it.person, TimeZone.UTC) },
    ) = CalendarService(
        { db }, transport, local,
        { current }, { it == current }, { who, work -> if (current?.login === who.login && current?.personId == who.personId) work() },
        { who, work -> if (current == who) work() }, refresh, {}, { "en" }, { validLink }, time, { TimeZone.UTC },
    )
    private suspend fun ready() {
        db.saveSyncState(a.person, SyncState(2, ""))
        db.saveFromServer(listOf(ServerCopy(RawRecord.read(a.person, "settings",
            """{"id":"$SETTINGS_ID","calendarLeaveOut":["future"],"futureValue":5,"updatedAt":"2026-03-01T10:00:00Z"}"""), null)))
    }
    private suspend fun flag() = SettingsReader(db.latestSettings(a.person, TimeZone.UTC)?.data).flag("calendarFeed")
    @After fun close() { http.close() }

    @Test fun beforeFirstSettingsPullTheServerChangeSurvivesProcessRestartAndUploadsWithoutAnotherPost() = runBlocking {
        val first = service().forPerson(a).make()
        assertTrue(first.pending)
        assertNull(first.link)
        assertNotNull(device.link(id))
        assertEquals(true, device.wanted(id))
        assertTrue(puts.isEmpty())
        ready()
        val restarted = service()
        restarted.afterSync(a)
        assertEquals(true, flag())
        assertNull(device.wanted(id))
        assertNotNull(restarted.forPerson(a).load().link)
        restarted.afterSync(a)
        assertEquals(listOf("/collections/$one/calendar"), puts)
        assertEquals(1, posts)
    }

    @Test fun failedLocalRecheckAfterPostAndDeleteRetriesOnlyThePersonalWrite() = runBlocking {
        db.saveSyncState(a.person, SyncState(2, ""))
        recheckFails = true
        val actions = service().forPerson(a)
        assertTrue(actions.make().pending)
        assertTrue(actions.load().pending)
        recheckFails = false
        assertNotNull(actions.load().link)
        assertEquals(1, posts)
        assertEquals(true, flag())
        // Simulate a newly reset settings cursor; the server's successful DELETE is not repeated.
        db.saveSyncState(a.person, SyncState(0, ""))
        val off = actions.off()
        assertFalse(off.on)
        assertTrue(off.pending)
        assertNull(device.link(id))
        db.saveSyncState(a.person, SyncState(1, ""))
        service().afterSync(a)
        assertEquals(false, flag())
        assertNull(device.wanted(id))
        assertEquals(1, deletes)
    }

    @Test fun refusedDeleteRestoresTheSameUsableAddressAfterReopeningWithoutRepeatingEitherMutation() = runBlocking {
        ready()
        val actions = service().forPerson(a)
        val original = checkNotNull(actions.make().link).https
        rejectDelete = HttpStatusCode.TooManyRequests
        assertEquals(429, (runCatching { actions.off() }.exceptionOrNull() as SyncHttpException).status)
        val reopened = service().forPerson(a).load()
        assertTrue(reopened.on)
        assertEquals(original, reopened.link?.https)
        assertEquals(original, CalendarDevice(folder.root).link(id)?.https)
        assertEquals(true, flag())
        assertNull(device.wanted(id))
        assertEquals(1, posts); assertEquals(1, deletes)
    }

    @Test fun failedRefreshBeforeTransportKeepsTheOriginalLinkForBothActionsAfterReopening() = runBlocking {
        ready()
        var now = 0L
        val hour = 3_600_000L
        val store = FakeTokenStore(StoredAccount("access-a", hour, "refresh-a", null, null, id, one))
        val auth = FakeAuthServer()
        suspend fun reopen(): CalendarActions {
            val session = AccountSession(store, auth, now = { now })
            session.observe { login -> current = login?.let { a.copy(login = it) } }
            return service({ login -> Accounts.api(session, login, http).calendar }, CalendarDevice(folder.root))
                .forPerson(checkNotNull(current))
        }
        val actions = reopen()
        val original = checkNotNull(actions.make().link).https
        assertEquals(original, actions.load().link?.https) // entered settings while online
        now = hour + 1
        auth.onRefresh = { throw RefreshHttpException(503) }
        assertTrue(runCatching { actions.off() }.exceptionOrNull() is RefreshHttpException)
        assertEquals(0, deletes)
        assertNull(device.wanted(id))
        assertEquals(original, device.link(id)?.https)
        // The same proof applies to a rotation whose access token could not be obtained offline.
        auth.connecting = { throw RefreshNotSentException(IOException("Offline")) }
        assertTrue(runCatching { actions.make(replace = true) }.exceptionOrNull() is RefreshNotSentException)
        assertEquals(1, posts)
        assertEquals(2, auth.refreshed.size)
        auth.connecting = {}
        auth.onRefresh = { TokenGrant("access-b", now + hour, "refresh-b", null) }
        val reopened = reopen().load()
        assertTrue(reopened.on)
        assertEquals(original, reopened.link?.https)
        assertEquals(true, flag())
        assertNull(device.wanted(id))
        assertEquals(1, posts); assertEquals(0, deletes)
    }

    @Test fun possiblySentDeleteRepairsConfirmedOffButNeverRevealsAnOldLinkAfterAnotherDeviceReenables() = runBlocking {
        ready()
        val actions = service().forPerson(a)
        assertNotNull(actions.make().link)
        afterDelete = { throw IOException() } // the server applied DELETE; its response was lost
        assertTrue(runCatching { actions.off() }.exceptionOrNull() is IOException)
        assertEquals(false, device.wanted(id))
        val off = service().forPerson(a).load()
        assertFalse(off.on); assertNull(off.link); assertEquals(false, flag())
        assertNull(device.wanted(id))
        assertNotNull(actions.make().link)
        assertTrue(runCatching { actions.off() }.exceptionOrNull() is IOException)
        on = true // another device made its own new link before GET could run
        val unknownLink = service().forPerson(a).load()
        assertTrue(unknownLink.on); assertNull(unknownLink.link)
        assertNull(device.link(id)); assertNull(device.wanted(id))
        assertEquals(2, posts); assertEquals(2, deletes)
    }

    @Test fun aForbiddenRotationPreservesTheExistingLinkUnlikeALostAnswer() = runBlocking {
        ready()
        val actions = service().forPerson(a)
        val original = checkNotNull(actions.make().link).https
        rejectPost = HttpStatusCode.Forbidden
        assertEquals(403, (runCatching { actions.make(replace = true) }.exceptionOrNull() as SyncHttpException).status)
        assertEquals(original, service().forPerson(a).load().link?.https)
        assertEquals(2, posts); assertEquals(0, deletes)
    }

    @Test fun aLostRotationReplyNeverOffersTheOldAddressOrSilentlyRotatesAgain() = runBlocking {
        ready()
        val actions = service().forPerson(a)
        assertNotNull(actions.make().link)
        answer = { throw IOException() }
        val error = runCatching { actions.make(replace = true) }.exceptionOrNull()
        assertTrue(error is IOException)
        val recovered = service().forPerson(a).load()
        assertTrue(recovered.on)
        assertNull(recovered.link)
        assertNull(device.link(id))
        assertEquals(2, posts)
    }

    @Test fun issuedLinkFollowsTheSamePersonToADifferentCollectionButNotAcrossSignOut() = runBlocking {
        ready()
        val actions = service().forPerson(a)
        val b = a.copy(collectionId = two, role = CollectionRole.Helper)
        answer = { current = b }
        assertNotNull(actions.make().link)
        assertEquals(listOf("/collections/$two/calendar"), puts)
        assertNotNull(service().forPerson(b).load().link)
        answer = { current = null; device.clear() }
        val error = runCatching { service().forPerson(b).make(replace = true) }.exceptionOrNull()
        assertTrue(error is CancellationException)
        current = b.copy(login = Login(id)) // even the same person signs in to a new login generation
        assertNull(service().forPerson(checkNotNull(current)).load().link)
    }

    @Test fun changingOneCategoryPullsTheWebRowEvenWithACacheAndDoesNotSaveWhenThePullFails() = runBlocking {
        ready()
        on = true
        db.saveSyncState(a.person, SyncState(1, ""))
        val cached = checkNotNull(db.latestSettings(a.person, TimeZone.UTC))
        db.saveFromServer(listOf(ServerCopy(RawRecord.read(a.person, "settings",
            """{"id":"$SETTINGS_ID","calendarFeed":true,"futureValue":5,"updatedAt":"2026-03-02T10:00:00Z"}"""), storedUpdatedAt(cached))))
        settingsReply = """{"id":"$SETTINGS_ID","calendarFeed":false,"calendarLeaveOut":["soil","next"],"newWebField":{"v":7},"updatedAt":"2026-04-19T10:00:00Z"}"""
        val server = HttpSyncServer(http, AccountConfig.API_BASE) { "synthetic" }
        val actions = service(refresh = { who ->
            server.readPersonalSettings(who.person, TimeZone.UTC)
        }).forPerson(a)
        val changed = actions.setShown("photos", false)
        assertEquals(2, reads) // actual GET for the patch, then current page
        assertEquals(setOf("soil", "next", "photos"), changed.leftOut)
        val saved = checkNotNull(db.latestSettings(a.person, TimeZone.UTC))
        assertEquals(false, flag())
        assertEquals("""{"v":7}""", saved.data["newWebField"].toString())
        assertFalse(saved.data.containsKey("futureValue"))
        val mark = db.pending(a.person, setOf("settings"), 1, null).single().mark
        recheckFails = true
        assertTrue(runCatching { actions.setShown("round", false) }.isFailure)
        assertEquals(3, reads)
        assertEquals(saved.json, db.latestSettings(a.person, TimeZone.UTC)?.json)
        assertEquals(mark, db.pending(a.person, setOf("settings"), 1, null).single().mark)
        assertTrue(puts.isEmpty())
    }

    @Test fun anEarlyOffAfterAnUnansweredFirstPostKeepsOnlyTheIntentUntilALaterOn() = runBlocking {
        ready()
        service().forPerson(a).off() // save an explicit false preference
        answer = { on = false; throw IOException() } // response lost; backend not finished yet
        assertTrue(runCatching { service().forPerson(a).make() }.isFailure)
        val early = service(local = CalendarDevice(folder.root)).forPerson(a).load()
        assertFalse(early.on); assertNull(early.link)
        assertEquals(true, device.wanted(id)); assertEquals(false, flag()); assertTrue(puts.isEmpty())
        service().afterSync(a) // a second early off is still not authorization for a new POST
        on = true
        val reopened = service(local = CalendarDevice(folder.root))
        reopened.afterSync(a)
        assertEquals(true, flag()); assertNull(device.wanted(id))
        assertNull(reopened.forPerson(a).load().link)
        reopened.afterSync(a)
        assertEquals(1, posts); assertEquals(1, deletes)
        assertEquals(listOf("/collections/$one/calendar"), puts)

        // If this installation never asked for a link, an on status alone must not change its preference.
        reopened.forPerson(a).off()
        on = true
        reopened.afterSync(a)
        assertNull(reopened.forPerson(a).load().link)
        assertEquals(false, flag()); assertEquals(1, posts)
    }

    @Test fun aKnownLinkIsWithdrawnOnAReplacedAddressAnOffPreferenceOrAnUpload404() = runBlocking {
        ready()
        val feed = service()
        val actions = feed.forPerson(a)
        val first = checkNotNull(actions.make().link)
        validLink = false // public HEAD returns not found although authenticated GET still says on
        val remote = actions.load()
        assertTrue(remote.on); assertNull(remote.link); assertNull(device.link(id))
        assertFalse(actions.useIfCurrent(first) { fail("A retired address was offered") })
        validLink = true
        val next = checkNotNull(actions.make(replace = true).link)
        val old = checkNotNull(db.latestSettings(a.person, TimeZone.UTC))
        val disabled = RawRecord.read(a.person, "settings",
            """{"id":"$SETTINGS_ID","calendarFeed":false,"updatedAt":"2030-04-20T12:00:00Z"}""")
        db.saveFromServer(listOf(ServerCopy(disabled, storedUpdatedAt(old))))
        assertTrue(actions.load().on)
        assertNull(device.link(id))
        assertFalse(actions.useIfCurrent(next) { fail("An off preference was ignored") })
        // A settings disagreement is not a revocation. A later true plus a successful HEAD may
        // release the same credential, without forcing a destructive rotation on the person.
        val restored = RawRecord.read(a.person, "settings",
            """{"id":"$SETTINGS_ID","calendarFeed":true,"updatedAt":"2030-04-20T12:01:00Z"}""")
        db.saveFromServer(listOf(ServerCopy(restored, storedUpdatedAt(disabled))))
        assertEquals(next.https, actions.load().link?.https)
        val third = checkNotNull(actions.make(replace = true).link)
        val before = feed.addressVersion.value
        refuseDays = true
        actions.setShown("round", false) // force PUT, 404, followed by status/on and otherwise usable HEAD
        assertTrue(feed.addressVersion.value > before)
        assertFalse(actions.useIfCurrent(third) { fail("A 404 link was offered") })
        assertNull(actions.load().link)
    }

    @Test @Config(sdk = [29])
    fun systemIntentRepresentationsDoNotContainTheSecretOnAndroidTen() {
        val marker = "k".repeat(43)
        val link = CalendarAddress.fromToken(AccountConfig.API_BASE, marker)
        val other = calendarIntent(link, false)
        assertNull(other.data)
        assertNull(other.selector?.data)
        assertTrue(other.selector!!.hasCategory(Intent.CATEGORY_APP_CALENDAR))
        assertFalse(other.toString().contains(marker))
        val google = calendarIntent(link, true)
        assertEquals(link.webcal, google.data!!.getQueryParameter("cid"))
        assertFalse(google.toString().contains(marker))
    }
}
