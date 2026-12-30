package app.stikling.growing

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import app.stikling.R
import app.stikling.core.care.SubjectType
import app.stikling.core.leaves.LeafTrend
import app.stikling.core.leaves.LoggedLeaf
import app.stikling.core.plants.PlantPicture
import app.stikling.plants.MenuRow
import app.stikling.plants.Meta
import app.stikling.plants.PagePhotos
import app.stikling.rooms.LinkButton

/** How many leaves are shown before the rest are asked for. */
private const val FEWER = 6

/** The leaves newest first, with what they say about the variegation. There is no card before the first one. */
@Composable
internal fun LeafCard(growing: Growing, modifier: Modifier = Modifier) {
    val read = growing.read?.takeIf { it.leaves.isNotEmpty() } ?: return
    var all by rememberSaveable(growing.subjectId) { mutableStateOf(false) }
    val photos = remember(growing.app, growing.view.space) {
        PagePhotos(growing.app.media, growing.view.space) { growing.app.sync.fetchFullPhoto(growing.view.space, it) }
    }
    GrowingCard(stringResource(R.string.growing_leaves), modifier) {
        when (read.trend) {
            LeafTrend.None -> {}
            LeafTrend.NewestReverted -> Text(stringResource(R.string.growing_leaf_newest_reverted))
            LeafTrend.LessTwice -> Text(stringResource(R.string.growing_leaf_less_twice))
        }
        Column {
            for (logged in if (all) read.leaves else read.leaves.take(FEWER)) LeafRow(logged, read, growing, photos)
        }
        if (!all && read.leaves.size > FEWER) LinkButton(stringResource(R.string.growing_leaf_show_all, read.leaves.size), { all = true })
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun LeafRow(logged: LoggedLeaf, read: GrowingRead, growing: Growing, photos: PagePhotos) {
    val open = if (growing.canEdit) Modifier.clickable(role = Role.Button, onClickLabel = stringResource(R.string.growing_this_leaf)) { growing.openLeaf(logged) }
        else Modifier.semantics(mergeDescendants = true) {}
    Row(Modifier.fillMaxWidth().then(open).heightIn(min = 48.dp).padding(vertical = 6.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
        read.photos[logged.leaf.id]?.let {
            photos.Show(PlantPicture(it, null, stringResource(R.string.growing_leaf_photo_of)), stringResource(R.string.growing_leaves), Modifier.size(48.dp))
        }
        FlowRow(Modifier.weight(1f), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            logged.leaf.rating?.let { Text(growing.words.rating(it), fontWeight = FontWeight.SemiBold) }
            Meta(growing.words.days.date(logged.leaf.on, read.today))
            if (logged.asCutting) Meta(stringResource(R.string.growing_leaf_as_cutting))
        }
    }
}

/** The row in the menu of a plant or a propagation that logs a leaf. Its sheet opens on the page under the menu. */
@Composable
internal fun LeafMenuRow(type: SubjectType, subjectId: String, closeMenu: () -> Unit) {
    val model = rememberGrowing(type, subjectId).model ?: return
    MenuRow(R.drawable.ic_sprout, stringResource(R.string.growing_leaf_new), stringResource(R.string.growing_leaf_menu_hint), true) {
        closeMenu()
        model.requested = Growing.LEAF
    }
}
