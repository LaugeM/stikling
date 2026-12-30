package app.stikling.photos

import android.content.ContentResolver
import android.content.Context
import android.content.Intent
import android.database.Cursor
import android.net.Uri
import android.provider.OpenableColumns
import app.stikling.core.care.SubjectType
import app.stikling.core.photos.StoredPhoto
import java.io.File
import java.io.FileNotFoundException
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong
import kotlin.concurrent.thread
import kotlin.time.Clock
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

/** A photo that is saved on the phone and waits to be given to a plant or a propagation. */
internal data class WaitingPhoto(
    val photo: StoredPhoto,
    val folder: File,
    val addedAt: Long,
    /** Taken from Stikling, so there is no original in the gallery. */
    val taken: Boolean,
    /** The new plant whose form the photo was chosen in, while that isn't saved. */
    val draft: String? = null,
    /** What the form the photo waits for is for, so a wish is said to be a wish. */
    val draftType: SubjectType? = null,
) {
    val id = photo.id
    val full = File(folder, "full")
    val thumbnail = File(folder, "thumbnail")
}

/**
 * The photos that wait on this phone, as the web's `shareinbox.js`. They belong to no collection until they are given
 * to a plant or a propagation, and a photo keeps the id it gets here.
 *
 * Each has a folder with its two images, already as they are to be stored, and what the original said about its date.
 * It is written in `tmp` and then moved, so a photo is here whole or not at all. The caller makes sure only one call
 * runs at a time, off the main thread.
 */
