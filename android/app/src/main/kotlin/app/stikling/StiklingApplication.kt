package app.stikling

import android.app.Application
import app.stikling.storage.AndroidRecordStorage

/** Owns what lives as long as the process: the record store, opened when first asked for. */
class StiklingApplication : Application() {
    internal val records by lazy { AndroidRecordStorage(this) }
}
