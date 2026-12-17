package app.stikling.storage

import android.content.Context
import app.cash.sqldelight.driver.android.AndroidSqliteDriver
import app.stikling.core.storage.RecordStore
import app.stikling.storage.db.RecordDatabase
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** The record store owned by the Android app process. */
internal object AndroidRecordStorage {
    private const val DATABASE_NAME = "stikling-records.db"
    private val lock = Mutex()
    private var opened: RecordStore? = null

    suspend fun open(context: Context): RecordStore = lock.withLock {
        opened ?: withContext(Dispatchers.IO) {
            val driver = AndroidSqliteDriver(RecordDatabase.Schema, context.applicationContext, DATABASE_NAME)
            SqlRecordStore(RecordDatabase(driver), Dispatchers.IO).also { opened = it }
        }
    }
}
