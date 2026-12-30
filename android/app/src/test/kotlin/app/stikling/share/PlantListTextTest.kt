package app.stikling.share

import app.stikling.core.model.NameQualifier
import app.stikling.core.plants.PlantReader
import app.stikling.core.storage.MainSpaces
import app.stikling.core.storage.RawRecord
import app.stikling.storage.contract.MemoryRecordStore
import kotlinx.coroutines.runBlocking
import kotlinx.datetime.TimeZone
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PlantListTextTest {

    private val labels = PlantShareLabels(
        unnamedPlant = "Unnamed plant",
        markCuttings = "Cuttings to spare",
        markUpForSwap = "Up for swap",
        footer = "Kept in Stikling, stikling.app",
    )

    private val noEveryday: (String?, String?, String?) -> String? = { _, _, _ -> null }

    private fun plant(
        nickname: String? = null,
        genus: String? = null,
        species: String? = null,
        cultivar: String? = null,
        qualifier: NameQualifier? = null,
        note: String? = null,
        number: String? = null,
        active: Boolean = true,
        spare: String? = null,
    ) = SharePlant(nickname, genus, species, cultivar, qualifier, note, number, active, spare)

    private fun build(
        plants: List<SharePlant>,
        everyday: (String?, String?, String?) -> String? = noEveryday,
        nicknames: Boolean = false,
        footer: Boolean = true,
        language: String = "en",
    ) = PlantListText.build(
        plants, everyday, labels, PlantShareOptions(nicknames, footer), language,
    )

    @Test
    fun botanicalNameCapitalizesGenusAndLowercasesSpecies() {
        val text = build(listOf(plant(genus = "MONSTERA", species = "DELICIOSA")), footer = false)
        assertEquals("Monstera deliciosa", text)
    }

    @Test
    fun cultivarIsQuoted() {
        val text = build(listOf(plant(genus = "Monstera", species = "deliciosa", cultivar = "Thai Constellation")), footer = false)
        assertEquals("Monstera deliciosa 'Thai Constellation'", text)
    }

    @Test
    fun cultivarQuotesAreStrippedBeforeRequoting() {
        val text = build(listOf(plant(genus = "Monstera", cultivar = "'Thai'")), footer = false)
        assertEquals("Monstera 'Thai'", text)
    }

    @Test
    fun nameNoteComesLast() {
        val text = build(listOf(plant(genus = "Monstera", species = "deliciosa", note = "Variegated")), footer = false)
        assertEquals("Monstera deliciosa Variegated", text)
    }

    @Test
    fun cfQualifierAddsCfBeforeSpecies() {
        val text = build(listOf(plant(genus = "Monstera", species = "deliciosa", qualifier = NameQualifier.Cf)), footer = false)
        assertEquals("Monstera cf. deliciosa", text)
    }

    @Test
    fun affQualifierAddsAffBeforeSpecies() {
        val text = build(listOf(plant(genus = "Monstera", species = "deliciosa", qualifier = NameQualifier.Aff)), footer = false)
        assertEquals("Monstera aff. deliciosa", text)
    }

    @Test
    fun spQualifierDropsSpeciesAndAddsSp() {
        val text = build(listOf(plant(genus = "Monstera", species = "deliciosa", qualifier = NameQualifier.Sp)), footer = false)
        assertEquals("Monstera sp.", text)
    }

    @Test
    fun unknownQualifierDropsSpecies() {
        val text = build(listOf(plant(genus = "Monstera", species = "deliciosa", qualifier = NameQualifier.Unknown)), footer = false)
        assertEquals("Monstera", text)
    }

    @Test
    fun unnamedPlantFallsBackToNickname() {
        val text = build(listOf(plant(nickname = "Mint")), footer = false)
        assertEquals("Mint", text)
    }

    @Test
    fun unnamedPlantWithoutNicknameUsesLabel() {
        val text = build(listOf(plant()), footer = false)
        assertEquals("Unnamed plant", text)
    }

    @Test
    fun everydayNameGoesInParentheses() {
        val everyday: (String?, String?, String?) -> String? = { g, s, _ ->
            if (g == "Monstera" && s == "deliciosa") "Swiss cheese plant" else null
        }
        val text = build(listOf(plant(genus = "Monstera", species = "deliciosa")), everyday = everyday, footer = false)
        assertEquals("Monstera deliciosa (Swiss cheese plant)", text)
    }

    @Test
    fun everydayLookupSkipsSpeciesForSpQualifier() {
        var lookedUpSpecies: String? = "not-set"
        val everyday: (String?, String?, String?) -> String? = { _, s, _ ->
            lookedUpSpecies = s
            null
        }
        build(listOf(plant(genus = "Monstera", species = "deliciosa", qualifier = NameQualifier.Sp)),
            everyday = everyday, footer = false)
        assertEquals(null, lookedUpSpecies)
    }

    @Test
    fun nicknamesAreOffByDefault() {
        val text = build(listOf(plant(nickname = "Monty", genus = "Monstera")), footer = false)
        assertEquals("Monstera", text)
    }

    @Test
    fun nicknamesAreQuotedWhenEnabled() {
        val text = build(listOf(plant(nickname = "Monty", genus = "Monstera")), nicknames = true, footer = false)
        assertEquals("Monstera \"Monty\"", text)
    }

    @Test
    fun blankNicknameIsIgnored() {
        val text = build(listOf(plant(nickname = "  ", genus = "Monstera")), nicknames = true, footer = false)
        assertEquals("Monstera", text)
    }

    @Test
    fun collectionNumberIsNormalizedAndPrefixed() {
        val text = build(listOf(plant(genus = "Monstera", number = "  #ABC-123  ")), footer = false)
        assertEquals("#abc-123 Monstera", text)
    }

    @Test
    fun blankCollectionNumberIsOmitted() {
        val text = build(listOf(plant(genus = "Monstera", number = "  ")), footer = false)
        assertEquals("Monstera", text)
    }

    @Test
    fun identicalPlantsAreGroupedWithCount() {
        val text = build(listOf(
            plant(genus = "Monstera", species = "deliciosa"),
            plant(genus = "Monstera", species = "deliciosa"),
            plant(genus = "Monstera", species = "deliciosa"),
        ), footer = false)
        assertEquals("Monstera deliciosa ×3", text)
    }

    @Test
    fun sameNameDifferentNumbersStaySeparate() {
        val text = build(listOf(
            plant(genus = "Monstera", number = "1"),
            plant(genus = "Monstera", number = "2"),
        ), footer = false)
        assertEquals("#1 Monstera\n#2 Monstera", text)
    }

    @Test
    fun spareMarkIsAppendedLowercase() {
        val text = build(listOf(plant(genus = "Monstera", spare = "CuttingsToSpare")), footer = false)
        assertEquals("Monstera, cuttings to spare", text)
    }

    @Test
    fun upForSwapMarkIsAppendedLowercase() {
        val text = build(listOf(plant(genus = "Monstera", spare = "UpForSwap")), footer = false)
        assertEquals("Monstera, up for swap", text)
    }

    @Test
    fun spareMarkRequiresActivePlant() {
        val text = build(listOf(plant(genus = "Monstera", active = false, spare = "CuttingsToSpare")), footer = false)
        assertEquals("Monstera", text)
    }

    @Test
    fun sameNameAndNumberWithDifferentMarksStaySeparate() {
        val text = build(listOf(
            plant(genus = "Monstera", number = "1", spare = "CuttingsToSpare"),
            plant(genus = "Monstera", number = "1", spare = "UpForSwap"),
        ), footer = false)
        assertEquals("#1 Monstera, cuttings to spare\n#1 Monstera, up for swap", text)
    }

    @Test
    fun footerIsAddedByDefault() {
        val text = build(listOf(plant(genus = "Monstera")))
        assertEquals("Monstera\n\nKept in Stikling, stikling.app", text)
    }

    @Test
    fun footerCanBeTurnedOff() {
        val text = build(listOf(plant(genus = "Monstera")), footer = false)
        assertEquals("Monstera", text)
    }

    @Test
    fun footerAloneWhenNoPlants() {
        val text = build(emptyList())
        assertEquals("Kept in Stikling, stikling.app", text)
    }

    @Test
    fun emptyListWithoutFooterIsEmpty() {
        val text = build(emptyList(), footer = false)
        assertEquals("", text)
    }

    @Test
    fun plantsAreSortedByNameCaseInsensitive() {
        val text = build(listOf(
            plant(genus = "zoo"),
            plant(genus = "Aloe"),
            plant(genus = "monstera"),
        ), footer = false)
        assertEquals("Aloe\nMonstera\nZoo", text)
    }

    @Test
    fun sameNameSortsByNumber() {
        val text = build(listOf(
            plant(genus = "Monstera", number = "b"),
            plant(genus = "Monstera", number = "a"),
        ), footer = false)
        assertEquals("#a Monstera\n#b Monstera", text)
    }

    @Test
    fun selectionNeverWidensWhenSyncRemovesTheSelectedPlant() = runBlocking {
        val store = MemoryRecordStore()
        val space = MainSpaces.collection
        fun row(n: Int, genus: String, spare: String) = RawRecord.read(space, "plants",
            """{"id":"00000000-0000-4000-8000-00000000000$n","genus":"$genus","spare":"$spare",
                "notes":"private","nickname":"private","source":"private","price":91,"tags":["private"]}""")
        val chosen = row(1, "Mint", "UpForSwap")
        store.saveLocal(listOf(chosen, row(2, "Aloe", "private")))
        val all = PlantReader(store, space, TimeZone.UTC).load("en").rows
        val visible = all.filter { it.plant.id != chosen.key.id }
        val ids = listOf(chosen.key.id)
        assertEquals("Aloe", build(plantsToShare(all, visible, emptyList()), footer = false))
        assertEquals("Mint, up for swap", build(plantsToShare(all, visible, ids), footer = false))
        assertTrue(plantsToShare(visible, visible, ids).isEmpty())
    }

    @Test
    fun swapMarksInAWebBackupReachTheSharedText() = runBlocking {
        val store = MemoryRecordStore()
        val space = MainSpaces.collection
        fun row(n: Int, name: String, mark: String) = RawRecord.read(space, "plants",
            """{"id":"00000000-0000-4000-8000-00000000000$n","genus":"$name","spare":$mark}""")
        store.saveLocal(listOf(row(1, "Aloe", "1"), row(2, "Mint", "\"cuttingstospare\""),
            row(3, "Fern", "null")))
        val all = PlantReader(store, space, TimeZone.UTC).load("en").rows
        assertEquals("Aloe, up for swap\nFern\nMint, cuttings to spare",
            build(plantsToShare(all, all, emptyList()), footer = false))
    }

    @Test
    fun danishLabelsProduceDanishMarks() {
        val daLabels = PlantShareLabels(
            unnamedPlant = "Plante uden navn",
            markCuttings = "Stiklinger til overs",
            markUpForSwap = "Til bytte",
            footer = "Samlet i Stikling, stikling.app",
        )
        val text = PlantListText.build(
            listOf(plant(genus = "Monstera", spare = "CuttingsToSpare")),
            noEveryday, daLabels, PlantShareOptions(footer = true), "da",
        )
        assertEquals("Monstera, stiklinger til overs\n\nSamlet i Stikling, stikling.app", text)
    }

    @Test
    fun danishUnnamedPlantUsesDanishLabel() {
        val daLabels = PlantShareLabels(
            unnamedPlant = "Plante uden navn",
            markCuttings = "Stiklinger til overs",
            markUpForSwap = "Til bytte",
            footer = "Samlet i Stikling, stikling.app",
        )
        val text = PlantListText.build(
            listOf(plant()), noEveryday, daLabels, PlantShareOptions(footer = false), "da",
        )
        assertEquals("Plante uden navn", text)
    }
}
