package app.stikling.numbers

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.dp
import app.stikling.OutlineButton
import app.stikling.R
import app.stikling.problems.BackButton
import app.stikling.problems.Heading
import app.stikling.problems.Page
import app.stikling.problems.Panel
import app.stikling.problems.PrimaryButton
import app.stikling.problems.Title

@Composable
internal fun NumbersBody(backLabel: Int, back: () -> Unit, title: String, content: @Composable ColumnScope.() -> Unit) {
    Page {
        BackButton(stringResource(backLabel), back)
        Title(title)
        content()
    }
}

@Composable
internal fun Section(title: String) {
    Heading(title, Modifier.padding(top = 8.dp))
}

@Composable
internal fun NumberCard(content: @Composable ColumnScope.() -> Unit) {
    Panel(content)
}

@Composable
internal fun <T> NumbersPicker(label: String, picked: T, options: List<T>, word: (T) -> String, primary: Boolean = false, pick: (T) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Box {
        val selectedLabel = label + ": " + word(picked)
        if (primary) PrimaryButton(selectedLabel, true, { open = true })
        else OutlineButton(selectedLabel, { open = true })
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            options.forEach { option ->
                DropdownMenuItem(text = { Text(word(option)) }, modifier = Modifier.heightIn(min = 48.dp)
                    .semantics { selected = option == picked }, onClick = { open = false; pick(option) })
            }
        }
    }
}

@Composable
internal fun YearPicker(years: List<Int>, picked: Int, today: Int, pick: (Int) -> Unit, primary: Boolean = false) {
    val resources = LocalContext.current.resources
    if (years.size > 1) NumbersPicker(stringResource(R.string.plant_form_year), picked, years, {
        if (it == today) resources.getString(R.string.money_year_so_far, it) else it.toString()
    }, primary, pick)
}
