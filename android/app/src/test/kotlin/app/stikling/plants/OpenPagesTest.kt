package app.stikling.plants

import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class OpenPagesTest {

    @Test
    fun aPlantPageAtAPhotoRoundTrips() {
        val page = plantPageAtPhoto("plant-id", "photo-id")
        assertEquals("plant", page.substringBefore(':'))
        assertEquals("plant-id" to "photo-id", pageAtPhoto(page.substringAfter(':')))
    }

    @Test
    fun aPropagationPageAtAPhotoRoundTrips() {
        val page = propagationPageAtPhoto("batch-id", "photo-id")
        assertEquals("propagation", page.substringBefore(':'))
        assertEquals("batch-id" to "photo-id", pageAtPhoto(page.substringAfter(':')))
    }

    @Test
    fun aPlainPageHasNoPhotoAskedFor() {
        assertEquals("plant-id" to null, pageAtPhoto("plant-id"))
    }

    @Test
    fun anEmptyPhotoAskedForIsNoPhoto() {
        assertEquals("plant-id" to null, pageAtPhoto("plant-id?photo="))
    }

    @Test
    fun aPhotoIdWithSeparatorsCannotBreakTheRoute() {
        // A "|" would start a form and a "?" a related page, so they are escaped
        val page = plantPageAtPhoto("plant-id", "a|b?c")
        assertEquals(1, page.count { it == '?' })
        assertEquals(-1, page.indexOf('|'))
        assertEquals("plant-id" to "a|b?c", pageAtPhoto(page.substringAfter(':')))
    }
}
