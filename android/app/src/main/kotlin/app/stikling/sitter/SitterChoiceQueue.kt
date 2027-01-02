package app.stikling.sitter

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.stikling.core.care.*
import app.stikling.core.edits.AskFirst
import app.stikling.core.edits.EditAnswers
import app.stikling.edits.FormQuestion
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

internal typealias WriteSitterChoice = suspend (SitterPick, EditAnswers) -> SitterSource

internal class SitterChoiceModel(folder: File, current: () -> Boolean) : ViewModel() {
    val choices = SitterChoiceQueue(SitterChoiceJournal(folder), viewModelScope, current)
}

/** The reply is for this exact tap. The object and its answers are never written to the journal. */
internal class SitterChoiceQuestion(val pick: SitterPick, val form: FormQuestion)

internal class SitterChoiceQueue(
    private val journal: SitterPickJournal,
    private val scope: CoroutineScope,
    private val current: () -> Boolean,
) {
    var pending by mutableStateOf(SitterPicks())
        private set
    var question by mutableStateOf<SitterChoiceQuestion?>(null)
        private set
    var failed by mutableStateOf(false)
        private set
    var saving by mutableStateOf(false)
        private set

    /** Invalidates a captured print synchronously, including while its thumbnails or private PDF are being prepared. */
    var generation by mutableLongStateOf(0L)
        private set
    /** A read that started before a write can't replace its result, even if it finishes afterwards. */
    var writes by mutableLongStateOf(0L)
        private set
    val prints = SitterPrints()
    private fun paperChanged() {
        generation++
        prints.invalidate()
    }
    private var justWritten by mutableStateOf<Map<String, String?>>(emptyMap())
    private var opening: Any? = null
    private var attached: Any? = null
    // A proposal which not even the private receipt could hold. Never show it as selected or
    // export either version; the person can retry, and only the previous selection is recoverable.
    private var refused by mutableStateOf<SitterPicks?>(null)
    val receiptFailed get() = refused != null
    private var opened: SitterData? = null
    private val savedSinceOpening = mutableMapOf<String, SitterSource>()
    private val recoveryRows = mutableMapOf<String?, String>()
    private val files = Mutex()
    private var onDisk: SitterPicks? = null

    suspend fun restore(): Unit = files.withLock {
        if (onDisk == null) {
            val disk = journal.read()
            check(current())
            pending = disk
            onDisk = disk
            failed = disk.items.isNotEmpty()
        }
    }

    private var visitCopy: SitterVisitCopy? = null

    private fun ownWrites() = SitterVisitCopy.Writes(
        savedSinceOpening.mapValues { it.value.value }, recoveryRows.mapKeys { it.key.orEmpty() },
    )

    /** Only the previous reference survives if Android saves again before the first load finishes. */
    fun keepOpening(visit: Any, previous: String): String {
        if (!current() || opening != visit) return previous
        return opened?.let { visitCopy?.keep(it, ownWrites()) } ?: previous
    }

    /** Keep the original row even when a refresh supplies a different value before the first tap. */
    suspend fun loaded(page: Any, since: Long, data: SitterData, visit: Any = page,
                       backup: SitterVisitCopy? = null, reference: String = ""): Boolean {
        if (writes != since || !current()) return false
        if (opening != visit) {
            val recovered = if (reference.isEmpty()) null else checkNotNull(backup).read(reference)
            if (writes != since || !current()) return false
            // Keep only the fields needed for baselines, not the collection's history or pictures.
            opened = recovered?.first ?: data.copy(collection = app.stikling.core.today.TodayData(), hiddenCoverIds = emptySet(),
                extra = data.extra.filterKeys { it.kind == SubjectType.Plant })
            savedSinceOpening.clear()
            recoveryRows.clear()
            recovered?.second?.let { saved ->
                for (field in saved.values.keys) savedSinceOpening[field] = saved.source(field)
                for ((id, row) in saved.rows) recoveryRows[id.takeIf { it.isNotEmpty() }] = row
            }
            visitCopy = backup
            opening = visit
        }
        attached = page
        if (justWritten.isNotEmpty()) {
            justWritten = emptyMap()
            paperChanged()
        }
        return true
    }

    fun left(page: Any) {
        if (attached !== page) return
        attached = null
        if (!current()) {
            opening = null
            visitCopy = null
            opened = null
            savedSinceOpening.clear()
            recoveryRows.clear()
        }
        paperChanged() // Don't hand off a previously rendered paper after this opening left.
        // Don't carry an outstanding invitation to resurrect a record to another opening.
        question = null
    }

    fun paper(data: SitterData): SitterData =
        data.showingChoices(justWritten + pending.items.associate { it.field to it.value })

    fun choose(field: String, value: String?, shown: SitterData, write: WriteSitterChoice) {
        if (!current() || onDisk == null) return
        val source = savedSinceOpening[field] ?: opened?.sourceFor(field) ?: shown.sourceFor(field) ?: return
        val plant = field.takeIf { it.startsWith("water:") }?.substringAfter(':')
        val proposed = (refused ?: pending).choose(field, recoveryRows[plant]?.let { source.copy(row = it) } ?: source, value)
        if (question?.pick?.field == field) question = null
        if (admit(proposed) && question == null) drain(write)
    }

    fun retry(write: WriteSitterChoice, answer: SitterChoiceQuestion?) {
        if (question !== answer || saving || !current()) return
        refused?.let { if (!admit(it)) return }
        drain(write, answer)
    }

    fun leaveDeleted(ask: SitterChoiceQuestion, write: WriteSitterChoice) {
        if (question !== ask || saving || !current()) return
        question = null
        if (!admit((refused ?: pending).without(ask.pick.field))) return
        writes++ // Read the newer version, or remove the subject that was deleted.
        drain(write)
    }

    private fun admit(next: SitterPicks): Boolean {
        paperChanged()
        return try {
            journal.admit(next)
            pending = next
            refused = null
            true
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            refused = next
            failed = true
            false
        }
    }

    private suspend fun checkpoint(): Unit = files.withLock {
        val snapshot = pending
        if (onDisk !== snapshot) {
            check(current())
            journal.checkpoint()
            onDisk = snapshot
        }
    }

    private fun drain(write: WriteSitterChoice, answer: SitterChoiceQuestion? = null) {
        if (saving || receiptFailed || !current()) return
        saving = true
        // Remove the answer before the suspend, even if the write commits and its notification fails.
        val approved = answer?.form?.answers ?: EditAnswers()
        val answeredHere = attached
        question = null
        scope.launch {
            var replying = answer
            try {
                while (true) {
                    if (receiptFailed) return@launch
                    checkpoint()
                    if (receiptFailed) return@launch
                    val pick = pending.items.firstOrNull() ?: break
                    // If the disk write suspended during another tap, journal that tap before saving it.
                    if (onDisk !== pending) continue
                    check(current())
                    val same = replying?.takeIf { it.pick === pick && attached != null && attached === answeredHere }
                    val answers = if (same != null) approved else EditAnswers()
                    replying = null
                    try {
                        val written = write(pick, answers)
                        savedSinceOpening[pick.field] = written
                        written.row?.let { recoveryRows[pick.plantId] = it }
                        try {
                            visitCopy?.written(ownWrites())
                        } catch (e: CancellationException) {
                            throw e
                        } catch (_: Exception) {
                            // The choice itself is saved. Without this note a restored sheet asks once more at most.
                        }
                        justWritten = justWritten + (pick.field to written.value)
                        writes++
                        if (!admit((refused ?: pending).saved(pick, written))) return@launch
                    } catch (ask: AskFirst) {
                        if (receiptFailed) return@launch
                        if (pending.items.any { it === pick }) {
                            // AskFirst guarantees no write. A full tombstone can ask both whether to
                            // bring it back and which value to keep. Keep only this same pick's answers.
                            val form = same?.takeIf { attached != null && attached === answeredHere }?.form ?: FormQuestion()
                            form.ask(ask.question)
                            question = SitterChoiceQuestion(pick, form)
                            failed = true
                            return@launch
                        }
                    }
                }
                failed = false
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
