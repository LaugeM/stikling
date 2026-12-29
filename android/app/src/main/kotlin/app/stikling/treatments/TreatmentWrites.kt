package app.stikling.treatments

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.stikling.core.edits.AskFirst
import app.stikling.edits.FormQuestion
import kotlinx.coroutines.*

/** A turn of the phone keeps the question and the result of a write, but reopening the page starts fresh. */
internal class TreatmentWrites : ViewModel() {
    private var current: Page? = null

    fun page(token: String): Page = current?.takeIf { it.token == token } ?: Page(token).also { current = it }

    data class Saved(val id: String?, val exit: Boolean)

    inner class Page(val token: String) {
        val question = FormQuestion()
        var failed by mutableStateOf(false)
        var saving by mutableStateOf(false)
            private set
        var saved by mutableStateOf<Saved?>(null)
        val busy get() = saving || saved != null
        var pendingTick: TickChange? = null
            private set

        fun save(tick: TickChange? = null, exit: Boolean = false, write: suspend () -> String?) {
            if (busy) return
            saving = true
            failed = false
            pendingTick = null
            viewModelScope.launch {
                try {
                    val id = withContext(Dispatchers.IO) { write() }
                    question.clear()
                    saved = Saved(id, exit)
                } catch (ask: AskFirst) {
                    pendingTick = tick
                    question.ask(ask.question)
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    failed = true
                } finally {
                    saving = false
                }
            }
        }
    }
}
