package app.stikling.core.dictionary

/** A page of the dictionary. [id] is a text it can be opened by again, also after the app was closed. */
sealed interface DictionaryPage {
    data object Index : DictionaryPage
    data class Group(val group: DictionaryGroup) : DictionaryPage
    data class Family(val name: String) : DictionaryPage
    data class Genus(val name: String) : DictionaryPage

    /** [name] is the part after the genus. */
    data class Species(val genus: String, val name: String) : DictionaryPage
    data class Cultivar(val genus: String, val name: String, val species: String? = null) : DictionaryPage

    val id: String
        get() = when (this) {
            Index -> ""
            is Group -> join("group", group.name)
            is Family -> join("family", name)
            is Genus -> join("genus", name)
            is Species -> join("species", genus, name)
            is Cultivar -> join("cultivar", genus, name, species.orEmpty())
        }

    companion object {
        /** The page with this id. One that can't be read opens the front of the dictionary. */
        fun of(id: String): DictionaryPage {
            val parts = id.split('/').map(::decode)
            return when {
                parts.size == 2 && parts[0] == "group" -> DictionaryGroup.entries.firstOrNull { it.name.equals(parts[1], ignoreCase = true) }?.let(::Group)
                parts.size == 2 && parts[0] == "family" -> Family(parts[1])
                parts.size == 2 && parts[0] == "genus" -> Genus(parts[1])
                parts.size == 3 && parts[0] == "species" -> Species(parts[1], parts[2])
                parts.size == 4 && parts[0] == "cultivar" -> Cultivar(parts[1], parts[2], parts[3].ifEmpty { null })
                else -> null
            } ?: Index
        }

        // A name can have any sign in it, and these two have a meaning in the id of a page
        private fun join(vararg parts: String) =
            parts.joinToString("/") { it.replace("%", "%25").replace("/", "%2F").replace("|", "%7C").replace("?", "%3F") }

        private fun decode(part: String) = part.replace("%3F", "?").replace("%7C", "|").replace("%2F", "/").replace("%25", "%")
    }
}
