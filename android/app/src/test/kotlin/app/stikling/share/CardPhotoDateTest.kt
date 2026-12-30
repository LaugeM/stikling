package app.stikling.share

import app.stikling.DisplayFormats
import app.stikling.core.settings.DateStyle
import java.time.LocalDate
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Test

class CardPhotoDateTest {
    private val day = LocalDate.of(2026, 12, 9)

    @Test fun anEnglishCardUsesTheSameDateChoiceAsThePlant() {
        val locale = Locale.US
        assertEquals("9 Dec 2026", cardPhotoFormatter(locale, DisplayFormats(DateStyle.DayFirst)).format(day))
        assertEquals("Dec 9, 2026", cardPhotoFormatter(locale, DisplayFormats(DateStyle.MonthFirst)).format(day))
        assertEquals("2026-12-09", cardPhotoFormatter(locale, DisplayFormats(DateStyle.YearFirst)).format(day))
    }

    @Test fun aDanishCardKeepsDanishMonthNamesWhenTheOrderChanges() {
        val locale = Locale.forLanguageTag("da-DK")
        assertEquals("9. dec. 2026", cardPhotoFormatter(locale, DisplayFormats(DateStyle.DayFirst)).format(day))
        assertEquals("dec. 9, 2026", cardPhotoFormatter(locale, DisplayFormats(DateStyle.MonthFirst)).format(day))
        assertEquals("2026-12-09", cardPhotoFormatter(locale, DisplayFormats(DateStyle.YearFirst)).format(day))
    }
}
