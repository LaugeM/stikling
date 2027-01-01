package app.stikling.maps

import app.stikling.LocalMenuLabel
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.ui.res.stringResource
import app.stikling.ActiveRecords
import app.stikling.R
import app.stikling.core.rooms.MapBook
import app.stikling.round.RoundRequest

@Composable
internal fun MapParent.label(book: MapBook?): String? = when (kind) {
    MapParent.Kind.More -> stringResource(LocalMenuLabel.current)
    MapParent.Kind.Rooms -> stringResource(R.string.rooms_title)
    MapParent.Kind.Home -> stringResource(R.string.map_home_title)
    MapParent.Kind.HomeEdit -> stringResource(R.string.map_home_edit_title)
    MapParent.Kind.RoomMap -> book?.room(id)?.let { stringResource(R.string.map_title, it.name) }
    MapParent.Kind.Place -> id?.let { book?.place(book.canonical(it) ?: it)?.name }
    MapParent.Kind.Subject -> book?.items?.singleOrNull { it.id == id && (subjectIsCutting == null || it.cutting == subjectIsCutting) }?.name
}

/** A room or its list can also be opened above one of the maps. */
@Composable
internal fun MapPageKind.backTitle(room: String?): String = when (this) {
    MapPageKind.Home -> stringResource(R.string.map_home_title)
    MapPageKind.HomeEdit -> stringResource(R.string.map_home_edit_title)
    MapPageKind.Room -> room?.let { stringResource(R.string.map_title, it) } ?: stringResource(R.string.map_show_map)
    MapPageKind.RoomEdit -> room?.let { stringResource(R.string.map_edit_title, it) } ?: stringResource(R.string.map_arrange)
}

internal val LocalMapForward = compositionLocalOf<((MapLink) -> Unit)?> { null }
internal val LocalMapParent = compositionLocalOf<MapParent?> { null }
internal val LocalMapRound = compositionLocalOf<((RoundRequest.Room) -> Unit)?> { null }

@Composable
internal fun NativeMapPage(
    route: MapPageRoute, active: ActiveRecords, revision: Long, back: () -> Unit,
    open: (String) -> Unit, replace: (String) -> Unit,
) {
    val round = LocalMapRound.current
    val go: (MapLink) -> Unit = { link ->
        if (link is MapLink.Round) {
            if (active.canLog) round?.invoke(link.request())
        } else open(route.next(link))
    }
    CompositionLocalProvider(LocalMapParent provides route.parent,
        LocalMapForward provides { link -> replace(route.next(link, replacing = true)) }) {
        when (route.kind) {
            MapPageKind.Home -> HomeMap(active, revision, route.subject, route.cutting, route.place, back, go)
            MapPageKind.HomeEdit -> HomeMapEdit(active, back, go)
            MapPageKind.Room -> RoomMap(active, revision, requireNotNull(route.place), route.subject, back = back, open = go, openedFor = route.roomSubject)
            MapPageKind.RoomEdit -> RoomMapEdit(active, requireNotNull(route.place), route.spot, back, go)
        }
    }
}
