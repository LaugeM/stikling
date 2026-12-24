package app.stikling.core.sync

enum class RecordOwner { Collection, Person }

data class RecordKind(
    val name: String,
    val owner: RecordOwner = RecordOwner.Collection,
    val isContent: Boolean = true,
) {
    override fun toString(): String = name
}

object RecordKinds {
    val plants = RecordKind("plants")
    val propagations = RecordKind("propagations")
    val propagationCareLogs = RecordKind("propagationCareLogs")
    val timeline = RecordKind("timeline")
    val photos = RecordKind("photos")
    val careLogs = RecordKind("careLogs")
    val pestCases = RecordKind("pestCases")
    val pestTreatments = RecordKind("pestTreatments")
    val pots = RecordKind("pots")
    val soilMixes = RecordKind("soilMixes")
    val products = RecordKind("products")
    val feeds = RecordKind("feeds")
    val treatmentRecipes = RecordKind("treatmentRecipes")
    val places = RecordKind("places")
    val putOffs = RecordKind("putOffs", isContent = false)
    val growLights = RecordKind("growLights")
    val receivedHistories = RecordKind("receivedHistories")
    val awayStretches = RecordKind("awayStretches")
    val sitterSheets = RecordKind("sitterSheets", isContent = false)
    val floweringMarks = RecordKind("floweringMarks")
    val problems = RecordKind("problems")
    val problemUpdates = RecordKind("problemUpdates")
    val wishes = RecordKind("wishes")
    val sellers = RecordKind("sellers")
    val ownCareKinds = RecordKind("ownCareKinds")
    val ownFields = RecordKind("ownFields")
    val careIntervals = RecordKind("careIntervals")
    val treatmentPlans = RecordKind("treatmentPlans")
    val orders = RecordKind("orders")
    val orderItems = RecordKind("orderItems")
    val leaves = RecordKind("leaves")
    val photoMarks = RecordKind("photoMarks")
    val supplies = RecordKind("supplies")
    val supplyEntries = RecordKind("supplyEntries")
    val shoppingItems = RecordKind("shoppingItems")
    val measurements = RecordKind("measurements")
    val ownMeasureKinds = RecordKind("ownMeasureKinds")
    val photoMarkups = RecordKind("photoMarkups")
    val placeReadings = RecordKind("placeReadings")
    val nameNotes = RecordKind("nameNotes")
    val files = RecordKind("files")
    val crosses = RecordKind("crosses")
    val seedLots = RecordKind("seedLots")
    val pollen = RecordKind("pollen")
    val soilBatches = RecordKind("soilBatches")
    val batchMixings = RecordKind("batchMixings")
    val feedMixings = RecordKind("feedMixings")
    val savedViews = RecordKind("savedViews")
    val stocktakeEntries = RecordKind("stocktakeEntries")
    val germinationTests = RecordKind("germinationTests")
    val promises = RecordKind("promises")
    val nameChecks = RecordKind("nameChecks")
    val settings = RecordKind("settings", RecordOwner.Person, isContent = false)

    val all: List<RecordKind> = listOf(
        plants,
        propagations,
        propagationCareLogs,
        timeline,
        photos,
        careLogs,
        pestCases,
        pestTreatments,
        pots,
        soilMixes,
        products,
        feeds,
        treatmentRecipes,
        places,
        putOffs,
        growLights,
        receivedHistories,
        awayStretches,
        sitterSheets,
        floweringMarks,
        problems,
        problemUpdates,
        wishes,
        sellers,
        ownCareKinds,
        ownFields,
        careIntervals,
        treatmentPlans,
        orders,
        orderItems,
        leaves,
        photoMarks,
        supplies,
        supplyEntries,
        shoppingItems,
        measurements,
        ownMeasureKinds,
        photoMarkups,
        placeReadings,
        nameNotes,
        files,
        crosses,
        seedLots,
        pollen,
        soilBatches,
        batchMixings,
        feedMixings,
        savedViews,
        stocktakeEntries,
        germinationTests,
        promises,
        nameChecks,
        settings,
    )
}

object SyncKinds {
    const val SETTINGS = "settings"
    const val PHOTOS = "photos"
    const val FILES = "files"

    val collection: List<String> = RecordKinds.all
        .filter { it.owner == RecordOwner.Collection }
        .map { it.name }

    val all: List<String> = collection + RecordKinds.all
        .filter { it.owner == RecordOwner.Person }
        .map { it.name }

    /**
     * The collection's kinds in the order a device sends them, one group after the other. Other devices make the
     * sellers and containers they lack out of the text on plants and propagations, so those can't come last.
     */
    val sendOrder: List<Set<String>> = run {
        val named = setOf(RecordKinds.sellers.name, RecordKinds.pots.name)
        val covers = setOf(RecordKinds.propagations.name, PHOTOS)
        listOf(named, covers, collection.toSet() - named - covers)
    }

    fun isCollection(kind: String): Boolean = kind in collection

    fun isKnown(kind: String): Boolean = kind in all
}
