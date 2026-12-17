package app.stikling.storage.contract

import app.stikling.core.storage.RecordStore

class MemoryRecordStoreTest : RecordStoreContract() {

    override fun newStore(): RecordStore = MemoryRecordStore()
}
