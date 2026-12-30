package app.stikling.share

import android.content.Context
import java.io.File
import kotlinx.serialization.json.*
import androidx.test.core.app.ApplicationProvider
import kotlinx.datetime.LocalDate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "en-rGB")
class CardWordsTest {
    private val en get() = ApplicationProvider.getApplicationContext<Context>().cardText()

    @Test fun cardOutcomesMatchTheWebInEnglish() = checkOutcomes("en")

    @Test
    @Config(qualifiers = "da-rDK")
    fun cardOutcomesMatchTheWebInDanish() = checkOutcomes("da")

    private fun checkOutcomes(lang: String) {
        val dir = checkNotNull(System.getenv("STIKLING_GOLDEN_VECTORS"))
        val cases = Json.parseToJsonElement(File(dir, "share-card-outcomes.json").readText())
            .jsonObject.getValue("cases").jsonArray.map { it.jsonObject }
            .filter { it.getValue("input").jsonObject.getValue("lang").jsonPrimitive.content == lang }
        check(cases.isNotEmpty())
        val text = ApplicationProvider.getApplicationContext<Context>().cardText()
        for (case in cases) {
            val input = case.getValue("input").jsonObject
            val expected = case.getValue("expected").jsonObject
            val day = LocalDate.parse(input.getValue("today").jsonPrimitive.content)
            val actual = cardWords(input.getValue("data").jsonObject, true, day, null, null, 0, text)
            assertEquals(case.getValue("name").jsonPrimitive.content,
                CardWords(expected["line"]?.jsonPrimitive?.contentOrNull,
                    expected["number"]?.jsonPrimitive?.intOrNull, expected["caption"]?.jsonPrimitive?.contentOrNull), actual)
        }
    }

    @Test fun pairUsesWholeMonthsAndYearsAndOmitsTheSameDay() {
        val start = LocalDate(2023, 1, 31)
        assertEquals("", apart(start, start, en))
        assertEquals("1 day apart.", apart(start, LocalDate(2023, 2, 1), en))
        assertEquals("8 months apart.", apart(start, LocalDate(2023, 10, 30), en))
        assertEquals("2 years apart.", apart(start, LocalDate(2025, 1, 31), en))
    }

    private fun propagation(
        type: String = "Cutting",
        stage: String = "Rooting",
        startedOn: String = "2024-06-01",
        medium: String = "Soil",
        firstRootOn: String? = null,
        firstGerminatedOn: String? = null,
        rootedOn: String? = null,
        finishedOn: String? = null,
        initialCount: Int = 1,
        pottedUpCount: Int = 0,
        splitOffCount: Int = 0,
    ): JsonObject = buildJsonObject {
        put("type", type)
        put("stage", stage)
        put("startedOn", startedOn)
        put("medium", medium)
        firstRootOn?.let { put("firstRootOn", it) }
        firstGerminatedOn?.let { put("firstGerminatedOn", it) }
        rootedOn?.let { put("rootedOn", it) }
        finishedOn?.let { put("finishedOn", it) }
        put("initialCount", initialCount)
        put("pottedUpCount", pottedUpCount)
        put("splitOffCount", splitOffCount)
    }

    private fun plant(
        origin: String? = null,
        status: String = "Active",
        acquiredOn: String? = null,
        pottedWithPlantId: String? = null,
        livesElsewhere: Boolean = false,
    ): JsonObject = buildJsonObject {
        origin?.let { put("origin", it) }
        put("status", status)
        acquiredOn?.let { put("acquiredOn", it) }
        pottedWithPlantId?.let { put("pottedWithPlantId", it) }
        put("livesElsewhere", livesElsewhere)
    }

    // --- Propagation line tests ---

    @Test fun activeCuttingWithFirstRootShowsFirstRootsDay() {
        val data = propagation(firstRootOn = "2024-06-15")
        val result = cardWords(data, true, LocalDate(2024, 6, 20), null, null, 0, en)
        assertEquals("Cutting, first roots on day 14 in soil.", result.line)
        assertEquals(14, result.number)
        assertEquals("days to root", result.caption)
    }

    @Test fun activeSeedWithFirstGerminatedShowsFirstSeedlingDay() {
        val data = propagation(type = "Seed", firstGerminatedOn = "2024-06-10")
        val result = cardWords(data, true, LocalDate(2024, 6, 20), null, null, 0, en)
        assertEquals("Seeds, first seedling on day 9 in soil.", result.line)
        assertEquals(9, result.number)
        assertEquals("days to come up", result.caption)
    }

