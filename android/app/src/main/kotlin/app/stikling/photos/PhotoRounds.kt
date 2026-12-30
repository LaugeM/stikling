package app.stikling.photos

import android.content.ContentResolver
import android.content.Intent
import android.net.Uri
import android.util.Log
import app.stikling.core.care.SubjectType
import app.stikling.core.storage.RecordOwner
import app.stikling.core.storage.RecordSpace
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

/** Photos picked or shared together, as noted before any of them is read. */
internal data class PhotoRound(val id: String, val target: PhotoTarget?, val at: Long, val photos: List<RoundPhoto>)

internal data class RoundPhoto(val id: String, val uri: Uri, val camera: Boolean = false)

/**
 * What went wrong with one round that was cut off when the app was stopped. Kept until the person has closed it. The
 * [count] is how many photos didn't come along. It is null when the note about the round couldn't be read, so nobody
 * knows how many there were or what they were for.
 */
internal data class MissingPhotos(
    val round: String, val target: PhotoTarget?, val count: Int?,
    /** Why the photos that did come along couldn't be added. They wait under Add photos. */
    val failure: PhotoFailure? = null,
    /** The round couldn't go on now, and the next start tries again. */
    val again: Boolean = false,
)

/**
 * A note on the phone for each round of photos that isn't finished, so a round goes on after the app was stopped.
 *
 * The note never changes. What happens to its photos is written as lines in a log beside it, which costs little enough
 * to do before each photo. The rounds are noted from the main thread, so everything here takes one caller at a time.
 */
