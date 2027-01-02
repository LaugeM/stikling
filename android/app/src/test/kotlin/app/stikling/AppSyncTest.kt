package app.stikling

import app.stikling.account.AccountSession
import app.stikling.account.AccountState
import app.stikling.account.Accounts
import app.stikling.account.FakeAuthServer
import app.stikling.account.FakeTokenStore
import app.stikling.account.RefreshNotSentException
import app.stikling.account.RefreshRefusedException
import app.stikling.account.StoredAccount
import app.stikling.account.TokenGrant
import app.stikling.core.media.MediaStore
import app.stikling.core.model.NotifyDays
import app.stikling.core.model.SETTINGS_ID
import app.stikling.core.sellers.SellerKind
import app.stikling.core.sellers.SellerWrites
import app.stikling.core.storage.MainSpaces
import app.stikling.core.storage.RawRecord
import app.stikling.core.storage.RecordKey
import app.stikling.core.storage.RecordOwner
import app.stikling.core.storage.RecordSpace
import app.stikling.core.storage.RestoreBatch
import app.stikling.core.storage.ServerCopy
import app.stikling.core.storage.SignInStore
import app.stikling.core.storage.WaitingItem
import app.stikling.core.sync.SyncState
import app.stikling.core.sync.CollectionDirectory
import app.stikling.core.sync.CollectionRole
import app.stikling.core.sync.Membership
import app.stikling.core.sync.PhotoSize
import app.stikling.core.tidy.RecentlyRemoved
import app.stikling.core.today.WriteContext
import app.stikling.round.RoundRequest
import app.stikling.round.RoundSession
import app.stikling.storage.FileMediaStore
import app.stikling.storage.RestoreCleanupException
import app.stikling.storage.contract.MemoryRecordStore
import app.stikling.today.TodayRecords.id
import app.stikling.today.TodayRecords.record
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.engine.mock.toByteArray
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import java.io.IOException
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.time.Clock
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelChildren
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.yield
import kotlinx.datetime.LocalTime
import kotlinx.datetime.TimeZone
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

internal abstract class AppSyncFixture {
    protected val person = id(1)
    protected val other = id(2)
    protected val home = id(3)
    protected val shared = id(4)
    protected val own = collectionSpace(person, home)
    protected val raw = """{"id":"${id(7)}", "updatedAt":"2026-01-02T00:00:00Z", "unknown":{"keep":true}}"""
    protected val personal = """{"id":"$SETTINGS_ID","updatedAt":"2026-01-02T00:00:00Z","future":42}"""
    protected var role: String? = null
    /** More collections in /me, after the one [role] is for. */
    protected var joined = ""
    protected var noCollections = false
    protected var incoming = ""
    /** The records on every page of it before the last. */
    protected var earlier = ""
    /** How many pages the server has for the main collection. */
    protected var pages = 1
    protected val pushes = CopyOnWriteArrayList<String>()
    protected var refused = ""
    /** Tag renames waiting for the main collection, and what happens when they are sent. */
    protected var renames = setOf<String>()
    protected var sendRenames: () -> Unit = {}
    /** The cursor of each pull of the main collection. */
    protected val pulls = CopyOnWriteArrayList<String>()
    protected val store = MemoryRecordStore()
    protected var db: SignInStore = store
    protected val settingsConditions = CopyOnWriteArrayList<String?>()
    protected val settingsPuts = CopyOnWriteArrayList<String>()
    @get:Rule val folder = TemporaryFolder()
    protected fun openMedia() = FileMediaStore(folder.root.toPath(), Dispatchers.IO)
    protected lateinit var media: FileMediaStore
    protected lateinit var files: MediaStore
    protected val tokens = FakeTokenStore(StoredAccount("first", Long.MAX_VALUE, "refresh", null, null))
    protected val auth = FakeAuthServer().apply {
        onRefresh = { TokenGrant("fresh", Long.MAX_VALUE, "rotated", null) }
        onExchange = { TokenGrant("second", Long.MAX_VALUE, "new", null) }
    }
    protected var clock = 1_000_000L
    protected val session = AccountSession(tokens, auth, now = { clock }, elapsedMs = { System.nanoTime() / 1_000_000 })
    protected val view = MutableStateFlow(CollectionView())
    protected val requests = CopyOnWriteArrayList<String>()
    protected val versions = CopyOnWriteArrayList<String?>()
    protected val choices = mutableMapOf<String, String?>()
    private val formerMains = mutableMapOf<String, Set<String>>()
    protected val last = mutableMapOf<String, Long>()
    /** What was asked of WorkManager, in order. */
    protected val jobs = CopyOnWriteArrayList<String>()
    protected var every = 5.minutes
    protected var alarms = 0
    protected val freeFailures = CopyOnWriteArrayList<Exception>()
    protected val adoptFailures = CopyOnWriteArrayList<Exception>()
    protected val widgetClears = CopyOnWriteArrayList<Boolean>()
    protected var homeRole = "editor"
    protected var homeName = "Home"
    protected var homeOwner = true
    protected var settings: String? = null
    protected var photo = byteArrayOf()
    protected var before: suspend (String) -> HttpStatusCode? = { null }
    protected var leftShared = false
    protected var loseLeaveAnswer = false
    protected val client = HttpClient(MockEngine { request ->
        val token = request.headers[HttpHeaders.Authorization]!!.removePrefix("Bearer ")
        val path = request.url.encodedPath
        val call = "$token ${request.method.value} $path"
        requests.add(call)
        versions.add(request.headers["X-Stikling-Android"])
        if (path == "/me/settings" && request.method == HttpMethod.Put) {
            settingsConditions.add(request.headers[HttpHeaders.IfNoneMatch])
        }
        val error = before(call)
        val who = if (token == "second") other else person
        when {
            error != null -> respond("", error)
            path == "/collections/$shared/leave" -> {
                leftShared = true
                if (loseLeaveAnswer) throw IOException("The answer was lost.")
                respond("", HttpStatusCode.NoContent)
            }
            path == "/me" && leftShared -> respond("""{"personId":"$who","collections":[
                {"id":"$home","name":"Home","role":"editor","isOwner":true}]}""")
            path == "/me" && noCollections -> respond("""{"personId":"$who","collections":[]}""")
            path == "/me" && role != null -> respond("""{"personId":"$who","collections":[
                {"id":"$shared","name":"Work","role":"$role"}$joined]}""")
            path == "/me" -> respond("""{"personId":"$who","collections":[
                {"id":"$shared","name":"Work","role":"viewer"},
                {"id":"$home","name":"$homeName","role":"$homeRole","isOwner":$homeOwner}]}""")
            path == "/me/settings" && request.method == HttpMethod.Put -> {
                val body = request.body.toByteArray().decodeToString()
                settingsPuts.add(body)
                respond(body)
            }
            path == "/me/settings" && settings != null -> respond(checkNotNull(settings))
            path == "/me/settings" -> respond("", HttpStatusCode.NoContent)
            path == "/collections/$home/records" && request.method == HttpMethod.Get -> {
                pulls += checkNotNull(request.url.parameters["after"])
                val next = checkNotNull(request.url.parameters["after"]).toInt() + 1
                val records = if (next < pages) earlier else incoming
                respond("""{"records":[$records],"next":$next,"more":${next < pages}}""")
            }
            path.endsWith("/records") && request.method == HttpMethod.Get ->
                respond("""{"records":[],"next":1,"more":false}""")
            path.endsWith("/records") -> {
                pushes.add(request.body.toByteArray().decodeToString())
                respond("""{"newer":[],"refused":[$refused]}""")
            }
            path.endsWith("/full") && request.method == HttpMethod.Get -> respond(photo)
            path.endsWith("/photos/stored") -> respond("""{"photos":[]}""")
            path.endsWith("/files/stored") -> respond("""{"files":[]}""")
            else -> respond("")
        }
    })

    protected fun exercise(block: suspend AppSync.() -> Unit) = runBlocking {
        withTimeout(15_000) {
            media = openMedia()
            files = media
            val sync = newSync()
            try {
                sync.block()
            } finally {
                coroutineContext.cancelChildren()
                client.close()
            }
        }
    }

    protected suspend fun AppSync.finished() = state.first { !it.running && (it.failed || it.lastSuccess != null) }

    // A run can start and end between two looks at the state, so waiting for it to be running can
    // wait forever. Hold the run at its first request until it has been seen, then let it finish.
    protected suspend fun AppSync.refreshed(): SyncStatus {
        val seen = CompletableDeferred<Unit>()
        val inner = before
        before = { call ->
            seen.await()
            inner(call)
        }
        refresh()
        state.first { it.running }
        before = inner
        seen.complete(Unit)
        return state.first { !it.running }
    }

    protected fun kotlinx.coroutines.CoroutineScope.newSync(account: AccountSession = session) = AppSync(
                this, account, { db }, { files }, { Accounts.api(account, it, client) }, view,
                last::get, { key, time -> last[key] = time }, {}, { alarms++ },
                choices::get, { who, id -> choices[who] = id },
                readFormerMains = { who -> formerMains[who].orEmpty() },
                saveFormerMains = { who, ids -> formerMains[who] = ids },

                jobs = object : SyncJobs {
                    override fun queue() { jobs += "queue" }
                    override fun cancel() { jobs += "cancel" }
                },
                refreshWidgets = { widgetClears += it },
                every = every,
                freeFailed = { freeFailures += it },
                adoptFailed = { adoptFailures += it },
                forget = { choices.remove(it.id) },
                sendPageRenames = { _, _, id -> if (id == home) sendRenames() },
                pageRenames = { if (it == own) renames else emptySet() },
            )

    protected suspend fun signedOutData() {
        store.saveLocal(listOf("plants", "files", "photos", "futureKind").map { record(it, raw) })
        store.saveLocal(listOf(record("settings", personal, MainSpaces.person)))
        media.putFile(MainSpaces.collection, id(7), byteArrayOf(1))
        media.putPhoto(MainSpaces.collection, id(7), byteArrayOf(2), byteArrayOf(3))
    }

    protected suspend fun checkMoved() {
        val source = MainSpaces.collection
        assertEquals(raw, store.list(own, "plants").single().json)
        assertEquals(raw, store.pending(own, setOf("futureKind"), 10, null).single().record?.json)
        assertArrayEquals(byteArrayOf(1), media.file(own, id(7)))
        assertArrayEquals(byteArrayOf(2), media.photo(own, id(7), PhotoSize.Full))
        assertArrayEquals(byteArrayOf(3), media.photo(own, id(7), PhotoSize.Thumbnail))
        assertNull(media.file(source, id(7)))
        assertNull(media.photo(source, id(7), PhotoSize.Full))
        assertNull(media.photo(source, id(7), PhotoSize.Thumbnail))
        assertTrue(media.fileUploads(source, null, 10).isEmpty())
        assertTrue(media.photoUploads(source, null, 10).isEmpty())
        assertTrue(store.pending(source, setOf("files", "photos", "plants", "futureKind"), 10, null).isEmpty())
        assertTrue(store.list(MainSpaces.person, "settings").isEmpty())
        assertTrue(store.list(source, "plants").isEmpty())
        assertTrue(pushes.single().contains(raw))
        assertFalse(pushes.single().contains("futureKind"))
        assertTrue("first POST /collections/$home/records" in requests)
        assertTrue("first PUT /collections/$home/photos/${id(7)}/thumb" in requests)
        assertTrue("first PUT /collections/$home/photos/${id(7)}/full" in requests)
        assertTrue("first PUT /collections/$home/files/${id(7)}" in requests)
        assertTrue(requests.none { own.id in it })
    }

    protected suspend fun AppSync.allowWaiting(id: String) {
        val question = state.first { !it.running && it.phoneCopy?.keptApart == false }.phoneCopy!!
        assertEquals(id, question.destination.id)
        answerPhoneCopy(question, combine = true)
    }
}

internal class AppSyncTest : AppSyncFixture() {
    @Test
    fun aBackgroundSyncAndALocalWriteRefreshTheWidgetButACacheReadDoesNot() = exercise {
        tokens.saved = tokens.saved!!.copy(personId = person, mainCollectionId = home)
        store.saveDirectory(CollectionDirectory(person, listOf(Membership(home, "Home", CollectionRole.Editor))))
        cachedForReminder()
        assertTrue(widgetClears.isEmpty())
        assertTrue(runJob())
        assertEquals(listOf(false), widgetClears)
        localWrite(active())
        assertEquals(listOf(false, false), widgetClears)
    }

    @Test
    fun signingOutWithoutAMembershipRefreshesTheLocalWidget() = exercise {
        assertNull(cachedForReminder())
        assertTrue(state.value.signedIn)
        session.signOut()
        assertEquals(listOf(true), widgetClears)
        assertEquals(MainSpaces.collection, cachedForReminder()?.space)
    }

    @Test
    fun switchingAccountsClearsTheWidgetBeforeTheNewAccountHasAnyData() = exercise {
        shown()
        val first = checkNotNull(finished().active)
        val waiting = CompletableDeferred<Unit>()
        before = {
            waiting.await()
            null
        }
        widgetClears.clear()
        session.finishSignIn(null)
        assertEquals(listOf(true), widgetClears)
        assertNull(state.value.active)
        ifCurrent(first) { error("The old account cannot publish its widget.") }
        waiting.complete(Unit)
        assertEquals(other, finished().active?.personId)
        assertEquals(listOf(true, false), widgetClears)
        ifCurrent(first) { error("The same collection belongs to a different account now.") }
    }

    @Test
    fun receivingACopyWaitsForWhatWasSavedOnAnotherDevice() = exercise {
        shown()
        val active = checkNotNull(finished().active)
        incoming = """{"kind":"plants","data":$raw}"""
        assertTrue(pullNow(active))
        assertEquals(id(7), store.list(own, "plants").single().key.id)
        before = { throw IOException("offline") }
        assertFalse(pullNow(active))
        session.signOut()
        assertFalse(pullNow(active))
        assertTrue(pullNow(active()))
    }

    @Test
    fun theSyncBeforeSavingACopyCanBeCancelled() = exercise {
        shown()
        val active = checkNotNull(finished().active)
        val syncing = CompletableDeferred<Unit>()
        val resume = CompletableDeferred<Unit>()
        before = {
            syncing.complete(Unit)
            resume.await()
            null
        }
        kotlinx.coroutines.coroutineScope {
            val pulled = async { pullNow(active) }
            syncing.await()
            pulled.cancel()
            pulled.join()
        }
        // Only the wait ends. The sync itself goes on.
        assertTrue(state.value.running)
        resume.complete(Unit)
        assertFalse(state.first { !it.running }.failed)
    }

