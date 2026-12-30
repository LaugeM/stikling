package app.stikling.dictionary

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.heightIn
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.stikling.CollectionView
import app.stikling.R
import app.stikling.StiklingApplication
import app.stikling.core.dictionary.DictionaryBrowser
import app.stikling.core.dictionary.DictionaryPage
import app.stikling.core.dictionary.NameNote
import app.stikling.core.dictionary.NameNotes
import app.stikling.core.model.Subject
import app.stikling.core.names.NoteLevel
import app.stikling.core.names.PlantDictionary
import app.stikling.core.names.PlantNames
import app.stikling.story.StoryLink

/** What a plant's page needs to show the notes on its name and the way to the dictionary. */
internal class NameLinks(val view: CollectionView, val open: (String) -> Unit)

private class NoteLine(val note: NameNote, val page: DictionaryPage?)

/** The person's own notes on the genus, species and cultivar of a plant, each cut off to one line. */
@Composable
internal fun NameNoteLines(name: Subject, links: NameLinks) {
    val app = LocalContext.current.applicationContext as StiklingApplication
    val language = stringResource(R.string.today_language)
    val species = PlantNames.speciesToLookUp(name.species, name.nameQualifier?.name)
    val lines = rememberRead(links.view, name.genus, species, name.cultivar, language) {
        val notes = NameNotes(app.records.open(), links.view.space)
        // The names take a moment to read, and most people have written no note
        if (name.genus.isNullOrBlank() || !notes.any()) emptyList()
        else {
            val dictionary = app.names.dictionary()
            val found = notes.forName(dictionary, name.genus, species, name.cultivar)
            if (found.isEmpty()) emptyList()
            else app.names.pages(language).let { browser ->
                found.map { NoteLine(it, browser.pageOf(it.level, dictionary, name.genus, species, name.cultivar)) }
            }
        }
    }.value.orEmpty()
    if (lines.isEmpty()) return
    Column {
        for (line in lines) {
            val level = stringResource(when (line.note.level) {
                NoteLevel.Genus -> R.string.name_note_line_genus
                NoteLevel.Species -> R.string.name_note_line_species
                NoteLevel.Cultivar -> R.string.name_note_line_cultivar
            })
            Box(
                (if (line.page == null) Modifier else Modifier.clickable(role = Role.Button) { links.open(dictionaryPath(line.page)) })
                    .heightIn(min = 48.dp), contentAlignment = Alignment.CenterStart,
            ) {
                Text(stringResource(R.string.name_note_line, level, line.note.text), maxLines = 1, overflow = TextOverflow.Ellipsis,
                    style = MaterialTheme.typography.bodyLarge,
                    color = if (line.page == null) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.primary)
            }
        }
    }
}

/** The page a note on one part of the name is written on, or null when the dictionary doesn't have it. */
internal fun DictionaryBrowser.pageOf(
    level: NoteLevel, dictionary: PlantDictionary, genus: String?, species: String?, cultivar: String?,
): DictionaryPage? {
    val (g, s) = dictionary.current(genus, species)
    if (g == null) return null
    return when (level) {
        NoteLevel.Genus -> genus(g)?.let { DictionaryPage.Genus(it.name) }
        NoteLevel.Species -> if (s == null) null else species(g, s)?.let { DictionaryPage.Species(it.genus, it.name) }
        NoteLevel.Cultivar -> PlantNames.cultivar(cultivar)?.let { cultivar(g, it, s) }?.let { DictionaryPage.Cultivar(it.genus, it.name, it.species) }
    }
}

/** The way to the most specific page the dictionary has for a name. There is nothing when it doesn't know the genus. */
@Composable
internal fun DictionaryLink(name: Subject, open: (String) -> Unit) {
    if (name.genus.isNullOrBlank()) return
    val app = LocalContext.current.applicationContext as StiklingApplication
    val language = stringResource(R.string.today_language)
    val found = rememberRead(name.genus, name.species, name.nameQualifier, name.cultivar, language) {
        listOfNotNull(app.names.pages(language).pageOf(name.genus, name.species, name.nameQualifier?.name, name.cultivar))
    }.value?.firstOrNull() ?: return
    StoryLink(stringResource(R.string.dictionary_see_in_dictionary)) { open(dictionaryPath(found)) }
}