internal class PhotoRounds(
    root: File,
    private val resolver: ContentResolver,
    private val takeRight: (Uri) -> Unit,
    /** Writes a file whole or not at all. */
    private val save: (JSONObject, File) -> Unit,
) {
    private val notes = File(root, "rounds")
    private val aside = File(notes, "unreadable")
    private val lost = File(root, "missing")
    private val finished = File(root, "finished.$NOTE")
    /** Rounds this process was given. All others are from before it started. */
    private val mine = mutableSetOf<String>()
    /** The notes on the phone, read the first time they are needed. */
    private var known: MutableMap<String, PhotoRound>? = null
    /** Notes that couldn't be read now, by the id of their round. Nobody knows which photos they need. */
    private val unread = mutableSetOf<String>()

    @Synchronized
    fun isNoted(id: String) = note(id).exists()

    /** Whether the photos with no target that were noted as [id] were taken in not long ago. */
    @Synchronized
    fun isFinished(id: String) = id in finishedIds()

    /** Notes [round] and asks to keep the right to read its photos after a new start, which not every app gives. */
    @Synchronized
    fun start(round: PhotoRound) {
        mine += round.id
        val about = JSONObject().put("at", round.at).put("target", round.target?.toJson()).put(
            "photos", JSONArray(round.photos.map { JSONObject().put("id", it.id).put("uri", it.uri.toString()).apply { if (it.camera) put("camera", true) } }),
        )
        try {
            save(about, note(round.id))
        } catch (_: IOException) {
            // With no room for the note the photos are still tried, as long as the app runs. A right would only be left behind.
            return
        }
        known?.put(round.id, round)
        for (uri in round.photos.map { it.uri }.distinct()) {
            if (uri.scheme != ContentResolver.SCHEME_CONTENT) continue
            try {
                takeRight(uri)
            } catch (_: RuntimeException) {
            }
        }
    }

    /** The rounds that were cut off when the app was last stopped, the oldest first. */
    @Synchronized
    fun cutOff(): List<PhotoRound> {
        for (log in notes.listFiles { file -> file.extension == LOG }.orEmpty()) {
            if (!note(log.nameWithoutExtension).exists()) log.delete()
        }
        return all().filter { it.id !in mine }.sortedWith(compareBy({ it.at }, { it.id }))
    }

    /** Lets go of every right to read a photo that no round needs. */
    @Synchronized
    fun releaseUnused() {
        val needed = all().flatMapTo(HashSet()) { round -> round.photos.map { it.uri } }
        if (unread.isNotEmpty()) return
        val held = try {
            resolver.persistedUriPermissions.map { it.uri }
        } catch (_: RuntimeException) {
            return
        }
        held.filter { it !in needed }.forEach(::release)
    }

    /**
     * Whether [photo] may be read once more. It is noted first, in case reading it is what stops the app. When the app
     * was stopped twice in a row with no photo of the round taken in, none of the others are tried either.
     */
    @Synchronized
    fun mayRead(round: PhotoRound, photo: RoundPhoto) =
        stopsInARow(log(round.id)) < STOPS && mayTry(round, "$READ ${photo.id}")

    /** Whether [photo] can be left for the next start: it has a try left, it is noted, and Stikling may still read it then. */
    @Synchronized
    fun isTriedAgain(round: PhotoRound, photo: RoundPhoto) = (tries(round)[photo.id] ?: 0) < TRIES && isNoted(round.id) && try {
        resolver.persistedUriPermissions.any { it.uri == photo.uri && it.isReadPermission }
    } catch (_: RuntimeException) {
        false
    }

    /** How many times each photo has been tried, by its id. */
    @Synchronized
    fun tries(round: PhotoRound): Map<String, Int> =
        log(round.id).filter { it.startsWith("$READ ") }.groupingBy { it.substringAfter(' ') }.eachCount()

    // A photo whose reading has no end in the log is one the app was stopped at.
    private fun stopsInARow(log: List<String>): Int {
        var stops = 0
        var reading = false
        for (line in log) when (line.substringBefore(' ')) {
            READ -> {
                if (reading) stops++
                reading = true
            }
            FAILED -> reading = false
            IN -> {
                reading = false
                stops = 0
            }
        }
        return if (reading) stops + 1 else stops
    }

    /** The same for adding the photos of [round] to their plant. One that ended doesn't count, however it went. */
    @Synchronized
    fun mayPlace(round: PhotoRound) = try {
        mayTry(round, PLACE, log(round.id).takeLastWhile { it != PLACED })
    } catch (_: IOException) {
        true
    }

    /** Adding photos of [round] didn't stop the app, and more of them come later. */
    @Synchronized
    fun placeDone(round: PhotoRound) = tell(round, PLACED)

    private fun mayTry(round: PhotoRound, what: String, lines: List<String> = log(round.id)): Boolean {
        if (lines.count { it == what } >= TRIES) return false
        if (isNoted(round.id)) write(round.id, what)
        return true
    }

    /** The photo is in the inbox or was taken off again, so it isn't read any more. */
    @Synchronized
    fun readDone(round: PhotoRound, photo: RoundPhoto) {
        val line = "$IN ${photo.id}"
        if (line !in log(round.id)) tell(round, line)
        if (round.photos.count { it.uri == photo.uri } == 1) letGo(listOf(photo), round)
    }

    /** The photo couldn't be read. The right to it is kept until [end], when that has been counted. */
    @Synchronized
    fun readFailed(round: PhotoRound, photo: RoundPhoto) = tell(round, "$FAILED ${photo.id}")

    private fun tell(round: PhotoRound, line: String) {
        if (isNoted(round.id)) try {
            write(round.id, line)
        } catch (_: IOException) {
            // It only means that the photo looks like one the app was stopped at.
        }
    }

    /** Lets go of [photos] of [round], apart from those another round still needs. */
    private fun letGo(photos: List<RoundPhoto>, round: PhotoRound) {
        val needed = all().filter { it.id != round.id }.flatMapTo(HashSet()) { other -> other.photos.map { it.uri } }
        // The next start lets go of what is left over
        if (unread.isEmpty()) photos.map { it.uri }.distinct().filter { it !in needed }.forEach(::release)
    }

    /**
     * These photos were added, taken off or discarded, so they must not come back from a note. One of them can be in a
     * note that couldn't be read now, so they are written beside that too.
     */
    @Synchronized
    fun settle(ids: Collection<String>) {
        for (round in all()) {
            val settled = settled(round)
            for (photo in round.photos) if (photo.id in ids && photo.id !in settled) write(round.id, "$SETTLED ${photo.id}")
        }
        for (round in unread) {
            val settled = settled(round)
            for (id in ids) if (id !in settled) write(round, "$SETTLED $id")
        }
    }

    @Synchronized
    fun settled(round: PhotoRound): Set<String> = settled(round.id)

    private fun settled(round: String): Set<String> =
        log(round).filter { it.startsWith("$SETTLED ") }.mapTo(HashSet()) { it.substringAfter(' ') }

    /** The form of the new plant or propagation [draft] was left, so none of its photos are kept. */
    @Synchronized
    fun leave(draft: String) {
        for (round in all().toList()) if (round.target?.draftId == draft) try {
            write(round.id, LEFT)
        } catch (_: IOException) {
            forget(round.id)
        }
        for (round in unread) try {
            write(round, "$LEFT $draft")
        } catch (_: IOException) {
        }
        for (missing in missing()) if (missing.target?.draftId == draft) lost(missing.round).delete()
    }

    /**
     * The form [draft] is being saved as the record [id], so those of its photos that come later go there. Noted before
     * the save, so a stop right after it doesn't leave them looking like they can be dropped. Gives the rounds it was
     * noted for now, for [notSaved] when the save fails.
     */
    @Synchronized
    fun saved(draft: String, id: String): List<String> =
        (all().filter { it.target?.draftId == draft }.map { it.id } + unread).filter { round ->
            savedAs(round, draft) != id && try {
                write(round, "$SAVED $draft $id")
                true
            } catch (_: IOException) {
                // They wait under Add photos instead
                false
            }
        }

    /** The save of [draft] failed after it was noted for [rounds]. */
    @Synchronized
    fun notSaved(rounds: List<String>, draft: String) {
        for (round in rounds) try {
            write(round, "$UNSAVED $draft")
        } catch (_: IOException) {
        }
    }

    /** The id of the record the form of [round] was saved as, when it was written down. */
    @Synchronized
    fun savedAs(round: PhotoRound): String? = round.target?.draftId?.let { savedAs(round.id, it) }

    private fun savedAs(round: String, draft: String): String? = log(round)
        .lastOrNull { it.startsWith("$SAVED $draft ") || it == "$UNSAVED $draft" }
        ?.takeIf { it.startsWith("$SAVED ") }?.substringAfterLast(' ')

    @Synchronized
    fun isLeft(round: PhotoRound) = log(round.id).let { LEFT in it || "$LEFT ${round.target?.draftId}" in it }

    /**
     * Forgets [round]. The photos that are [missing], and why those that are [waiting] weren't added, are written down
     * first, so a stop in between only counts them again. If that can't be written, the round is kept as it is.
     */
    @Synchronized
    fun end(round: PhotoRound, missing: Int = 0, failure: PhotoFailure? = null, waiting: List<String> = emptyList()) {
        if (missing > 0 || failure != null) tellMissing(round, missing, failure, waiting)
        if (round.target == null) try {
            save(JSONObject().put("rounds", JSONArray((finishedIds() - round.id + round.id).takeLast(REMEMBERED))), finished)
        } catch (_: IOException) {
        }
        letGo(round.photos, round)
        forget(round.id)
    }

    /** Writes down why the photos of [round] that are [waiting] weren't added, while others of it come later. */
    @Synchronized
    fun notAdded(round: PhotoRound, failure: PhotoFailure, waiting: List<String>) = tellMissing(round, 0, failure, waiting)

    private fun tellMissing(round: PhotoRound, missing: Int, failure: PhotoFailure?, waiting: List<String>) = save(
        JSONObject().put("target", round.target?.toJson()).put("count", missing)
            .put("failure", failure?.name).put("waiting", JSONArray(waiting)),
        lost(round.id),
    )

    /**
     * What the person hasn't closed yet. With the ids of the photos that are [waiting], it isn't said any more that some
     * couldn't be added when they have all been given to a plant or discarded since.
     */
    @Synchronized
    fun missing(waiting: Set<String>? = null): List<MissingPhotos> {
        val counted = lost.notes().mapNotNull { file ->
            readOrPutAside(file) { about ->
                val ids = about.optJSONArray("waiting")?.strings().orEmpty()
                val failure = if (about.isNull("failure")) null else PhotoFailure.valueOf(about.getString("failure"))
                MissingPhotos(file.nameWithoutExtension, about.target(), about.getInt("count"),
                    failure.takeIf { waiting == null || ids.any { it in waiting } })
            }?.takeIf { one -> (one.count != 0 || one.failure != null).also { if (!it) file.delete() } }
        }
        return counted + aside.notes().map { MissingPhotos(it.nameWithoutExtension, null, null) }
    }

    @Synchronized
    fun seen(missing: List<MissingPhotos>) {
        for (one in missing) {
            if (one.again) continue
            if (one.count != null) lost(one.round).delete()
            // What couldn't be read is kept under another name
            else File(aside, "${one.round}.$NOTE").let { it.renameTo(File(aside, "${it.name}.$SEEN")) }
        }
    }

    private fun File.notes() = listFiles { file -> file.extension == NOTE }.orEmpty().sortedBy { it.name }

    private fun all(): Collection<PhotoRound> =
        (known ?: readNotes().associateByTo(LinkedHashMap<String, PhotoRound>()) { it.id }.also { known = it }).values

    private fun forget(id: String) {
        known?.remove(id)
        note(id).delete()
        logFile(id).delete()
    }

    private fun finishedIds(): List<String> = try {
        JSONObject(finished.readText()).getJSONArray("rounds").strings()
    } catch (_: IOException) {
        emptyList()
    } catch (_: JSONException) {
        emptyList()
    }

    private fun readNotes(): List<PhotoRound> = notes.notes().mapNotNull { file ->
        readOrPutAside(file, notNow = { unread += file.nameWithoutExtension }) { about ->
            val photos = about.getJSONArray("photos")
            PhotoRound(file.nameWithoutExtension, about.target(), about.getLong("at"), List(photos.length()) {
                val photo = photos.getJSONObject(it)
                RoundPhoto(photo.getString("id"), Uri.parse(photo.getString("uri")), photo.optBoolean("camera"))
            })
        }
    }

    /** A file that can't be read at all may be fine the next time, so only one that makes no sense is put aside. */
    private fun <T : Any> readOrPutAside(file: File, notNow: () -> Unit = {}, read: (JSONObject) -> T): T? = try {
        read(JSONObject(file.readText()))
    } catch (_: IOException) {
        notNow()
        null
    } catch (_: JSONException) {
        putAside(file)
    } catch (_: IllegalArgumentException) {
        putAside(file)
    }

    private fun putAside(file: File): Nothing? {
        aside.mkdirs()
        if (file.renameTo(File(aside, file.name))) Log.w("Photos", "A note about photos on their way in couldn't be read and was put aside.")
        return null
    }

    private fun release(uri: Uri) {
        try {
            resolver.releasePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
        } catch (_: RuntimeException) {
            // It was never given.
        }
    }

    private fun log(id: String): List<String> = try {
        logFile(id).readLines()
    } catch (_: IOException) {
        emptyList()
    }

    private fun write(id: String, line: String) = FileOutputStream(logFile(id), true).use { it.write("$line\n".toByteArray()) }

    private fun note(id: String) = File(notes, "$id.$NOTE")
    private fun logFile(id: String) = File(notes, "$id.$LOG")
    private fun lost(id: String) = File(lost, "$id.$NOTE")

    private fun JSONArray.strings() = List(length(), this::getString)

    private fun PhotoTarget.toJson() =
        JSONObject().put("type", type.name).put("id", id).put("collection", space.id).put("draft", draft)

    private fun JSONObject.target(): PhotoTarget? = if (isNull("target")) null else getJSONObject("target").let {
        PhotoTarget(RecordSpace(RecordOwner.Collection, it.getString("collection")), SubjectType.valueOf(it.getString("type")),
            it.getString("id"), it.getBoolean("draft"))
    }

    private companion object {
        const val NOTE = "json"
        const val LOG = "log"
        const val READ = "read"
        const val IN = "in"
        const val FAILED = "failed"
        const val PLACE = "place"
        const val PLACED = "placed"
        const val SETTLED = "settled"
        const val LEFT = "left"
        const val SAVED = "saved"
        const val UNSAVED = "unsaved"
        const val SEEN = "seen"
        /** Once, and once more after a new start. */
        const val TRIES = 2
        const val STOPS = 2
        /** How many finished rounds are remembered, so a share that Android starts over isn't taken in twice. */
        const val REMEMBERED = 50
    }
}