    @Test
    fun switchingChangesTheViewAndRefreshKeepsTheChoiceForThisPersonOnly() = exercise {
        shown()
        val initial = checkNotNull(finished().active)
        val revision = view.value.revision
        assertEquals(own, initial.space)
        choose(initial, shared)
        assertEquals(shared, choices[person])
        assertNull(choices[other])
        assertEquals(collectionSpace(person, shared), view.value.space)
        assertTrue(view.value.revision > revision)
        assertFalse(active().canEdit)
        choose(initial, home)
        assertEquals(shared, active().collectionId)
        refreshed()
        assertEquals(shared, finished().active?.collectionId)
        assertTrue(runCatching { restore(initial, emptyList(), db) }.exceptionOrNull() is IllegalStateException)
    }

    @Test
    fun interruptedPlantUploadResumesAfterSwitchAndTemporaryReadOnlyAccess() = exercise {
        role = "editor"
        joined = """,{"id":"$home","name":"Home","role":"editor","isOwner":true}"""
        shown()
        choose(checkNotNull(finished().active), shared)
        val work = active()
        assertEquals(collectionSpace(person, shared), work.space)
        assertTrue(work.canEdit)
        val plant = record("plants", """{"id":"${id(7)}","updatedAt":"2026-01-02T00:00:00Z","nickname":"Blue fern"}""", work.space)
        val post = "first POST /collections/$shared/records"
        store.saveLocal(listOf(plant))
        before = { call -> if (call == post) throw IOException("offline before receipt") else null }
        assertTrue(refreshed().failed)
        assertTrue(post in requests)
        assertTrue(store.isPending(plant.key))

        choose(work, home)
        before = { null }
        role = "viewer"
        requests.clear()
        val readOnly = refreshed()
        assertFalse(readOnly.failed)
        assertEquals(0, readOnly.pending)
        assertTrue(store.isPending(plant.key))
        assertEquals(plant.key, store.onlyHere(work.space).turnedAway.single().key)
        val calls = meCalls()
        assertTrue(runJob())
        assertEquals(calls, meCalls())
        assertEquals(home, readOnly.active?.collectionId)
        assertEquals(CollectionRole.Viewer, readOnly.memberships.single { it.id == shared }.role)
        assertTrue(requests.none { it.endsWith("/records") && " POST " in it })
        assertEquals(plant.json, store.find(plant.key)?.json)
        assertTrue(store.list(own, "plants").isEmpty())

        role = "editor"
        choose(active(), shared)
        val restored = refreshed()
        assertEquals(shared, restored.active?.collectionId)
        assertEquals(CollectionRole.Editor, restored.active?.role)
        assertEquals(listOf(post), requests.filter { it.endsWith("/records") && " POST " in it })
        assertTrue(pushes.single().contains(plant.json))
        assertFalse(store.isPending(plant.key))
        assertTrue(store.onlyHere(work.space).records.isEmpty())
    }

    @Test
    fun aRoleRefusalAfterMeWaitsForAnotherSyncWithoutRequestingAJob() = exercise {
        shown()
        finished()
        val plant = record("plants", raw, own)
        store.saveLocal(listOf(plant))
        refused = """{"index":0,"reason":"A helper can't change this kind of record."}"""
        val result = refreshed()
        assertFalse(result.failed)
        assertEquals(0, result.pending)
        assertEquals(1, pushes.size)
        assertEquals(plant.key, store.onlyHere(own).turnedAway.single().key)
        assertTrue(jobs.isEmpty())
        val calls = meCalls()
        assertTrue(runJob())
        assertEquals(calls, meCalls())

        homeRole = "helper"
        refused = ""
        assertEquals(0, refreshed().pending)
        assertEquals(1, pushes.size)
        homeRole = "editor"
        assertFalse(refreshed().failed)
        assertEquals(2, pushes.size)
        assertEquals(pushes.first(), pushes.last())
        assertFalse(store.isPending(plant.key))
        assertTrue(store.onlyHere(own).records.isEmpty())
    }

    @Test
    fun aRefusedRecordDoesNotHoldTagRenamesBackAndOneNotSentCountsAsWaiting() = exercise {
        renames = setOf("1 a")
        sendRenames = { throw IOException("offline") }
        shown()
        finished()
        assertEquals(1, state.value.pending)
        store.saveLocal(listOf(record("plants", raw, own)))
        refused = """{"index":0,"reason":"Not this one."}"""
        sendRenames = { renames = emptySet() }
        refreshed()
        assertEquals(1, pushes.size)
        assertTrue(renames.isEmpty())
    }

    @Test
    fun signedInRestoreChecksMeAgainEvenAfterASuccessfulSync() = exercise {
        shown()
        val editor = checkNotNull(finished().active)
        val count = requests.count { it.endsWith("GET /me") }
        before = { throw IOException() }
        assertTrue(runCatching { restore(editor, emptyList(), db) }.exceptionOrNull() is RestoreNeedsConnection)
        assertTrue(requests.count { it.endsWith("GET /me") } > count)
        before = { null }
        homeRole = "helper"
        assertTrue(runCatching { restore(editor, emptyList(), db) }.exceptionOrNull() is RestoreAccessDenied)
        assertTrue(store.pending(own, setOf("plants"), 10, null).isEmpty())
    }

    @Test
    fun cachedHelperCannotRestoreAndAGoneChoiceFallsBackToTheOwner() = exercise {
        tokens.saved = tokens.saved!!.copy(personId = person)
        choices[person] = shared
        store.saveDirectory(CollectionDirectory(person, listOf(
            Membership(home, "Home", CollectionRole.Editor, isOwner = true),
            Membership(shared, "Work", CollectionRole.Helper),
        )))
        val helper = active()
        assertEquals(shared, helper.collectionId)
        assertFalse(helper.canEdit)
        assertTrue(runCatching { restore(helper, emptyList(), db) }.exceptionOrNull() is IllegalStateException)
        choices[person] = id(99)
        shown()
        assertEquals(own, finished().active?.space)
        assertNull(choices[person])
    }

    /** A photo deleted this long before the last moment it can be put back, or live with no [age]. */
    private suspend fun keptPhoto(n: Int, space: RecordSpace, age: Duration? = null) {
        val deleted = age?.let {
            val at = Instant.fromEpochSeconds((Clock.System.now() - RecentlyRemoved.window - it).epochSeconds)
            ""","deletedAt":"$at""""
        }.orEmpty()
        store.saveLocal(listOf(record("photos", """{"id":"${id(n)}","updatedAt":"2026-01-02T00:00:00Z"$deleted}""", space)))
        media.putPhoto(space, id(n), byteArrayOf(1), byteArrayOf(2), queue = false)
    }

    private suspend fun hasImages(n: Int, space: RecordSpace) =
        media.hasPhoto(space, id(n), PhotoSize.Full) || media.hasPhoto(space, id(n), PhotoSize.Thumbnail)

    private suspend fun until(done: suspend () -> Boolean) {
        while (!done()) delay(10.milliseconds)
    }

    /** Waits for anything that has asked to run between the runs. */
    private suspend fun AppSync.idle() {
        yield()
        betweenRuns(10.seconds) {}
    }

    @Test
    fun oldDeletedPhotosAndFilesAreFreedWithNoSignInOnceNothingElseRuns() = exercise {
        tokens.saved = null
        val space = MainSpaces.collection
        keptPhoto(1, space, age = 1.minutes)
        keptPhoto(2, space, age = (-1).minutes)
        keptPhoto(3, space)
        store.saveLocal(listOf(record("files", raw.replace(id(7), id(4)).replace("}}", """},"deletedAt":"2026-01-02T00:00:00Z"}"""))))
        media.putFile(space, id(4), byteArrayOf(1))
        cachedActive()

        // A backup, a restore or a removal holds the same lock.
        betweenRuns(10.seconds) {
            shown()
            delay(100.milliseconds)
            assertTrue(hasImages(1, space))
        }
        idle()

        assertFalse(hasImages(1, space))
        assertNull(media.file(space, id(4)))
        assertTrue(hasImages(2, space))
        assertTrue(hasImages(3, space))
        assertEquals(3, store.list(space, "photos").size)
        assertTrue(requests.isEmpty())
        assertTrue(freeFailures.isEmpty())
    }

    @Test
    fun eachCollectionThatIsOpenedIsFreedOnceAStart() = exercise {
        val work = collectionSpace(person, shared)
        keptPhoto(1, own, age = 1.minutes)
        keptPhoto(1, work, age = 1.minutes)
        shown()
        val first = checkNotNull(finished().active)
        until { !hasImages(1, own) }
        idle()
        assertTrue(hasImages(1, work))

        choose(first, shared)
        until { !hasImages(1, work) }
        keptPhoto(2, own, age = 1.minutes)
        choose(active(), home)
        hidden()
        shown()
        idle()

        assertTrue(hasImages(2, own))
    }

    @Test
    fun aFailureToFreeIsOnlyNotedAndTheSyncGoesOn() = exercise {
        files = object : MediaStore by media {
            override suspend fun removePhoto(space: RecordSpace, id: String) = throw IOException()
        }
        keptPhoto(1, own, age = 1.minutes)
        shown()
        assertFalse(finished().failed)
        until { freeFailures.isNotEmpty() }
        assertFalse(refreshed().failed)
        assertEquals(1, freeFailures.size)
        assertTrue(hasImages(1, own))
    }

    @Test
    fun alarmOnlyStartupWithAnOlderSignInDoesNotWaitForSync() = exercise {
        assertNull(cachedActive())
        assertTrue(requests.isEmpty())
    }

    @Test
    fun alarmOnlyStartupWithoutMembershipsDoesNotOpenSignedOutRecords() = exercise {
        tokens.saved = tokens.saved!!.copy(personId = person)
        assertNull(cachedActive())
        assertTrue(requests.isEmpty())
    }

    @Test
    fun alarmOnlyStartupUsesTheCachedCollectionWithoutNetworkAccess() = exercise {
        tokens.saved = tokens.saved!!.copy(personId = person)
        store.saveDirectory(CollectionDirectory(person, listOf(Membership(home, "Home", CollectionRole.Editor))))
        assertEquals(own, cachedActive()?.space)
        assertTrue(requests.isEmpty())
    }

    @Test
    fun startupSyncsEveryMembershipAndKeepsUnrelatedDataSeparate() = exercise {
        store.saveLocal(listOf(record("plants", raw, collectionSpace(other, home))))
        media.putFile(MainSpaces.collection, id(7), byteArrayOf(1))
        shown()
        allowWaiting(home)
        val result = finished()
        assertFalse(result.failed)
        assertEquals(own, view.value.space)
        assertEquals(person, tokens.saved?.personId)
        assertEquals(0, result.pending)
        assertEquals(last[person], result.lastSuccess)
        assertTrue(requests.contains("first GET /collections/$shared/records"))
        assertTrue(requests.contains("first GET /collections/$home/records"))
        assertTrue(requests.none { "POST" in it || "PUT" in it })
        assertEquals(raw, store.list(collectionSpace(other, home), "plants").single().json)
        assertTrue(store.list(own, "plants").isEmpty())
        assertEquals(1, media.fileUploads(MainSpaces.collection, null, 10).size)
        assertTrue(alarms > 0)
    }

    @Test
    fun signedOutRecordsAreMergedBeforeTheFirstPush() = exercise {
        signedOutData()
        shown()
        allowWaiting(home)
        val result = finished()
        assertFalse(result.failed)
        assertEquals(0, result.pending)
        checkMoved()
        assertEquals(personal, store.list(result.active!!.person, "settings").single().json)
        assertEquals(listOf(personal), settingsPuts)
        assertEquals(listOf("*"), settingsConditions)
        assertEquals(home, tokens.saved?.mainCollectionId)
        session.signOut()
        assertEquals(MainSpaces.collection, view.value.space)
        assertTrue(store.list(view.value.space, "plants").isEmpty())
    }

    @Test
    fun firstPullKeepsTheNewerVersionOfEachRecordAndSettings() = exercise {
        val older = raw.replace("01-02", "01-01")
        val newer = raw.replace("01-02", "01-03").replace(id(7), id(8))
        store.saveLocal(listOf(record("plants", raw), record("plants", raw.replace(id(7), id(8)))))
        store.saveLocal(listOf(record("settings", personal, MainSpaces.person)))
        settings = personal.replace("01-02", "01-03")
        incoming = """{"kind":"plants","data":$older},{"kind":"plants","data":$newer}"""
        shown()
        allowWaiting(home)
        val result = finished()
        assertFalse(result.failed)
        assertEquals(listOf(raw, newer), store.list(own, "plants").map { it.json })
        assertEquals(settings, store.list(result.active!!.person, "settings").single().json)
        assertTrue(pushes.single().contains(raw))
        assertFalse(pushes.single().contains(id(8)))
        // Nothing of the signed-out settings differed, so only the server's own record goes back.
        assertEquals(listOf(settings), settingsPuts)
    }

    @Test
    fun helperKeepsCollectionSignedOutButSendsPersonalSettings() = exercise {
        signedOutData()
        role = "helper"
        shown()
        allowWaiting(shared)
        val result = finished()
        assertFalse(result.failed)
        assertTrue(result.signedOutLeft)
        assertTrue("first PUT /me/settings" in requests)
        assertTrue(store.list(MainSpaces.person, "settings").isEmpty())
        assertTrue(pushes.isEmpty())
        assertEquals(raw, store.list(MainSpaces.collection, "plants").single().json)
        assertEquals(1, media.photoUploads(MainSpaces.collection, null, 10).size)
        assertEquals(1, media.fileUploads(MainSpaces.collection, null, 10).size)
        assertNull(tokens.saved?.mainCollectionId)
        // Another try can't help before the role changes, so no job is asked for one and no screen reads again.
        assertTrue(jobs.isEmpty())
        val calls = meCalls()
        assertTrue(runJob())
        assertEquals(calls, meCalls())
        val revision = view.value.revision
        syncAgain()
        assertTrue(state.value.signedOutLeft)
        assertEquals(revision, view.value.revision)
    }

    @Test
    fun signedOutRecordsMoveOnceTheHelperBecomesAnEditor() = exercise {
        signedOutData()
        role = "helper"
        shown()
        allowWaiting(shared)
        assertTrue(finished().signedOutLeft)
        role = "editor"
        syncAgain()
        val target = collectionSpace(person, shared)
        assertFalse(state.value.signedOutLeft)
        assertEquals(shared, tokens.saved?.mainCollectionId)
        assertEquals(raw, store.list(target, "plants").single().json)
        assertTrue(store.list(MainSpaces.collection, "plants").isEmpty())
        assertArrayEquals(byteArrayOf(1), media.file(target, id(7)))
        assertTrue(pushes.single().contains(raw))
    }

    @Test
    fun signedOutRecordsMoveIntoTheFirstCollectionThePersonCanEditAndItOpens() = exercise {
        signedOutData()
        role = "viewer"
        shown()
        allowWaiting(shared)
        assertTrue(finished().signedOutLeft)
        joined = """,{"id":"$home","name":"Home","role":"editor","isOwner":true}"""
        syncAgain()
        allowWaiting(home)
        finished()
        assertFalse(state.value.signedOutLeft)
        assertEquals(home, state.value.active?.collectionId)
        assertEquals(home, tokens.saved?.mainCollectionId)
        checkMoved()
    }

