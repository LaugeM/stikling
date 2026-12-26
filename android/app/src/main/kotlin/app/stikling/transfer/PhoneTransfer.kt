package app.stikling.transfer

import android.database.DatabaseErrorHandler
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteException
import app.stikling.storage.db.RecordDatabase
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.REPLACE_EXISTING

internal fun moveInOneStep(from: File, to: File) {
    Files.move(from.toPath(), to.toPath(), ATOMIC_MOVE, REPLACE_EXISTING)
}

/**
 * Moves the records, images and files straight to a new phone when Android copies one phone to
 * another. Everything here goes along, also what an earlier sign-in left hidden, since some of it
 * may never have been sent. So do the photos that wait to be given to a plant. The sign-in itself
 * stays behind, so the new phone starts signed out.
 *
 * What arrives waits in a folder of its own until [adopt] puts it in place, before the database is
 * opened. A phone that already has something keeps that instead. One transfer that comes after another
 * takes its place only when it is whole.
 */
internal class PhoneTransfer(
    files: File,
    private val database: File,
    private val moveAtOnce: (File, File) -> Unit = ::moveInOneStep,
) {
    private val files = files.canonicalFile
    private val media = File(this.files, MEDIA)
    private val inbox = File(this.files, INBOX)
    private val sent = File(this.files, "$TRANSFER/out/$RECORDS")
    /** What is being received, until all of it is here. */
    private val coming = File(this.files, "$TRANSFER/next")
    private val whole = File(coming, COMPLETE)
    /** There when a file of what is being received was lost. It is an empty file, which a full disk has room for. */
    private val lacking = File(coming, "lacking")
    private val arriving = File(this.files, "$TRANSFER/in")
    /** The one that waited before, while the next one takes its place. */
    private val earlier = File(this.files, "$TRANSFER/earlier")
    private val arrived = File(arriving, RECORDS)
    private val complete = File(arriving, COMPLETE)
    /** The images and files a start has begun to move, one path to a line. */
    private val moving = File(arriving, "moving")
    private var started = false
    private var refused = false
    private var missing = false

    /**
     * Hands every file to [write]. The database is copied first, so an image saved meanwhile comes
     * along without its record rather than the other way round, and handed over last. [holding] runs
     * the copying while nothing is written to the database. Throws when the database can't be copied
     * whole, and then Android sends nothing.
     */
    suspend fun send(holding: suspend (copy: () -> Unit) -> Unit = ::alone, write: (File) -> Unit) {
        if (!database.exists()) return
        try {
            // Waits until the first opening is done with what may have come from another phone.
            holding {}
            // Before the records, so a photo that is given to a plant meanwhile comes twice rather than not at all.
            inbox.walkTopDown().filter { it.isFile && INBOX_FILE.matches(it.relativeTo(files).invariantSeparatorsPath) }
                .forEach(write)
            copyRecords(holding)
            for (space in children(media).filter { it.name != "tmp" }) {
                // Unfinished restores first, since finishing one moves its images to the other folders.
                for (group in children(space).sortedBy { it.name != "restore" }) {
                    // One that is freed meanwhile is no longer a file when its turn comes.
                    group.walkTopDown().filter { it.isFile }.forEach(write)
                }
            }
            write(sent)
        } finally {
            sent.parentFile?.deleteRecursively()
        }
    }

    /** For a process where nobody else has the database open. */
    private fun alone(copy: () -> Unit) = opened(database) { db ->
        db.beginTransactionNonExclusive()
        try {
            copy()
        } finally {
            db.endTransaction()
        }
    }

    private suspend fun copyRecords(holding: suspend (() -> Unit) -> Unit) {
        sent.parentFile?.deleteRecursively()
        Files.createDirectories(sent.parentFile!!.toPath())
        holding {
            // With every writer held off, the file and its log belong together.
            database.copyTo(sent)
            val log = File(database.path + WAL)
            if (log.exists()) log.copyTo(File(sent.path + WAL))
        }
        opened(sent) { db ->
            db.disableWriteAheadLogging()
            // The log goes into the copy, which is then one whole file.
            db.rawQuery("PRAGMA journal_mode=DELETE", null).use { it.moveToFirst() }
            if (!isWhole(db)) throw IOException("The records couldn't be copied whole.")
        }
        if (File(sent.path + WAL).let { it.exists() && it.length() > 0 }) {
            throw IOException("The records couldn't be copied whole.")
        }
    }

    private fun begin() {
        refused = isUsed(database)
        if (refused) return
        try {
            // One that is whole may have been stopped before it took over.
            takeOver()
        } catch (_: IOException) {
            // What is here can't be moved now. It is kept rather than the new one.
            refused = true
            return
        }
        if (whole.exists()) refused = true else coming.deleteRecursively()
        if (!complete.exists()) arriving.deleteRecursively()
    }

    /**
     * Takes one file that Android has for [target]. Every byte is read, also of a file that isn't
     * kept, since the next file follows in the same stream.
     */
    fun receive(input: InputStream, size: Long, target: File) {
        if (!started) {
            started = true
            synchronized(lock) { begin() }
        }
        val path = target.canonicalFile.relativeToOrNull(files)?.invariantSeparatorsPath
        val file = when {
            refused || path == null -> null
            path == "$TRANSFER/out/$RECORDS" -> File(coming, RECORDS)
            MEDIA_FILE.matches(path) || INBOX_FILE.matches(path) -> File(coming, path)
            else -> null
        }
        var left = size
        val buffer = ByteArray(64 * 1024)
        fun copy(write: (Int) -> Unit) {
            while (left > 0) {
                val count = input.read(buffer, 0, minOf(left, buffer.size.toLong()).toInt())
                if (count < 0) throw IOException("The transfer ended early.")
                left -= count
                write(count)
            }
        }
        var kept = false
        try {
            if (file != null) {
                Files.createDirectories(file.parentFile!!.toPath())
                file.outputStream().use { out ->
                    copy { out.write(buffer, 0, it) }
                    out.fd.sync()
                }
                kept = true
            }
        } catch (_: IOException) {
            // A full disk costs this file. Without the records nothing is used.
        } finally {
            if (file != null && !kept) {
                file.delete()
                missing = true
                try {
                    lacking.createNewFile()
                } catch (_: IOException) {
                    // It is still known until this process ends.
                }
            }
        }
        copy {}
    }

    /** Android has handed over everything. */
    fun received() {
        synchronized(lock) {
            if (refused) return
            val records = File(coming, RECORDS)
            if (!records.exists() || complete.exists() && !isBetter()) {
                coming.deleteRecursively()
                return
            }
            whole.outputStream().use { it.fd.sync() }
            try {
                takeOver()
            } catch (_: IOException) {
                // The next start does it.
            }
        }
    }

    /**
     * A file that is missing costs only that file, but never a transfer that waits and holds something. Records from a
     * newer version wait until the app is updated.
     */
    private fun isBetter(): Boolean {
        val waits = versionOf(arriving, photosCount = true) ?: return true
        val comes = versionOf(coming, photosCount = false) ?: return false
        return !missing && !lacking.exists() && (comes in versions || waits !in versions)
    }

    /** Lets a transfer that is whole take the place of one that waits. It can be repeated. */
    private fun takeOver() {
        if (whole.exists()) {
            // Without its records the one that waits is in use already, and its images stay where they are.
            if (arrived.exists()) putBack()
            try {
                if (arriving.exists()) {
                    earlier.deleteRecursively()
                    moveAtOnce(arriving, earlier)
                }
                moveAtOnce(coming, arriving)
            } catch (_: IOException) {
                // The earlier one goes back, and is used if this fails at the next start too.
                if (!arriving.exists() && earlier.exists()) try {
                    moveAtOnce(earlier, arriving)
                } catch (_: IOException) {
                    // Nothing of either is in place yet, so the app can open and try again the next time.
                }
            }
        }
    }

    /**
     * Puts what arrived in place. Each step can be repeated, and the database goes last, so a start
     * that stops halfway goes on with it the next time. When it can't be done now, everything goes
     * back to where it arrived and the app opens without it. Throws only when that fails too, since
     * the app would then free images whose records are still waiting.
     */
    fun adopt() {
        synchronized(lock) {
            takeOver()
            if (!complete.exists()) return
            // Not while receiving, since Android gives that little time.
            earlier.deleteRecursively()
            if (arrived.exists()) {
                // Something was saved here before the transfer could be used. Touch neither.
                if (isUsed(database)) return
                if (!isReadable(arrived)) return
                try {
                    putInPlace()
                } catch (_: IOException) {
                    putBack()
                    return
                }
            }
            arriving.deleteRecursively()
            // One that never could take over is not needed any more, unless the one that was used held nothing.
            if (whole.exists() && isUsed(database)) coming.deleteRecursively()
        }
    }

    private fun putInPlace() {
        val paths = listOf(MEDIA, INBOX).flatMap { folder -> File(arriving, folder).walkTopDown() }
            .filter { it.isFile && it.extension != PART }
            .map { it.relativeTo(arriving).invariantSeparatorsPath }
        if (!moving.exists()) {
            val list = File(arriving, "list")
            list.outputStream().use {
                it.write(paths.joinToString("\n").encodeToByteArray())
                it.fd.sync()
            }
            move(list, moving)
        }
        for (path in paths) move(File(arriving, path), File(files, path))
        Files.createDirectories(database.parentFile!!.toPath())
        // The log of the empty database here must not be read into the one that arrived.
        for (end in listOf(WAL, "-shm", "-journal")) Files.deleteIfExists(File(database.path + end).toPath())
        move(arrived, database)
    }

    private fun putBack() {
        if (!moving.exists()) return
        for (path in moving.readLines().filter { it.isNotEmpty() }) {
            val from = File(arriving, path)
            val to = File(files, path)
            if (!from.exists() && to.exists()) move(to, from)
        }
        Files.delete(moving.toPath())
    }

    private fun move(from: File, to: File) {
        Files.createDirectories(to.parentFile!!.toPath())
        try {
            moveAtOnce(from, to)
        } catch (_: AtomicMoveNotSupportedException) {
            // Copied beside its place first, so what is there is always whole.
            val copy = File("${to.path}.$PART")
            try {
                from.inputStream().use { input ->
                    copy.outputStream().use { output ->
                        input.copyTo(output)
                        output.fd.sync()
                    }
                }
                moveAtOnce(copy, to)
            } finally {
                copy.delete()
            }
            Files.delete(from.toPath())
        }
    }

    private fun isUsed(file: File): Boolean {
        if (!file.exists()) return false
        return try {
            opened(file) { db ->
                number(db, "SELECT COUNT(*) FROM sqlite_master WHERE name = 'raw_record'") > 0 &&
                    number(db, "SELECT EXISTS(SELECT 1 FROM raw_record) OR EXISTS(SELECT 1 FROM collection_directory)") > 0
            }
        } catch (_: SQLiteException) {
            // It may hold something that can still be saved.
            true
        }
    }

    // An older version is migrated when it is opened. A newer one can't be read by this app.
    private fun isReadable(file: File): Boolean = try {
        opened(file) { it.version in versions && isWhole(it) }
    } catch (_: SQLiteException) {
        false
    }

    /**
     * The version of the records in [folder], or null when they are damaged or it holds nothing. With [photosCount] a
     * photo that waits to be given to a plant is something too.
     */
    private fun versionOf(folder: File, photosCount: Boolean): Int? {
        val file = File(folder, RECORDS)
        if (!file.exists()) return null
        val photos = photosCount && File(folder, INBOX).walkTopDown().any { it.name == "photo.json" }
        if (!photos && !isUsed(file)) return null
        return try {
            opened(file) { db -> db.version.takeIf { it > 0 && isWhole(db) } }
        } catch (_: SQLiteException) {
            null
        }
    }

    private fun isWhole(db: SQLiteDatabase) =
        db.rawQuery("PRAGMA quick_check", null).use { it.moveToFirst() && it.getString(0) == "ok" }

    private fun number(db: SQLiteDatabase, query: String) =
        db.rawQuery(query, null).use { if (it.moveToFirst()) it.getLong(0) else 0 }

    // The app's driver uses write-ahead logging, and Android may put the file back in its default journal
    // mode when it is opened here. SQLite moves the log into the file then, and the app turns it on again.
    // Android's own handler deletes a database it can't read.
    private fun <T> opened(file: File, use: (SQLiteDatabase) -> T): T {
        val db = SQLiteDatabase.openDatabase(
            file.path, null, SQLiteDatabase.OPEN_READWRITE or SQLiteDatabase.NO_LOCALIZED_COLLATORS,
            DatabaseErrorHandler { },
        )
        return db.use { use(it) }
    }

    private fun children(folder: File) = folder.listFiles().orEmpty().filter { it.isDirectory }.sortedBy { it.name }

    private companion object {
        /** The app and Android's agent each have their own [PhoneTransfer], and can be in one process. */
        val lock = Any()
        /** The versions this app can open. */
        val versions = 1..RecordDatabase.Schema.version.toInt()
        const val MEDIA = "media"
        /** The folder of PhotoInbox. */
        const val INBOX = "photo-inbox"
        const val TRANSFER = "transfer"
        const val COMPLETE = "complete"
        const val RECORDS = "records.db"
        const val WAL = "-wal"
        const val PART = "part"
        val MEDIA_FILE = Regex("media/(?!tmp/)[0-9A-Za-z_-]+(/[0-9A-Za-z_-]+){1,3}/[0-9A-Za-z_-]+(\\.[a-z]+)?")
        val INBOX_FILE = Regex("photo-inbox/(placing\\.json|waiting/[0-9a-f-]+/(full|thumbnail|photo\\.json))")
    }
}