    @Test fun activeCuttingWithRootedOnFallbackShowsRootedInDays() {
        val data = propagation(rootedOn = "2024-06-15", medium = "Water")
        val result = cardWords(data, true, LocalDate(2024, 6, 20), null, null, 0, en)
        assertEquals("Cutting, rooted in 14 days in water.", result.line)
        assertEquals(14, result.number)
        assertEquals("days to root", result.caption)
    }

    @Test fun activePropagationStartedTodayShowsStartedToday() {
        val data = propagation(stage = "Started", startedOn = "2024-06-15")
        val result = cardWords(data, true, LocalDate(2024, 6, 15), null, null, 0, en)
        assertEquals("Cutting, started today in soil.", result.line)
        assertNull(result.number)
        assertNull(result.caption)
    }

    @Test fun activePropagationDayNShowsDayCount() {
        val data = propagation(stage = "Started", medium = "Leca")
        val result = cardWords(data, true, LocalDate(2024, 6, 15), null, null, 0, en)
        assertEquals("Cutting, day 14 in LECA.", result.line)
        assertEquals(14, result.number)
        assertEquals("days so far", result.caption)
    }

    @Test fun activePropagationWithParentNameShowsFromMy() {
        val data = propagation(firstRootOn = "2024-06-15")
        val result = cardWords(data, true, LocalDate(2024, 6, 20), "Monstera", null, 0, en)
        assertEquals("Cutting from my Monstera, first roots on day 14 in soil.", result.line)
    }

    @Test fun donePropagationWithSignShowsRootedInDays() {
        val data = propagation(stage = "Done", firstRootOn = "2024-06-15", finishedOn = "2024-07-01")
        val result = cardWords(data, true, LocalDate(2024, 7, 5), null, null, 0, en)
        assertEquals("Cutting, rooted in 14 days in soil.", result.line)
        assertEquals(14, result.number)
        assertEquals("days to root", result.caption)
    }

    @Test fun donePropagationWithoutSignShowsPottedUpAfter() {
        val data = propagation(stage = "Done", finishedOn = "2024-07-01", pottedUpCount = 1)
        val result = cardWords(data, true, LocalDate(2024, 7, 5), null, null, 0, en)
        assertEquals("Cutting, potted up after 30 days in soil.", result.line)
        assertEquals(30, result.number)
        assertEquals("days to pot up", result.caption)
    }

    @Test fun failedPropagationWithSignAddsItDidntMakeIt() {
        val data = propagation(stage = "Failed", firstRootOn = "2024-06-15", finishedOn = "2024-07-01")
        val result = cardWords(data, true, LocalDate(2024, 7, 5), null, null, 0, en)
        assertEquals("Cutting, rooted in 14 days in soil. It didn't make it.", result.line)
        assertEquals(14, result.number)
        assertEquals("days to root", result.caption)
    }

    @Test fun failedPropagationWithoutSignShowsDidntMakeItAfter() {
        val data = propagation(stage = "Failed", finishedOn = "2024-07-01")
        val result = cardWords(data, true, LocalDate(2024, 7, 5), null, null, 0, en)
        assertEquals("Cutting, didn't make it after 30 days in soil.", result.line)
        assertEquals(30, result.number)
        assertEquals("days it ran", result.caption)
    }

    @Test fun donePropagationWithPottedUpCountShowsSomePottedUp() {
        val data = propagation(
            stage = "Done",
            firstRootOn = "2024-06-15",
            finishedOn = "2024-07-01",
            initialCount = 3,
            pottedUpCount = 2,
        )
        val result = cardWords(data, true, LocalDate(2024, 7, 5), null, null, 0, en)
        assertEquals("Cutting, rooted in 14 days in soil. 2 of 3 potted up.", result.line)
    }

    @Test fun donePropagationWithoutFinishedOnHasNoFigure() {
        val data = propagation(stage = "Done", pottedUpCount = 1)
        val result = cardWords(data, true, LocalDate(2024, 7, 5), null, null, 0, en)
        assertEquals("Cutting, potted up in soil.", result.line)
        assertNull(result.number)
        assertNull(result.caption)
    }

    // --- Plant line tests ---