    @Test
    fun aSharedCollectionToEditTakesThemWhenThePersonOwnsNone() = exercise {
        signedOutData()
        role = "viewer"
        joined = """,{"id":"$home","name":"Home","role":"editor"}"""
        shown()
        allowWaiting(home)
        assertFalse(finished().signedOutLeft)
        assertEquals(home, state.value.active?.collectionId)
        checkMoved()
    }

    @Test
    fun recordsLeftBehindByAnOlderVersionAreAnnouncedOfflineAndMoveLater() = exercise {
        // The older version saved the viewer's collection as the main one and never looked again.
        tokens.saved = tokens.saved!!.copy(personId = person, mainCollectionId = shared)
        store.saveDirectory(CollectionDirectory(person, listOf(Membership(shared, "Work", CollectionRole.Viewer))))
        signedOutData()
        role = "viewer"
        before = { throw IOException() }
        shown()
        assertTrue(finished().signedOutLeft)
        before = { null }
        syncAgain()
        assertTrue(state.value.signedOutLeft)
        joined = """,{"id":"$home","name":"Home","role":"editor","isOwner":true}"""
        syncAgain()
        allowWaiting(home)
        finished()
        assertFalse(state.value.signedOutLeft)
        assertEquals(home, tokens.saved?.mainCollectionId)
        checkMoved()
    }

    @Test
    fun onlyDeletedRecordsLeftSignedOutAreNotAnnounced() = exercise {
        store.saveLocal(listOf(record("plants", raw.replace("}}", """},"deletedAt":"2026-01-02T00:00:00Z"}"""))))
        role = "viewer"
        shown()
        allowWaiting(shared)
        assertFalse(finished().signedOutLeft)
        assertEquals(shared, tokens.saved?.mainCollectionId)
    }

    @Test
    fun anOldMainThatLeftMeStaysAnnouncedUntilThereIsSomewhereToMoveIt() = exercise {
        val gone = id(9)
        val old = collectionSpace(person, gone)
        tokens.saved = tokens.saved!!.copy(personId = person, mainCollectionId = gone)
        store.saveLocal(listOf(record("plants", raw, old)))
        role = "viewer"
        shown()
        allowWaiting(shared)
        assertTrue(finished().signedOutLeft)
        assertEquals(gone, tokens.saved?.mainCollectionId)
        assertEquals(raw, store.list(old, "plants").single().json)
        joined = """,{"id":"$home","name":"Home","role":"editor","isOwner":true}"""
        syncAgain()
        allowWaiting(home)
        finished()
        assertFalse(state.value.signedOutLeft)
        assertEquals(home, tokens.saved?.mainCollectionId)
        assertEquals(raw, store.list(own, "plants").single().json)
    }

    private suspend fun recordsInAMainThatLeft() {
        tokens.saved = tokens.saved!!.copy(personId = person, mainCollectionId = id(9))
        store.saveDirectory(CollectionDirectory(person, listOf(
            Membership(id(9), "Old", CollectionRole.Viewer, gone = true),
            Membership(shared, "Work", CollectionRole.Viewer),
        )))
        store.saveLocal(listOf(record("plants", raw, collectionSpace(person, id(9)))))
        role = "viewer"
    }

    @Test
    fun recordsInAMainThatLeftAreAnnouncedWhenTheAppStartsOffline() = exercise {
        recordsInAMainThatLeft()
        cachedForReminder()
        assertTrue(state.value.signedOutLeft)
        assertTrue(requests.isEmpty())
    }

    @Test
    fun aSyncThatFailsKeepsAnnouncingRecordsInAMainThatLeft() = exercise {
        recordsInAMainThatLeft()
        shown()
        allowWaiting(shared)
        assertTrue(finished().signedOutLeft)
        before = { throw IOException() }
        assertTrue(refreshed().signedOutLeft)
    }

    @Test
    fun mediaThatAlreadyMovedIsFreedAlsoWhenThePersonCanNoLongerEdit() = exercise {
        signedOutData()
        role = "editor"
        files = object : MediaStore by media {
            override suspend fun removeFile(space: RecordSpace, id: String) = throw IOException("process died")
            override suspend fun removePhoto(space: RecordSpace, id: String) = throw IOException("process died")
        }
        shown()
        allowWaiting(shared)
        finished()
        val target = collectionSpace(person, shared)
        val source = MainSpaces.collection
        assertEquals(raw, store.list(target, "plants").single().json)
        assertArrayEquals(byteArrayOf(1), media.file(source, id(7)))
        files = media
        role = "helper"
        syncAgain()
        assertFalse(state.value.signedOutLeft)
        assertNull(media.file(source, id(7)))
        for (size in PhotoSize.entries) assertNull(media.photo(source, id(7), size))
        assertTrue(store.pending(source, setOf("files", "photos"), 10, null).isEmpty())
        assertArrayEquals(byteArrayOf(1), media.file(target, id(7)))
        assertArrayEquals(byteArrayOf(2), media.photo(target, id(7), PhotoSize.Full))
    }

    @Test
    fun unclaimedDataWaitsForACollectionAndItsAnswer() = exercise {
        signedOutData()
        noCollections = true
        shown()
        val result = state.first { !it.running && it.phoneCopyNeedsMembership }
        assertTrue(requests.all { it.endsWith(" GET /me") })
        assertFalse(result.failed)
        assertTrue(result.signedOutLeft)
        assertTrue(settingsPuts.isEmpty())
        assertEquals(personal, store.list(MainSpaces.person, "settings").single().json)
        assertEquals(raw, store.list(MainSpaces.collection, "plants").single().json)
        assertArrayEquals(byteArrayOf(1), media.file(MainSpaces.collection, id(7)))
        assertNull(tokens.saved?.mainCollectionId)
        noCollections = false
        syncAgain()
        allowWaiting(home)
        finished()
        assertFalse(state.value.signedOutLeft)
        checkMoved()
    }

    @Test
    fun signingInWithNothingSignedOutSendsNothingAndRemembersTheMain() = exercise {
        shown()
        val result = finished()
        assertFalse(result.failed)
        assertEquals(home, tokens.saved?.mainCollectionId)
        assertEquals(home, result.active?.collectionId)
        assertTrue(requests.none { "POST" in it || "PUT" in it })
        assertTrue(store.list(own, "plants").isEmpty())
        assertTrue(media.fileUploads(own, null, 10).isEmpty())
    }

    @Test
    fun resumedSignInKeepsItsMain() = exercise {
        tokens.saved = tokens.saved!!.copy(personId = person, mainCollectionId = shared)
        shown()
        val result = finished()
        assertFalse(result.failed)
        assertFalse(result.signedOutLeft)
        assertEquals(shared, result.active?.collectionId)
        assertEquals(shared, tokens.saved?.mainCollectionId)
        assertTrue(pushes.isEmpty())
    }

    // Wait for this run's own /me call. Waiting for the running flag could miss a run that is already over.
    private suspend fun AppSync.syncAgain() {
        val before = requests.count { it.endsWith(" GET /me") }
        refresh()
        while (requests.count { it.endsWith(" GET /me") } == before) delay(5)
        state.first { !it.running }
    }

    @Test
    fun aFailedMoveStillOpensAndSyncsTheCollectionThenRetries() = exercise {
        signedOutData()
        files = object : MediaStore by media {
            override suspend fun putFile(space: RecordSpace, id: String, bytes: ByteArray) {
                media.putFile(space, id, bytes)
                throw IOException()
            }
        }
        shown()
        allowWaiting(home)
        val result = finished()
        assertFalse(result.failed)
        assertTrue(result.signedOutLeft)
        assertEquals(home, result.active?.collectionId)
        assertTrue("first GET /collections/$home/records" in requests)
        assertTrue(pushes.isEmpty())
        assertNull(tokens.saved?.mainCollectionId)
        // Nobody has to open the app for the next try, and a job that finds it failed asks for one too.
        assertEquals(listOf("queue"), jobs)
        assertFalse(runJob())
        assertEquals(listOf("queue"), jobs)
        // The copy of a move that did not happen is freed.
        assertNull(media.file(own, id(7)))
        assertTrue(media.fileUploads(own, null, 10).isEmpty())
        assertEquals(1, media.fileUploads(MainSpaces.collection, null, 10).size)
        assertEquals(raw, store.list(MainSpaces.collection, "plants").single().json)
        files = media
        syncAgain()
        assertFalse(state.value.signedOutLeft)
        checkMoved()
    }

    @Test
    fun aFullDiskDuringTheCopyLeavesNoCopiesAndTheNextSyncMovesEverything() = exercise {
        signedOutData()
        files = object : MediaStore by media {
            override suspend fun putPhoto(
                space: RecordSpace, id: String, full: ByteArray, thumbnail: ByteArray?, queue: Boolean,
            ) = throw IOException("No space left on device")
        }
        shown()
        allowWaiting(home)
        val result = finished()
        assertFalse(result.failed)
        assertTrue(result.signedOutLeft)
        assertEquals(home, result.active?.collectionId)
        assertNull(media.file(own, id(7)))
        assertFalse(media.hasPhoto(own, id(7), PhotoSize.Full))
        assertTrue(media.fileUploads(own, null, 10).isEmpty())
        assertEquals(raw, store.list(MainSpaces.collection, "plants").single().json)
        assertArrayEquals(byteArrayOf(1), media.file(MainSpaces.collection, id(7)))
        files = media
        syncAgain()
        assertFalse(state.value.signedOutLeft)
        checkMoved()
    }

    @Test
    fun aCopyLeftByAProcessDeathIsFreedByTheNextRunAndNothingElse() = exercise {
        signedOutData()
        // A photo taken while signed in, whose record is still being saved. The move did not copy it.
        media.putPhoto(own, id(9), byteArrayOf(9), byteArrayOf(8))
        // The copy is made, then the process dies: nothing after it runs, not even the cleanup.
        files = object : MediaStore by media {
            override suspend fun putFile(space: RecordSpace, id: String, bytes: ByteArray) {
                media.putFile(space, id, bytes)
                throw IOException("process died")
            }
            override suspend fun removeFile(space: RecordSpace, id: String) = throw IOException("process died")
            override suspend fun removePhoto(space: RecordSpace, id: String) = throw IOException("process died")
        }
        shown()
        allowWaiting(home)
        assertTrue(finished().signedOutLeft)
        val journal = RecordSpace(RecordOwner.Collection, "media-copies")
        assertEquals(1, store.list(journal, "mediaCopy").size)
        assertArrayEquals(byteArrayOf(1), media.file(own, id(7)))
        assertEquals(raw, store.list(MainSpaces.collection, "plants").single().json)
        // After the restart this person can't take the collection, so only the cleanup runs.
        files = media
        homeRole = "helper"
        syncAgain()
        assertNull(media.file(own, id(7)))
        assertTrue(media.fileUploads(own, null, 10).isEmpty())
        assertTrue(store.list(journal, "mediaCopy").isEmpty())
        assertArrayEquals(byteArrayOf(9), media.photo(own, id(9), PhotoSize.Full))
        assertArrayEquals(byteArrayOf(1), media.file(MainSpaces.collection, id(7)))
        assertEquals(raw, store.list(MainSpaces.collection, "plants").single().json)
    }

    private suspend fun thumbnailOnly() {
        store.saveLocal(listOf(record("photos", raw)))
        media.putFetchedPhoto(MainSpaces.collection, id(7), PhotoSize.Thumbnail, byteArrayOf(3))
    }

    @Test
    fun aThumbnailOnlyPhotoIsCopiedAndSent() = exercise {
        thumbnailOnly()
        shown()
        allowWaiting(home)
        assertFalse(finished().signedOutLeft)
        assertArrayEquals(byteArrayOf(3), media.photo(own, id(7), PhotoSize.Thumbnail))
        assertFalse(media.hasPhoto(own, id(7), PhotoSize.Full))
        assertFalse(media.hasPhoto(MainSpaces.collection, id(7), PhotoSize.Thumbnail))
        assertEquals(listOf("first PUT /collections/$home/photos/${id(7)}/thumb"), requests.filter { "/photos/${id(7)}/" in it })
        assertTrue(media.photoUploads(own, null, 10).isEmpty())
    }

    @Test
    fun aDamagedCopyInTheCollectionIsReplacedBeforeTheOriginalIsFreed() = exercise {
        signedOutData()
        val full = byteArrayOf(-1, -40, -1, 5)
        val file = "%PDF-whole".encodeToByteArray()
        media.putPhoto(MainSpaces.collection, id(7), full, full)
        media.putFile(MainSpaces.collection, id(7), file)
        for (size in PhotoSize.entries) media.putFetchedPhoto(own, id(7), size, byteArrayOf())
        media.putFetchedFile(own, id(7), byteArrayOf())
        shown()
        allowWaiting(home)
        assertFalse(finished().signedOutLeft)
        for (size in PhotoSize.entries) {
            assertArrayEquals(full, media.photo(own, id(7), size))
            assertNull(media.photo(MainSpaces.collection, id(7), size))
        }
        assertArrayEquals(file, media.file(own, id(7)))
        assertNull(media.file(MainSpaces.collection, id(7)))
    }

    @Test
    fun aThumbnailOnlyCopyOfAMoveThatFailsIsFreed() = exercise {
        thumbnailOnly()
        files = object : MediaStore by media {
            override suspend fun putFetchedPhoto(space: RecordSpace, id: String, size: PhotoSize, bytes: ByteArray) {
                media.putFetchedPhoto(space, id, size, bytes)
                throw IOException("No space left on device")
            }
        }
        shown()
        allowWaiting(home)
        assertTrue(finished().signedOutLeft)
        assertFalse(media.hasPhoto(own, id(7), PhotoSize.Thumbnail))
        assertEquals(raw, store.list(MainSpaces.collection, "photos").single().json)
        assertTrue(media.hasPhoto(MainSpaces.collection, id(7), PhotoSize.Thumbnail))
        files = media
        syncAgain()
        assertFalse(state.value.signedOutLeft)
        assertArrayEquals(byteArrayOf(3), media.photo(own, id(7), PhotoSize.Thumbnail))
    }

