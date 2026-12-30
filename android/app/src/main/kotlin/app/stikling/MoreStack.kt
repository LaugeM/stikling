package app.stikling

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import kotlinx.serialization.json.Json

/** An empty stack shows the More menu. */
internal class MoreStack(initial: List<MoreDestination> = emptyList()) {
    private var pages by mutableStateOf(initial)
    val weekVisit get() = pages.filterIsInstance<WeekPage>().firstOrNull()?.visit
    val depth get() = pages.size
    val current get() = pages.lastOrNull()
    val previous get() = pages.getOrNull(pages.lastIndex - 1)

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
