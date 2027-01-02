package app.stikling

import app.stikling.account.AccountSession
import app.stikling.account.PhoneCopyAnswer
import app.stikling.core.media.MediaStore
import app.stikling.core.storage.MainSpaces
import app.stikling.core.storage.RawRecord
import app.stikling.core.storage.RecordOwner
import app.stikling.core.storage.RecordSpace
import app.stikling.core.sync.PhotoSize
import app.stikling.today.TodayRecords.id
import app.stikling.today.TodayRecords.record
import java.io.IOException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.first
import org.junit.Assert.*
import org.junit.Test

/** Only an in-memory server, record store, fake tokens and synthetic local media. */
internal class PhoneCopyTest : AppSyncFixture() {
    private suspend fun AppSync.question() = state.first { !it.running && it.phoneCopy?.keptApart == false }.phoneCopy!!

    private suspend fun originalsIntact() {
        assertEquals(raw, store.list(MainSpaces.collection, "plants").single().json)
        assertEquals(personal, store.list(MainSpaces.person, "settings").single().json)
        assertArrayEquals(byteArrayOf(2), media.photo(MainSpaces.collection, id(7), PhotoSize.Full))
        assertArrayEquals(byteArrayOf(3), media.photo(MainSpaces.collection, id(7), PhotoSize.Thumbnail))
        assertArrayEquals(byteArrayOf(1), media.file(MainSpaces.collection, id(7)))
        assertEquals(1, media.photoUploads(MainSpaces.collection, null, 2).size)
        assertEquals(1, media.fileUploads(MainSpaces.collection, null, 2).size)
    }

    @Test fun noAnswerNoPushCopyOrRemovalEvenWhenTheWorkerRunsOrThePersonSignsOut() = exercise {
        signedOutData()
        shown()
        val first = question()
        assertEquals(person, first.person)
        assertNull(state.value.active)
        assertTrue(runJob())
        assertTrue(requests.all { it == "first GET /me" })
        originalsIntact()
        assertTrue(store.list(own, "plants").isEmpty())
        assertNull(media.file(own, id(7)))
        session.signOut()
        assertEquals(MainSpaces.collection, cachedActive()!!.space)
        originalsIntact()
        session.finishSignIn(null)
        val second = question()
        assertEquals(other, second.person)
        assertEquals(first.destination.id, second.destination.id)
        answerPhoneCopy(first, true) // A callback from the previous screen is not this person's answer.
        assertEquals(second, state.value.phoneCopy)
        assertTrue(requests.all { it.endsWith(" GET /me") })
        originalsIntact()
    }

    @Test fun separateOpensTheCollectionWithoutTakingEvenSettingsAndCanLaterBeCombined() = exercise {
        signedOutData()
        shown()
        val asked = question()
        answerPhoneCopy(asked, false)
        val opened = finished()
        assertEquals(own, opened.active?.space)
        val kept = checkNotNull(opened.phoneCopy)
        assertTrue(kept.keptApart)
        answerPhoneCopy(asked, true) // A second press on the old view cannot replace the decision.
        assertTrue(runJob())
        assertTrue(pushes.isEmpty() && settingsPuts.isEmpty())
        assertTrue(store.list(own, "plants").isEmpty())
        assertNull(media.file(own, id(7)))
        originalsIntact()
        answerPhoneCopy(kept, true)
        assertNull(finished().phoneCopy)
        checkMoved()
    }

    @Test fun noExtraQuestionForAnEmptyPhoneOrJustUnclaimedPersonalSettings() = exercise {
        store.saveLocal(listOf(record("settings", personal, MainSpaces.person)))
        shown()
        assertEquals(own, finished().active?.space)
        assertNull(state.value.phoneCopy)
        assertEquals(listOf(personal), settingsPuts)
        assertTrue(pushes.isEmpty())
    }

    @Test fun anUnrecognisedKindAloneIsNotMistakenForAnEmptyPhone() = exercise {
        store.saveLocal(listOf(record("futureKind", raw)))
        shown()
        assertEquals(home, question().destination.id)
        assertTrue(requests.all { it.endsWith(" GET /me") })
        assertEquals(raw, store.list(MainSpaces.collection, "futureKind").single().json)
    }

    @Test fun aViewerCanKeepThePlantsApartAndPromotionDoesNotReinterpretThatAnswer() = exercise {
        role = "viewer"
        signedOutData()
        shown()
        answerPhoneCopy(question(), false)
        val first = finished()
        assertEquals(shared, first.active?.collectionId)
        role = "editor"
        val next = refreshed()
        assertTrue(next.phoneCopy?.keptApart == true)
        originalsIntact()
        assertTrue(pushes.isEmpty() && settingsPuts.isEmpty())
    }