    @Test
    fun aSourceFileThatCannotBeDeletedAfterTheMoveIsFreedOnTheNextSync() = exercise {
        signedOutData()
        files = object : MediaStore by media {
            override suspend fun removeFile(space: RecordSpace, id: String) {
                media.removeFile(space, id)
                throw IOException()
            }
        }
        shown()
        allowWaiting(home)
        val result = finished()
        assertFalse(result.failed)
        assertTrue(result.signedOutLeft)
        assertEquals(home, result.active?.collectionId)
        assertNull(tokens.saved?.mainCollectionId)
        assertTrue(store.list(MainSpaces.collection, "plants").isEmpty())
        assertEquals(1, pushes.size)
        assertNull(media.file(MainSpaces.collection, id(7)))
        assertTrue(media.hasPhoto(MainSpaces.collection, id(7), PhotoSize.Full))
        assertTrue("first PUT /collections/$home/photos/${id(7)}/full" in requests)
        files = media
        syncAgain()
        assertFalse(state.value.signedOutLeft)
        checkMoved()
    }

    @Test
    fun anUnreadableSignedOutRowStaysAndTheCollectionStillSyncs() = exercise {
        signedOutData()
        db = object : SignInStore by store {
            override suspend fun moveSignedOut(source: RecordSpace, target: RecordSpace, zone: TimeZone, discard: Boolean) =
                store.moveSignedOut(source, target, zone, discard) + 1
        }
        shown()
        allowWaiting(home)
        val result = finished()
        assertFalse(result.failed)
        assertTrue(result.signedOutLeft)
        assertEquals(home, result.active?.collectionId)
        assertTrue("first GET /collections/$home/records" in requests)
        assertNull(tokens.saved?.mainCollectionId)
        assertEquals(raw, store.list(own, "plants").single().json)
        // Trying again can't make the row readable.
        assertTrue(jobs.isEmpty())
        assertTrue(runJob())
    }

    @Test
    fun signingOutDuringACopyLeavesTheSignedOutCollectionIntact() = exercise {
        signedOutData()
        val reading = CompletableDeferred<Unit>()
        val resume = CompletableDeferred<Unit>()
        val returned = CompletableDeferred<Unit>()
        files = object : MediaStore by media {
            override suspend fun file(space: RecordSpace, id: String) = withContext(NonCancellable) {
                reading.complete(Unit)
                resume.await()
                media.file(space, id).also { returned.complete(Unit) }
            }
        }
        shown()
        allowWaiting(home)
        reading.await()
        session.signOut()
        resume.complete(Unit)
        returned.await()
        assertNull(media.file(own, id(7)))
        assertEquals(MainSpaces.collection, view.value.space)
        assertEquals(raw, store.list(MainSpaces.collection, "plants").single().json)
        assertTrue(store.list(own, "plants").isEmpty())
        assertArrayEquals(byteArrayOf(1), media.file(MainSpaces.collection, id(7)))
        assertTrue(media.hasPhoto(MainSpaces.collection, id(7), PhotoSize.Full))
        assertTrue(pushes.isEmpty())
    }

    private val full = """{"id":"$SETTINGS_ID","createdAt":"2026-01-01T00:00:00Z","updatedAt":"2026-01-03T00:00:00Z",
        "notifyEnabled":false,"theme":"dark","sort":"name","nested":{"a":1,"b":2},"future":42}""".replace("\n", "")
    private val sparse = """{"id":"$SETTINGS_ID","createdAt":"2026-01-04T00:00:00Z","updatedAt":"2026-01-04T00:00:00Z",
        "notifyEnabled":true,"nested":{"b":3}}""".replace("\n", "")

    @Test
    fun aSparseSignedOutReminderEditOnlyPatchesTheServersSettings() = exercise {
        settings = full
        store.saveLocal(listOf(record("settings", sparse, MainSpaces.person)))
        shown()
        val result = finished()
        assertFalse(result.failed)
        assertFalse(result.signedOutLeft)
        val mine = store.list(result.active!!.person, "settings").single().data
        assertEquals(JsonPrimitive("dark"), mine["theme"])
        assertEquals(JsonPrimitive("name"), mine["sort"])
        assertEquals(JsonPrimitive(42), mine["future"])
        assertEquals(JsonPrimitive(true), mine["notifyEnabled"])
        assertEquals(JsonPrimitive(1), mine["nested"]!!.jsonObject["a"])
        assertEquals(JsonPrimitive(3), mine["nested"]!!.jsonObject["b"])
        assertEquals(JsonPrimitive("2026-01-01T00:00:00Z"), mine["createdAt"])
        assertTrue(mine["updatedAt"]!!.jsonPrimitive.content > "2026-01-04")
        val sent = settingsPuts.single()
        assertTrue(sent.contains("\"theme\":\"dark\""))
        assertTrue(sent.contains("\"notifyEnabled\":true"))
        assertTrue(store.list(MainSpaces.person, "settings").isEmpty())
        assertTrue(store.pending(MainSpaces.person, setOf("settings"), 10, null).isEmpty())
        assertEquals(home, tokens.saved?.mainCollectionId)
    }

    @Test
    fun settingsStaySignedOutWhenTheServerCannotBeAskedButTheRecordsStillMove() = exercise {
        signedOutData()
        before = { call -> if (call.endsWith("GET /me/settings")) HttpStatusCode.InternalServerError else null }
        shown()
        allowWaiting(home)
        val result = finished()
        assertTrue(result.signedOutLeft)
        assertEquals(home, result.active?.collectionId)
        assertEquals(personal, store.list(MainSpaces.person, "settings").single().json)
        assertTrue(settingsPuts.isEmpty())
        assertEquals(raw, store.list(own, "plants").single().json)
        assertNull(tokens.saved?.mainCollectionId)
        before = { null }
        settings = full
        syncAgain()
        assertFalse(state.value.signedOutLeft)
        assertTrue(store.list(MainSpaces.person, "settings").isEmpty())
        val mine = store.list(result.active!!.person, "settings").single().data
        assertEquals(JsonPrimitive("dark"), mine["theme"])
        assertEquals(JsonPrimitive(42), mine["future"])
        assertEquals(home, tokens.saved?.mainCollectionId)
    }

    @Test
    fun aRefusedLeaveKeepsTheOriginalMainAndMembership() = exercise {
        role = "viewer"
        shown()
        val active = checkNotNull(finished().active)
        val warning = beforeLeaving(active)
        before = { if (it.endsWith("/leave")) HttpStatusCode.Conflict else null }
        val error = runCatching { leave(active, warning) }.exceptionOrNull()
        assertEquals(409, (error as app.stikling.core.sync.SyncHttpException).status)
        syncAgain()
        assertEquals(shared, tokens.saved?.mainCollectionId)
        assertEquals(active, state.value.active)
        assertFalse(leftShared)
    }

    /** Opens the shared collection as the main one, with a change on the phone that can't be sent. */
    private suspend fun AppSync.openShared(): ActiveRecords {
        role = "viewer"
        joined = """,{"id":"$home","name":"Home","role":"editor","isOwner":true}"""
        tokens.saved = tokens.saved!!.copy(personId = person, mainCollectionId = shared)
        store.saveLocal(listOf(record("plants", raw, collectionSpace(person, shared))))
        shown()
        return checkNotNull(finished().active).also { assertEquals(shared, it.collectionId) }
    }

    private suspend fun nothingAdopted() {
        assertEquals(raw, store.list(collectionSpace(person, shared), "plants").single().json)
        assertTrue(store.list(own, "plants").isEmpty())
        assertTrue(pushes.isEmpty())
    }

    @Test
    fun aLeaveWithoutConnectionOrWithAServerErrorKeepsTheCollectionOpen() = exercise {
        val active = openShared()
        val warning = beforeLeaving(active)
        for (fail in listOf<() -> HttpStatusCode?>({ throw IOException("offline") }, { HttpStatusCode.ServiceUnavailable })) {
            // Nothing answers, so the sync after the leave can't tell either.
            before = { fail() }
            assertTrue(runCatching { leave(active, warning) }.isFailure)
            syncAgain()
            assertEquals(active, state.value.active)
            assertEquals(shared, tokens.saved?.mainCollectionId)
            assertEquals(setOf(shared), tokens.saved?.leaving?.keys)
        }
        before = { null }
        syncAgain()
        assertFalse(leftShared)
        assertEquals(active, state.value.active)
        assertEquals(shared, tokens.saved?.mainCollectionId)
        // The request can still be on its way, so the mark stays until it can't be.
        assertEquals(setOf(shared), tokens.saved?.leaving?.keys)
        clock += 11 * 60_000L
        syncAgain()
        assertEquals(emptySet<String>(), tokens.saved?.leaving?.keys)
        assertEquals(active, state.value.active)
        nothingAdopted()
    }

    @Test
    fun aFailedTokenRefreshDuringALeaveKeepsTheCollectionOpen() = exercise {
        val active = openShared()
        val warning = beforeLeaving(active)
        auth.onRefresh = { throw RefreshNotSentException(IOException("offline")) }
        clock = Long.MAX_VALUE
        assertTrue(runCatching { leave(active, warning) }.isFailure)
        assertFalse(leftShared)
        assertEquals(active, state.value.active)
        assertEquals(shared, tokens.saved?.mainCollectionId)
        nothingAdopted()
    }

    @Test
    fun aLeaveWhoseAnswerWasLostIsSettledByTheNextSyncWithoutAdoption() = exercise {
        val active = openShared()
        val warning = beforeLeaving(active)
        loseLeaveAnswer = true
        before = { if (it.endsWith(" GET /me")) HttpStatusCode.ServiceUnavailable else null }
        assertTrue(runCatching { leave(active, warning) }.isFailure)
        assertTrue(leftShared)
        assertEquals(active, state.value.active)
        // Trying again is refused, since the person is no longer in it. That must not undo the mark.
        before = { if (it.endsWith(" GET /me")) HttpStatusCode.ServiceUnavailable else if (it.endsWith("/leave")) HttpStatusCode.Forbidden else null }
        assertTrue(runCatching { leave(active, warning) }.isFailure)
        before = { null }
        syncAgain()
        assertEquals(home, state.value.active?.collectionId)
        assertEquals(home, tokens.saved?.mainCollectionId)
        assertEquals(emptySet<String>(), tokens.saved?.leaving?.keys)
        nothingAdopted()
    }

    @Test
    fun anAppStoppedDuringALeaveOpensTheSameCollectionUntilTheServerAnswers() = exercise {
        val mine = listOf(Membership(shared, "Work", CollectionRole.Viewer), Membership(home, "Home", CollectionRole.Editor, isOwner = true))
        tokens.saved = tokens.saved!!.copy(personId = person, mainCollectionId = shared, leaving = mapOf(shared to clock))
        store.saveDirectory(CollectionDirectory(person, mine))
        store.saveLocal(listOf(record("plants", raw, collectionSpace(person, shared))))
        before = { throw IOException("offline") }
        shown()
        state.first { it.failed }
        assertEquals(shared, state.value.active?.collectionId)
        leftShared = true
        before = { null }
        syncAgain()
        assertEquals(home, state.value.active?.collectionId)
        assertEquals(home, tokens.saved?.mainCollectionId)
        nothingAdopted()
    }

    @Test
    fun anAppStoppedJustAfterALeaveOpensAnotherCollectionAndSaysNothingWaits() = exercise {
        val mine = listOf(Membership(shared, "Work", CollectionRole.Viewer, gone = true), Membership(home, "Home", CollectionRole.Editor, isOwner = true))
        tokens.saved = tokens.saved!!.copy(personId = person, mainCollectionId = shared, leaving = mapOf(shared to clock))
        store.saveDirectory(CollectionDirectory(person, mine))
        store.saveLocal(listOf(record("plants", raw, collectionSpace(person, shared))))
        before = { throw IOException("offline") }
        shown()
        val offline = state.first { it.failed && !it.running }
        assertEquals(home, offline.active?.collectionId)
        assertFalse(offline.signedOutLeft)
        leftShared = true
        before = { null }
        syncAgain()
        assertEquals(home, tokens.saved?.mainCollectionId)
        nothingAdopted()
    }

    @Test
    fun leavingRechecksHeldBackChangesAndDoesNotAdoptTheSharedMainIntoHome() = exercise {
        role = "viewer"
        shown()
        val active = checkNotNull(finished().active)
        assertEquals(shared, tokens.saved?.mainCollectionId)
        val before = beforeLeaving(active)
        store.saveLocal(listOf(record("plants", raw, active.space)))
        val warning = checkNotNull(leave(active, before))
        assertFalse(leftShared)
        assertTrue(warning.items.isNotEmpty())
        assertNull(leave(active, warning))
        syncAgain()
        assertTrue(leftShared)
        assertEquals(home, state.value.active?.collectionId)
        assertEquals(raw, store.list(active.space, "plants").single().json)
        assertTrue(store.list(own, "plants").isEmpty())
        assertTrue(pushes.isEmpty())
        assertTrue(onPhone().single().waiting.gone.isNotEmpty())
    }

    @Test
    fun aMainCollectionThatLeftMeMovesIntoTheNewMainLikeTheWeb() = exercise {
        val gone = id(9)
        val old = collectionSpace(person, gone)
        tokens.saved = tokens.saved!!.copy(personId = person, mainCollectionId = gone)
        store.saveLocal(listOf(record("plants", raw, old), record("files", raw, old)))
        store.saveSyncState(old, SyncState(7, "something"))
        media.putFile(old, id(7), byteArrayOf(5))
        store.saveLocal(listOf(record("plants", raw.replace(id(7), id(8)))))
        shown()
        allowWaiting(home)
        val result = finished()
        assertFalse(result.failed)
        assertFalse(result.signedOutLeft)
        assertEquals(home, result.active?.collectionId)
        assertEquals(home, tokens.saved?.mainCollectionId)
        assertEquals(listOf(id(7), id(8)), store.list(own, "plants").map { it.key.id })
        assertTrue(pushes.single().contains(raw))
        assertTrue(store.list(old, "plants").isEmpty())
        assertNull(media.file(old, id(7)))
        assertArrayEquals(byteArrayOf(5), media.file(own, id(7)))
        assertTrue("first PUT /collections/$home/files/${id(7)}" in requests)
        assertEquals(SyncState(0, ""), store.syncState(old))
        // Signed-out records an older version left behind go along.
        assertTrue(store.list(MainSpaces.collection, "plants").isEmpty())
    }

    @Test
    fun aMoveCancelledAfterAFileWasCopiedFreesTheCopy() = exercise {
        signedOutData()
        val reading = CompletableDeferred<Unit>()
        val resume = CompletableDeferred<Unit>()
        files = object : MediaStore by media {
            override suspend fun photo(space: RecordSpace, id: String, size: PhotoSize) = withContext(NonCancellable) {
                reading.complete(Unit)
                resume.await()
                media.photo(space, id, size)
            }
        }
        shown()
        allowWaiting(home)
        reading.await()
        assertArrayEquals(byteArrayOf(1), media.file(own, id(7)))
        session.signOut()
        resume.complete(Unit)
        while (media.file(own, id(7)) != null) delay(10)
        assertTrue(media.fileUploads(own, null, 10).isEmpty())
        assertFalse(media.hasPhoto(own, id(7), PhotoSize.Full))
        assertEquals(raw, store.list(MainSpaces.collection, "plants").single().json)
        assertArrayEquals(byteArrayOf(1), media.file(MainSpaces.collection, id(7)))
        assertTrue(pushes.isEmpty())
    }

