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
    private var answer: suspend () -> Unit = {}
    private var afterDelete: suspend () -> Unit = {}
    private val http = HttpClient(MockEngine { req ->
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
            HttpMethod.Put -> { puts += req.url.encodedPath; respond("", HttpStatusCode.NoContent) }
            else -> error("Unexpected calendar request")
        }
    })
    private val time = object : Clock { override fun now() = Instant.parse("2026-04-20T12:00:00Z") }
    private fun service(
        transport: (Login) -> CalendarApi = { HttpSyncServer(http, AccountConfig.API_BASE) { "synthetic" }.calendar },
        local: CalendarDevice = device,
    ) = CalendarService(
        { db }, transport, local,
        { current }, { it == current }, { who, work -> if (current?.login === who.login && current?.personId == who.personId) work() },
        { who, work -> if (current == who) work() }, { if (recheckFails) throw IOException() }, {}, { "en" }, time, { TimeZone.UTC },
    )
    private suspend fun ready() {
        db.saveSyncState(a.person, SyncState(2, ""))
        db.saveFromServer(listOf(ServerCopy(RawRecord.read(a.person, "settings",
            """{"id":"$SETTINGS_ID","calendarLeaveOut":["future"],"futureValue":5}"""), null)))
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
        assertTrue(runCatching { actions.make() }.exceptionOrNull() is RefreshNotSentException)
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
        assertEquals(403, (runCatching { actions.make() }.exceptionOrNull() as SyncHttpException).status)
        assertEquals(original, service().forPerson(a).load().link?.https)
        assertEquals(2, posts); assertEquals(0, deletes)
    }

    @Test fun aLostRotationReplyNeverOffersTheOldAddressOrSilentlyRotatesAgain() = runBlocking {
        ready()
        val actions = service().forPerson(a)
        assertNotNull(actions.make().link)
        answer = { throw IOException() }
        val error = runCatching { actions.make() }.exceptionOrNull()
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
        val error = runCatching { service().forPerson(b).make() }.exceptionOrNull()
        assertTrue(error is CancellationException)
        current = b.copy(login = Login(id)) // even the same person signs in to a new login generation
        assertNull(service().forPerson(checkNotNull(current)).load().link)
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
