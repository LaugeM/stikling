package app.stikling.imports

internal interface ReceiptFile {
    fun load(): String?
    fun save(text: String)
    fun clear()
}

/** One atomic file per owner and import kind. A stale page cannot discard a different import's receipt. */
internal class ImportCheckpoint(private val current: ReceiptFile, private val old: ReceiptFile) {
    private var seen: String? = null

    fun load(): String? = synchronized(lock) {
        val content = current.load() ?: old.load()?.also { persist(it) }
        old.clear()
        seen = content
        content
    }

    /** Called under the same record lock as the batch write, before any records change. */
    fun begin(text: String) = synchronized(lock) {
        check(current.load() == null) { "A previous import must be reviewed first" }
        persist(text)
    }

    fun save(text: String) = synchronized(lock) {
        check(seen != null && current.load() == seen) { "Import receipt changed" }
        persist(text)
    }

    private fun persist(text: String) {
        current.save(text)
        check(current.load() == text) { "Import receipt was not saved" }
        seen = text
    }

    fun clear() = synchronized(lock) {
        check(current.load() == seen) { "Import receipt changed" }
        current.clear()
        old.clear()
        seen = null
    }

    companion object { internal val lock = Any() }
}
