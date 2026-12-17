package app.stikling.core.backup

import app.stikling.core.storage.RecordSpace
import app.stikling.core.sync.RecordKind
import app.stikling.core.sync.RecordKinds
import app.stikling.core.sync.RecordOwner

/**
 * One kind of record paired with its list in data.json, so reading and writing a backup can go
 * through every kind without naming each one.
 *
 * [property] is the file's own name for the list. It is written out rather than made from the
 * kind: a rename or a reorder would leave older backups unreadable.
 */
data class BackupList(val kind: RecordKind, val property: String)

/** Where a list's records are kept: settings belong to the person, every other kind to the collection. */
fun BackupList.space(collection: RecordSpace, person: RecordSpace): RecordSpace =
    if (kind.owner == RecordOwner.Person) person else collection

/** Every list data.json holds, in the order the file writes them. */
object BackupLists {
    val plants = BackupList(RecordKinds.plants, "plants")

    val propagations = BackupList(RecordKinds.propagations, "propagations")

    /** The photos' list on its own, since their images are written and read after the records. */
    val photos = BackupList(RecordKinds.photos, "photos")

    /** The files' list on its own, since their bytes are written and read after the records. */
    val files = BackupList(RecordKinds.files, "files")

    /** Each kind of record with its list, in the order of the lists. */
    val all: List<BackupList> = listOf(
        plants,
        propagations,
        BackupList(RecordKinds.propagationCareLogs, "propagationCareLogs"),
        BackupList(RecordKinds.timeline, "timeline"),
        photos,
        BackupList(RecordKinds.careLogs, "careLogs"),
        BackupList(RecordKinds.pestCases, "pestCases"),
        BackupList(RecordKinds.pestTreatments, "pestTreatments"),
        BackupList(RecordKinds.pots, "pots"),
        BackupList(RecordKinds.soilMixes, "soilMixes"),
        BackupList(RecordKinds.products, "products"),
        BackupList(RecordKinds.feeds, "feeds"),
        BackupList(RecordKinds.treatmentRecipes, "treatmentRecipes"),
        BackupList(RecordKinds.places, "places"),
        BackupList(RecordKinds.settings, "settings"),
        BackupList(RecordKinds.putOffs, "putOffs"),
        BackupList(RecordKinds.growLights, "growLights"),
        BackupList(RecordKinds.receivedHistories, "receivedHistories"),
        BackupList(RecordKinds.awayStretches, "awayStretches"),
        BackupList(RecordKinds.sitterSheets, "sitterSheets"),
        BackupList(RecordKinds.floweringMarks, "floweringMarks"),
        BackupList(RecordKinds.problems, "problems"),
        BackupList(RecordKinds.problemUpdates, "problemUpdates"),
        BackupList(RecordKinds.wishes, "wishes"),
        BackupList(RecordKinds.sellers, "sellers"),
        BackupList(RecordKinds.ownCareKinds, "ownCareKinds"),
        BackupList(RecordKinds.careIntervals, "careIntervals"),
        BackupList(RecordKinds.treatmentPlans, "treatmentPlans"),
        BackupList(RecordKinds.ownFields, "ownFields"),
        BackupList(RecordKinds.orders, "orders"),
        BackupList(RecordKinds.orderItems, "orderItems"),
        BackupList(RecordKinds.leaves, "leaves"),
        BackupList(RecordKinds.photoMarks, "photoMarks"),
        BackupList(RecordKinds.supplies, "supplies"),
        BackupList(RecordKinds.supplyEntries, "supplyEntries"),
        BackupList(RecordKinds.shoppingItems, "shoppingItems"),
        BackupList(RecordKinds.measurements, "measurements"),
        BackupList(RecordKinds.ownMeasureKinds, "ownMeasureKinds"),
        BackupList(RecordKinds.photoMarkups, "photoMarkups"),
        BackupList(RecordKinds.placeReadings, "placeReadings"),
        BackupList(RecordKinds.nameNotes, "nameNotes"),
        files,
        BackupList(RecordKinds.crosses, "crosses"),
        BackupList(RecordKinds.seedLots, "seedLots"),
        BackupList(RecordKinds.pollen, "pollen"),
        BackupList(RecordKinds.soilBatches, "soilBatches"),
        BackupList(RecordKinds.batchMixings, "batchMixings"),
        BackupList(RecordKinds.feedMixings, "feedMixings"),
        BackupList(RecordKinds.savedViews, "savedViews"),
        BackupList(RecordKinds.stocktakeEntries, "stocktakeEntries"),
        BackupList(RecordKinds.germinationTests, "germinationTests"),
        BackupList(RecordKinds.promises, "promises"),
        BackupList(RecordKinds.nameChecks, "nameChecks"),
    )
}
