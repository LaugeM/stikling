package app.stikling.storage.contract

import app.stikling.core.storage.SignInStore

class MemoryRecordStoreTest : RecordStoreContract() {

    override fun newStore(): SignInStore = MemoryRecordStore()
}
