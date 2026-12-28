package app.stikling

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

@Serializable
internal sealed interface MoreDestination {
    @Serializable data object Settings : MoreDestination
    @Serializable data object Backup : MoreDestination
    @Serializable data object Migration : MoreDestination
    @Serializable data object Report : MoreDestination

    @Serializable sealed interface CollectionPage : MoreDestination
    @Serializable data object Rooms : CollectionPage
    @Serializable data object CareIntervals : CollectionPage
    @Serializable data object Wishlist : CollectionPage
    @Serializable data object Pots : CollectionPage
    @Serializable data object CareKinds : CollectionPage
    @Serializable data object MeasureKinds : CollectionPage
    @Serializable data object Orders : CollectionPage
    @Serializable data object Supplies : CollectionPage
    @Serializable data object Sellers : CollectionPage
    @Serializable data class Away(val fromToday: Boolean = false, val editId: String? = null) : CollectionPage
}

/** An empty stack shows the More menu. */
internal class MoreStack(initial: List<MoreDestination> = emptyList()) {
    private var pages by mutableStateOf(initial)
    val current get() = pages.lastOrNull()

    fun push(page: MoreDestination) {
        if (pages.lastOrNull() != page) pages = pages + page
    }

    fun pop() {
        pages = pages.dropLast(1)
    }

    fun closeCollectionPages() {
        pages = pages.filterNot { it is MoreDestination.CollectionPage }
    }

    fun clear() {
        pages = emptyList()
    }

    companion object {
        val saver = Saver<MoreStack, String>(
            save = { Json.encodeToString(it.pages) },
            restore = { MoreStack(Json.decodeFromString(it)) },
        )
    }
}

@Composable
internal fun rememberMoreStack() = rememberSaveable(saver = MoreStack.saver) { MoreStack() }
