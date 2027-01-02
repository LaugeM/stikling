package app.stikling.plants

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.heightIn
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import app.stikling.Announced
import app.stikling.FirstRunCard
import app.stikling.Loading
import app.stikling.R
import app.stikling.SyncStatus
import app.stikling.problems.PrimaryButton
import app.stikling.core.model.PlantStatus
import app.stikling.core.plants.PlantGroup
import app.stikling.core.plants.PlantQuery
import app.stikling.core.storage.RecordSpace

@Composable
internal fun ClearPlantFilters(clear: () -> Unit) {
    TextButton(onClick = clear, modifier = Modifier.heightIn(min = 48.dp)) {
        Text(stringResource(R.string.plants_clear))
    }
}

/** With no search or extra filters, explain the empty status instead of offering a reset that cannot help. */
@Composable
internal fun EmptyPlantResults(query: PlantQuery, clear: (() -> Unit)?) {
    val message = when {
        clear != null -> R.string.plants_no_match
        query.status == PlantGroup.Active -> R.string.plant_filter_none_active
        else -> when (query.goneAs) {
            PlantStatus.Died -> R.string.plant_filter_none_died
            PlantStatus.GivenAway -> R.string.plant_filter_none_given_away
            PlantStatus.Sold -> R.string.plant_filter_none_sold
            else -> R.string.plant_filter_none_gone
        }
    }
    Column {
        Announced { Meta(stringResource(message)) }
        if (clear != null) ClearPlantFilters(clear)
    }
}

@Composable
internal fun EmptyPlantCollection(sync: SyncStatus, space: RecordSpace, open: ((String) -> Unit)? = null) {
    val active = sync.active?.takeIf { it.space == space }
    when {
        active == null -> Loading()
        active.canEdit -> FirstRunCard(stringResource(R.string.plants_title), stringResource(R.string.plant_list_intro)) {
            if (open != null) {
                PrimaryButton(stringResource(R.string.plant_list_first_add), true, { open(newPlantPage()) })
                for ((label, route) in listOf(R.string.plant_list_start_import to "plant-import:",
                    R.string.plant_list_begin_wishlist to "wishlist:", R.string.plant_list_see_help to "help:plants/")) {
                    TextButton({ open(route) }, Modifier.heightIn(min = 48.dp)) { Text(stringResource(label)) }
                }
            }
        }
        else -> {
            val owner = sync.memberships.firstOrNull { it.id == active.collectionId && !it.gone }?.ownerName
            Announced { Meta(if (owner.isNullOrBlank()) stringResource(R.string.plant_filter_empty_shared)
                else stringResource(R.string.plant_filter_empty_owner, owner)) }
        }
    }
}
