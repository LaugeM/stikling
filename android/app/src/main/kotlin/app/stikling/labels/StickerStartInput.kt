package app.stikling.labels

import app.stikling.core.labels.LabelChoices

/**
 * Keep the edited text and the last usable starting cell together. No output is allowed with an
 * invalid draft.
 */
internal data class StickerStartInput(val start: Int = 1, val text: String = "1") {
    fun edit(typed: String, choices: LabelChoices): StickerStartInput {
        val n = typed.toIntOrNull()?.takeIf { it in 1..choices.stickersPerSheet }
        return copy(start = n ?: start, text = typed)
    }

    /** The web preserves the requested cell across a paper change, clamping it to the new sheet. */
    fun forPaper(choices: LabelChoices): StickerStartInput =
        choices.stickerStart(start).let { StickerStartInput(it, it.toString()) }

    fun valid(choices: LabelChoices): Boolean =
        text.toIntOrNull() == start && start in 1..choices.stickersPerSheet
}
