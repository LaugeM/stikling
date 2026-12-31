package app.stikling.core.plants

import app.stikling.core.model.ProblemSign
import app.stikling.core.today.UpdateAction
import app.stikling.core.today.UpdateTrend
import kotlinx.datetime.LocalDate
import kotlinx.datetime.daysUntil

/** The parts of the text, in the order they are written and listed. Never stored. */
enum class DescribePart { Name, Room, Pot, Light, Likes, Care, Lately, Problems, CameFrom, Price, Tags }

/** One part of the text and its lines, already worded. */
data class DescribeSection(val part: DescribePart, val lines: List<String>)

/** A problem as the description needs it. The caller words the signs and the days. */
data class DescribeProblem(
    val startedOn: LocalDate,
    val closedOn: LocalDate? = null,
    val signs: List<ProblemSign> = emptyList(),
    val note: String? = null,
    val isDeleted: Boolean = false,
    val updates: List<DescribeProblemUpdate> = emptyList(),
)

/** An update on a problem, with only what the text shows. */
data class DescribeProblemUpdate(
    val occurredOn: LocalDate,
    val trend: UpdateTrend? = null,
    val did: List<UpdateAction> = emptyList(),
    val note: String? = null,
    val isDeleted: Boolean = false,
)

/** The words the problem lines need, so this rule stays free of any one platform's text. */
interface DescribeWords {
    fun title(signs: List<ProblemSign>): String
    fun shortDay(day: LocalDate): String
    fun duration(days: Int): String
    fun trend(trend: UpdateTrend): String
    fun actions(did: List<UpdateAction>): String
    fun problem(title: String, since: String, lasted: String): String
    fun update(day: String, what: String): String
}

/**
 * "Describe my plant": a short plain text about a plant to paste into a forum post or send to a friend.
 * The page words each part, and this puts the chosen ones together. Nothing here is stored.
 */
object PlantDescription {
    /** Room, CameFrom, Price and Tags start unticked, everything else ticked. */
    fun onAtFirst(part: DescribePart) =
        part != DescribePart.Room && part != DescribePart.CameFrom &&
            part != DescribePart.Price && part != DescribePart.Tags

    /** The chosen sections that have lines, in part order, one line per line, no trailing line break. */
    fun write(sections: List<DescribeSection>, chosen: Set<DescribePart>): String =
        sections.filter { it.part in chosen && it.lines.isNotEmpty() }
            .sortedBy { it.part }
            .flatMap { it.lines }
            .joinToString("\n")

    /** The lines of the Problems part for the open problems, oldest problem first. */
    fun problemLines(problems: List<DescribeProblem>, today: LocalDate, words: DescribeWords): List<String> {
        val lines = mutableListOf<String>()
        for (problem in problems.filter { !it.isDeleted }.sortedBy { it.startedOn }) {
            val lasted = maxOf(0, problem.startedOn.daysUntil(problem.closedOn ?: today))
            var header = words.problem(
                words.title(problem.signs), words.shortDay(problem.startedOn), words.duration(lasted))
            val note = problem.note?.trim()
            if (!note.isNullOrEmpty()) header += ". $note"
            lines += header
            for (update in problem.updates.filter { !it.isDeleted }.sortedBy { it.occurredOn }) {
                val parts = mutableListOf<String>()
                update.trend?.let { parts += words.trend(it) }
                if (update.did.isNotEmpty()) parts += words.actions(update.did)
                val updateNote = update.note?.trim()
                if (!updateNote.isNullOrEmpty()) parts += updateNote
                if (parts.isNotEmpty()) {
                    lines += "  " + words.update(words.shortDay(update.occurredOn), parts.joinToString(". "))
                }
            }
        }
        return lines
    }
}
