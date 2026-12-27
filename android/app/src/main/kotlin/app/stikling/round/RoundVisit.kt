package app.stikling.round

import android.os.Bundle
import app.stikling.ActiveRecords

/** The activity saves only the open visit. A rotation keeps its view model, a new process reads the records again. */
internal class RoundVisit private constructor(val key: String, val saved: Bundle?) {
    constructor(space: String, request: RoundRequest) : this("$space|${System.nanoTime()}|${request.save()}", null)

    var model: RoundViewModel? = null

    fun request(active: ActiveRecords?): RoundRequest? {
        if (active?.canRound != true || key.substringBefore('|') != active.space.id) return null
        return RoundRequest.restore(key.substringAfterLast('|'))
    }

    fun save(): Bundle {
        val shown = model?.snapshot
        if (shown == null || shown.phase == RoundPhase.Loading) return saved ?: Bundle().apply { putString("key", key) }
        return Bundle().apply {
            putString("key", key)
            putBoolean("done", shown.done)
            putString("card", shown.index?.let { shown.cards[it].subject.id })
            putString("day", shown.today.toString())
            putBoolean("skipped", shown.skippedOnly)
            // Answered plants can drop out of Due and Next. Keep a bounded list for Back, never the records.
            val request = RoundRequest.restore(key.substringAfterLast('|'))
            if (!shown.done && (request == RoundRequest.Due || request == RoundRequest.Next) && shown.cards.size <= 512) {
                putStringArrayList("order", ArrayList(shown.cards.map { it.subject.id }))
            }
        }
    }

    companion object {
        fun restore(saved: Bundle?) = saved?.getString("key")?.let { RoundVisit(it, saved) }
    }
}