    @Test fun plantWithParentNameShowsPropagatedFromMy() {
        val data = plant(acquiredOn = "2024-06-12")
        val result = cardWords(data, false, LocalDate(2024, 7, 1), "Monstera", null, 0, en)
        assertEquals("Propagated from my Monstera. With me since 12 Jun 2024.", result.line)
    }

    @Test fun plantWithGiftOriginShowsAGift() {
        val data = plant(origin = "Gift", acquiredOn = "2024-06-12")
        val result = cardWords(data, false, LocalDate(2024, 7, 1), null, null, 0, en)
        assertEquals("A gift. With me since 12 Jun 2024.", result.line)
    }

    @Test fun plantWithSwapOriginShowsFromASwap() {
        val data = plant(origin = "Swap", acquiredOn = "2024-06-12")
        val result = cardWords(data, false, LocalDate(2024, 7, 1), null, null, 0, en)
        assertEquals("From a swap. With me since 12 Jun 2024.", result.line)
    }

    @Test fun plantWithGrownFromSeedOriginShowsGrownFromSeed() {
        val data = plant(origin = "GrownFromSeed", acquiredOn = "2024-06-12")
        val result = cardWords(data, false, LocalDate(2024, 7, 1), null, null, 0, en)
        assertEquals("Grown from seed. With me since 12 Jun 2024.", result.line)
    }

    @Test fun plantWithFromPropagationShowsRootedInfo() {
        val data = plant(acquiredOn = "2024-06-12")
        val from = propagation(startedOn = "2024-05-01", firstRootOn = "2024-05-15")
        val result = cardWords(data, false, LocalDate(2024, 7, 1), null, from, 0, en)
        assertEquals("Rooted in 14 days in soil. With me since 12 Jun 2024.", result.line)
    }

    @Test fun plantWithParentAndFromJoinsOriginAndRooted() {
        val data = plant(acquiredOn = "2024-06-12")
        val from = propagation(startedOn = "2024-05-01", firstRootOn = "2024-05-15")
        val result = cardWords(data, false, LocalDate(2024, 7, 1), "Monstera", from, 0, en)
        assertEquals("Propagated from my Monstera, rooted in 14 days in soil. With me since 12 Jun 2024.", result.line)
    }

    @Test fun plantWithMonthPrecisionAcquiredOnFormatsMonthYear() {
        val data = plant(acquiredOn = "2024-06")
        val result = cardWords(data, false, LocalDate(2024, 7, 1), null, null, 0, en)
        assertEquals("With me since June 2024.", result.line)
    }

    @Test fun plantWithYearPrecisionAcquiredOnPassesThrough() {
        val data = plant(acquiredOn = "2024")
        val result = cardWords(data, false, LocalDate(2024, 7, 1), null, null, 0, en)
        assertEquals("With me since 2024.", result.line)
    }

    @Test fun plantNotInCollectionOmitsWithMeSince() {
        val data = plant(status = "GivenAway", acquiredOn = "2024-06-12")
        val result = cardWords(data, false, LocalDate(2024, 7, 1), null, null, 0, en)
        assertNull(result.line)
    }

    @Test fun plantLivesElsewhereOmitsWithMeSince() {
        val data = plant(acquiredOn = "2024-06-12", livesElsewhere = true)
        val result = cardWords(data, false, LocalDate(2024, 7, 1), null, null, 0, en)
        assertNull(result.line)
    }

    // --- Plant figure tests ---

    @Test fun plantFigureWithTakenShowsPropagationCount() {
        val data = plant()
        val result = cardWords(data, false, LocalDate(2024, 7, 1), null, null, 3, en)
        assertEquals(3, result.number)
        assertEquals("propagations", result.caption)
    }

    @Test fun plantFigureWithTakenOneShowsSingular() {
        val data = plant()
        val result = cardWords(data, false, LocalDate(2024, 7, 1), null, null, 1, en)
        assertEquals(1, result.number)
        assertEquals("propagation", result.caption)
    }

    @Test fun plantFigureWithFromSignShowsDaysToRoot() {
        val data = plant()
        val from = propagation(startedOn = "2024-05-01", firstRootOn = "2024-05-15")
        val result = cardWords(data, false, LocalDate(2024, 7, 1), null, from, 0, en)
        assertEquals(14, result.number)
        assertEquals("days to root", result.caption)
    }

