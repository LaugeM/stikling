package app.stikling.pots

import app.stikling.core.pots.LibraryMaterial
import app.stikling.core.pots.LibraryPot
import app.stikling.core.plantform.PlantFormUnits
import app.stikling.plantform.PlantFormText
import app.stikling.sitter.SitterAndroidWords
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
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
    fun aHeightHasTheDecimalSignOfTheTextsAlsoOnAPhoneInAnotherLanguage() {
        fun about(danish: Boolean) = PotsText(resources, danish, inches = false).about(LibraryPot(heightCm = "8.5"))
        assertTrue("8,5 cm" in about(true))
        // The app has no German, so the texts are in English
        RuntimeEnvironment.setQualifiers("de-rDE")
        assertTrue("8.5 cm" in about(false))
        assertEquals("7.5 L", PlantFormText(resources, false, PlantFormUnits()).litres(7.5))
        val sitter = SitterAndroidWords(RuntimeEnvironment.getApplication(), java.util.Locale.GERMANY, PlantFormUnits())
        assertEquals("2.5 cm", sitter.length(2.5))
    }

    @Test
    @Config(qualifiers = "en-rGB-w412dp-h907dp")
    fun englishTextSaysOtherAndIncludesTheHeight() {
        val text = PotsText(resources, danish = false, inches = false)
        assertEquals("Other", text.materialLabel(LibraryMaterial.Other))
        assertEquals("Other · 8 cm tall", text.about(LibraryPot(material = LibraryMaterial.Other, heightCm = "8")))
    }
}