internal class PhotoInbox(
    private val context: Context,
    private val clock: Clock = Clock.System,
    /** How long another app may bring nothing of a photo before it is given up. */
    private val patience: (Uri) -> Duration = { 30.seconds },
    /** The same for an app that let a photo hang already, when this one can't wait for the next start. */
    private val shortPatience: Duration = 3.seconds,
    takeRight: (Uri) -> Unit = {
        context.contentResolver.takePersistableUriPermission(it, Intent.FLAG_GRANT_READ_URI_PERMISSION)
    },
    private val moveOnce: (File, File) -> Unit = { from, to -> Files.move(from.toPath(), to.toPath(), ATOMIC_MOVE) },
) {
    private val root = File(context.filesDir, "photo-inbox")
    private val waiting = File(root, "waiting")
    private val tmp = File(root, "tmp")
    private val placing = File(root, "placing.json")
    private var started = false

    /** The rounds of photos that aren't finished. Unlike the rest, these are safe to use from any thread. */
    val rounds = PhotoRounds(root, context.contentResolver, takeRight, ::save)

    /** Where the camera app writes. FileProvider grants write access to individual camera files. */
    val camera = File(context.filesDir, "photo-camera")

    /** Owned by a round note, never swept up as a loose photo from the phone's camera. */
    fun roundShot(id: String): File {
        require(UUID.fromString(id).toString() == id)
        return File(folder(File(root, "camera")), "$id.jpg")
    }

    fun list(): List<WaitingPhoto> = waiting.listFiles().orEmpty().mapNotNull(::read)
        .sortedWith(compareBy({ it.addedAt }, { it.id }))

    fun has(id: String) = File(waiting, id).exists()

    /** A copy of a photo from another app, before it is an image Stikling can keep. */
    class Fetched(val copy: File, val name: String?, val date: Instant)

    fun add(id: String, uri: Uri, draft: String? = null, draftType: SubjectType? = null) = add(id, fetch(id, uri), draft, draftType)

    /**
     * Copies the photo behind [uri] first, since the right to read it can end at any moment. This can take as long as the
     * other app likes, so unlike the rest it can run while something else uses the inbox, once [tidy] has. When nothing
     * comes for as long as the [patience], or the [shortPatience] when it is [hurried], it ends with [PhotoHangs]. A slow
     * photo that still comes is waited for.
     */
    fun fetch(id: String, uri: Uri, hurried: Boolean = false): Fetched {
        // Only what another app hands over. A file path or our own provider would let it point at Stikling's files.
        // Android also reads an authority with a user in front, like "0@app.stikling.photos".
        if (uri.scheme != ContentResolver.SCHEME_CONTENT || uri.authority?.substringAfterLast('@') == authority(context)) {
            throw PhotoException(PhotoProblem.Gone)
        }
        // The name is its own each time, so one that was given up can't write in the file of the next try
        return Fetch(uri, File(folder(tmp), "$id-${UUID.randomUUID()}.original")).await(hurried)
    }

    /** Nothing can stop a call to an app that doesn't answer, so it has a thread of its own, which can be left behind. */
    private inner class Fetch(private val uri: Uri, private val file: File) {
        private val ended = CountDownLatch(1)
        private val steps = AtomicLong()
        private val lock = Any()
        private var outcome: Result<Fetched>? = null
        @Volatile private var stream: InputStream? = null
        @Volatile private var givenUp = false

        init {
            thread(isDaemon = true, name = "photo-fetch") {
                val result = runCatching { read() }
                synchronized(lock) {
                    outcome = result
                    if (givenUp || result.isFailure) file.delete()
                }
                ended.countDown()
            }
        }

        fun await(hurried: Boolean): Fetched {
            val longest = patience(uri).let { if (hurried) minOf(it, shortPatience) else it }
            val wait = longest.inWholeMilliseconds / WAITS
            var seen = steps.get()
            var quiet = 0
            // Counted in small waits, so time the phone kept the whole app asleep isn't held against the other one
            while (quiet < WAITS && !ended.await(wait, TimeUnit.MILLISECONDS)) {
                val now = steps.get()
                quiet = if (now == seen) quiet + 1 else 0
                seen = now
            }
            synchronized(lock) {
                outcome?.let { return it.getOrThrow() }
                givenUp = true
            }
            // Closing can wake the read that hangs, or hang as well
            thread(isDaemon = true) { try { stream?.close() } catch (_: Exception) { } }
            throw PhotoHangs()
        }

        private fun read(): Fetched {
            val about = about(uri)
            step()
            val from = try {
                context.contentResolver.openInputStream(uri)
            } catch (e: IOException) {
                throw PhotoException(PhotoProblem.Gone, e)
            } catch (e: RuntimeException) {
                throw PhotoException(PhotoProblem.Gone, e)
            } ?: throw PhotoException(PhotoProblem.Gone)
            from.use {
                stream = it
                copy(it, file, ::step)
            }
            return Fetched(file, about.first, about.second)
        }

        private fun step() {
            if (givenUp) throw PhotoHangs()
            steps.incrementAndGet()
        }
    }

    fun add(id: String, fetched: Fetched, draft: String? = null, draftType: SubjectType? = null) = try {
        add(id, fetched.copy, fetched.name, fetched.date, taken = false, draft, draftType)
    } finally {
        fetched.copy.delete()
    }

    /** Clears away what was half done when the app was last stopped. Only the first call does anything. */
    fun tidy() {
        if (started) return
        started = true
        // A note can be on its way through this folder
        synchronized(rounds) { tmp.deleteRecursively() }
    }

    /** Takes in a photo from Stikling's own camera button. The camera's file stays until the photo is safe here. */
    fun addTaken(id: String, file: File, draft: String? = null, draftType: SubjectType? = null) {
        val date = file.lastModified().takeIf { it > 0 }?.let(Instant::fromEpochMilliseconds) ?: clock.now()
        add(id, file, name = null, date, taken = true, draft, draftType)
        file.delete()
    }

    private fun add(id: String, source: File, name: String?, date: Instant, taken: Boolean, draft: String?, draftType: SubjectType?) {
        val made = PhotoConverter.convert(source)
        val folder = File(tmp, id)
        try {
            folder.deleteRecursively()
            folder(folder)
            write(File(folder, "full"), made.full)
            write(File(folder, "thumbnail"), made.thumbnail)
            val about = JSONObject()
                .put("width", made.width).put("height", made.height)
                .put("cameraDate", made.cameraDate).put("fileName", name).put("fileDate", date.toString())
                .put("addedAt", clock.now().toEpochMilliseconds()).put("taken", taken)
                .put("draft", draft).put("draftType", draftType?.name)
            write(File(folder, ABOUT), about.toString().toByteArray())
            folder(waiting)
            move(folder, File(waiting, id))
        } catch (e: IOException) {
            throw PhotoException(PhotoProblem.Full, e)
        } finally {
            folder.deleteRecursively()
        }
    }

    fun remove(ids: Collection<String>) {
        rounds.settle(ids)
        for (id in ids) {
            val folder = File(waiting, id)
            // Out of the list in one step, so a stop halfway doesn't leave half a photo waiting
            val gone = File(folder(tmp), "$id.gone")
            if (folder.exists()) move(folder, gone)
            gone.deleteRecursively()
        }
    }

    /** The collection and photos that were being given to a plant when the app was last stopped. */
    fun placing(): Pair<String, List<String>>? {
        tidy()
        if (!placing.exists()) return null
        val note = JSONObject(placing.readText())
        val ids = note.getJSONArray("photos")
        return note.getString("collection") to List(ids.length(), ids::getString)
    }

    fun startPlacing(collection: String, ids: List<String>) =
        save(JSONObject().put("collection", collection).put("photos", JSONArray(ids)), placing)

    fun endPlacing() {
        placing.delete()
    }

    private fun read(folder: File): WaitingPhoto? = try {
        val about = JSONObject(File(folder, ABOUT).readText())
        fun text(name: String) = if (about.isNull(name)) null else about.getString(name)
        WaitingPhoto(
            StoredPhoto(folder.name, about.getInt("width"), about.getInt("height"), text("cameraDate"), text("fileName"),
                Instant.parse(about.getString("fileDate"))),
            folder, about.getLong("addedAt"), about.getBoolean("taken"), text("draft"),
            SubjectType.entries.firstOrNull { it.name == text("draftType") },
        )
    } catch (_: JSONException) {
        null
    } catch (_: IllegalArgumentException) {
        null
    } catch (_: FileNotFoundException) {
        null
    }

    // The gallery, the photo picker and a file app each name the file's date in their own way.
    private fun about(uri: Uri): Pair<String?, Instant> = try {
        context.contentResolver.query(uri, null, null, null, null)?.use { row ->
            if (!row.moveToFirst()) return@use null
            val date = row.number("last_modified") ?: row.number("date_modified")?.times(1000) ?: row.number("datetaken")
            row.text(OpenableColumns.DISPLAY_NAME) to (date?.let(Instant::fromEpochMilliseconds)?.let { minOf(it, clock.now()) } ?: clock.now())
        }
    } catch (_: RuntimeException) {
        null
    } ?: (null to clock.now())

    private fun Cursor.text(name: String) = getColumnIndex(name).takeIf { it >= 0 && !isNull(it) }?.let(::getString)

    private fun Cursor.number(name: String) =
        getColumnIndex(name).takeIf { it >= 0 && !isNull(it) }?.let(::getLong)?.takeIf { it in 1..MAX_SECONDS_OR_MILLIS }

    private fun copy(from: InputStream, to: File, step: () -> Unit) {
        val out = try { FileOutputStream(to) } catch (e: IOException) { throw PhotoException(PhotoProblem.Full, e) }
        out.use {
            val buffer = ByteArray(64 * 1024)
            var total = 0L
            while (true) {
                val read = try {
                    from.read(buffer)
                } catch (e: IOException) {
                    throw PhotoException(PhotoProblem.Gone, e)
                } catch (e: RuntimeException) {
                    throw PhotoException(PhotoProblem.Gone, e)
                }
                step()
                if (read < 0) return
                total += read
                if (total > MAX_BYTES) throw PhotoException(PhotoProblem.Unreadable)
                try { out.write(buffer, 0, read) } catch (e: IOException) { throw PhotoException(PhotoProblem.Full, e) }
            }
        }
    }

    private fun save(note: JSONObject, to: File) {
        val written = File(folder(tmp), to.name)
        write(written, note.toString().toByteArray())
        folder(to.parentFile!!)
        move(written, to)
    }

    private fun write(file: File, bytes: ByteArray) = FileOutputStream(file).use {
        it.write(bytes)
        it.fd.sync()
    }

    /**
     * Moves a file or a folder in one step. Windows, where the tests also run, can refuse for a moment
     * right after the files were written, so it is tried again before it counts as a failure.
     */
    private fun move(from: File, to: File) {
        repeat(MOVE_TRIES - 1) {
            try {
                moveOnce(from, to)
                return
            } catch (_: IOException) {
                Thread.sleep(50)
            }
        }
        moveOnce(from, to)
    }

    private fun folder(folder: File): File {
        if (!folder.isDirectory && !folder.mkdirs() && !folder.isDirectory) throw IOException("The folder could not be made.")
        return folder
    }

    companion object {
        private const val ABOUT = "photo.json"
        private const val MOVE_TRIES = 4
        private const val WAITS = 30
        private const val MAX_BYTES = 256L * 1024 * 1024
        private const val MAX_SECONDS_OR_MILLIS = 253_402_300_799_000L

        fun authority(context: Context) = "${context.packageName}.photos"
    }
}
