package app.stikling.pots

import app.stikling.core.pots.LibraryMaterial
import app.stikling.core.pots.LibraryPot
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "da-rDK-w412dp-h907dp")
class PotsTextTest {
    private val resources get() = RuntimeEnvironment.getApplication().resources

    @Test
    fun danishInputIsStoredWithAPointAndWithoutDisplayRounding() {
        val text = PotsText(resources, danish = true, inches = true)
        assertEquals("3.175", text.cmFromInput("1,25"))
        assertEquals("12.7", text.cmFromInput("5"))
        assertEquals("31.75", text.mmFromInput("1,25"))
        assertEquals("1,25", text.cmToInput("3.175"))
        assertEquals("1,25", text.mmToInput("31.75"))
    }

    @Test
    fun danishTextSaysOtherAndIncludesTheHeight() {
        val text = PotsText(resources, danish = true, inches = false)
        assertEquals("Andet", text.materialLabel(LibraryMaterial.Other))
        assertEquals("Andet · 8 cm høj", text.about(LibraryPot(material = LibraryMaterial.Other, heightCm = "8")))
    }

    @Test
    @Config(qualifiers = "en-rGB-w412dp-h907dp")
    fun englishTextSaysOtherAndIncludesTheHeight() {
        val text = PotsText(resources, danish = false, inches = false)
        assertEquals("Other", text.materialLabel(LibraryMaterial.Other))
        assertEquals("Other · 8 cm tall", text.about(LibraryPot(material = LibraryMaterial.Other, heightCm = "8")))
    }
}
