package app.stikling.plants

import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test

class HistoryJumpTest {
    @Test fun revisitingDoesNotScrollAgainAndAFreshTapOnTheSameRowStillWorks() = runBlocking {
        var visible: HistoryHit? = null
        val timeouts = mutableListOf<CompletableDeferred<Unit>>()
        val jump = HistoryJump(this, pause = { CompletableDeferred<Unit>().also(timeouts::add).await() }) { visible = it }
        var moves = 0
        jump.to("care") { moves++ }
        val first = requireNotNull(visible)
        assertTrue(first.takeScroll()); assertFalse(first.takeScroll())
        jump.to("care") { moves++ }
        val second = requireNotNull(visible)
        assertNotSame(first,second); assertTrue(second.takeScroll())
        timeouts.first().complete(Unit); yield()
        assertSame(second,visible)
        timeouts.last().complete(Unit); yield()
        assertNull(visible)
        assertEquals(2,moves)
    }

    @Test fun aSecondTapCancelsAnUnfinishedDayScroll() = runBlocking {
        var visible: HistoryHit? = null
        val hold = CompletableDeferred<Unit>()
        val jump = HistoryJump(this, pause = { awaitCancellation() }) { visible = it }
        jump.to("old") { hold.await() }
        jump.to("new") {}
        hold.complete(Unit); yield()
        assertEquals("new",visible?.id)
        jump.cancel()
    }
}