    @Test
    fun offlineStartupUsesSavedMembershipAndCountsRecordsAndMedia() = exercise {
        tokens.saved = tokens.saved!!.copy(personId = person)
        last[person] = 123L
        store.saveDirectory(CollectionDirectory(person, listOf(Membership(home, "Home", CollectionRole.Helper))))
        store.saveLocal(listOf(record("plants", raw, own)))
        media.putPhoto(own, id(8), byteArrayOf(1), null, true)
        media.putFile(own, id(9), byteArrayOf(2))
        before = { throw IOException() }
        shown()
        val failed = state.first { it.failed }
        assertEquals(123L, failed.lastSuccess)
        // The file isn't counted, since a helper can't send it.
        assertEquals(2, failed.pending)
        assertTrue(failed.unreachable)
        assertFalse(failed.active!!.canRound)
        assertEquals(own, view.value.space)
        assertEquals("refresh", tokens.saved?.refreshToken)
    }

    private suspend fun queueFile() {
        store.saveLocal(listOf(record("files", raw, own)))
        media.putFile(own, id(7), byteArrayOf(2))
    }

    @Test
    fun partialFailuresKeepLastSuccessUntilRetry() = exercise {
        last[person] = 123L
        queueFile()
        before = { if (it.endsWith("/files/stored")) HttpStatusCode.ServiceUnavailable else null }
        shown()
        val failed = state.first { it.failed }
        assertEquals(123L, failed.lastSuccess)
        assertEquals(1, failed.pending)
        assertFalse(failed.unreachable)
        before = { if (it.contains(shared)) HttpStatusCode.Forbidden else null }
        val again = refreshed()
        assertTrue(again.failed)
        assertEquals(0, again.pending)
        assertEquals(123L, last[person])
        before = { null }
        refresh()
        state.first { !it.running && !it.failed }
        assertTrue(last[person]!! > 123L)
        assertTrue(requests.contains("first PUT /collections/$home/files/${id(7)}"))
    }

    @Test
    fun notificationEditsWaitForTheFirstSettingsPullAndPreserveOtherFields() = exercise {
        val pulling = CompletableDeferred<Unit>()
        val resume = CompletableDeferred<Unit>()
        settings = """{"id":"$SETTINGS_ID","updatedAt":"2026-01-01T00:00:00Z",
            "wateringReminder":true,"future":{"untouched":3},"notifyAt":"08:00:00"}"""
        before = {
            if (it.endsWith("/me/settings")) {
                pulling.complete(Unit)
                resume.await()
            }
            null
        }
        shown()
        pulling.await()
        val owner = active()
        val reminders = reminders(owner)
        assertFalse(state.value.settingsReady)
        assertTrue(runCatching { reminders.setTime(LocalTime(9, 30), Clock.System.now()) }.isFailure)
        assertTrue(store.list(owner.person, "settings").isEmpty())
        resume.complete(Unit)
        assertTrue(finished().settingsReady)
        val original = store.list(owner.person, "settings").single().data
        reminders.setTime(LocalTime(9, 30), Clock.System.now())
        val edited = store.list(owner.person, "settings").single().data
        val changed = setOf("notifyAt", "updatedAt")
        assertTrue("future" in edited)
        assertEquals(original - changed, edited - changed)
        assertEquals(JsonPrimitive("09:30:00"), edited["notifyAt"])
    }

    @Test
    fun onlyAConfirmedEmptyResponseAllowsCreatingSettings() = exercise {
        before = { if (it.endsWith("/me/settings")) HttpStatusCode.ServiceUnavailable else null }
        shown()
        assertFalse(finished().settingsReady)
        assertNull(cachedForReminder())
        val owner = active()
        val reminders = reminders(owner)
        assertTrue(runCatching { reminders.ensureTime() }.isFailure)
        assertTrue(store.list(owner.person, "settings").isEmpty())
        before = { null }
        refresh()
        state.first { it.settingsReady }
        assertEquals(owner, cachedForReminder())
        assertFalse(finished().failed)
        requests.clear()
        assertEquals(LocalTime(8, 0), reminders.ensureTime())
        assertTrue(store.list(owner.person, "settings").isEmpty())
        // An older version recorded a successful empty pull as cursor 1.
        store.saveSyncState(owner.person, store.syncState(owner.person)!!.copy(cursor = 1))
        reminders.setTime(LocalTime(9, 0), Clock.System.now())
        assertEquals(2L, store.syncState(owner.person)?.cursor)
        val created = store.list(owner.person, "settings").single()
        assertEquals(SETTINGS_ID, created.key.id)
        assertEquals(JsonPrimitive("09:00:00"), created.data["notifyAt"])
        assertEquals(listOf("first GET /me/settings", "first GET /me/settings"), requests)
        assertFalse(refreshed().failed)
        assertEquals(listOf("*"), settingsConditions)
    }

    @Test
    fun firstEditAfterAnEmptyPullPatchesTheRecordCreatedOnTheWeb() = exercise {
        shown()
        val owner = checkNotNull(finished().active)
        val reminders = reminders(owner)
        requests.clear()
        settings = """{"id":"${id(34)}","updatedAt":"2026-01-01T00:00:00Z",
            "future":{"untouched":[1,2]},"notifyAt":"14:00:00","notifyOn":"EveryDay"}"""
        reminders.setDays(NotifyDays.Picked, Clock.System.now())
        val changed = store.list(owner.person, "settings").single()
        assertEquals(id(34), changed.key.id)
        val fields = setOf("notifyOn", "updatedAt")
        assertEquals(record("settings", settings!!, owner.person).data - fields, changed.data - fields)
        assertEquals(JsonPrimitive("Picked"), changed.data["notifyOn"])
        assertEquals(listOf("first GET /me/settings"), requests)
        assertEquals(changed, store.pending(owner.person, setOf("settings"), 2, null).single().record)
    }

    @Test
    fun turningOnKeepsTheTimeFoundByTheRecheck() = exercise {
        shown()
        val owner = checkNotNull(finished().active)
        settings = """{"id":"$SETTINGS_ID","updatedAt":"2026-01-01T00:00:00Z","notifyAt":"14:00:00"}"""
        assertEquals(LocalTime(14, 0), reminders(owner).ensureTime())
        assertTrue(store.pending(owner.person, setOf("settings"), 2, null).isEmpty())
    }

    @Test
    fun anOfflineOrInvalidRecheckLeavesSettingsEmptyAndAllowsRetry() = exercise {
        shown()
        val owner = checkNotNull(finished().active)
        val reminders = reminders(owner)
        before = { throw IOException() }
        suspend fun blocked() {
            val error = runCatching { reminders.ensureTime() }.exceptionOrNull()
            assertTrue(error is SettingsUnavailableException)
            assertTrue(store.list(owner.person, "settings").isEmpty())
            assertTrue(store.pending(owner.person, setOf("settings"), 2, null).isEmpty())
        }
        blocked()
        before = { HttpStatusCode.ServiceUnavailable }
        blocked()
        before = { null }
        settings = "{}"
        blocked()
        settings = null
        assertEquals(LocalTime(8, 0), reminders.ensureTime())
    }

    @Test
    fun signingOutDuringTheRecheckDoesNotCreateSettings() = exercise {
        shown()
        val owner = checkNotNull(finished().active)
        val pulling = CompletableDeferred<Unit>()
        val resume = CompletableDeferred<Unit>()
        before = {
            pulling.complete(Unit)
            resume.await()
            null
        }
        kotlinx.coroutines.coroutineScope {
            val edit = async { runCatching { reminders(owner).ensureTime() } }
            pulling.await()
            session.signOut()
            resume.complete(Unit)
            assertTrue(edit.await().isFailure)
        }
        assertTrue(store.list(owner.person, "settings").isEmpty())
        assertTrue(store.list(MainSpaces.person, "settings").isEmpty())
    }

    @Test
    fun aDifferentSettingsIdFinishesThePullAndWorksOffline() = exercise {
        settings = """{"id":"${id(35)}","updatedAt":"2026-01-01T00:00:00Z","notifyAt":"14:00:00","future":{"keep":true}}"""
        shown()
        assertTrue(finished().settingsReady)
        val owner = checkNotNull(cachedForReminder())
        before = { throw IOException() }
        val reminders = reminders(owner)
        assertEquals("14:00:00", reminders.settings().notifyAt)
        reminders.setTime(LocalTime(10, 0), Clock.System.now())
        val changed = store.list(owner.person, "settings").single()
        assertEquals(id(35), changed.key.id)
        assertEquals(JsonPrimitive(true), changed.data.getValue("future").jsonObject["keep"])
        assertEquals("10:00:00", reminders.settings().notifyAt)
    }

    @Test
    fun twoSettingsRecordsUseTheNewestInstantForBothReadingAndWriting() = exercise {
        settings = """{"id":"$SETTINGS_ID","updatedAt":"2026-01-01T12:00:00+02:00","notifyAt":"11:00:00"}"""
        shown()
        val owner = checkNotNull(finished().active)
        val newer = record("settings", """{"id":"${id(36)}","updatedAt":"2026-01-01T11:00:00Z","notifyAt":"14:00:00"}""", owner.person)
        store.saveFromServer(listOf(ServerCopy(newer, null)))
        val reminders = reminders(owner)
        assertEquals("14:00:00", reminders.settings().notifyAt)
        reminders.setTime(LocalTime(10, 0), Clock.System.now())
        val records = store.list(owner.person, "settings")
        assertEquals(2, records.size)
        assertEquals(settings, records.single { it.key.id == SETTINGS_ID }.json)
        assertEquals(JsonPrimitive("10:00:00"), store.find(newer.key)!!.data["notifyAt"])
    }

    @Test
    fun aCollectionRenameKeepsTheOpenRoundWritable() = exercise {
        tokens.saved = tokens.saved!!.copy(personId = person)
        val old = Membership(home, "Old name", CollectionRole.Editor, isOwner = true)
        store.saveDirectory(CollectionDirectory(person, listOf(old)))
        store.saveLocal(listOf(
            record("places", """{"id":"${id(50)}","name":"Kitchen"}""", own),
            record("plants", """{"id":"${id(10)}","nickname":"Fern","placeId":"${id(50)}"}""", own),
        ))
        val original = active()
        val round = RoundSession(
            store, RoundRequest.Room(id(50)), Clock.System, { TimeZone.UTC }, "en",
            active = original, isCurrent = { state.value.active == original }, saved = { localWrite(original) },
        )
        round.load()
        shown()
        assertFalse(finished().failed)
        assertEquals("Home", store.directory(person)!!.collections.single { it.id == home }.name)
        val revision = view.value.revision
        round.reading(4)
        assertEquals(4, round.snapshot.days.single().reading?.value)
        assertTrue(view.value.revision > revision)
    }

    @Test
    fun settings401RetriesTheRequestAndKeepsTheRotatedSignIn() = exercise {
        before = { if (it == "first GET /me/settings") HttpStatusCode.Unauthorized else null }
        shown()
        assertFalse(finished().failed)
        assertEquals(listOf("refresh"), auth.refreshed)
        assertEquals("rotated", tokens.saved?.refreshToken)
        assertEquals(person, tokens.saved?.personId)
        assertTrue(requests.contains("fresh GET /me/settings"))
        assertTrue(requests.contains("fresh GET /collections/$home/records"))
    }

    @Test
    fun media401RefreshesOnceThenSignsOut() = exercise {
        queueFile()
        before = { if (it.endsWith("/files/stored")) HttpStatusCode.Unauthorized else null }
        shown()
        state.first { it.signedIn }
        state.first { !it.signedIn }
        assertEquals(listOf("refresh"), auth.refreshed)
        assertEquals(2, requests.count { it.endsWith("/files/stored") })
        assertNull(tokens.saved)
        assertEquals(MainSpaces.collection, view.value.space)
        assertEquals(1, media.fileUploads(own, null, 10).size)
    }

    @Test
    fun newLoginCancelsOldPullAndNeverSendsItsPendingEdits() = exercise {
        val pulling = CompletableDeferred<Unit>()
        before = {
            if (it == "first GET /collections/$home/records") {
                pulling.complete(Unit)
                CompletableDeferred<Unit>().await()
            }
            null
        }
        shown()
        pulling.await()
        val original = active()
        store.saveLocal(listOf(record("plants", raw, own)))
        localWrite(original)
        session.signOut()
        assertEquals(MainSpaces.collection, view.value.space)
        session.finishSignIn(null)
        assertEquals(other, finished().active?.personId)
        assertEquals(collectionSpace(other, home), view.value.space)
        assertTrue(requests.none { "POST" in it })
        assertTrue(store.list(view.value.space, "plants").isEmpty())
        assertEquals(1, store.pending(own, setOf("plants"), 10, null).size)
        assertTrue(runCatching { session.accessToken(original.login) }.isFailure)
    }

    @Test
    fun writesDuringSyncAreDebouncedWithoutCancellingIt() = exercise {
        val pulling = CompletableDeferred<Unit>()
        val resume = CompletableDeferred<Unit>()
        before = {
            if (it.endsWith("/$home/records")) {
                pulling.complete(Unit)
                resume.await()
            }
            null
        }
        shown()
        pulling.await()
        store.saveLocal(listOf(record("plants", raw, own)))
        assertEquals(1, store.pending(own, setOf("plants"), 10, null).size)
        repeat(3) { localWrite(active()) }
        delay(1_100)
        assertEquals(1, requests.count { it.endsWith("/me") })
        resume.complete(Unit)
        state.first { !it.running && requests.count { call -> call.endsWith("/me") } == 2 }
        assertEquals(1, requests.count { it == "first POST /collections/$home/records" })
        assertTrue(store.pending(own, setOf("plants"), 10, null).isEmpty())
        assertTrue(view.value.revision >= 5)
    }

    private fun meCalls() = requests.count { it.endsWith(" GET /me") }

    private suspend fun signedInWithAWrite() {
        tokens.saved = tokens.saved!!.copy(personId = person, mainCollectionId = home)
        store.saveDirectory(CollectionDirectory(person, listOf(Membership(home, "Home", CollectionRole.Editor, isOwner = true))))
        store.saveLocal(listOf(record("plants", raw, own)))
    }

    /** Holds the first request whose call ends with [path] until the returned latch is completed. */
    private fun holdAt(path: String): Pair<CompletableDeferred<Unit>, CompletableDeferred<Unit>> {
        val reached = CompletableDeferred<Unit>()
        val resume = CompletableDeferred<Unit>()
        before = {
            if (it.endsWith(path)) {
                reached.complete(Unit)
                resume.await()
            }
            null
        }
        return reached to resume
    }

