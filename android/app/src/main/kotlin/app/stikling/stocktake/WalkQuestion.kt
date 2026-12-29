package app.stikling.stocktake

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import app.stikling.core.edits.*
import app.stikling.edits.FormQuestion
import app.stikling.edits.SheetCopy
import java.io.File
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject

/** Only the departure field group is offered on this sheet. Preserve the *values* a choice was made for. */
@Serializable
private data class Pick(val fields: List<String>, val different: List<String>, val mine: JsonObject,
                        val newer: JsonObject, val choice: String?)

@Serializable
private data class Prompt(val kind: String?, val conflicts: List<Pick>, val bringBack: Boolean)

@Composable
internal fun rememberWalkQuestion(id: String, folder: File): FormQuestion {
    val saver = remember(id, folder) {
        val copy = SheetCopy(folder, id)
        Saver<FormQuestion, String>(save = { state ->
            val q = state.question
            val choices = (q as? EditQuestion.Newer)?.conflicts.orEmpty().map {
                Pick(it.unit.fields, it.fields, it.mine, it.newer, state.choice(it)?.name)
            }
            copy.saveText("changes", Json.encodeToString(Prompt(when (q) {
                EditQuestion.Deleted -> "deleted"
                is EditQuestion.Newer -> "newer"
                else -> null
            }, choices, state.answers.bringBack)))
        }, restore = { saved -> copy.readText("changes", saved)?.let {
            val p = Json.decodeFromString<Prompt>(it)
            FormQuestion().apply {
                opened(id)
                if (p.kind == "deleted") ask(EditQuestion.Deleted)
                if (p.kind == "newer") {
                    val cs = p.conflicts.map { c -> EditConflict(EditUnit(c.fields), c.different, c.mine, c.newer) }
                    ask(EditQuestion.Newer(cs))
                    p.conflicts.zip(cs).forEach { (c, e) -> c.choice?.let { choice -> pick(e, EditChoice.valueOf(choice)) } }
                }
                if (p.bringBack) bringBack()
            }
        } })
    }
    return rememberSaveable(id, saver = saver) { FormQuestion().apply { opened(id) } }
}
