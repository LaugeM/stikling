package app.stikling.share

import app.stikling.core.model.NameQualifier
import app.stikling.core.model.displayNameOrder
import app.stikling.core.plants.PlantRow

/** The fields of a plant the shared text needs, lifted out of the row so the text builder stays pure. */
internal data class SharePlant(
    val nickname: String?,
    val genus: String?,
    val species: String?,
    val cultivar: String?,
    val nameQualifier: NameQualifier?,
    val nameNote: String?,
    val number: String?,
    val active: Boolean,
    val spare: String?,
)

internal fun plantsToShare(all: List<PlantRow>, visible: List<PlantRow>, selected: List<String>): List<SharePlant> {
    val ids = selected.toSet()
    val rows = if (ids.isEmpty()) visible else all.filter { it.plant.id in ids }
    return rows.map { it.toSharePlant() }
}

/** Maps a plant row to the fields the shared text uses. No rooms, prices, sources or tags cross over. */
private fun PlantRow.toSharePlant() = SharePlant(
    nickname = plant.nickname,
    genus = plant.genus,
    species = plant.species,
    cultivar = plant.cultivar,
    nameQualifier = plant.nameQualifier,
    nameNote = plant.nameNote,
    number = number,
    active = active,
    spare = spare,
)

/** The words the shared text needs, from the app's string resources. */
internal data class PlantShareLabels(
    val unnamedPlant: String,
    val markCuttings: String,
    val markUpForSwap: String,
    val footer: String,
)

/** What to include in the shared text. Nicknames stay off unless the person asks for them. */
internal data class PlantShareOptions(
    val nicknames: Boolean = false,
    val footer: Boolean = true,
)

/**
 * Builds the plain-text plant list exactly like the web's `SwapLists.WritePlants`.
 * Names only: never rooms, prices, where plants came from, or tags.
 */
internal object PlantListText {

    fun build(
        plants: List<SharePlant>,
        everyday: (genus: String?, species: String?, cultivar: String?) -> String?,
        labels: PlantShareLabels,
        options: PlantShareOptions,
        language: String,
    ): String {
        data class Key(val number: String?, val name: String, val mark: String?)

        val groups = plants.groupBy { plant ->
            Key(
                number = normalizeNumber(plant.number),
                name = shareName(plant, everyday, labels, options),
                mark = plant.spare?.takeIf { plant.active && (it == "CuttingsToSpare" || it == "UpForSwap") },
            )
        }

        val byName = displayNameOrder(language)
        val sorted = groups.entries.sortedWith(
            compareBy<Map.Entry<Key, List<SharePlant>>, String>(byName) { it.key.name }
                .thenBy { it.key.number }
                .thenBy { it.key.mark },
        )

        val lines = sorted.map { (key, groupRows) ->
            var line = if (key.number != null) "#${key.number} ${key.name}" else key.name
            if (groupRows.size > 1) line += " ×${groupRows.size}"
            if (key.mark != null) {
                val markText = when (key.mark) {
                    "CuttingsToSpare" -> labels.markCuttings
                    "UpForSwap" -> labels.markUpForSwap
                    else -> error("Unknown spare mark")
                }
                line += ", ${markText.lowercase()}"
            }
            line
        }

        var text = lines.joinToString("\n")
        if (options.footer) {
            if (lines.isNotEmpty()) text += "\n\n"
            text += labels.footer
        }
        return text.trimEnd()
    }

    /** Trims, lowercases and strips a leading `#`, as the web's `CollectionNumbers.Normalize` does. */
    private fun normalizeNumber(code: String?): String? {
        var value = code.orEmpty().trim().lowercase()
        if (value.startsWith('#')) value = value.drop(1).trim()
        return value.ifEmpty { null }
    }

    private fun shareName(
        plant: SharePlant,
        everyday: (String?, String?, String?) -> String?,
        labels: PlantShareLabels,
        options: PlantShareOptions,
    ): String {
        val botanical = botanicalName(
            plant.genus, plant.species, plant.cultivar,
            plant.nameQualifier, plant.nameNote,
        )
        val nick = plant.nickname?.trim()?.ifEmpty { null }

        if (botanical == null) return nick ?: labels.unnamedPlant

        // The everyday lookup skips the species for sp. and unknown, as the web's SpeciesToLookUp does
        val lookupSpecies = if (plant.nameQualifier == NameQualifier.Sp || plant.nameQualifier == NameQualifier.Unknown) {
            null
        } else {
            plant.species
        }
        val everydayName = everyday(plant.genus, lookupSpecies, plant.cultivar)?.trim()?.ifEmpty { null }

        val name = if (everydayName == null) botanical else "$botanical ($everydayName)"
        return if (options.nicknames && nick != null) "$name \"$nick\"" else name
    }

    /** The botanical name, as the web's `PlantNames.Botanical` builds it. */
    private fun botanicalName(
        genus: String?,
        species: String?,
        cultivar: String?,
        qualifier: NameQualifier?,
        note: String?,
    ): String? {
        val g = genus?.trim()?.ifEmpty { null }?.let {
            it.substring(0, 1).uppercase() + it.substring(1).lowercase()
        }
        val s = if (qualifier == NameQualifier.Sp || qualifier == NameQualifier.Unknown) {
            null
        } else {
            species?.trim()?.ifEmpty { null }?.lowercase()
        }
        val c = cultivar?.trim()?.trim('\'', '"')?.ifEmpty { null }
        val n = note?.trim()?.ifEmpty { null }

        val parts = mutableListOf<String>()
        if (g != null) parts.add(g)
        when (qualifier) {
            NameQualifier.Cf -> if (s != null) parts.add("cf.")
            NameQualifier.Aff -> if (s != null) parts.add("aff.")
            NameQualifier.Sp -> if (g != null) parts.add("sp.")
            else -> {}
        }
        if (s != null) parts.add(s)
        if (c != null) parts.add("'$c'")
        if (n != null) parts.add(n)

        return if (parts.isEmpty()) null else parts.joinToString(" ")
    }
}
