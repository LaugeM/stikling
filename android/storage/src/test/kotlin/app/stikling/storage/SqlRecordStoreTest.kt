package app.stikling.storage

import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import app.stikling.core.storage.RecordStore
import app.stikling.storage.contract.RecordStoreContract
import app.stikling.storage.db.RecordDatabase
import kotlin.test.AfterTest
import kotlinx.coroutines.Dispatchers

class SqlRecordStoreTest : RecordStoreContract() {

    private val drivers = mutableListOf<JdbcSqliteDriver>()

    override fun newStore(): RecordStore {
        val driver = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY)
        RecordDatabase.Schema.create(driver)
        drivers += driver
        return SqlRecordStore(RecordDatabase(driver), Dispatchers.IO)
    }

    @AfterTest
    fun closeDrivers() {
        drivers.forEach { it.close() }
        drivers.clear()
    }
}