    @Test
    fun aJobThatStartsTheProcessWaitsForTheSignInAndForTheRunToEnd() = exercise {
        signedInWithAWrite()
        val reading = java.util.concurrent.CountDownLatch(1)
        tokens.onLoad = { reading.await() }
        val (pulling, resume) = holdAt("/$home/records")
        kotlinx.coroutines.coroutineScope {
            val job = async { runJob() }
            delay(100)
            assertFalse(job.isCompleted)
            assertTrue(requests.isEmpty())
            reading.countDown()
            pulling.await()
            assertFalse(job.isCompleted)
            resume.complete(Unit)
            assertTrue(job.await())
        }
        assertFalse(state.value.running)
        assertTrue(pushes.single().contains(raw))
        assertTrue(store.pending(own, setOf("plants"), 10, null).isEmpty())
        // The job that was already there is neither cancelled nor queued again.
        assertTrue(jobs.isEmpty())
    }

    @Test
    fun aJobWithNobodySignedInEndsAtOnce() = exercise {
        tokens.saved = null
        assertTrue(runJob())
        assertTrue(requests.isEmpty())
    }

    @Test
    fun aJobKeepsTheRotatedTokenEvenWhenTheRunThenFails() = exercise {
        signedInWithAWrite()
        tokens.saved = StoredAccount("old", 0, "refresh", null, null, person, home)
        before = { throw IOException() }
        assertFalse(runJob())
        assertEquals("rotated", tokens.saved?.refreshToken)
    }

    @Test
    fun aWriteWhileAJobRunsIsSentByThatJobAndDoesNotReplaceIt() = exercise {
        signedInWithAWrite()
        val (pulling, resume) = holdAt("/$home/files/stored")
        store.saveLocal(listOf(record("files", raw, own)))
        media.putFile(own, id(7), byteArrayOf(2))
        kotlinx.coroutines.coroutineScope {
            val job = async { runJob() }
            pulling.await()
            // The records are sent by now, so this run can't take the new one along.
            val late = raw.replace(id(7), id(8))
            store.saveLocal(listOf(record("plants", late, own)))
            localWrite(active())
            hidden()
            // Queueing replaces the job, which would take away what keeps the process alive for this run.
            assertTrue(jobs.isEmpty())
            resume.complete(Unit)
            assertTrue(job.await())
            assertEquals(2, pushes.size)
            assertTrue(pushes.last().contains(late))
        }
        // The next write is after the job, so it gets one of its own.
        localWrite(active())
        assertEquals(listOf("queue"), jobs)
        assertTrue(store.pending(own, setOf("plants"), 10, null).isEmpty())
    }

    @Test
    fun aJobThatJoinsARunSendsWhatWasWrittenTooLateForIt() = exercise {
        signedInWithAWrite()
        val (uploading, resume) = holdAt("/$home/files/stored")
        store.saveLocal(listOf(record("files", raw, own)))
        media.putFile(own, id(7), byteArrayOf(2))
        shown()
        uploading.await()
        // The records are sent by now, so this run can't take the new one along.
        val late = raw.replace(id(7), id(8))
        store.saveLocal(listOf(record("plants", late, own)))
        localWrite(active())
        kotlinx.coroutines.coroutineScope {
            val job = async { runJob() }
            delay(50)
            assertFalse(job.isCompleted)
            assertEquals(1, pushes.size)
            resume.complete(Unit)
            assertTrue(job.await())
        }
        assertEquals(2, pushes.size)
        assertTrue(pushes.last().contains(late))
        assertTrue(store.pending(own, setOf("plants"), 10, null).isEmpty())
    }

    @Test
    fun aWriteFromACollectionThatIsNoLongerOpenIsStillSent() = exercise {
        shown()
        val owner = checkNotNull(finished().active)
        jobs.clear()
        store.saveLocal(listOf(record("plants", raw, own)))
        choose(owner, shared)
        localWrite(owner)
        assertEquals(listOf("queue"), jobs)
        while (pushes.isEmpty()) delay(10)
        assertTrue(pushes.single().contains(raw))
    }

    @Test
    fun settingsAreStillSavedWhenAnotherCollectionWasOpenedMeanwhile() = exercise {
        shown()
        val owner = checkNotNull(finished().active)
        choose(owner, shared)
        assertTrue(isSignedIn(owner))
        // Doesn't cancel, as it would for another sign-in
        recheckSettings(owner)
        session.signOut()
        assertFalse(isSignedIn(owner))
    }

    @Test
    fun aJobWithNothingLeftToSendDoesNotSyncAgain() = exercise {
        shown()
        finished()
        val calls = meCalls()
        assertTrue(runJob())
        assertEquals(calls, meCalls())
    }

    @Test
    fun aJobDuringARunWaitsForItInsteadOfStartingAnother() = exercise {
        signedInWithAWrite()
        val (pulling, resume) = holdAt("/$home/records")
        shown()
        pulling.await()
        kotlinx.coroutines.coroutineScope {
            val job = async { runJob() }
            delay(50)
            assertFalse(job.isCompleted)
            resume.complete(Unit)
            assertTrue(job.await())
        }
        assertEquals(1, meCalls())
    }

    @Test
    fun aFailedRunQueuesAJobButAFailedJobOnlyAsksToTryAgain() = exercise {
        signedInWithAWrite()
        before = { throw IOException() }
        shown()
        state.first { it.failed && !it.running }
        assertEquals(listOf("queue"), jobs)
        assertFalse(runJob())
        assertEquals(listOf("queue"), jobs)
        before = { null }
        assertTrue(runJob())
        assertTrue(pushes.single().contains(raw))
    }

    @Test
    fun whatTheServerWillNeverTakeIsNotTriedOverAndOver() = exercise {
        signedInWithAWrite()
        store.saveLocal(listOf(record("files", raw, own)))
        media.putFile(own, id(7), byteArrayOf(2))
        before = { if (it.contains("PUT /collections/$home/files/")) HttpStatusCode.InsufficientStorage else null }
        shown()
        assertTrue(state.first { it.failed && !it.running }.failed)
        assertTrue(jobs.isEmpty())
    }

    @Test
    fun aFileOrPhotoTheServerWontTakeStaysQueuedAndIsNeverASuccessfulSync() = exercise {
        signedInWithAWrite()
        store.saveLocal(listOf(record("files", raw, own), record("photos", raw, own)))
        media.putFile(own, id(7), byteArrayOf(2))
        media.putPhoto(own, id(7), byteArrayOf(1), byteArrayOf(3))
        val put = "PUT /collections/$home"
        before = {
            if ("$put/files/" in it || "$put/photos/" in it) HttpStatusCode.UnsupportedMediaType else null
        }
        shown()
        val first = state.first { it.failed && !it.running }
        assertEquals(2, first.refusedMedia)
        assertEquals(2, first.pending)
        // The next run doesn't call it synced either, and doesn't send the same bytes again.
        assertTrue(runJob())
        assertEquals(2, meCalls())
        val second = state.value
        assertTrue(second.failed)
        assertNull(second.lastSuccess)
        assertEquals(2, second.refusedMedia)
        assertEquals(3, requests.count { "$put/files/" in it || "$put/photos/" in it })
        assertTrue(last.isEmpty())
        assertTrue(jobs.isEmpty())
        // A run that only gets to the files doesn't hide the photo.
        before = {
            if (it.endsWith("/photos/stored")) HttpStatusCode.InternalServerError else null
        }
        assertFalse(runJob())
        assertEquals(2, state.value.refusedMedia)
        // Now the server takes both.
        before = { null }
        jobs.clear()
        media.putFile(own, id(7), byteArrayOf(2))
        media.putPhoto(own, id(7), byteArrayOf(1), byteArrayOf(3))
        assertTrue(runJob())
        assertEquals(0, state.value.refusedMedia)
        assertFalse(state.value.failed)
        assertTrue(person in last)
    }

    @Test
    fun aCollectionTooLargeForOneRunIsNotSyncedUntilTheRestHasCome() = exercise {
        signedInWithAWrite()
        pages = 101
        incoming = """{"kind":"plants","data":${raw.replace(id(7), id(8))}}"""
        shown()
        val first = state.first { it.failed && !it.running }
        assertNull(first.lastSuccess)
        assertTrue(last.isEmpty())
        assertNull(store.find(RecordKey(own, "plants", id(8))))
        // Nobody has to ask for the rest.
        assertEquals(listOf("queue"), jobs)
        assertTrue(runJob())
        assertFalse(state.value.failed)
        assertTrue(person in last)
        assertNotNull(store.find(RecordKey(own, "plants", id(8))))
    }

    @Test
    fun signingOutWithAJobQueuedCancelsItAndSendsNothing() = exercise {
        val (pulling, resume) = holdAt("/$home/records")
        signedInWithAWrite()
        kotlinx.coroutines.coroutineScope {
            val job = async { runJob() }
            pulling.await()
            localWrite(active())
            session.signOut()
            assertTrue(job.await())
        }
        resume.complete(Unit)
        assertEquals(listOf("cancel"), jobs)
        assertTrue(runJob())
        assertTrue(pushes.isEmpty())
        assertEquals(1, store.pending(own, setOf("plants"), 10, null).size)
    }

    @Test
    fun aJobForOnePersonNeverSyncsTheNext() = exercise {
        val (pulling, resume) = holdAt("first GET /collections/$home/records")
        signedInWithAWrite()
        kotlinx.coroutines.coroutineScope {
            val job = async { runJob() }
            pulling.await()
            session.signOut()
            session.finishSignIn(null)
            assertTrue(job.await())
        }
        resume.complete(Unit)
        // The screen isn't open, and the first person's job didn't ask for anything for the second.
        assertTrue(requests.none { it.startsWith("second") })
        assertTrue(pushes.isEmpty())
        // The second person gets a job of their own, after the first one's is gone.
        assertEquals(listOf("cancel", "cancel", "queue"), jobs)
        assertTrue(runJob())
        assertEquals(other, state.value.active?.personId)
        assertTrue(pushes.isEmpty())
        assertEquals(1, store.pending(own, setOf("plants"), 10, null).size)
    }

    @Test
    fun aSignInThatEndsInTheBackgroundIsRememberedAndTheJobStops() = exercise {
        signedInWithAWrite()
        tokens.saved = StoredAccount("old", 0, "refresh", null, null, person, home)
        auth.onRefresh = { throw RefreshRefusedException() }
        assertTrue(runJob())
        assertEquals(AccountState.SignedOut(ended = true), session.state.value)
        assertTrue(tokens.ended)
        assertNull(tokens.saved)
        assertEquals(listOf("cancel"), jobs)
        assertEquals(1, store.pending(own, setOf("plants"), 10, null).size)
    }

    @Test
    fun openingTheAppSyncsOnceWhetherOrNotTheSignInHasBeenRead() = exercise {
        shown()
        shown()
        finished()
        delay(100)
        assertEquals(1, meCalls())
        hidden()
        shown()
        while (meCalls() < 2) delay(5)
        state.first { !it.running }
        delay(100)
        assertEquals(2, meCalls())
    }

    @Test
    fun theTimerSyncsWhileTheAppIsOpenAndStopsWhenItIsLeft() {
        every = 300.milliseconds
        exercise {
            shown()
            finished()
            assertEquals(1, meCalls())
            while (meCalls() < 3) delay(10)
            hidden()
            state.first { !it.running }
            val calls = meCalls()
            delay(700)
            assertEquals(calls, meCalls())
        }
    }

    @Test
    fun leavingDuringARunQueuesAJobToHoldTheProcess() = exercise {
        val (pulling, resume) = holdAt("/$home/records")
        shown()
        pulling.await()
        hidden()
        assertEquals(listOf("queue"), jobs)
        resume.complete(Unit)
        assertFalse(finished().failed)
        hidden()
        assertEquals(listOf("queue"), jobs)
    }

    @Test
    fun theFirstSyncCountsWhatWasMovedInBeforeItIsSent() = exercise {
        signedOutData()
        val (pulling, resume) = holdAt("/$home/records")
        shown()
        allowWaiting(home)
        pulling.await()
        // The record, the file record, the photo record, the photo, the file and the settings, which are sent first.
        assertEquals(6, state.value.pending)
        resume.complete(Unit)
        assertEquals(0, finished().pending)
    }

    @Test
    fun aSyncThatBringsNothingLeavesTheScreensAlone() = exercise {
        shown()
        finished()
        val revision = view.value.revision
        assertFalse(refreshed().failed)
        assertEquals(revision, view.value.revision)
        incoming = """{"kind":"plants","data":$raw}"""
        assertFalse(refreshed().failed)
        assertTrue(view.value.revision > revision)
    }

    private suspend fun photoWithThumbnail() {
        store.saveFromServer(listOf(ServerCopy(record("photos", raw, own), null)))
        media.putFetchedPhoto(own, id(7), PhotoSize.Thumbnail, byteArrayOf(3))
    }

    @Test
    fun theFullSizeIsFetchedOnceAndKept() = exercise {
        shown()
        finished()
        photoWithThumbnail()
        photo = byteArrayOf(-1, -40, -1, 4)
        assertTrue(fetchFullPhoto(own, id(7)))
        assertArrayEquals(photo, media.photo(own, id(7), PhotoSize.Full))
        assertArrayEquals(byteArrayOf(3), media.photo(own, id(7), PhotoSize.Thumbnail))
        assertTrue(media.photoUploads(own, null, 10).isEmpty())
    }

    @Test
    fun theThumbnailStaysOfflineAndNothingIsFetchedForAnotherCollectionOrSignedOut() = exercise {
        shown()
        finished()
        photoWithThumbnail()
        before = { throw IOException() }
        assertFalse(fetchFullPhoto(own, id(7)))
        requests.clear()
        assertFalse(fetchFullPhoto(collectionSpace(person, shared), id(7)))
        session.signOut()
        assertFalse(fetchFullPhoto(MainSpaces.collection, id(7)))
        assertTrue(requests.isEmpty())
        assertFalse(media.hasPhoto(own, id(7), PhotoSize.Full))
        assertArrayEquals(byteArrayOf(3), media.photo(own, id(7), PhotoSize.Thumbnail))
    }

    @Test
    fun aRestoreWaitsForAPhotoBeingFetched() = exercise {
        shown()
        val owner = checkNotNull(finished().active)
        photoWithThumbnail()
        photo = byteArrayOf(-1, -40, -1, 4)
        val (downloading, resume) = holdAt("/photos/${id(7)}/full")
        kotlinx.coroutines.coroutineScope {
            val fetch = async { fetchFullPhoto(own, id(7)) }
            downloading.await()
            val restore = async { runCatching { restore(owner, listOf(folder.newFile("not-a-backup.zip")), db) } }
            delay(100)
            assertFalse(restore.isCompleted)
            resume.complete(Unit)
            assertTrue(fetch.await())
            assertTrue(restore.await().isFailure)
        }
        assertTrue(media.hasPhoto(own, id(7), PhotoSize.Full))
    }

