package app.stikling.core.today

import app.stikling.core.model.PestCase

/** The words for a pest case on Today. */
object PestText {
    /** "Done with Neem oil": what Today says when a treatment plan has run its last step. */
    fun doneWith(case: PestCase, language: String) = TodayStrings.format(language, "TodayDoneWith", case.planName ?: "")
}
