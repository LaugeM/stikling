package app.stikling.plants

import app.stikling.core.care.CareKind
import app.stikling.core.model.OwnCareKind
import app.stikling.core.plants.CareChoice
import app.stikling.core.today.HarvestUnit
import app.stikling.today.TodayRecords.day
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test

class CareFormTest {
    private fun dose(id: String, amount: Double) = buildJsonObject { put("productId", id); put("name", id); put("amount", amount); put("future", 1) }
    private val silica = CareChoice("silica", "Silica", listOf(dose("silica", 0.5)))
    private val green = CareChoice("green", "Green", listOf(dose("green", 2.0)))
    private val mix = CareChoice("mix", "Mix", silica.doses + green.doses)
    private val form = CareForm("Fertilised", CareKind.Fertilised)

    @Test
    fun anotherKindClearsWhatDoesNotBelongToItAndKeepsTheNote() {
        val typed = form.toggleFeed(mix).copy(water = "2", ec = "1", ph = "6", notes = "Weak", day = day(-1))
        val pruned = typed.pick(CareKind.Pruned)

        assertEquals(CareForm("Pruned", CareKind.Pruned, day = day(-1), notes = "Weak"), pruned)
        assertNull(form.pick(CareKind.MoistureReading).copy(moisture = 4).pick(CareKind.Rotated).moisture)
        assertNull(form.pickReservoir().copy(level = 50).pick(CareKind.Rotated).level)
        assertEquals("", form.pick(CareKind.Harvested).copy(harvest = "3").pick(CareKind.Pruned).harvest)
        // Topping up takes a feed as well, so what was typed stays
        assertEquals("2", typed.pick(CareKind.ToppedUp).water)
    }

    @Test
    fun aSubmissionDoesNotDependOnTheLanguageThatDisplaysItsValues() {
        val opening = "00000000-0000-4000-8000-000000000071"
        val plain = CareForm("Watered", CareKind.Watered)
        assertEquals(plain.submissionTicket(opening), plain.copy(danish = true).submissionTicket(opening))
        assertTrue(plain.submissionTicket(opening) != plain.copy(notes = "Rain").submissionTicket(opening))
        assertTrue(plain.submissionTicket(opening) != plain.copy(day = day(0)).submissionTicket(opening))

        val english = CareForm("ToppedUp", CareKind.ToppedUp, day = day(-1), water = "1.25")
        val danish = english.copy(danish = true, water = "1,25")
        assertEquals(english.entry(day(0)), danish.entry(day(0)))
        assertEquals(english.submissionTicket(opening), danish.submissionTicket(opening))
        val interpretedDifferently = english.copy(danish = true, water = "1.250")
        assertTrue(english.entry(day(0)).waterLitres != interpretedDifferently.entry(day(0)).waterLitres)
        assertTrue(english.submissionTicket(opening) != interpretedDifferently.submissionTicket(opening))
    }

    @Test
    fun howAnEmptyFieldIsShownIsNotSomethingTyped() {
        fun same(changed: CareForm) = changed.withoutChoicesOfView() == form.withoutChoicesOfView()
        assertTrue(same(form.copy(readings = true, millilitres = true, other = true, harvestUnit = HarvestUnit.Pieces)))

        assertFalse(same(form.copy(millilitres = true, water = "200")))
        assertFalse(same(form.copy(harvestUnit = HarvestUnit.Pieces, harvest = "3")))
        assertFalse(same(form.toggleOther().toggleProduct(silica)))
        assertFalse(same(form.copy(ec = "1")))
        assertFalse(same(form.copy(day = day(-1))))
        assertFalse(same(form.pick(CareKind.Rotated)))
    }

    @Test
    fun aFeedPutsItsProductsInAndTakesThemOutAgain() {
        val fed = form.toggleFeed(mix)
        assertEquals("mix" to "Mix", fed.feedId to fed.feedName)
        assertEquals(listOf("0.5", "2.0"), fed.amounts)
        assertEquals(form, fed.toggleFeed(mix))

        val less = fed.toggleProduct(silica)
        assertEquals("mix", less.feedId)
        assertEquals(green.doses, less.doses)
        assertNull(less.toggleProduct(green).feedId)

        val other = fed.toggleOther()
        assertTrue(other.other && other.doses.isEmpty() && other.feedId == null)
        assertTrue(other.showsProducts(listOf(mix)))
        assertFalse(form.showsProducts(listOf(mix)))
        assertTrue(form.showsProducts(emptyList()))
    }

    @Test
    fun aDoseKeepsItsOtherFieldsAndGetsTheTypedAmount() {
        val entry = form.toggleFeed(mix).amount(0, "0,75").amount(1, "").entry(day(0))

        assertEquals("0.75", entry.products[0]["amount"].toString())
        assertEquals("1", entry.products[0]["future"].toString())
        assertEquals(JsonNull, entry.products[1]["amount"])
    }

    @Test
    fun numbersTakeACommaAndMillilitresAreSavedAsLitres() {
        val entry = form.copy(water = "250", millilitres = true, ec = "1,20", ph = "6.5").entry(day(0))
        assertEquals(listOf("0.25", "1.2", "6.5"), listOf(entry.waterLitres, entry.ec, entry.ph))
        assertEquals("1.5", form.copy(water = "1,5").entry(day(0)).waterLitres)
        assertNull(form.copy(water = "0").entry(day(0)).waterLitres)
        assertEquals("100", form.copy(water = "100").entry(day(0)).waterLitres)
    }