    private suspend fun <T> begun(block: suspend () -> T) = CoroutineScope(currentCoroutineContext()).async { block() }

    /** A finished first sync that brought a plant, with a photo and a file the server has. */
    private suspend fun AppSync.syncedOnce() {
        incoming = """{"kind":"plants","data":$raw},{"kind":"photos","data":$raw},{"kind":"files","data":$raw}"""
        auth.onExchange = { TokenGrant("first", Long.MAX_VALUE, "again", null) }
        shown()
        assertFalse(finished().failed)
        media.putFetchedPhoto(own, id(7), PhotoSize.Full, byteArrayOf(1))
        media.putFetchedFile(own, id(7), byteArrayOf(2))
    }

    private suspend fun AppSync.signedOutAfterASync() {
        syncedOnce()
        session.signOut()
        assertEquals(1, onPhone().size)
        assertTrue(onPhone().single().waiting.nothing)
    }

    @Test
    fun removingAfterASignOutLeavesTheRestAndSigningInAgainBringsEverythingBack() = exercise {
        signedOutAfterASync()
        store.saveLocal(listOf("plants", "files").map { record(it, raw.replace(id(7), id(8))) })
        store.saveLocal(listOf(record("settings", personal, MainSpaces.person)))
        media.putFile(MainSpaces.collection, id(8), byteArrayOf(3))
        store.saveLocal(listOf(record("plants", raw, collectionSpace(other, home))))
        choices[person] = shared

        assertTrue(removeFromPhone(person).nothing)

        assertTrue(store.list(own, "plants").isEmpty())
        assertFalse(media.hasPhoto(own, id(7), PhotoSize.Full))
        assertFalse(media.hasFile(own, id(7)))
        assertNull(store.syncState(own))
        assertNull(store.directory(person))
        assertNull(choices[person])
        assertEquals(listOf(other), onPhone().map { it.personId })
        assertEquals(1, store.list(MainSpaces.collection, "plants").size)
        assertEquals(1, store.pending(MainSpaces.collection, setOf("plants"), 10, null).size)
        assertEquals(personal, store.list(MainSpaces.person, "settings").single().json)
        assertArrayEquals(byteArrayOf(3), media.file(MainSpaces.collection, id(8)))
        // The widget and the reminder go on with the records saved with no account.
        assertEquals(MainSpaces.collection, cachedForReminder()?.space)

        pulls.clear()
        session.finishSignIn(null)
        allowWaiting(home)
        assertFalse(finished().failed)
        assertEquals("0", pulls.first())
        assertEquals(raw, store.find(RecordKey(own, "plants", id(7)))?.json)
        assertArrayEquals(byteArrayOf(3), media.file(own, id(8)))
        assertTrue(store.removals().isEmpty())
    }

    @Test
    fun aSyncCutShortByTheSignOutWritesNothingAfterTheRemoval() = exercise {
        syncedOnce()
        incoming = """{"kind":"plants","data":${raw.replace(id(7), id(8))}}"""
        val reached = CompletableDeferred<Unit>()
        val answer = CompletableDeferred<Unit>()
        before = { call ->
            if (call == "first GET /collections/$home/records") withContext(NonCancellable) {
                reached.complete(Unit)
                answer.await()
            }
            null
        }
        refresh()
        reached.await()
        session.signOut()
        val removal = begun { removeFromPhone(person) }
        delay(50)
        // The answer is still on its way, so the run hasn't let go yet.
        answer.complete(Unit)
        assertTrue(removal.await().nothing)
        delay(50)
        assertTrue(onPhone().isEmpty())
        assertNull(store.syncState(own))
    }

    @Test
    fun aNewSignInWaitsForTheRemovalAndThenGetsEverything() = exercise {
        signedOutAfterASync()
        val clearing = CompletableDeferred<Unit>()
        val goOn = CompletableDeferred<Unit>()
        files = object : MediaStore by media {
            override suspend fun clearSent(
                space: RecordSpace, accepted: Set<WaitingItem>, inUse: suspend (RecordKey) -> Boolean,
            ) {
                clearing.complete(Unit)
                goOn.await()
                media.clearSent(space, accepted, inUse)
            }
        }
        requests.clear()
        val removal = begun { removeFromPhone(person) }
        clearing.await()
        session.finishSignIn(null)
        delay(50)
        assertTrue(requests.isEmpty())
        goOn.complete(Unit)
        assertTrue(removal.await().nothing)
        assertFalse(finished().failed)
        assertEquals(raw, store.find(RecordKey(own, "plants", id(7)))?.json)
        assertEquals(1, onPhone().size)
        // Nothing of the old removal is left to touch what the new sign-in brought.
        assertTrue(store.removals().isEmpty())
    }

    @Test
    fun onlySomeoneWhoIsSignedOutCanBeRemoved() = exercise {
        syncedOnce()
        assertTrue(runCatching { removeFromPhone(person) }.exceptionOrNull() is IllegalStateException)
        assertEquals(raw, store.list(own, "plants").single().json)

        // A new sign-in that hasn't reached the server could be anyone.
        auth.onExchange = { TokenGrant("second", Long.MAX_VALUE, "new", null) }
        before = { throw IOException() }
        session.signOut()
        session.finishSignIn(null)
        state.first { it.failed && !it.running }
        assertTrue(runCatching { removeFromPhone(person) }.exceptionOrNull() is IllegalStateException)
        before = { null }
        syncAgain()
        assertEquals(other, state.value.active?.personId)
        assertTrue(removeFromPhone(person).nothing)
        assertTrue(store.list(own, "plants").isEmpty())
        assertEquals(raw, store.list(collectionSpace(other, home), "plants").single().json)
    }

    @Test
    fun aChangeSavedAtTheLastMomentStopsTheRemoval() = exercise {
        signedOutAfterASync()
        val late = record("plants", raw.replace(id(7), id(9)), own)
        db = object : SignInStore by store {
            override suspend fun removePerson(
                personId: String, media: Set<RecordSpace>, accepted: Set<WaitingItem>, uploads: Set<WaitingItem>,
            ): Boolean {
                store.saveLocal(listOf(late))
                return store.removePerson(personId, media, accepted, uploads)
            }
        }
        assertEquals(1, removeFromPhone(person).changes)
        // The same goes for someone who had accepted to lose what they saw.
        assertEquals(1, removeFromPhone(person, onPhone().single().waiting).changes)
        assertEquals(2, store.list(own, "plants").size)
        assertTrue(media.hasPhoto(own, id(7), PhotoSize.Full))
    }

    @Test
    fun whatWasAcceptedIsRemovedAndNeverComesBackWhileTheRestDoes() = exercise {
        syncedOnce()
        before = { if (it.contains("records")) throw IOException() else null }
        store.saveLocal(listOf(record("plants", raw.replace(id(7), id(9)), own), record("photos", raw.replace(id(7), id(9)), own)))
        media.putPhoto(own, id(9), byteArrayOf(4), byteArrayOf(5))
        session.signOut()
        before = { null }
        // They can still be sent, so accepting to lose them isn't enough.
        val waiting = onPhone().single().waiting
        assertEquals(2, waiting.changes)
        assertEquals(waiting, removeFromPhone(person, waiting))
        store.noteRefused(store.pending(own, setOf("plants", "photos"), 10, null).map { WaitingItem(it.key, it.mark) })
        store.noteRefusedUploads(media.photoUploads(own, null, 10).map { WaitingItem(RecordKey(own, "photos", it.id), it.mark) })
        val shown = onPhone().single().waiting
        assertEquals(3, shown.turnedAway)
        assertTrue(removeFromPhone(person, shown).nothing)
        assertTrue(onPhone().isEmpty())
        assertFalse(media.hasPhoto(own, id(9), PhotoSize.Full))
        assertTrue(store.removals().isEmpty())
        session.finishSignIn(null)
        assertFalse(finished().failed)
        assertEquals(listOf(id(7)), store.list(own, "plants").map { it.key.id })
    }

    @Test
    fun askingTwiceRemovesOnceAndADatabaseErrorRemovesNothing() = exercise {
        signedOutAfterASync()
        db = object : SignInStore by store {
            override suspend fun removePerson(
                personId: String, media: Set<RecordSpace>, accepted: Set<WaitingItem>, uploads: Set<WaitingItem>,
            ) = throw IOException()
        }
        assertTrue(runCatching { removeFromPhone(person) }.exceptionOrNull() is IOException)
        assertTrue(media.hasPhoto(own, id(7), PhotoSize.Full))
        db = store
        val both = listOf(begun { removeFromPhone(person) }, begun { removeFromPhone(person) }).map { it.await() }
        assertTrue(both.all { it.nothing })
        assertTrue(onPhone().isEmpty())
    }

    @Test
    fun aCopyForANewPhoneWaitsForASyncButNotForever() = exercise {
        val reached = CompletableDeferred<Unit>()
        val answer = CompletableDeferred<Unit>()
        before = {
            reached.complete(Unit)
            answer.await()
            null
        }
        shown()
        reached.await()
        assertTrue(betweenRuns(20.milliseconds) { state.value.running })
        val copy = begun { betweenRuns(5.minutes) { state.value.running } }
        delay(50)
        assertFalse(copy.isCompleted)
        answer.complete(Unit)
        copy.await()
        assertFalse(finished().failed)
        // The lock is free again.
        betweenRuns(5.minutes) {}
        assertTrue(removeFromPhone(other).nothing)
    }

    private suspend fun signedInWithARecordAPhotoAndAFile() {
        signedInWithAWrite()
        store.saveLocal(listOf(record("files", raw, own), record("photos", raw, own)))
        media.putFile(own, id(7), byteArrayOf(2))
        media.putPhoto(own, id(7), byteArrayOf(1), byteArrayOf(3))
    }

    private suspend fun waitingRecords() = store.pending(own, setOf("plants", "files", "photos"), 10, null).size

    private suspend fun waitingUploads() =
        media.photoUploads(own, null, 10).size + media.fileUploads(own, null, 10).size

    private fun tooOldAt(call: String) {
        before = { if (call in it) HttpStatusCode.UpgradeRequired else null }
    }

    private suspend fun AppSync.tooOldRun(): SyncStatus {
        shown()
        val result = state.first { it.failed && !it.running }
        assertTrue(result.tooOld)
        assertNull(result.lastSuccess)
        assertTrue(last.isEmpty())
        // No job is asked to try again, and the one that is queued for a change asks for no retry either.
        assertTrue(jobs.isEmpty())
        assertTrue(runJob())
        assertTrue(jobs.isEmpty())
        assertTrue(state.value.tooOld)
        return state.value
    }

    @Test
    fun everyRequestSaysTheAppsVersionCode() = exercise {
        shown()
        finished()
        assertTrue(versions.isNotEmpty())
        assertTrue(versions.all { it == BuildConfig.VERSION_CODE.toString() })
    }

    @Test
    fun tooOldAtTheFirstRequestKeepsEverythingWaiting() = exercise {
        signedInWithARecordAPhotoAndAFile()
        tooOldAt("GET /me")
        tooOldRun()
        assertEquals(3, waitingRecords())
        assertEquals(2, waitingUploads())
        assertTrue(requests.all { it.endsWith("GET /me") })
    }

    @Test
    fun tooOldWhenSendingRecordsKeepsEverythingWaitingAndEndsTheRun() = exercise {
        signedInWithARecordAPhotoAndAFile()
        tooOldAt("POST /collections/$home/records")
        tooOldRun()
        assertEquals(3, waitingRecords())
        assertEquals(2, waitingUploads())
        assertTrue(requests.none { "/photos/" in it || "/files/" in it })
    }

    @Test
    fun tooOldAtOneCollectionLeavesTheNextOneAlone() = exercise {
        signedInWithARecordAPhotoAndAFile()
        tooOldAt("GET /collections/$shared/records")
        tooOldRun()
        assertEquals(3, waitingRecords())
        assertTrue(requests.none { "/collections/$home/" in it })
    }

    @Test
    fun tooOldWhenSendingAPhotoKeepsTheUploadsAndEndsTheRun() = exercise {
        signedInWithARecordAPhotoAndAFile()
        tooOldAt("PUT /collections/$home/photos/")
        val result = tooOldRun()
        // The server took the records before it turned the photo away.
        assertEquals(0, waitingRecords())
        assertEquals(2, waitingUploads())
        assertEquals(2, result.pending)
        assertEquals(0, result.refusedMedia)
        assertTrue(requests.none { "/files/" in it })
    }

    @Test
    fun tooOldWhenSendingAFileKeepsItOnTheList() = exercise {
        signedInWithARecordAPhotoAndAFile()
        tooOldAt("PUT /collections/$home/files/")
        val result = tooOldRun()
        assertEquals(1, media.fileUploads(own, null, 10).size)
        assertEquals(0, result.refusedMedia)
    }

    @Test
    fun aLaterTryStillRunsAndSendsOnceTheServerTakesTheVersion() = exercise {
        signedInWithARecordAPhotoAndAFile()
        tooOldAt("GET /me")
        tooOldRun()
        // Without a connection it is not known to be new enough, so it still says too old.
        before = { throw IOException() }
        assertFalse(runJob())
        assertTrue(state.value.tooOld)
        before = { null }
        assertTrue(runJob())
        assertFalse(state.value.tooOld)
        assertFalse(state.value.failed)
        assertEquals(0, waitingRecords())
        assertEquals(0, waitingUploads())
    }

    @Test
    fun anUpdateOfTheAppQueuesAJobOnlyWhenSomeoneIsSignedIn() = exercise {
        appUpdated()
        assertEquals(listOf("queue"), jobs)
        session.signOut()
        jobs.clear()
        appUpdated()
        assertTrue(jobs.isEmpty())
    }

    @Test
    fun aRoleThatCannotSendMediaLeavesNothingWaitingForAnotherRun() = exercise {
        shown()
        finished()
        for (lower in listOf("viewer", "helper")) {
            homeRole = lower
            store.saveLocal(listOf(record("files", raw, own)))
            media.putFile(own, id(7), byteArrayOf(2))
            syncAgain()
            assertFalse(state.value.failed)
            assertEquals(0, state.value.pending)
            val calls = meCalls()
            assertTrue(runJob())
            assertEquals(calls, meCalls())
            // They stay listed, so they are sent if the person becomes an editor again.
            assertEquals(1, media.fileUploads(own, null, 10).size)
        }
        homeRole = "editor"
        syncAgain()
        assertTrue("first PUT /collections/$home/files/${id(7)}" in requests)
        assertTrue(media.fileUploads(own, null, 10).isEmpty())
    }

