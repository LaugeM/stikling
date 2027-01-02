package app.stikling.plants

import android.content.pm.PackageManager
import androidx.compose.foundation.layout.Box
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import app.stikling.R

internal val LocalInboxFromPlants = compositionLocalOf<(() -> Unit)?> { null }

/** Secondary destinations of the Plants list. Opening one uses the existing back stack. */
@Composable
internal fun PlantListDestinations(canLog: Boolean, open: (String) -> Unit, coldNight: () -> Unit, canEdit: Boolean = false, select: (() -> Unit)? = null) {
    var expanded by rememberSaveable { mutableStateOf(false) }
    val inbox = LocalInboxFromPlants.current
    val context = LocalContext.current
    val camera = remember(context) { context.packageManager.hasSystemFeature(PackageManager.FEATURE_CAMERA_ANY) }
    Box {
        IconButton({ expanded = true }) {
            Icon(painterResource(R.drawable.ic_dots), stringResource(R.string.more))
        }
        DropdownMenu(expanded, onDismissRequest = { expanded = false }) {
            @Composable fun item(title: Int, go: () -> Unit) = DropdownMenuItem(
                text = { Text(stringResource(title)) }, onClick = { expanded = false; go() },
            )
            if (canLog && inbox != null) item(R.string.photos_title, inbox)
            item(R.string.plant_list_flowering) { open("flowering:") }
            item(R.string.list_cold, coldNight)
            item(R.string.more_collection) { open("collection:") }
            if (canEdit) item(R.string.today_stocktake) { open("stocktake") }
            item(R.string.all_photos_title) { open(allPhotosPage()) }
            item(R.string.wishes_wishlist_title) { open("wishlist:") }
            if (camera) item(R.string.scan_title) { open("scan-label:") }
            if (canEdit && select != null) item(R.string.label_selection_select, select)
        }
    }
}
