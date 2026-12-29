package app.stikling.labels

import java.io.File
import java.util.UUID

private val labelProcess = UUID.randomUUID().toString()

/** Temporary PNGs belong to a single explicit share, not to the underlying collection. */
internal class LabelCopyCache(cache: File, private val process: String = labelProcess) {
    private val root = File(cache, "label-pictures")
    private val ownPrefix = "writing-$process-"
    private val readyPrefix = "ready-$process-"

    fun start(): File {
        check(root.isDirectory || root.mkdirs() || root.isDirectory)
        return File(root, ownPrefix + UUID.randomUUID()).also { check(it.mkdir()) }
    }

    /** A complete batch has a stable URI path, but no receiving app has been offered it yet. */
    fun finish(writing: File): File {
        require(writing.parentFile == root && writing.name.startsWith(ownPrefix))
        val ready = File(root, readyPrefix + writing.name.removePrefix(ownPrefix))
        check(!ready.exists() && writing.renameTo(ready))
        return ready
    }

    /** Own the prepared batch from here. Keep its URI paths unchanged when the chooser opens. */
    fun offer(ready: File, current: () -> Boolean, launch: () -> Unit): Boolean {
        require(ready.parentFile == root && ready.name.startsWith(readyPrefix))
        var launched = false
        try {
            if (!current()) return false
            // Prepare the marker before opening another activity. Only acknowledge the launch
            // after Android accepts it; a prepared marker alone is not evidence of an offer.
            val marker = File(ready, ".offering").also { check(it.createNewFile()) }
            if (!current()) return false
            launch()
            launched = true
            check(marker.renameTo(File(ready, ".offered")))
            return true
        } finally {
            // A successful handoff's files must not be deleted on the caller's return.
            if (!launched) ready.deleteRecursively()
        }
    }

    fun clean(before: Long) {
        root.listFiles()?.forEach { file ->
            val writing = file.name.startsWith("writing-")
            val prepared = file.name.startsWith("ready-") && !File(file, ".offered").isFile
            val own = file.name.startsWith(ownPrefix) || file.name.startsWith(readyPrefix)
            val abandoned = (writing || prepared) && !own
            // Old UUID-only batches are unclassified; keep the grace for any existing grants.
            if (abandoned || file.lastModified() <= before) file.deleteRecursively()
        }
    }
}

/** Give the receiving app time to read its grant, even if Stikling restarts. */
internal fun cleanLabelCopies(cache: File, before: Long = System.currentTimeMillis() - 86_400_000L) {
    LabelCopyCache(cache).clean(before)
}
