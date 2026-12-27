package app.stikling.away

import android.content.res.Resources
import app.stikling.R
import app.stikling.core.care.AwayKind
import app.stikling.core.edits.EditUnit
import app.stikling.edits.EditWords
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonPrimitive

/** What the question about a newer version calls the kind and the days of a stretch, which are chosen together. */
internal class AwayWords(private val resources: Resources, private val dates: DateTimeFormatter) : EditWords {
    override fun heading(unit: EditUnit) = resources.getString(R.string.away_edit_title)

    override fun value(unit: EditUnit, values: JsonObject): String {
        fun text(name: String) = values.getValue(name).jsonPrimitive.content
        fun day(name: String) = LocalDate.parse(text(name)).format(dates)
        val kind = resources.getString(if (text("kind") == AwayKind.Away.name) R.string.away_kind_away else R.string.away_kind_quiet)
        return "$kind, ${resources.getString(R.string.away_range, day("from"), day("until"))}"
    }

    override fun reason(reason: Any) = resources.getString(
        if (reason == AwayKind.Away) R.string.away_edit_back_after_leave else R.string.away_edit_end_after_start)
}
