package app.stikling.storage

import android.content.Context
import app.cash.sqldelight.db.QueryResult
import app.cash.sqldelight.driver.android.AndroidSqliteDriver
import app.stikling.core.storage.RecordStore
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
    private val recover: suspend (RecordStore) -> Unit = {},
) {
    private val context = context.applicationContext
    private val lock = Mutex()
    private var driver: AndroidSqliteDriver? = null
    private var opened: SignInStore? = null

    // Release the lock on the I/O thread before resuming the caller on the main thread.
    suspend fun open(): SignInStore = withContext(Dispatchers.IO) {
        lock.withLock {
            opened?.let { return@withLock it }
            val driver = AndroidSqliteDriver(RecordDatabase.Schema, context, name)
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
