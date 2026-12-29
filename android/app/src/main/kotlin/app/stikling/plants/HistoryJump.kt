package app.stikling.plants

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** Each tap is a fresh event. Re-entering a lazy row cannot replay a consumed request. */
internal class HistoryHit(val id: String) {
    private var pending = true
    fun takeScroll(): Boolean = pending.also { pending = false }
}

internal class HistoryJump(
    private val scope: CoroutineScope,
    private val pause: suspend () -> Unit = { delay(1800) },
    private val show: (HistoryHit?) -> Unit,
) {
    private var job: Job? = null
    fun to(id: String, scrollToDay: suspend () -> Unit) {
        cancel()
        job = scope.launch(start = CoroutineStart.UNDISPATCHED) {
            show(null)
            scrollToDay()
            show(HistoryHit(id))
            pause()
            show(null)
        }
    }
    fun cancel() { job?.cancel() }
}
