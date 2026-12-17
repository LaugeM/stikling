package app.stikling.core.sync

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class RecordKindsTest {
    private val expectedNames = listOf(
        "plants",
        "propagations",
        "propagationCareLogs",
        "timeline",
        "photos",
        "careLogs",
        "pestCases",
        "pestTreatments",
        "pots",
        "soilMixes",
        "products",
        "feeds",
        "treatmentRecipes",
        "places",
        "putOffs",
        "growLights",
        "receivedHistories",
        "awayStretches",
        "sitterSheets",
        "floweringMarks",
        "problems",
        "problemUpdates",
        "wishes",
        "sellers",
        "ownCareKinds",
        "ownFields",
        "careIntervals",
        "treatmentPlans",
        "orders",
        "orderItems",
        "leaves",
        "photoMarks",
        "supplies",
        "supplyEntries",
        "shoppingItems",
        "measurements",
        "ownMeasureKinds",
        "photoMarkups",
        "placeReadings",
        "nameNotes",
        "files",
        "crosses",
        "seedLots",
        "pollen",
        "soilBatches",
        "batchMixings",
        "feedMixings",
        "savedViews",
        "stocktakeEntries",
        "germinationTests",
        "promises",
        "nameChecks",
        "settings",
    )

    @Test
    fun registryHasTheExactKindsInSyncOrder() {
        assertEquals(53, RecordKinds.all.size)
        assertEquals(expectedNames, RecordKinds.all.map { it.name })
        assertEquals(53, RecordKinds.all.map { it.name }.toSet().size)
        assertEquals(52, SyncKinds.collection.size)
        assertEquals(expectedNames.dropLast(1), SyncKinds.collection)
        assertEquals(expectedNames, SyncKinds.all)
        assertEquals(1, RecordKinds.all.count { it.owner == RecordOwner.Person })
    }

    @Test
    fun onlyPutOffsSitterSheetsAndSettingsAreNotContent() {
        assertEquals(
            setOf("putOffs", "sitterSheets", "settings"),
            RecordKinds.all.filter { !it.isContent }.map { it.name }.toSet(),
        )
        assertEquals(RecordOwner.Person, RecordKinds.settings.owner)
        assertTrue(RecordKinds.all.filter { it.name != "settings" }.all { it.owner == RecordOwner.Collection })
    }

    @Test
    fun recordKindToStringIsItsWireName() {
        for (kind in RecordKinds.all) {
            assertEquals(kind.name, kind.toString())
        }
    }

    @Test
    fun syncKindMembershipIsExactAndCaseSensitive() {
        assertTrue(SyncKinds.isCollection("plants"))
        assertFalse(SyncKinds.isCollection("Plants"))
        assertTrue(SyncKinds.isKnown("plants"))
        assertFalse(SyncKinds.isKnown("Plants"))
        assertTrue(SyncKinds.isKnown("settings"))
        assertFalse(SyncKinds.isCollection("settings"))
        assertFalse(SyncKinds.isKnown("unknown"))
        assertFalse(SyncKinds.isCollection("unknown"))
    }

    @Test
    fun syncConstantsMatchTheRegistry() {
        assertEquals("settings", SyncKinds.SETTINGS)
        assertEquals("photos", SyncKinds.PHOTOS)
        assertEquals("files", SyncKinds.FILES)
        assertEquals(SyncKinds.SETTINGS, RecordKinds.settings.name)
        assertEquals(SyncKinds.PHOTOS, RecordKinds.photos.name)
        assertEquals(SyncKinds.FILES, RecordKinds.files.name)
    }
}
