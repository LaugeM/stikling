package app.stikling.plantform

import androidx.compose.runtime.Composable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import app.stikling.LeaveDialog

/** Lets open forms ask before a tap outside them takes their pages off the screen. */
internal class UnsavedForm {
    internal class Entry(val owner: Any) {
        var unsaved = false
        var photos = false
        var visible = false
        var group: String? = null
        var order = 0L
        var leave: () -> Unit = {}
    }

    private val entries = mutableMapOf<Any, Entry>()
    private var order = 0L
    private var headed: (() -> Unit)? = null

    var current by mutableStateOf<Entry?>(null)
        private set
    var asking by mutableStateOf(false)
        private set

    /** Registers the form currently being drawn. A covered form keeps its entry. */
    fun update(owner: Any, unsaved: Boolean, photos: Boolean, leave: () -> Unit, group: String? = null) {
        val entry = entries.getOrPut(owner) { Entry(owner) }
        entry.unsaved = unsaved
        entry.photos = photos
        entry.visible = true
        entry.group = group
        entry.leave = leave
        entry.order = ++order
    }

    /** Marks a form as covered without forgetting what would be lost if its page is removed. */
    fun cover(owner: Any) {
        entries[owner]?.visible = false
    }

    fun remove(owner: Any) {
        entries.remove(owner)
        if (current?.owner == owner) {
            current = null
            asking = false
            headed = null
        }
    }

    /** Asks the newest visible form. */
    fun leave(go: () -> Unit) = leave(null, go)

    /** Asks the newest form in the page group being removed. */
    fun leave(group: String?, go: () -> Unit) {
        if (asking) return
        val next = entries.values.filter { it.unsaved && if (group == null) it.visible else it.group == group }
            .maxByOrNull { it.order } ?: return go()
        current = next
        headed = go
        asking = true
    }

    fun stay() {
        current = null
        asking = false
        headed = null
    }

    /** Drops the form that was asked about, then continues the tap that asked. */
    fun confirm() {
        val entry = current ?: return
        val go = headed
        current = null
        asking = false
        headed = null
        entry.unsaved = false
        entry.leave()
        go?.invoke()
    }
}

@Composable
internal fun UnsavedFormDialog(unsaved: UnsavedForm) {
    val entry = unsaved.current
    if (unsaved.asking && entry != null) {
        LeaveDialog(entry.photos, stay = unsaved::stay, leave = unsaved::confirm)
    }
}

internal val LocalUnsavedForm = compositionLocalOf<UnsavedForm?> { null }
internal val LocalFormGroup = compositionLocalOf<String?> { null }
