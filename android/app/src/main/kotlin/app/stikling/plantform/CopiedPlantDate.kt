package app.stikling.plantform

import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import app.stikling.R
import app.stikling.rooms.LinkButton

@Composable
internal fun CopiedPlantDate(ui: FormUi) {
    val draft = ui.draft
    if (!draft.isNew) return
    val date = draft.copyDate?.takeUnless { it == ui.today.toString() } ?: return
    val dateText = ui.days.acquired(date) ?: return
    val source = ui.choices.plants.firstOrNull { it.plant.id == draft.copyOf } ?: return
    if (draft.choice("acquiredOn") == date)
        LinkButton(stringResource(R.string.plant_form_when_use_today), { ui.update { it.keepToday(ui.today) } })
    else
        LinkButton(stringResource(R.string.more_like_same_date, ui.names.plant(source.plant).text, dateText),
            { ui.update { it.pick("acquiredOn", date).copy(keepsDay = true, dayFromPhotos = null) } })
}
