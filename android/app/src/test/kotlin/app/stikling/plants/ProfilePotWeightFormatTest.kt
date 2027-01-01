package app.stikling.plants

import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Test

class ProfilePotWeightFormatTest {
    @Test fun dryAndWateredWeightsUseTheSameUnitsAsTheAppWithoutChangingStoredGrams() {
        val en = ProfileAmountFormats(Locale.ENGLISH)
        val da = ProfileAmountFormats(Locale.forLanguageTag("da"))
        assertEquals("1,320", en.weight(1320.toBigDecimal(), false))
        assertEquals("1.320", da.weight(1320.toBigDecimal(), false))
        assertEquals("46.6", en.weight(1320.toBigDecimal(), true))
        assertEquals("46,6", da.weight(1320.toBigDecimal(), true))
    }
}
