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

internal data class RoundPhoto(val id: String, val uri: Uri)

/**
 * How many photos of one round didn't come along when the app was stopped. Kept until the person has closed it. The
 * [count] is null when the note about the round couldn't be read, so nobody knows how many there were or what they were for.
 */
internal data class MissingPhotos(val round: String, val target: PhotoTarget?, val count: Int?)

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
    /** Rounds this process was given. All others are from before it started. */
    private val mine = mutableSetOf<String>()

    @Synchronized
    fun isNoted(id: String) = note(id).exists()

    /** Notes [round] and asks to keep the right to read its photos after a new start, which not every app gives. */
    @Synchronized
    fun start(round: PhotoRound) {
        mine += round.id
        val about = JSONObject().put("at", round.at).put("target", round.target?.toJson()).put(
            "photos", JSONArray(round.photos.map { JSONObject().put("id", it.id).put("uri", it.uri.toString()) }),
        )
        try {
            save(about, note(round.id))
        } catch (_: IOException) {
            // With no room for the note the photos are still tried, as long as the app runs. A right would only be left behind.
            return
        }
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
        val held = try {
            resolver.persistedUriPermissions.map { it.uri }
        } catch (_: RuntimeException) {
            return
        }
        val needed = all().flatMapTo(HashSet()) { round -> round.photos.map { it.uri } }
        held.filter { it !in needed }.forEach(::release)
    }

    /** Whether [photo] may be read once more. It is noted first, in case reading it is what stops the app. */
    @Synchronized
    fun mayRead(round: PhotoRound, photo: RoundPhoto) = mayTry(round, "$READ ${photo.id}")

    /** The same for adding the photos of [round] to their plant. */
    @Synchronized
    fun mayPlace(round: PhotoRound) = try {
        mayTry(round, PLACE)
    } catch (_: IOException) {
        true
    }

    private fun mayTry(round: PhotoRound, what: String): Boolean {
        if (log(round.id).count { it == what } >= TRIES) return false
        if (isNoted(round.id)) write(round.id, what)
        return true
    }

    /** The photo is in the inbox or given up, so it isn't read again. */
    @Synchronized
    fun readDone(round: PhotoRound, photo: RoundPhoto) {
        val others = all().filter { it.id != round.id }.flatMap { it.photos }
        val later = round.photos.drop(round.photos.indexOf(photo) + 1)
        if ((others + later).none { it.uri == photo.uri }) release(photo.uri)
    }

    /** These photos were added, taken off or discarded, so they must not come back from a note. */
    @Synchronized
    fun settle(ids: Collection<String>) {
        for (round in all()) {
            val settled = settled(round)
            for (photo in round.photos) if (photo.id in ids && photo.id !in settled) write(round.id, "$SETTLED ${photo.id}")
        }
    }

    @Synchronized
    fun settled(round: PhotoRound): Set<String> =
        log(round.id).filter { it.startsWith("$SETTLED ") }.mapTo(HashSet()) { it.substringAfter(' ') }

    /** The form of the new plant [draft] was left, so none of its photos are kept. */
    @Synchronized
    fun leave(draft: String) {
        for (round in all()) if (round.target?.draftId == draft) try {
            write(round.id, LEFT)
        } catch (_: IOException) {
            note(round.id).delete()
        }
        for (missing in missing()) if (missing.target?.draftId == draft) lost(missing.round).delete()
    }

    @Synchronized
    fun isLeft(round: PhotoRound) = LEFT in log(round.id)

    /** Forgets [round]. The photos that are [missing] are kept count of first, so a stop in between only counts them again. */
    @Synchronized
    fun end(round: PhotoRound, missing: Int = 0) {
        if (missing > 0) save(JSONObject().put("target", round.target?.toJson()).put("count", missing), lost(round.id))
        round.photos.forEach { readDone(round, it) }
        note(round.id).delete()
        logFile(round.id).delete()
    }

    @Synchronized
    fun missing(): List<MissingPhotos> {
        val counted = lost.notes().mapNotNull { file ->
            readOrPutAside(file) { MissingPhotos(file.nameWithoutExtension, it.target(), it.getInt("count")) }
        }
        return counted + aside.notes().map { MissingPhotos(it.nameWithoutExtension, null, null) }
    }

    @Synchronized
    fun seen(missing: List<MissingPhotos>) {
        for (one in missing) {
            if (one.count != null) lost(one.round).delete()
            // What couldn't be read is kept under another name
            else File(aside, "${one.round}.$NOTE").let { it.renameTo(File(aside, "${it.name}.$SEEN")) }
        }
    }

    private fun File.notes() = listFiles { file -> file.extension == NOTE }.orEmpty().sortedBy { it.name }

    private fun all(): List<PhotoRound> = notes.notes().mapNotNull { file ->
        readOrPutAside(file) { about ->
            val photos = about.getJSONArray("photos")
            PhotoRound(file.nameWithoutExtension, about.target(), about.getLong("at"), List(photos.length()) {
                val photo = photos.getJSONObject(it)
                RoundPhoto(photo.getString("id"), Uri.parse(photo.getString("uri")))
            })
        }
    }

    private fun <T : Any> readOrPutAside(file: File, read: (JSONObject) -> T): T? =
        reading(file, read).also { if (it == null && file.exists()) putAside(file) }

    private fun <T : Any> reading(file: File, read: (JSONObject) -> T): T? = try {
        read(JSONObject(file.readText()))
    } catch (_: JSONException) {
        null
    } catch (_: IllegalArgumentException) {
        null
    } catch (_: IOException) {
        null
    }

    private fun putAside(file: File) {
        aside.mkdirs()
        if (file.renameTo(File(aside, file.name))) Log.w("Photos", "A note about photos on their way in couldn't be read and was put aside.")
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
        const val PLACE = "place"
        const val SETTLED = "settled"
        const val LEFT = "left"
        const val SEEN = "seen"
        /** Once, and once more after a new start. */
        const val TRIES = 2
    }
}