    @Test
    fun numbersReadThousandsInTheLanguagesOwnMarks() {
        val danish = form.copy(danish = true)
        assertEquals("1500", danish.copy(water = "1.500").entry(day(0)).waterLitres)
        assertEquals("1.5", danish.copy(water = "1,5").entry(day(0)).waterLitres)
        assertEquals("1500", form.copy(water = "1,500").entry(day(0)).waterLitres)
        assertEquals("1.5", form.copy(water = "1.5").entry(day(0)).waterLitres)

        val harvest = form.pick(CareKind.Harvested)
        assertEquals("1500", harvest.copy(danish = true, harvest = "1.500").entry(day(0)).harvestAmount)
        assertEquals("1.5", harvest.copy(danish = true, harvest = "1,5").entry(day(0)).harvestAmount)
        assertEquals("1500", harvest.copy(harvest = "1,500").entry(day(0)).harvestAmount)
        assertEquals("1.5", harvest.copy(harvest = "1.5").entry(day(0)).harvestAmount)

        val fed = form.toggleFeed(mix)
        assertEquals("1500", fed.copy(danish = true).amount(0, "1.500").entry(day(0)).products[0]["amount"].toString())
        assertEquals("1.5", fed.copy(danish = true).amount(0, "1,5").entry(day(0)).products[0]["amount"].toString())
        assertEquals("1500", fed.amount(0, "1,500").entry(day(0)).products[0]["amount"].toString())
        assertEquals("1.5", fed.amount(0, "1.5").entry(day(0)).products[0]["amount"].toString())

        assertFalse(danish.copy(water = "-1.500").ready)
        assertFalse(form.copy(water = "-1,500").ready)
    }

    @Test
    fun danishThousandsOfMillilitresAreSavedAsLitres() {
        assertEquals("1.5", form.copy(danish = true, water = "1.500", millilitres = true).entry(day(0)).waterLitres)
    }

    @Test
    fun ecAndPhHaveNoThousandsInEitherLanguage() {
        for (danish in listOf(true, false)) {
            val inLanguage = form.copy(danish = danish)
            assertEquals("6.5", inLanguage.copy(ec = "6.5").entry(day(0)).ec)
            assertEquals("6.5", inLanguage.copy(ec = "6,5").entry(day(0)).ec)
            assertEquals("6.5", inLanguage.copy(ph = "6.5").entry(day(0)).ph)
            assertEquals("6.5", inLanguage.copy(ph = "6,5").entry(day(0)).ph)
            // A group of three digits reads as thousands and is out of range, so it is refused
            val thousands = if (danish) "6.500" else "6,500"
            assertFalse(inLanguage.copy(ec = thousands).ready)
            assertFalse(inLanguage.copy(ph = thousands).ready)
        }
    }

    @Test
    fun aFormThatCannotBeSavedIsNotReady() {
        assertTrue(form.ready)
        for (wrong in listOf(form.copy(water = "a lot"), form.copy(water = "-1"), form.copy(ec = "21"), form.copy(ph = "14.1"),
            form.toggleFeed(mix).amount(0, "x"), form.pick(CareKind.MoistureReading), form.pickReservoir(),
            form.pick(CareKind.Harvested).copy(harvest = "0"))) assertFalse(wrong.toString(), wrong.ready)
        assertTrue(form.copy(ph = "14", ec = "20").ready)
        assertTrue(form.pick(CareKind.MoistureReading).copy(moisture = 0).ready)
        assertTrue(form.pickReservoir().copy(level = 0).ready)
    }

    @Test
    fun aHarvestHasAUnitOnlyWithAnAmountAndAnotherUnitStartsOver() {
        val harvest = form.pick(CareKind.Harvested)
        assertNull(harvest.entry(day(0)).harvestUnit)
        val grams = harvest.copy(harvest = "40")
        assertEquals(HarvestUnit.Grams, grams.entry(day(0)).harvestUnit)
        assertEquals("", grams.unit(HarvestUnit.Pieces).harvest)
        assertEquals("40", grams.unit(HarvestUnit.Grams).harvest)
    }

    @Test
    fun aKindOfYourOwnIsSavedAsTheKindItCountsAs() {
        val misted = form.pick(OwnCareKind("own", "Misted ")).entry(day(0))
        assertEquals(Triple(CareKind.Rotated, "own", "Misted"), Triple(misted.kind, misted.ownKindId, misted.ownKindName))
        val rain = form.pick(OwnCareKind("rain", "Rain", CareKind.Watered)).entry(day(0))
        assertEquals(CareKind.Watered, rain.kind)
        assertNull(form.pick(OwnCareKind("rain", "Rain")).pick(CareKind.Watered).entry(day(0)).ownKindId)
    }

    @Test
    fun noDayIsTheDayItIsSaved() {
        assertEquals(day(0), form.entry(day(0)).occurredOn)
        assertEquals(day(-5), form.copy(day = day(-5)).entry(day(0)).occurredOn)
    }

    @Test
    fun theFormSurvivesBeingSaved() {
        val full = form.toggleFeed(mix).amount(0, "0,75").copy(day = day(-1), water = "2", notes = "Weak")
        assertEquals(full, Json.decodeFromString<CareForm>(Json.encodeToString(full)))
    }
}
