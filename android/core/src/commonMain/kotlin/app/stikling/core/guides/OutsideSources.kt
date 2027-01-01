package app.stikling.core.guides

import app.stikling.core.model.DotNetText
import app.stikling.core.model.Pest

/**
 * Only the contextual pages from OutsidePages.cs. The bundled guide shelf has their localized text, site
 * and address, but not their IDs. Match by exact address, never by position, translated title or plant input.
 */
enum class OutsideSource(private val english: String, private val danish: String? = null) {
    Thrips("https://www.rhs.org.uk/biodiversity/thrips"),
    SpiderMites("https://www.rhs.org.uk/biodiversity/glasshouse-red-spider-mite"),
    FungusGnats("https://www.rhs.org.uk/biodiversity/fungus-gnats"),
    Mealybugs("https://www.rhs.org.uk/biodiversity/mealybug"),
    Scale("https://www.rhs.org.uk/biodiversity/scale-insects", "https://www.bolius.dk/slip-af-med-skjoldlus-41666"),
    Aphids("https://www.rhs.org.uk/biodiversity/aphids"),
    Whitefly("https://www.rhs.org.uk/biodiversity/glasshouse-whitefly"),
    HouseplantPests("https://ipm.ucanr.edu/home-and-landscape/houseplant-problems/",
        "https://www.bolius.dk/saadan-slipper-du-af-med-insekter-og-skadedyr-i-stueplanter-97772"),
    Aroids("https://yardandgarden.extension.iastate.edu/article/2021/01/aroids"),
    Begonias("https://www.rhs.org.uk/plants/begonias/houseplants"),
    Bromeliads("https://www.rhs.org.uk/plants/bromeliads/growing-guide"),
    AirPlants("https://www.rhs.org.uk/plants/types/houseplants/air-plants"),
    CactiSucculents("https://www.rhs.org.uk/plants/types/cacti-succulents/houseplants/growing-guide"),
    Carnivorous("https://www.rhs.org.uk/plants/types/carnivorous/growing-guide"),
    VenusFlytrap("https://www.carnivorousplants.org/grow/guides/Dionaea"),
    Ferns("https://www.rhs.org.uk/plants/types/ferns/tender-ferns-houseplants"),
    Hoyas("https://www.rhs.org.uk/plants/hoya/how-to-grow"),
    Orchids("https://www.rhs.org.uk/plants/types/houseplants/top-tips-for-growing-orchids-at-home"),
    MothOrchids("https://www.rhs.org.uk/plants/phalaenopsis/growing-guide"),
    PrayerPlants("https://www.rhs.org.uk/plants/calathea/growing-guide");

    fun address(language: String): String = if (language.equals("da", ignoreCase = true)) danish ?: english else english

    companion object {
        fun forPest(pest: Pest): OutsideSource = when (pest) {
            Pest.Thrips -> Thrips
            Pest.SpiderMites -> SpiderMites
            Pest.FungusGnats -> FungusGnats
            Pest.Mealybugs -> Mealybugs
            Pest.Scale -> Scale
            Pest.Aphids -> Aphids
            Pest.Whitefly -> Whitefly
            Pest.Other -> HouseplantPests
        }

        fun forGroup(genus: String?, guide: PlantGroupGuide): List<OutsideSource> {
            val name = DotNetText.ignoreCaseKey(DotNetText.trim(genus.orEmpty()))
            val group = when (guide) {
                PlantGroupGuide.Aroids -> Aroids
                PlantGroupGuide.Begonias -> Begonias
                PlantGroupGuide.Bromeliads -> Bromeliads
                PlantGroupGuide.Succulents -> CactiSucculents
                PlantGroupGuide.Carnivorous -> Carnivorous
                PlantGroupGuide.Ferns -> Ferns
                PlantGroupGuide.Hoyas -> Hoyas
                PlantGroupGuide.Orchids -> Orchids
                PlantGroupGuide.PrayerPlants -> PrayerPlants
            }
            val specific = when {
                group == Bromeliads && name == "TILLANDSIA" -> AirPlants
                group == Carnivorous && name == "DIONAEA" -> VenusFlytrap
                group == Orchids && name == "PHALAENOPSIS" -> MothOrchids
                else -> null
            }
            return listOfNotNull(specific, group)
        }
    }
}