    @Test
    fun aPhotoOrFileThatWasRefusedIsTriedAgainAfterSigningInAgain() = exercise {
        signedInWithARecordAPhotoAndAFile()
        before = { if ("PUT /collections/$home/files/" in it) HttpStatusCode.UnsupportedMediaType else null }
        shown()
        assertEquals(1, state.first { it.failed && !it.running }.refusedMedia)
        before = { null }
        auth.onExchange = { TokenGrant("first", Long.MAX_VALUE, "new", null) }
        session.signOut()
        session.finishSignIn(null)
        assertFalse(finished().failed)
        assertEquals(2, requests.count { "PUT /collections/$home/files/" in it })
        assertTrue(media.fileUploads(own, null, 10).isEmpty())
    }

    private fun backup(vararg plants: String) = folder.newFile("backup.zip").also { file ->
        java.util.zip.ZipOutputStream(file.outputStream()).use { zip ->
            zip.putNextEntry(java.util.zip.ZipEntry("data.json"))
            val data = """{"version":1,"app":"Stikling","exportedAt":"2026-12-01T12:00:00Z",
                "plants":[${plants.joinToString()}]}"""
            zip.write(data.encodeToByteArray())
            zip.closeEntry()
        }
    }

    @Test
    fun aRestoreLetsWhatWasRefusedBeTriedAgain() = exercise {
        signedInWithARecordAPhotoAndAFile()
        before = { if ("PUT /collections/$home/files/" in it) HttpStatusCode.UnsupportedMediaType else null }
        shown()
        assertEquals(1, state.first { it.failed && !it.running }.refusedMedia)
        before = { null }
        restore(active(), listOf(backup()), db)
        while (media.fileUploads(own, null, 10).isNotEmpty()) delay(10)
        assertEquals(2, requests.count { "PUT /collections/$home/files/" in it })
    }

    @Test
    fun aRestoreThatOnlyFailsToTidyUpStillSyncsAndMovesTheReminder() = exercise {
        shown()
        val owner = checkNotNull(finished().active)
        delay(100)
        files = object : MediaStore by media {
            override suspend fun <T> duringRestore(space: RecordSpace, block: suspend (RestoreBatch?) -> T): T {
                media.duringRestore(space, block)
                throw RestoreCleanupException(IOException())
            }
        }
        jobs.clear()
        val before = alarms
        val revision = view.value.revision
        assertTrue(runCatching { restore(owner, listOf(backup()), db) }.exceptionOrNull() is RestoreCleanupException)
        assertEquals(listOf("queue"), jobs)
        assertTrue(view.value.revision > revision)
        withTimeout(500) { while (alarms == before) delay(5) }
    }

    private fun plantFrom(number: Int, source: String) =
        """{"id":"${id(number)}","updatedAt":"2026-01-02T00:00:00Z","nickname":"P$number","source":"$source"}"""

    private fun onPage(kind: String, vararg data: String) = data.joinToString { """{"kind":"$kind","data":$it}""" }

    /** The id the name makes, which a seller of that name gets on any device. */
    private fun sellerId(name: String): String {
        val context = WriteContext(own, Clock.System.now(), TimeZone.UTC, null) { error("The name has an id.") }
        return checkNotNull(SellerWrites(emptyList(), context, CollectionRole.Editor).choose(name, SellerKind.Shop).sellerId)
    }

    private fun deletedSeller(name: String) =
        """{"id":"${sellerId(name)}","updatedAt":"2026-01-02T00:00:00Z","deletedAt":"2026-01-02T00:00:00Z"}"""

    private suspend fun sellerNames(space: RecordSpace = own) =
        store.list(space, "sellers").mapNotNull { it.data["name"]?.jsonPrimitive?.content }.sorted()

    private suspend fun storedSeller(name: String) = store.find(RecordKey(own, "sellers", sellerId(name)))?.json

    private fun pullsFail(call: String) =
        HttpStatusCode.ServiceUnavailable.takeIf { call == "first GET /collections/$home/records" }

    /** The phone's records, with [change] run on each list that is read. */
    private fun listing(change: (String, List<RawRecord>) -> List<RawRecord>) = object : SignInStore by store {
        override suspend fun listReadable(space: RecordSpace, kind: String) =
            change(kind, store.listReadable(space, kind))
    }

    @Test
    fun aFirstSyncStoppedHalfWayMakesNoSellerThatTheServerHasAlready() = exercise {
        // One seller was deleted elsewhere and one renamed, and both come after the plants.
        val deleted = deletedSeller("Corner Nursery")
        val renamed = """{"id":"${sellerId("Stall")}","updatedAt":"2026-01-02T00:00:00Z","name":"Market Stall"}"""
        earlier = onPage("plants", plantFrom(8, "Corner Nursery"), plantFrom(9, "Stall"), plantFrom(10, "Swap table"))
        incoming = onPage("sellers", deleted, renamed)
        pages = 2
        before = { call -> pullsFail(call).takeIf { pulls.isNotEmpty() } }
        shown()
        state.first { it.failed && !it.running }
        idle()
        assertNotNull(store.find(RecordKey(own, "plants", id(8))))
        assertTrue(store.list(own, "sellers").isEmpty())

        before = { null }
        assertFalse(refreshed().failed)

        assertEquals(deleted, storedSeller("Corner Nursery"))
        assertEquals(renamed, storedSeller("Stall"))
        assertEquals(listOf("Market Stall", "Swap table"), sellerNames())
        // The one that was made is sent, and neither of the others.
        until { pushes.isNotEmpty() }
        assertTrue(sellerId("Swap table") in pushes.single())
        assertFalse(sellerId("Corner Nursery") in pushes.single())
        assertFalse(sellerId("Stall") in pushes.single())
        assertTrue(adoptFailures.isEmpty())
    }

    @Test
    fun aRunThatStopsAtItsLimitOfPagesMakesNoSellerYet() = exercise {
        val deleted = deletedSeller("Corner Nursery")
        store.saveLocal(listOf(
            record("plants", plantFrom(8, "Corner Nursery"), own),
            record("plants", plantFrom(9, "Swap table"), own),
        ))
        // A run gives up after 100 pages with nothing on them, and the seller is on the next one.
        incoming = onPage("sellers", deleted)
        pages = 101
        shown()
        state.first { it.failed && !it.running }
        idle()
        assertTrue(store.list(own, "sellers").isEmpty())

        assertTrue(runJob())

        assertEquals(deleted, storedSeller("Corner Nursery"))
        assertEquals(listOf("Swap table"), sellerNames())
    }

    @Test
    fun plantsThatCameInARunThatStoppedGetTheirSellersAfterTheNext() = exercise {
        shown()
        assertFalse(finished().failed)
        idle()

        // The plant is on the first of two more pages, and the run stops before the second.
        earlier = onPage("plants", plantFrom(8, "Swap table"))
        pages = 3
        before = { call -> pullsFail(call).takeIf { pulls.size > 1 } }
        assertTrue(refreshed().failed)
        idle()
        assertNotNull(store.find(RecordKey(own, "plants", id(8))))
        assertTrue(sellerNames().isEmpty())

        // The next run brings nothing.
        before = { null }
        assertFalse(refreshed().failed)

        assertEquals(listOf("Swap table"), sellerNames())
    }

    @Test
    fun anAccountThatStartsOfflineMakesNoSellerUntilASyncGetsThrough() = exercise {
        signedInWithAWrite()
        store.saveLocal(listOf(record("plants", plantFrom(8, "Swap table"), own)))
        before = { throw IOException() }
        shown()
        state.first { it.failed && !it.running }
        idle()
        assertTrue(sellerNames().isEmpty())

        before = { null }
        assertFalse(refreshed().failed)

        assertEquals(listOf("Swap table"), sellerNames())
    }

    @Test
    fun plantsMovedInAtSignInWaitForTheSellersOfTheAccount() = exercise {
        val deleted = deletedSeller("Corner Nursery")
        store.saveLocal(listOf(record("plants", plantFrom(8, "Corner Nursery"))))
        incoming = onPage("sellers", deleted)
        before = { pullsFail(it) }
        shown()
        allowWaiting(home)
        state.first { it.failed && !it.running }
        idle()
        assertNotNull(store.find(RecordKey(own, "plants", id(8))))
        assertTrue(store.list(own, "sellers").isEmpty())
        assertTrue(store.list(MainSpaces.collection, "sellers").isEmpty())

        before = { null }
        assertFalse(refreshed().failed)

        assertEquals(listOf(deleted), store.list(own, "sellers").map { it.json })
    }

    @Test
    fun withNoAccountTheSellersAreMadeOnceAStartAndWaitForARestore() = exercise {
        tokens.saved = null
        val space = MainSpaces.collection
        store.saveLocal(listOf(record("plants", plantFrom(8, "Swap table"))))
        cachedActive()
        val revision = view.value.revision
        // A restore holds the same lock, so half of one is never read.
        betweenRuns(10.seconds) {
            shown()
            delay(100.milliseconds)
            assertTrue(sellerNames(space).isEmpty())
        }
        idle()
        assertEquals(listOf("Swap table"), sellerNames(space))
        assertTrue(view.value.revision > revision)

        store.saveLocal(listOf(record("plants", plantFrom(9, "Stall"))))
        hidden()
        shown()
        idle()

        assertEquals(listOf("Swap table"), sellerNames(space))
        assertTrue(requests.isEmpty())
        assertTrue(adoptFailures.isEmpty())
    }

    @Test
    fun legacyPropagationContainersAreMadeWhenTheCollectionOpens() = exercise {
        tokens.saved = null
        val space = MainSpaces.collection
        store.saveLocal(listOf(
            record("propagations", """{"id":"${id(8)}","container":"Jar","stage":"Started"}""", space),
            record("propagations", """{"id":"${id(9)}","container":"Jar","stage":"Started"}""", space),
        ))
        cachedActive()

        shown()
        idle()

        val made = store.list(space, "pots").single()
        assertEquals("Jar", made.data["name"]?.jsonPrimitive?.content)
        assertEquals("2", made.data["owned"]?.jsonPrimitive?.content)
        assertEquals("1970-01-01T00:00:00+00:00", made.data["updatedAt"]?.jsonPrimitive?.content)
        assertTrue(adoptFailures.isEmpty())
    }

    @Test
    fun aRestoreWithNoAccountMakesItsSellersAtOnce() = exercise {
        tokens.saved = null
        shown()
        val owner = active()
        idle()

        restore(owner, listOf(backup(plantFrom(8, "Swap table"))), db)

        assertEquals(listOf("Swap table"), sellerNames(MainSpaces.collection))
    }

    @Test
    fun aRestoreIntoAnAccountMakesItsSellersOnceARunGetsThrough() = exercise {
        shown()
        val owner = checkNotNull(finished().active)
        idle()
        before = { pullsFail(it) }

        restore(owner, listOf(backup(plantFrom(8, "Swap table"))), db)

        assertTrue(sellerNames().isEmpty())
        state.first { it.failed && !it.running }
        idle()
        assertTrue(sellerNames().isEmpty())
        before = { null }
        assertFalse(refreshed().failed)
        assertEquals(listOf("Swap table"), sellerNames())
    }

    @Test
    fun aHelperOrAViewerMakesNoSellers() = exercise {
        homeRole = "helper"
        store.saveLocal(listOf(record("plants", plantFrom(8, "Swap table"), own)))
        shown()
        assertEquals(own, finished().active?.space)
        idle()
        assertTrue(sellerNames().isEmpty())
        homeRole = "viewer"
        syncAgain()
        assertTrue(sellerNames().isEmpty())

        homeRole = "editor"
        syncAgain()

        assertEquals(listOf("Swap table"), sellerNames())
    }

    @Test
    fun anotherCollectionGetsItsSellersWhenItIsOpened() = exercise {
        role = "editor"
        joined = """,{"id":"$home","name":"Home","role":"editor","isOwner":true}"""
        val work = collectionSpace(person, shared)
        store.saveLocal(listOf(record("plants", plantFrom(8, "Swap table"), work)))
        shown()
        val first = checkNotNull(finished().active)
        idle()
        assertEquals(own, first.space)
        assertTrue(sellerNames(work).isEmpty())

        choose(first, shared)

        until { sellerNames(work).isNotEmpty() }
        assertTrue(sellerNames().isEmpty())
    }

    @Test
    fun aRoleLoweredWhileTheSellersWaitedMakesNone() = exercise {
        role = "editor"
        joined = """,{"id":"$home","name":"Home","role":"editor","isOwner":true}"""
        val work = collectionSpace(person, shared)
        store.saveLocal(listOf(record("plants", plantFrom(8, "Swap table"), work)))
        shown()
        val first = checkNotNull(finished().active)
        idle()

        val held = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        before = { call ->
            if (call.endsWith(" GET /me")) {
                held.complete(Unit)
                release.await()
            }
            null
        }
        role = "viewer"
        refresh()
        held.await()
        // Opened as the editor the phone still knows, while the run that will say otherwise is under way.
        choose(first, shared)
        yield()
        release.complete(Unit)
        state.first { !it.running }
        idle()

        assertEquals(shared, state.value.active?.collectionId)
        assertFalse(checkNotNull(state.value.active).canEdit)
        assertTrue(sellerNames(work).isEmpty())
    }

    @Test
    fun aStoredSellerThatTheListLeavesOutIsNotReplaced() = exercise {
        tokens.saved = null
        val space = MainSpaces.collection
        val stored = """{"id":"${sellerId("Swap table")}","name":"Renamed since"}"""
        store.saveLocal(listOf(record("plants", plantFrom(8, "Swap table")), record("sellers", stored)))
        // As when the stored row can't be read.
        db = listing { kind, rows -> if (kind == "sellers") emptyList() else rows }
        shown()
        active()
        idle()

        assertEquals(listOf(stored), store.list(space, "sellers").map { it.json })
        assertTrue(adoptFailures.isEmpty())
    }

    @Test
    fun aFailureToMakeSellersIsOnlyNotedAndTheSyncGoesOn() = exercise {
        store.saveLocal(listOf(record("plants", plantFrom(8, "Swap table"), own)))
        var broken = true
        db = listing { kind, rows -> if (kind == "propagations" && broken) throw IOException() else rows }
        shown()

        assertFalse(finished().failed)

        assertEquals(1, adoptFailures.size)
        assertTrue(sellerNames().isEmpty())

        broken = false
        assertFalse(refreshed().failed)

        assertEquals(listOf("Swap table"), sellerNames())
    }

    @Test
    fun aCancelledMakingIsNoFailureAndIsDoneLater() = exercise {
        tokens.saved = null
        val space = MainSpaces.collection
        store.saveLocal(listOf(record("plants", plantFrom(8, "Swap table"))))
        var cancel = true
        db = listing { kind, rows ->
            if (kind == "plants" && cancel) {
                cancel = false
                throw CancellationException()
            }
            rows
        }
        shown()
        until { !cancel }
        idle()
        assertTrue(sellerNames(space).isEmpty())
        assertTrue(adoptFailures.isEmpty())

        hidden()
        shown()

        until { sellerNames(space).isNotEmpty() }
    }
}