    @Test fun plantFigureDaysWithMeUnderSixtyDays() {
        val data = plant(acquiredOn = "2024-06-12")
        val result = cardWords(data, false, LocalDate(2024, 7, 1), null, null, 0, en)
        assertEquals(19, result.number)
        assertEquals("days with me", result.caption)
    }

    @Test fun plantFigureMonthsWithMeUnderTwentyFourMonths() {
        val data = plant(acquiredOn = "2024-01-12")
        val result = cardWords(data, false, LocalDate(2024, 7, 1), null, null, 0, en)
        assertEquals(5, result.number)
        assertEquals("months with me", result.caption)
    }

    @Test fun plantFigureYearsWithMeOverTwentyFourMonths() {
        val data = plant(acquiredOn = "2022-01-12")
        val result = cardWords(data, false, LocalDate(2024, 7, 1), null, null, 0, en)
        assertEquals(2, result.number)
        assertEquals("years with me", result.caption)
    }

    @Test fun plantFigureMonthPrecisionAcquiredOnHasNoFigure() {
        val data = plant(acquiredOn = "2024-06")
        val result = cardWords(data, false, LocalDate(2024, 7, 1), null, null, 0, en)
        assertNull(result.number)
        assertNull(result.caption)
    }

    // --- Day suffix tests ---

    @Test fun daySuffixPropagationShowsDayNumber() {
        val data = propagation(startedOn = "2024-06-01")
        val result = daySuffix(data, true, LocalDate(2024, 6, 15), en)
        assertEquals(" · day 14", result)
    }

    @Test fun daySuffixPropagationBeforeStartIsEmpty() {
        val data = propagation(startedOn = "2024-06-15")
        val result = daySuffix(data, true, LocalDate(2024, 6, 1), en)
        assertEquals("", result)
    }

    @Test fun daySuffixPropagationWithoutStartIsEmpty() {
        val data = buildJsonObject { put("type", "Cutting") }
        val result = daySuffix(data, true, LocalDate(2024, 6, 15), en)
        assertEquals("", result)
    }

    @Test fun daySuffixPlantFirstDay() {
        val data = plant(acquiredOn = "2024-06-12")
        val result = daySuffix(data, false, LocalDate(2024, 6, 12), en)
        assertEquals(" · first day", result)
    }

    @Test fun daySuffixPlantDays() {
        val data = plant(acquiredOn = "2024-06-12")
        val result = daySuffix(data, false, LocalDate(2024, 6, 20), en)
        assertEquals(" · 8 days", result)
    }

    @Test fun daySuffixPlantOneDay() {
        val data = plant(acquiredOn = "2024-06-12")
        val result = daySuffix(data, false, LocalDate(2024, 6, 13), en)
        assertEquals(" · 1 day", result)
    }

    @Test fun daySuffixPlantMonths() {
        val data = plant(acquiredOn = "2024-01-12")
        val result = daySuffix(data, false, LocalDate(2024, 6, 12), en)
        assertEquals(" · 5 mo", result)
    }

    @Test fun daySuffixPlantYears() {
        val data = plant(acquiredOn = "2022-06-12")
        val result = daySuffix(data, false, LocalDate(2024, 6, 12), en)
        assertEquals(" · 2 yr", result)
    }

    @Test fun daySuffixPlantYearsAndMonths() {
        val data = plant(acquiredOn = "2022-01-12")
        val result = daySuffix(data, false, LocalDate(2024, 6, 12), en)
        assertEquals(" · 2 yr 5 mo", result)
    }

    @Test fun daySuffixPlantYearPrecisionIsEmpty() {
        val data = plant(acquiredOn = "2024")
        val result = daySuffix(data, false, LocalDate(2024, 6, 12), en)
        assertEquals("", result)
    }

    @Test fun daySuffixPlantMonthPrecisionUnderOneMonthIsEmpty() {
        val data = plant(acquiredOn = "2024-06")
        val result = daySuffix(data, false, LocalDate(2024, 6, 12), en)
        assertEquals("", result)
    }

    @Test fun daySuffixPlantBeforeAcquisitionIsEmpty() {
        val data = plant(acquiredOn = "2024-06-12")
        val result = daySuffix(data, false, LocalDate(2024, 6, 1), en)
        assertEquals("", result)
    }

    @Test fun daySuffixPlantWithoutAcquiredOnIsEmpty() {
        val data = plant()
        val result = daySuffix(data, false, LocalDate(2024, 6, 12), en)
        assertEquals("", result)
    }
}
