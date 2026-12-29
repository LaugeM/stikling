package app.stikling.labels

import java.io.File
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class LabelCopyCacheTest {
    @get:Rule val temporary = TemporaryFolder()

    @Test fun fullyRenderedButNeverOfferedIsRemovedAfterRestart() {
        val root = temporary.root
        val old = LabelCopyCache(root, "first")
        fun complete(cache: LabelCopyCache): File {
            val writing = cache.start()
            File(writing, "label-1.png").writeText("synthetic image")
            return cache.finish(writing).also { assertTrue(it.setLastModified(2000L)) }
        }
        val abandoned = complete(old) // died after rendering/URI preparation, before opening chooser
        old.clean(1000L)
        assertTrue("current process still needs its prepared files", abandoned.isDirectory)
        val restarted = LabelCopyCache(root, "second")
        val current = complete(restarted)
        restarted.clean(1000L)
        assertFalse("a rendered but never offered batch survived its process", abandoned.exists())
        assertTrue(File(current, "label-1.png").isFile)
    }

    @Test fun staleSelectionOrFailedChooserDiscardsPreparedCopies() {
        val root = temporary.root
        val cache = LabelCopyCache(root, "first")
        fun complete(): File {
            val writing = cache.start()
            File(writing, "label-1.png").writeText("synthetic image")
            return cache.finish(writing)
        }
        val stale = complete()
        assertFalse(cache.offer(stale, { false }) { fail("stale chooser was launched") })
        assertFalse(stale.exists())
        val changedAtLastCheck = complete()
        var checks = 0
        assertFalse(cache.offer(changedAtLastCheck, { ++checks == 1 }) { fail("stale chooser was launched") })
        assertFalse(changedAtLastCheck.exists())
        val failed = complete()
        assertTrue(runCatching {
            cache.offer(failed, { true }) { error("chooser rejected") }
        }.isFailure)
        assertFalse(failed.exists())
    }

    @Test fun onlySuccessfulOfferSurvivesProcessRestartAtSameUriPath() {
        val root = temporary.root
        val old = LabelCopyCache(root, "first")
        val writing = old.start()
        File(writing, "label-1.png").writeText("synthetic image")
        val ready = old.finish(writing)
        val recipientPath = File(ready, "label-1.png")
        assertTrue(old.offer(ready, { true }) {
            assertEquals("synthetic image", recipientPath.readText())
            assertFalse(File(ready, ".offered").exists())
        })
        assertTrue(ready.setLastModified(2000L))
        val restarted = LabelCopyCache(root, "second")
        restarted.clean(1000L)
        assertEquals("synthetic image", recipientPath.readText())
        restarted.clean(2000L)
        assertFalse(ready.exists())
    }

    @Test fun restartingCleansInterruptedSharesWithoutBreakingRecentGrantsOrCurrentOutput() {
        val root = temporary.root
        val old = LabelCopyCache(root, "first")
        fun fill(dir: File): File = dir.also { File(it, "label-1.png").writeText("synthetic image") }
        val interrupted = fill(old.start()) // terminated before all the pictures were generated
        val offered = old.finish(fill(old.start()))
        assertTrue(old.offer(offered, { true }) {
            assertTrue(File(offered, "label-1.png").isFile)
        })
        val restarted = LabelCopyCache(root, "second")
        val current = fill(restarted.start())
        val unrelated = File(root, "unrelated.png").apply { writeText("keep") }
        listOf(interrupted, offered, current).forEach { assertTrue(it.setLastModified(2000L)) }
        restarted.clean(1000L)
        assertFalse("a partial unshared batch from a stopped process survived", interrupted.exists())
        assertTrue(File(offered, "label-1.png").isFile)
        assertTrue(File(current, "label-1.png").isFile)
        restarted.clean(2000L)
        assertFalse(offered.exists())
        assertFalse(current.exists())
        assertTrue(unrelated.isFile)
    }
}
