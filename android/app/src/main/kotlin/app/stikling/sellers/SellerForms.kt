package app.stikling.sellers

import app.stikling.core.sellers.SellerKind
import kotlinx.serialization.Serializable

/** What is typed in the edit form, kept so a turn of the phone and a stop by Android don't lose it. */
@Serializable
internal data class SellerDraft(
    val sellerId: String,
    /** The seller as the form opened, to see what changed and to leave another device's fields alone. */
    val opened: OpenedSeller,
    val name: String,
    val kind: SellerKind,
    val notes: String,
) {
    /** True once leaving would lose something. */
    val changed: Boolean
        get() = name != opened.name.orEmpty() || kind != opened.kind || notes != opened.notes.orEmpty()

    /** The name to save, or null when it is empty, which the session refuses. */
    val savedName: String? get() = name.trim().ifEmpty { null }

    fun toOpened() = OpenedSeller(opened.name, opened.kind, opened.notes)
}

/** What the tidy up section is showing: nothing, the merge choices, or the delete question. */
@Serializable
internal enum class SellerMode { None, Merging, Deleting }
