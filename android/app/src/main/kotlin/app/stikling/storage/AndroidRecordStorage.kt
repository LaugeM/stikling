package app.stikling.storage

import android.content.Context
import androidx.sqlite.db.SupportSQLiteDatabase
import app.cash.sqldelight.db.QueryResult
import app.cash.sqldelight.driver.android.AndroidSqliteDriver
import app.stikling.core.storage.RecordSpace
import app.stikling.core.storage.SignInStore
import app.stikling.storage.db.RecordDatabase
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * The record store of one SQLite file. The app keeps one of these for the process in
 * [app.stikling.StiklingApplication], so there is one driver per process. The file is opened,
 * and created or migrated, off the main thread on the first call to [open].
 */
internal class AndroidRecordStorage(
    context: Context,
    private val name: String = DATABASE_NAME,
    private val recover: suspend (SignInStore) -> Unit = {},
    /** What must happen before the file is opened, such as putting one from another phone in place. */
    private val prepare: () -> Unit = {},
) {
    private val context = context.applicationContext
    private val lock = Mutex()
    private var driver: AndroidSqliteDriver? = null
    private var opened: SqlRecordStore? = null

    // Release the lock on the I/O thread before resuming the caller on the main thread.
    suspend fun open(): SignInStore = openStore()

    suspend fun forRestore(collection: RecordSpace, person: RecordSpace) = openStore().forRestore(collection, person)

    /** Runs [block] while nothing is written, on the connection the app itself writes with. */
    suspend fun <T> holdingWrites(block: () -> T): T = openStore().holdingWrites(block)

    private suspend fun openStore(): SqlRecordStore = withContext(Dispatchers.IO) {
        lock.withLock {
            opened?.let { return@withLock it }
            prepare()
            val driver = AndroidSqliteDriver(
                schema = RecordDatabase.Schema,
                context = context,
                name = name,
                callback = object : AndroidSqliteDriver.Callback(RecordDatabase.Schema, backfillSubjects) {
                    override fun onConfigure(db: SupportSQLiteDatabase) {
                        super.onConfigure(db)
                        db.enableWriteAheadLogging()
                        // A commit must be on disk before files are removed on the strength of it, also in a power cut.
                        db.execSQL("PRAGMA synchronous = FULL")
                        db.query("PRAGMA busy_timeout = 5000").use { it.moveToFirst() }
                    }
                },
            )
            // The driver opens the file lazily. Open it here, so a create or migration runs off the main thread.
            driver.executeQuery(null, "PRAGMA user_version", { QueryResult.Value(it.next().value) }, 0)
            val store = SqlRecordStore(RecordDatabase(driver), Dispatchers.IO)
            try {
                recover(store)
            } catch (failure: Throwable) {
                driver.close()
                throw failure
            }
            this@AndroidRecordStorage.driver = driver
            store.also { opened = it }
        }
    }

    /** For tests only: the app keeps its store open for the life of the process. */
    suspend fun close() = withContext(Dispatchers.IO) {
        lock.withLock {
            driver?.close()
            driver = null
            opened = null
        }
    }

    companion object {
        const val DATABASE_NAME = "stikling-records.db"
    }
}
