package app.stikling.plants

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import app.stikling.R
import app.stikling.StiklingApplication
import app.stikling.core.model.Plant
import app.stikling.core.names.PlantNames

@Composable
internal fun EverydayName(plant: Plant) {
    if (!plant.nickname.isNullOrBlank() || plant.genus.isNullOrBlank()) return
    val app = LocalContext.current.applicationContext as StiklingApplication
    val language = stringResource(R.string.today_language)
    val name by produceState<String?>(null, plant, language) {
        val species = PlantNames.speciesToLookUp(plant.species, plant.nameQualifier?.name)
        value = app.names.everyday(language).of(plant.genus, species, plant.cultivar)
    }
    name?.let { Text(it, style = MaterialTheme.typography.bodyLarge) }
}
