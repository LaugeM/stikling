package app.stikling.today

import androidx.compose.foundation.layout.*
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.dp
import app.stikling.OutlineButton
import app.stikling.R
import app.stikling.core.care.WateringForm
import app.stikling.core.today.BoardAction
import app.stikling.core.today.WaterOffer
import app.stikling.edits.sheetOwner
import kotlinx.datetime.LocalDate

internal fun waterAnswerLabel(form: WateringForm, done: Boolean): Int = if (done) when (form) {
    WateringForm.TopWatered -> R.string.today_answer_watered
    WateringForm.Reservoir -> R.string.today_answer_refilled
    WateringForm.InWater -> R.string.today_answer_topped
} else if (form == WateringForm.TopWatered) R.string.today_answer_wet else R.string.today_answer_not_yet

@Composable
internal fun WaterAnswerButtons(offer: WaterOffer, name: String, actions: TodayButtonActions, day: LocalDate, pos: WaterPlace) {
    val form = offer.guess.form
    var choosing by key(actions.owner.sheetOwner, day.toString(), offer) { rememberSaveable { mutableStateOf(false) } }
    fun answer(done: Boolean, reading: Int? = null) {
        choosing = false
        actions.perform(day, BoardAction.AnswerWater(offer, done, reading), name, waterUndoFocus(offer.plant), pos)
    }
    @Composable fun button(text: String, first: Boolean = false, onClick: () -> Unit) {
        val focus = first && actions.notice?.let { it.day == day && it.moveFocus && it.focus == waterAnswerFocus(offer.plant) } == true
        OutlineButton(text, onClick, Modifier.heightIn(min = 48.dp).semantics { contentDescription = "$name: $text" }
            .then(if (first) Modifier.waterButtonFocus(focus) else Modifier), enabled = !actions.busy)
    }
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        button(stringResource(waterAnswerLabel(form, true)), first = true) { answer(true) }
        if (actions.owner.canEdit) button(stringResource(waterAnswerLabel(form, false))) {
            if (form == WateringForm.InWater) answer(false) else choosing = !choosing
        }
    }
    if (!choosing || !actions.owner.canEdit) return
    val meter = form == WateringForm.TopWatered
    Text(stringResource(if (meter) R.string.today_answer_meter else R.string.today_answer_level))
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        if (meter) for (value in 0..10) button(value.toString()) { answer(false, value) }
        else for ((value, label) in listOf(0 to R.string.today_answer_empty, 25 to R.string.today_answer_low,
            50 to R.string.today_answer_half, 100 to R.string.today_answer_full))
            button(stringResource(label)) { answer(false, value) }
        button(stringResource(if (meter) R.string.today_answer_no_meter else R.string.today_answer_no_level)) { answer(false) }
    }
}
