package app.stikling.core.wishes

import app.stikling.core.names.PlantNames
import app.stikling.core.plantform.formText

data class WishFormChoices(val showSpecies: Boolean, val expandUncertainty: Boolean,
    val qualifiers: List<String?>, val priorities: List<WishPriority>, val selectedPriority: WishPriority,
    val showDelete: Boolean, val deleteIncludesGotNote: Boolean, val offerMorePhotos: Boolean,
    val maySaveOrPickPhotos: Boolean)

/** A wish uses the shared plant name fields without the optional camera identification button. */
fun WishEditData.choices(saving: Boolean = false, pickingPhotos: Boolean = false, displayedPhotoCount: Int = photos.size) =
    WishFormChoices(PlantNames.showSpecies(form.nameQualifier),
        form.nameQualifier != null || formText(form.nameNote) != null,
        listOf(null,"Cf","Aff","Sp","Unknown"),WishScreenRules.priorities,WishScreenRules.priority(form),
        !isNew,!isNew && got,displayedPhotoCount > 0,!saving && !pickingPhotos)