    @Test fun freshMeMustStillNameTheSameAudienceEvenWithTheSamePersonAndCollectionId() = exercise {
        signedOutData()
        shown()
        val initial = question()
        homeName = "Other project"
        answerPhoneCopy(initial, true)
        val renamed = question()
        assertEquals(initial.destination.id, renamed.destination.id)
        assertEquals(homeName, renamed.destination.name)
        assertTrue(requests.all { it.endsWith(" GET /me") })
        originalsIntact()
        homeOwner = false
        answerPhoneCopy(renamed, true)
        val changedOwner = question()
        assertEquals(renamed.destination.id, changedOwner.destination.id)
        assertFalse(changedOwner.destination.isOwner)
        assertTrue(requests.all { it.endsWith(" GET /me") })
        originalsIntact()
        answerPhoneCopy(changedOwner, true)
        finished()
        checkMoved()
    }

    @Test fun anOfflineRestartOfAnUnansweredSignInCannotTurnItIntoPermission() = exercise {
        signedOutData()
        val accountPlant = raw.replace(id(7), id(8))
        store.saveFromServer(listOf(app.stikling.core.storage.ServerCopy(record("plants", accountPlant, own), null)))
        shown()
        question()
        hidden()
        before = { throw IOException("offline") }
        val scope = CoroutineScope(currentCoroutineContext() + SupervisorJob())
        try {
            val restarted = scope.newSync(AccountSession(tokens, auth, now = { clock }))
            assertNull(restarted.cachedActive())
            val pending = restarted.question()
            assertEquals(home, pending.destination.id)
            assertTrue(restarted.runJob())
            assertTrue(requests.all { it.endsWith(" GET /me") })
            originalsIntact()
            restarted.answerPhoneCopy(pending, false)
            val offline = restarted.state.first { !it.running && it.failed }
            assertEquals(own, offline.active?.space)
            assertFalse(offline.signedOutLeft)
            assertTrue(offline.phoneCopy?.keptApart == true)
            assertEquals(accountPlant, store.list(checkNotNull(offline.active).space, "plants").single().json)
            originalsIntact()
            assertTrue(requests.all { it.endsWith(" GET /me") })
        } finally { scope.cancel() }
    }

    @Test fun stoppedAfterTheRecordTransactionFinishesCleanupWithoutReintroducingThePlant() = exercise {
        signedOutData()
        files = object : MediaStore by media {
            override suspend fun removeFile(space: RecordSpace, id: String) {
                if (space == MainSpaces.collection) throw IOException("stopped after commit")
                media.removeFile(space, id)
            }
        }
        shown()
        val approved = question()
        answerPhoneCopy(approved, true)
        assertTrue(finished().signedOutLeft)
        assertTrue(store.list(MainSpaces.collection, "plants").isEmpty())
        assertEquals(raw, store.list(own, "plants").single().json)
        assertEquals(PhoneCopyAnswer.forMember(person, approved.destination, true), tokens.saved!!.phoneCopies.single())
        hidden()
        files = media
        val scope = CoroutineScope(currentCoroutineContext() + SupervisorJob())
        try {
            val restarted = scope.newSync(AccountSession(tokens, auth, now = { clock }))
            // The account changes its visible name *after* the record transaction.
            // The source receipt still needs cleanup but must never recreate the plant or requeue it.
            homeName = "After the move"
            restarted.cachedActive()
            val complete = restarted.refreshed()
            assertFalse(complete.signedOutLeft)
            assertNull(complete.phoneCopy)
            checkMoved()
        } finally { scope.cancel() }
    }

