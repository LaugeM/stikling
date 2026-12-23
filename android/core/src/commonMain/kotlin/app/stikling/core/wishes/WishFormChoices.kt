package app.stikling.core.wishes

import app.stikling.core.plantform.formText

enum class WishNameField { Search, Genus, Species, Cultivar }

data class WishNameChoice(val genus: String, val species: String? = null, val cultivar: String? = null, val formerly: String? = null, val everyday: String? = null)
data class WishFormChoices(val showSpecies: Boolean, val expandUncertainty: Boolean,
    val qualifiers: List<String?>, val priorities: List<WishPriority>, val selectedPriority: WishPriority,
    val showDelete: Boolean, val deleteIncludesGotNote: Boolean, val offerMorePhotos: Boolean,
    val maySaveOrPickPhotos: Boolean)

/** A wish uses the shared plant name fields without the optional camera identification button. */
fun WishEditData.choices(saving: Boolean = false, pickingPhotos: Boolean = false, displayedPhotoCount: Int = photos.size) =
    WishFormChoices(form.nameQualifier != "Sp" && form.nameQualifier != "Unknown",
        form.nameQualifier != null || formText(form.nameNote) != null,
        listOf(null,"Cf","Aff","Sp","Unknown"),WishScreenRules.priorities,WishScreenRules.priority(form),
        !isNew,!isNew && got,displayedPhotoCount > 0,!saving && !pickingPhotos)

/** A whole search result clears stale names; a single-field suggestion changes only its fields. */
fun WishForm.pickName(field: WishNameField, pick: WishNameChoice): WishForm = copy(genus = pick.genus,
    species = if (field == WishNameField.Search) pick.species else if (field != WishNameField.Genus) pick.species ?: species else species,
    cultivar = if (field == WishNameField.Search || field == WishNameField.Cultivar) pick.cultivar else cultivar)

/** Removing a staged image frees only its temporary bytes. Removing an existing one waits for Save. */
enum class WishPhotoRemoval { DiscardTemporaryBytes, DeleteOnSave }
fun wishPhotoRemoval(id: String, newlyAdded: Collection<String>) =
    if (id in newlyAdded) WishPhotoRemoval.DiscardTemporaryBytes else WishPhotoRemoval.DeleteOnSave
