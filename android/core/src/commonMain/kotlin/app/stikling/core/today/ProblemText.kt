package app.stikling.core.today

import app.stikling.core.model.Problem
import app.stikling.core.model.ProblemSign
import kotlinx.datetime.LocalDate
import kotlinx.datetime.daysUntil

/** The words for problems. They only say what the person saw, never what to do. */
object ProblemText {
    fun sign(sign: ProblemSign, language: String) = TodayStrings.format(language, "Sign${sign.name}")

    /** "Yellow leaves, drooping, root rot": the first as written, the rest in lower case. */
    fun signs(signs: List<ProblemSign>, language: String) = signs.mapIndexed { i, sign ->
        sign(sign, language).let { if (i == 0 || it.isEmpty()) it else it[0].lowercaseChar() + it.substring(1) }
    }.joinToString(", ")

    /** The days a problem has lasted: since it started, or until it was closed. */
    fun daysLasted(problem: Problem, day: LocalDate) =
        maxOf(0, problem.startedOn.daysUntil(problem.closedOn ?: day))
}