    @Test fun aFormerMainIsNotAnonymousAndRemainsRecoverableOnlyByItsOwnerAfterLogout() = exercise {
        val former = id(9)
        val old = collectionSpace(person, former)
        tokens.saved = tokens.saved!!.copy(personId = person, mainCollectionId = former)
        store.saveLocal(listOf(record("plants", raw, old)))
        shown()
        val initial = question()
        assertTrue(initial.hasFormer)
        answerPhoneCopy(initial, false)
        val kept = finished()
        assertEquals(own, kept.active?.space)
        assertTrue(kept.phoneCopy?.hasFormer == true)
        assertTrue(pushes.isEmpty())
        hidden()
        val scope = CoroutineScope(currentCoroutineContext() + SupervisorJob())
        try {
            val account = AccountSession(tokens, auth, now = { clock })
            val restarted = scope.newSync(account)
            restarted.shown()
            val again = restarted.finished()
            assertTrue(again.phoneCopy?.keptApart == true)
            assertTrue(again.phoneCopy?.hasFormer == true)
            account.signOut()
            assertEquals(MainSpaces.collection, restarted.cachedActive()!!.space)
            assertTrue(store.list(MainSpaces.collection, "plants").isEmpty())
            account.finishSignIn(null) // synthetic second person, also has a collection called home
            val otherOpen = restarted.state.first { !it.running && it.active?.personId == other && it.lastSuccess != null }
            assertNull(otherOpen.phoneCopy)
            assertTrue(store.list(collectionSpace(other, home), "plants").isEmpty())
            assertEquals(raw, store.list(old, "plants").single().json)
            assertTrue(pushes.isEmpty())
            account.signOut()
            auth.onExchange = { app.stikling.account.TokenGrant("first", Long.MAX_VALUE, "first-again", null) }
            account.finishSignIn(null)
            val returned = restarted.question()
            assertTrue(returned.hasFormer)
            assertEquals(person, returned.person)
            restarted.answerPhoneCopy(returned, true)
            assertEquals(own, restarted.finished().active?.space)
            assertEquals(raw, store.list(own, "plants").single().json)
            assertTrue(store.list(old, "plants").isEmpty())
            assertTrue(store.list(MainSpaces.collection, "plants").isEmpty())
            assertTrue(store.list(collectionSpace(other, home), "plants").isEmpty())
        } finally { scope.cancel() }
    }

    @Test fun anUpgradedSignInWithAnAlreadyMovedCollectionNeverRequeuesOrRestoresIt() = exercise {
        tokens.saved = tokens.saved!!.copy(personId = person, mainCollectionId = home)
        store.saveFromServer(listOf(app.stikling.core.storage.ServerCopy(record("plants", raw, own), null)))
        // A previously synced collection has a cursor. Missing it intentionally means queue-all in SyncEngine.
        store.saveSyncState(own, app.stikling.core.sync.SyncState(12, "earlier-known-kinds"))
        shown()
        val result = finished()
        assertNull(result.phoneCopy)
        assertEquals(raw, store.list(own, "plants").single().json)
        assertTrue(store.list(MainSpaces.collection, "plants").isEmpty())
        assertTrue(pushes.isEmpty())
    }

    @Test fun separateNeverPullsAnIdOntoAnUnconfirmedFileWhenJournalCleanupFails() = exercise {
        val journal = RecordSpace(RecordOwner.Collection, "media-copies")
        val item = """{"id":"${id(9)}","space":"${own.id}","kind":"files","media":"${id(7)}"}"""
        signedOutData()
        // Previous version stopped after copying MainSpaces bytes but before moving the file row.
        store.saveLocal(listOf(RawRecord.read(journal, "mediaCopy", item)))
        media.putFile(own, id(7), byteArrayOf(1))
        incoming = """{"kind":"files","data":$raw}"""
        files = object : MediaStore by media {
            override suspend fun removeFile(space: RecordSpace, id: String) {
                if (space == own) throw IOException("synthetic blocked unlink")
                media.removeFile(space, id)
            }
        }
        shown()
        answerPhoneCopy(question(), false)
        val blocked = state.first { !it.running && it.failed }
        assertEquals(own, blocked.active?.space)
        assertTrue(requests.all { it.endsWith(" GET /me") })
        assertTrue(store.list(own, "files").isEmpty())
        assertArrayEquals(byteArrayOf(1), media.file(own, id(7)))
        assertTrue(store.list(journal, "mediaCopy").isNotEmpty())
        originalsIntact()

        files = media
        assertFalse(refreshed().failed)
        assertTrue(store.list(journal, "mediaCopy").isEmpty())
        assertNull(media.file(own, id(7)))
        assertTrue(media.fileUploads(own, null, 2).isEmpty())
        assertTrue(requests.none { it.contains(" PUT /collections/") })
        assertEquals(raw, store.list(own, "files").single().json)
        originalsIntact()
    }

    @Test fun acceptingForOnePersonDoesNotEraseAnotherPersonsUnfinishedCopyJournal() = exercise {
        val foreign = collectionSpace(other, home)
        val journal = RecordSpace(RecordOwner.Collection, "media-copies")
        val item = """{"id":"${id(9)}","space":"${foreign.id}","kind":"files","media":"${id(8)}"}"""
        store.saveLocal(listOf(RawRecord.read(journal, "mediaCopy", item)))
        media.putFile(foreign, id(8), byteArrayOf(42))
        signedOutData()
        shown()
        allowWaiting(home)
        finished()
        assertEquals(item, store.list(journal, "mediaCopy").single { it.key.id == id(9) }.json)
        assertArrayEquals(byteArrayOf(42), media.file(foreign, id(8)))
        checkMoved()
    }
}
