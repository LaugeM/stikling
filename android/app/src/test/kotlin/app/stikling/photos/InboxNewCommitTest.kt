package app.stikling.photos

import android.content.Context
import android.net.Uri
import app.stikling.ActiveRecords
import app.stikling.core.care.SubjectType
import app.stikling.core.storage.MainSpaces
import app.stikling.core.storage.RawRecord
import app.stikling.storage.contract.MemoryMediaStore
import app.stikling.storage.contract.MemoryRecordStore
import app.stikling.today.TodayRecords.id
import app.stikling.today.TodayRecords.now
import java.io.ByteArrayInputStream
import kotlin.time.Clock
import kotlinx.coroutines.*
import kotlinx.datetime.TimeZone
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class InboxNewCommitTest {
    private val context: Context = RuntimeEnvironment.getApplication()
    private val records = MemoryRecordStore()
    private val media = MemoryMediaStore { now }
    private val who = ActiveRecords()
    private val inbox = PhotoInbox(context, Clock.System)
    private val plant = PhotoTarget(MainSpaces.collection, SubjectType.Plant, id(17), draft = true)
    private fun service() = Photos(CoroutineScope(SupervisorJob() + Dispatchers.Default), inbox, { records }, { media },
        { who }, {}, Clock.System, { TimeZone.UTC })
    private suspend fun photo(name: String, target: PhotoTarget? = null): String {
        val uri = Uri.parse("content://gallery.test/$name")
        shadowOf(context.contentResolver).registerInputStreamSupplier(uri) { ByteArrayInputStream(TestPhotos.jpeg()) }
        val before = inbox.list().map { it.id }.toSet()
        checkNotNull(service().add(listOf(uri), target)).join()
        return inbox.list().single { it.id !in before }.id
    }
    private fun subject(kind: String, recordId: String) = RawRecord.read(who.space, kind, buildJsonObject {
        put("id", recordId); put("nickname", "Synthetic")
    }.toString())

    @Test fun afterRestartSavingANewPropagationConsumesOnlyTheSubmittedSelectionAndOwnNewPhoto() = runBlocking {
        val form = plant.copy(type = SubjectType.Propagation)
        val chosen = photo("chosen"); val other = photo("other"); val own = photo("own", form)
        val foreign = photo("foreign", plant.copy(id = id(19)))
        service().saveWith(form, who, inboxIds = setOf(chosen)) { _, images ->
            assertEquals(setOf(chosen, own), images.map { it.id }.toSet())
            listOf(subject("propagations", form.id)) + images.map { image ->
                RawRecord.read(who.space, "photos", buildJsonObject {
                    put("id", image.id); put("subjectId", form.id); put("subjectType", "Propagation")
                }.toString())
            }
        }
        assertEquals(setOf(other, foreign), inbox.list().map { it.id }.toSet())
        assertEquals(setOf(chosen, own), records.list(who.space, "photos").map { it.key.id }.toSet())
    }

    @Test fun refusalFailureAndCancellationPreserveOrdinaryPhotosAndProtectOtherDrafts() = runBlocking {
        val chosen = photo("chosen"); val foreign = photo("foreign", plant.copy(id = id(18))); val keep = setOf(chosen, foreign)
        service().saveWith(plant, who, inboxIds = setOf(chosen)) { _, _ -> emptyList() }
        assertTrue(runCatching {
            service().saveWith(plant, who, inboxIds = setOf(chosen, foreign)) { _, _ -> listOf(subject("plants", plant.id)) }
        }.isFailure)
        assertTrue(records.list(who.space, "plants").isEmpty())
        assertEquals(keep, inbox.list().map { it.id }.toSet())
        service().drop(plant).join()
        assertEquals(keep, inbox.list().map { it.id }.toSet())
    }
}
