package app.stikling.core.sync

/** How a collection's name is to be written out, as Core's CollectionLabelKind. */
enum class CollectionLabelKind { Named, Yours, Owners }

/** [text] is the collection's name for Named and the owner's name for Owners. */
data class CollectionLabel(val kind: CollectionLabelKind, val text: String)

/** The name the server gives a person's first collection, in English whatever the language. */
const val SERVER_DEFAULT_NAME = "My plants"

fun isServerDefaultName(name: String) = name.trim().equals(SERVER_DEFAULT_NAME, ignoreCase = true)

/** As CollectionNames.Label. */
fun collectionLabel(name: String, isOwner: Boolean, ownerName: String?): CollectionLabel = when {
    !isServerDefaultName(name) -> CollectionLabel(CollectionLabelKind.Named, name)
    isOwner -> CollectionLabel(CollectionLabelKind.Yours, "")
    ownerName.isNullOrBlank() -> CollectionLabel(CollectionLabelKind.Named, name)
    else -> CollectionLabel(CollectionLabelKind.Owners, ownerName.trim())
}

/**
 * As DeviceCopy.LabelFor, for what a phone holds. [yours] is whether it is the signed-in person's data, and
 * [personName] is whose it is, so "Your plants" is never said to anyone else.
 */
fun copyLabel(name: String, yours: Boolean, isOwner: Boolean, ownerName: String?, personName: String?) =
    collectionLabel(name, yours && isOwner, if (isOwner) personName else ownerName)

/** As Possessive.Of: "Anna's", and in Danish "Annas" and "Jens'". [language] is the app's, like "da". */
fun possessive(name: String, language: String): String {
    val trimmed = name.trim()
    return when {
        trimmed.isEmpty() -> trimmed
        language != "da" -> "$trimmed's"
        trimmed.last().lowercaseChar() in "sxz" -> "$trimmed'"
        else -> "${trimmed}s"
    }
}
