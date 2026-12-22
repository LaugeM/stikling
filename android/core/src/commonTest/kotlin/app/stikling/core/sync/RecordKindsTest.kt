package app.stikling.core.sync

import app.stikling.core.RecordKindsVector
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class RecordKindsTest {
    @Test
    fun theRegistryMatchesTheNamesOwnersAndContentFlagsInSyncOrder() {
        val expected = RecordKindsVector.kinds
        assertEquals(expected, RecordKinds.all)
        assertEquals(expected.map { it.name }, SyncKinds.all)
        assertEquals(expected.filter { it.owner == RecordOwner.Collection }.map { it.name }, SyncKinds.collection)
        assertEquals(expected.size, RecordKinds.all.distinctBy { it.name }.size)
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
