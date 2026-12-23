package app.stikling.core.wishes

import app.stikling.core.names.EverydayNameBook
import app.stikling.core.names.PlantDictionary

/** The wishlist's names from the files that come with the app. */
class WishNameCatalog(private val dictionary: PlantDictionary, private val everyday: EverydayNameBook) : WishNames {
    override fun current(genus: String?, species: String?) = dictionary.current(genus, species)
    override fun everyday(genus: String?, species: String?, cultivar: String?) = everyday.of(genus, species, cultivar)
}
