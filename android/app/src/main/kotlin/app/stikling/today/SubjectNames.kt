package app.stikling.today

import android.content.res.Resources
import app.stikling.R
import app.stikling.core.model.NameQualifier
import app.stikling.core.model.Plant
import app.stikling.core.model.Propagation
import app.stikling.core.model.PropagationType
import app.stikling.core.model.Subject

/**
 * The names of plants and propagations as the web app writes them. The same rules are in `:core`
 * for its own sorting, but it keeps them to itself, so they are repeated here.
 */
internal class SubjectNames(private val resources: Resources) {
    data class Name(val text: String, val italic: Boolean)

    /** The name of a plant: the nickname, else the botanical name. */
    fun plant(plant: Plant): Name = nickname(plant) ?: botanical(plant)?.let { Name(it, isBotanical(plant)) }
        ?: Name(
            resources.getString(
                if (plant.nameQualifier == NameQualifier.Unknown) R.string.today_name_unknown_plant else R.string.today_name_none,
            ),
            italic = false,
        )

    /** The name where plants and propagations are listed together, like "Cutting of Monstera deliciosa". */
    fun propagation(propagation: Propagation): Name {
        nickname(propagation)?.let { return it }
        val botanical = botanical(propagation)
        val text = if (botanical == null) {
            resources.getString(unnamed(propagation.type))
        } else {
            resources.getString(listOf(propagation.type), botanical)
        }
        return Name(text, italic = false)
    }

    /** True when the name shown for [subject] is its genus or species. */
    fun isBotanical(subject: Subject): Boolean =
        subject.nickname.isNullOrBlank() && (!subject.genus.isNullOrBlank() || species(subject) != null)

    /** The botanical name shown under a nickname, or null when there is no nickname or no botanical name. */
    fun botanicalUnderNickname(subject: Subject): String? =
        if (nickname(subject) == null) null else botanical(subject)

    /** The botanical name on its own, for a text that names the plant as the web does. */
    fun botanicalName(subject: Subject): String? = botanical(subject)

    private fun nickname(subject: Subject) =
        subject.nickname?.trim()?.takeIf { it.isNotEmpty() }?.let { Name(it, italic = false) }

    private fun species(subject: Subject) = subject.species?.trim()?.lowercase()?.takeUnless {
        it.isEmpty() || subject.nameQualifier == NameQualifier.Sp || subject.nameQualifier == NameQualifier.Unknown
    }

    private fun botanical(subject: Subject): String? {
        val genus = subject.genus?.trim()?.lowercase()?.replaceFirstChar { it.uppercaseChar() }?.ifEmpty { null }
        val species = species(subject)
        val qualifier = when {
            subject.nameQualifier == NameQualifier.Cf && species != null -> "cf."
            subject.nameQualifier == NameQualifier.Aff && species != null -> "aff."
            subject.nameQualifier == NameQualifier.Sp && genus != null -> "sp."
            else -> null
        }
        val cultivar = subject.cultivar?.trim()?.trim('\'', '"')?.takeIf { it.isNotEmpty() }?.let { "'$it'" }
        return listOfNotNull(genus, qualifier, species, cultivar, subject.nameNote?.trim()?.ifEmpty { null })
            .joinToString(" ").ifEmpty { null }
    }

    private fun listOf(type: PropagationType) = when (type) {
        PropagationType.Cutting -> R.string.today_list_of_cutting
        PropagationType.Corm -> R.string.today_list_of_corm
        PropagationType.Offset -> R.string.today_list_of_offset
        PropagationType.Seed -> R.string.today_list_of_seed
        PropagationType.Division -> R.string.today_list_of_division
        PropagationType.AirLayer -> R.string.today_list_of_air_layer
        PropagationType.Leaf -> R.string.today_list_of_leaf
        PropagationType.Other -> R.string.today_list_of_other
    }

    private fun unnamed(type: PropagationType) = when (type) {
        PropagationType.Cutting -> R.string.today_list_unnamed_cutting
        PropagationType.Corm -> R.string.today_list_unnamed_corm
        PropagationType.Offset -> R.string.today_list_unnamed_offset
        PropagationType.Seed -> R.string.today_list_unnamed_seed
        PropagationType.Division -> R.string.today_list_unnamed_division
        PropagationType.AirLayer -> R.string.today_list_unnamed_air_layer
        PropagationType.Leaf -> R.string.today_list_unnamed_leaf
        PropagationType.Other -> R.string.today_list_unnamed_other
    }
}
