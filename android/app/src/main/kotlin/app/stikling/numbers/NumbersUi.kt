package app.stikling.numbers

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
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

@Composable
internal fun NumbersBody(backLabel: Int, back: () -> Unit, title: String, content: @Composable ColumnScope.() -> Unit) {
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).imePadding().padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)) {
        BackButton(stringResource(backLabel), back)
        Text(title, Modifier.semantics { heading() }, style = MaterialTheme.typography.headlineMedium)
        content()
    }
}

@Composable
internal fun Section(title: String) {
    Text(title, Modifier.padding(top = 8.dp).semantics { heading() }, style = MaterialTheme.typography.titleLarge)
}

@Composable
internal fun NumberCard(content: @Composable ColumnScope.() -> Unit) {
    OutlinedCard(Modifier.fillMaxWidth()) {
        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp), content = content)
    }
}

@Composable
internal fun <T> NumbersPicker(label: String, picked: T, options: List<T>, word: (T) -> String, pick: (T) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Box {
        OutlineButton(label + ": " + word(picked), { open = true })
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            options.forEach { option ->
                DropdownMenuItem(text = { Text(word(option)) }, modifier = Modifier.heightIn(min = 48.dp)
                    .semantics { selected = option == picked }, onClick = { open = false; pick(option) })
            }
        }
    }
}

@Composable
internal fun YearPicker(years: List<Int>, picked: Int, today: Int, pick: (Int) -> Unit) {
    val resources = LocalContext.current.resources
    if (years.size > 1) NumbersPicker(stringResource(R.string.plant_form_year), picked, years, {
        if (it == today) resources.getString(R.string.money_year_so_far, it) else it.toString()
    }, pick)
}
