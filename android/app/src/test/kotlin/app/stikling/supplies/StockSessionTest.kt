package app.stikling.supplies

import app.stikling.ActiveRecords
import app.stikling.account.Login
import app.stikling.core.edits.AskFirst
import app.stikling.core.edits.EditAnswers
import app.stikling.core.edits.EditChoice
import app.stikling.core.edits.EditQuestion
import app.stikling.core.stock.ShelfLevel
import app.stikling.core.stock.ShoppingLine
import app.stikling.core.stock.StockKind
import app.stikling.core.stock.StockUnit
import app.stikling.core.stock.StockWords
import app.stikling.core.storage.MainSpaces
import app.stikling.core.storage.RawRecord
import app.stikling.core.storage.RecordStore
import app.stikling.core.sync.CollectionRole
import app.stikling.storage.contract.MemoryRecordStore
import java.util.concurrent.atomic.AtomicInteger
import kotlin.time.Clock
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant
import kotlinx.coroutines.runBlocking
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

private val space = MainSpaces.collection

private fun id(n: Int) = "abcdef00-1234-4567-89ab-${n.toString().padStart(12, '0')}"

/** Counts the writes, and can fail them. */
private class GatedStore(private val inner: MemoryRecordStore) : RecordStore by inner {
    val saves = AtomicInteger()
    var fails = false

    override suspend fun saveLocal(records: List<RawRecord>) {
        saves.incrementAndGet()
        if (fails) error("The database failed")
        inner.saveLocal(records)
    }
}

class StockSessionTest {
    private val memory = MemoryRecordStore()
    private val store = GatedStore(memory)
    private var current = true
    private var sent = 0
    private val words = StockWords(emptyList(), emptyList()) { "Pot" }

    // Two marks at the same moment have no order, so every look at the clock is a second later
    private var time = Instant.parse("2026-12-21T12:00:00Z")
    private val clock = object : Clock {
        override fun now() = time.also { time += 1.seconds }
    }

    private fun session(role: CollectionRole = CollectionRole.Editor, login: Login? = null) = StockSession(
        store, ActiveRecords(login = login, role = role), clock, TimeZone.UTC, isCurrent = { current }, saved = { sent++ },
    )

    private fun put(kind: String, n: Int, json: String) = runBlocking {
        memory.saveLocal(listOf(RawRecord.read(space, kind, """{"id":"${id(n)}",$json}""")))
    }

    private fun leca(more: String = "") = put("supplies", 1, """"name":"LECA","kind":"Mixing","unit":"Litres"$more""")

    private fun rows(kind: String): List<JsonObject> = runBlocking { memory.list(space, kind) }.map { it.data }
    private fun live(kind: String) = rows(kind).filter { it.text("deletedAt") == null }
    private fun JsonObject.text(field: String) = this[field]?.jsonPrimitive?.contentOrNull

    private fun shelf() = runBlocking { session().stock("en", words).shelf }
    private fun list() = runBlocking { session().shopping("en", words).shelf }
    private fun row() = shelf().supplies.single()

    private fun run(session: StockSession = session(), change: suspend StockSession.() -> Unit) = runBlocking { session.change() }
    private fun refused(session: StockSession = session(), change: suspend StockSession.() -> Unit) =
        checkNotNull(runCatching { run(session, change) }.exceptionOrNull())

    @Test
    fun tickingOrRemovingALooseLineNeverActsOnAStockItemWithTheSameId() {
        leca()
        run { setLevel(id(1), ShelfLevel.Low); add(id(1), "Synthetic labels") }
        val loose = list().toBuy.single { it.item != null }
        val stock = list().toBuy.single { it.supply != null }
        run { tick(loose) }
        assertTrue(refused { tick(loose) } is StockGoneException)
        assertEquals(listOf("LECA"), list().toBuy.map { it.name })
        assertEquals(listOf("Synthetic labels"), list().boughtToday.map { it.name })
        assertEquals(1, live("supplyEntries").size)
        run { undo(list().boughtToday.single()); remove(loose); remove(loose) }
        assertTrue(live("shoppingItems").isEmpty())
        assertEquals(listOf("LECA"), list().toBuy.map { it.name })
        run { tick(stock) }
        assertTrue(refused { tick(stock) } is StockGoneException)
        assertEquals(listOf("LECA"), list().boughtToday.map { it.name })
        assertEquals(1, live("supplyEntries").count { it.text("kind") == "Bought" })
    }

    @Test
    fun aNewSupplyIsSavedOnceWithItsLevel() {
        val sheet = SupplySheet.new().let { it.copy(fields = it.fields.copy(name = " LECA ", keeps = "6"), level = ShelfLevel.Low) }
        run { save(sheet) }
        // The same sheet again, as after a stop right after the save
        run { save(sheet) }

        val saved = rows("supplies").single()
        assertEquals(sheet.key, saved.text("id"))
        assertEquals("LECA", saved.text("name"))
        assertEquals("6", saved.text("keepsMonths"))
        assertEquals("RunningLow", rows("supplyEntries").single().text("kind"))
        assertEquals(ShelfLevel.Low, row().level)
        assertEquals(listOf("LECA"), list().toBuy.map { it.name })
    }

    @Test
    fun aProductAlreadyInTheStockKeepsWhatAnotherDeviceWrote() {
        put("products", 5, """"name":"Fern food"""")
        val sheet = SupplySheet.new()
        val product = runBlocking { memory.list(space, "products") }.single()
        val picked = sheet.copy(fields = sheet.fields.pick(StockKind.Water).pick(product))
        run { save(picked) }
        val first = rows("supplies").single()
        assertEquals(id(5), first.text("productId"))

        val edit = SupplySheet.edit(row())
        run { save(edit.copy(fields = edit.fields.copy(notes = "Top shelf"))) }
        // Another device picks the same product without having seen the supply
        run { save(picked.copy(key = id(50))) }

        val saved = rows("supplies").single()
        assertEquals(first.text("id"), saved.text("id"))
        assertEquals("Top shelf", saved.text("notes"))
    }

    @Test
    fun anEditKeepsWhatAnotherDeviceChangedAndUnknownFields() {
        leca()
        val sheet = SupplySheet.edit(row())
        leca(""","notes":"From another device","future":"stays"""")
        run { save(sheet.copy(fields = sheet.fields.copy(name = "LECA 8-16 mm", unit = StockUnit.Packs))) }

        val saved = rows("supplies").single()
        assertEquals("LECA 8-16 mm", saved.text("name"))
        assertEquals("Packs", saved.text("unit"))
        assertEquals("From another device", saved.text("notes"))
        assertEquals("stays", saved.text("future"))
    }

    @Test
    fun aSupplyThatIsGoneIsSaidAndNotMadeAgain() {
        leca()
        val row = row()
        leca(""","deletedAt":"2026-12-21T10:00:00Z"""")

        assertEquals(EditQuestion.Deleted, asked { save(SupplySheet.edit(row).let { it.copy(fields = it.fields.copy(name = "Pebbles")) }) })
        assertTrue(refused { setLevel(id(1), ShelfLevel.Out) } is StockGoneException)
        assertTrue(refused { save(BoughtSheet.new(row)) } is StockGoneException)
        assertTrue(refused { save(CountSheet.of(row).copy(amount = "3")) } is StockGoneException)
        // Someone else deleting it first is what was asked for
        run { delete(id(1)) }
        assertEquals(0, store.saves.get())
        assertEquals("LECA", rows("supplies").single().text("name"))
    }

    private fun asked(change: suspend StockSession.() -> Unit) = (refused(change = change) as AskFirst).question
    private fun conflicts(change: suspend StockSession.() -> Unit) = (asked(change) as EditQuestion.Newer).conflicts.map { it.unit.name }

    @Test
    fun aNoteThatWasChangedElsewhereTooIsAskedAbout() {
        leca(""","notes":"Bottom shelf"""")
        val sheet = SupplySheet.edit(row())
        leca(""","notes":"From another device"""")

        assertEquals(listOf("notes"), conflicts { save(sheet.copy(fields = sheet.fields.copy(notes = "Top shelf"))) })
        assertEquals("From another device", rows("supplies").single().text("notes"))
        assertEquals(0, store.saves.get())
    }

    @Test
    fun theNameAndTheKindOfASupplyAreAskedAboutAsOne() {
        leca()
        val sheet = SupplySheet.edit(row())
        put("supplies", 1, """"name":"LECA","kind":"Other","unit":"Litres"""")

        assertEquals(listOf("kind+productId+name"), conflicts { save(sheet.copy(fields = sheet.fields.copy(name = "Pebbles"))) })
        assertEquals("LECA", rows("supplies").single().text("name"))
    }

    @Test
    fun aPriceThatWasChangedElsewhereTooIsAskedAbout() {
        run { add(id(20), "Labels") }
        run { tick(list().toBuy.single()) }
        val sheet = details(list().boughtToday.single())
        run { save(sheet.copy(fields = sheet.fields.copy(price = "30"))) }
        val writes = store.saves.get()

        assertEquals(listOf("price"), conflicts { save(sheet.copy(fields = sheet.fields.copy(price = "35"))) })
        assertEquals("30", rows("shoppingItems").single().text("price"))
        assertEquals(writes, store.saves.get())
    }

    @Test
    fun aDeletedSupplyComesBackWithWhatWasTyped() {
        leca(""","notes":"Bottom shelf","future":"stays"""")
        val sheet = SupplySheet.edit(row()).let { it.copy(fields = it.fields.copy(name = "Pebbles")) }
        put("supplies", 1, """"updatedAt":"2026-12-21T11:00:00Z","deletedAt":"2026-12-21T11:00:00Z"""")

        assertEquals(EditQuestion.Deleted, asked { save(sheet) })
        run { save(sheet, EditAnswers(bringBack = true)) }
        val saved = live("supplies").single()
        assertEquals("Pebbles", saved.text("name"))
        assertEquals("Bottom shelf", saved.text("notes"))
        assertEquals("stays", saved.text("future"))
    }

    @Test
    fun aPurchaseTakenBackElsewhereIsNotTickedOffAgain() {
        run { add(id(20), "Labels") }
        run { tick(list().toBuy.single()) }
        val line = list().boughtToday.single()
        val sheet = details(line)
        run { undo(line) }
        run { save(sheet.copy(fields = sheet.fields.copy(price = "30"))) }

        assertEquals(null, rows("shoppingItems").single().text("boughtAt"))
        assertEquals("30", rows("shoppingItems").single().text("price"))
        assertEquals(listOf("Labels"), list().toBuy.map { it.name })
    }

    @Test
    fun aSellerThatIsNotKeptIsNotMade() {
        run { add(id(20), "Labels") }
        run { tick(list().toBuy.single()) }
        val sheet = details(list().boughtToday.single())
        run { save(sheet.copy(fields = sheet.fields.copy(seller = "Garden centre"))) }

        val other = sheet.copy(fields = sheet.fields.copy(seller = "Market"))
        val conflict = (asked { save(other) } as EditQuestion.Newer).conflicts.single()
        assertEquals("sellerId", conflict.unit.name)
        run { save(other, EditAnswers().pick(conflict, EditChoice.Newer)) }
        assertEquals(listOf("Garden centre"), rows("sellers").map { it.text("name") })
        run { save(other, EditAnswers().pick(conflict, EditChoice.Mine)) }
        assertEquals(2, rows("sellers").size)
    }

    /** Bought from "Market" once, and that seller is deleted now. A new one of the name can't get the id made from it. */
    private fun marketIsDeleted() {
        run { add(id(21), "Trays") }
        run { tick(list().toBuy.single()) }
        val sheet = details(list().boughtToday.single())
        run { save(sheet.copy(fields = sheet.fields.copy(seller = "Market"))) }
        val gone = JsonObject(rows("sellers").single() + ("deletedAt" to JsonPrimitive("2026-12-21T13:00:00Z")))
        runBlocking { memory.saveLocal(listOf(RawRecord.read(space, "sellers", gone.toString()))) }
    }

    @Test
    fun theNewerSellerIsKeptAlsoWhenADeletedOneHadTheNameThatWasTyped() {
        marketIsDeleted()
        run { add(id(20), "Labels") }
        run { tick(list().toBuy.single()) }
        fun labels() = rows("shoppingItems").single { it.text("text") == "Labels" }
        val sheet = details(list().boughtToday.first { it.name == "Labels" })
        run { save(sheet.copy(fields = sheet.fields.copy(seller = "Garden centre"))) }
        val centre = live("sellers").single().text("id")

        val other = sheet.copy(fields = sheet.fields.copy(seller = "Market"))
        val conflict = (asked { save(other) } as EditQuestion.Newer).conflicts.single()
        run { save(other, EditAnswers().pick(conflict, EditChoice.Newer)) }
        assertEquals(centre, labels().text("sellerId"))
        assertEquals(1, live("sellers").size)

        run { save(other, EditAnswers().pick(conflict, EditChoice.Mine)) }
        assertEquals(labels().text("sellerId"), live("sellers").single { it.text("name") == "Market" }.text("id"))
    }

    @Test
    fun aPurchaseThatComesBackBringsItsDeletedSupply() {
        leca(""","future":"stays"""")
        run { setLevel(id(1), ShelfLevel.Out) }
        run { tick(list().toBuy.single()) }
        val sheet = details(list().boughtToday.single()).let { it.copy(fields = it.fields.copy(price = "30")) }
        run { delete(id(1)) }

        assertEquals(EditQuestion.Deleted, asked { save(sheet) })
        assertTrue(live("supplies").isEmpty())
        run { save(sheet, EditAnswers(bringBack = true)) }
        assertEquals("30", live("supplyEntries").single().text("price"))
        assertEquals("stays", live("supplies").single().text("future"))
        assertEquals(listOf("LECA"), list().boughtToday.map { it.name })
    }

    @Test
    fun onlyPurchasesAndCountsAreSaidToBeLostWithASupply() {
        leca()
        run { setLevel(id(1), ShelfLevel.Low) }
        assertFalse(SupplySheet.edit(row()).hadMarks)
        run { save(CountSheet.of(row()).copy(amount = "3")) }
        assertTrue(SupplySheet.edit(row()).hadMarks)
    }

    @Test
    fun aPurchaseIsWrittenOnceAndMakesTheSeller() {
        leca()
        run { setLevel(id(1), ShelfLevel.Out) }
        val sheet = BoughtSheet.new(row()).let {
            it.copy(fields = BoughtFields(LocalDate(2026, 12, 20), "2,5", "45", "Plant shop"))
        }
        run { save(sheet) }
        run { save(sheet) }

        val seller = live("sellers").single()
        assertEquals("Plant shop", seller.text("name"))
        val bought = live("supplyEntries").single { it.text("kind") == "Bought" }
        assertEquals(sheet.key, bought.text("id"))
        assertEquals("2.5", bought.text("amount"))
        assertEquals("45", bought.text("price"))
        assertEquals(seller.text("id"), bought.text("sellerId"))
        assertTrue(bought.text("at")!!.startsWith("2026-12-20"))
    }

    @Test
    fun aKnownSellerIsUsedAgain() {
        leca()
        put("sellers", 7, """"name":"Plant shop"""")
        run { save(BoughtSheet.new(row()).let { it.copy(fields = it.fields.copy(seller = "plant shop")) }) }
        assertEquals(id(7), live("supplyEntries").single().text("sellerId"))
        assertEquals(1, rows("sellers").size)
    }

    @Test
    fun countingNoneLeftPutsItOnTheList() {
        leca()
        val sheet = CountSheet.of(row()).copy(amount = "0")
        run { save(sheet) }
        run { save(sheet) }
        assertEquals("0", rows("supplyEntries").single().text("amount"))
        assertEquals(ShelfLevel.Out, row().level)
        assertEquals(1, list().toBuy.size)
    }

    @Test
    fun aLineIsAddedOnceTickedOffAndPutBack() {
        run { add(id(20), " Sticky traps ") }
        run { add(id(20), " Sticky traps ") }
        assertEquals("Sticky traps", rows("shoppingItems").single().text("text"))

        val line = list().toBuy.single()
        run { tick(line) }
        assertNotNull(rows("shoppingItems").single().text("boughtAt"))
        assertEquals(listOf("Sticky traps"), list().boughtToday.map { it.name })
        // Ticked off here and on another device: once is enough
        val before = store.saves.get()
        assertTrue(refused { tick(line) } is StockGoneException)
        assertEquals(before, store.saves.get())

        run { undo(list().boughtToday.single()) }
        assertNull(rows("shoppingItems").single().text("boughtAt"))
        run { remove(list().toBuy.single()) }
        assertTrue(refused { tick(line) } is StockGoneException)
        assertTrue(list().toBuy.isEmpty())
    }

    @Test
    fun tickingOffASupplyMarksItAsBoughtAndUndoPutsItBack() {
        leca()
        run { setLevel(id(1), ShelfLevel.Low) }
        run { tick(list().toBuy.single()) }
        assertEquals(ShelfLevel.Have, row().level)
        run { undo(list().boughtToday.single()) }
        assertEquals(ShelfLevel.Low, row().level)
        assertEquals(listOf("LECA"), list().toBuy.map { it.name })
    }

    private fun details(line: ShoppingLine): BoughtSheet = BoughtSheet.edit(line, session().boughtStart(line), null)

    @Test
    fun theDetailsOfAPurchaseKeepWhatAnotherDeviceAdded() {
        run { add(id(20), "Labels") }
        run { tick(list().toBuy.single()) }
        val sheet = details(list().boughtToday.single())
        // Another device writes the price while the sheet is open
        run { save(details(list().boughtToday.single()).let { it.copy(fields = it.fields.copy(price = "30")) }) }
        run { save(sheet.copy(fields = sheet.fields.copy(amount = "4"))) }

        val saved = rows("shoppingItems").single()
        assertEquals("4", saved.text("amount"))
        assertEquals("30", saved.text("price"))
    }

    @Test
    fun thePotsOwnedGoUpOnlyTheFirstTimeAnAmountIsWritten() {
        put("pots", 9, """"group":"Nursery","owned":2""")
        put("shoppingItems", 20, """"text":"Pot","potId":"${id(9)}","boughtAt":"2026-12-21T08:00:00Z"""")
        fun owned() = rows("pots").single().text("owned")

        val first = details(list().boughtToday.single())
        assertTrue(first.offersPots)
        run { save(first.copy(fields = first.fields.copy(amount = "3"))) }
        assertEquals("5", owned())
        // The same sheet saved again after a stop
        run { save(first.copy(fields = first.fields.copy(amount = "3"))) }
        assertEquals("5", owned())

        val second = details(list().boughtToday.single())
        assertEquals(false, second.offersPots)
        run { save(second.copy(fields = second.fields.copy(amount = "4"))) }
        assertEquals("5", owned())
    }

    @Test
    fun deletingTakesItsHistoryAndItsPlaceOnTheListWithIt() {
        leca()
        run { setLevel(id(1), ShelfLevel.Out) }
        run { delete(id(1)) }
        assertTrue(live("supplies").isEmpty())
        assertTrue(live("supplyEntries").isEmpty())
        assertTrue(list().toBuy.isEmpty())
    }

    @Test
    fun viewersAndHelpersCannotWrite() {
        leca()
        for (role in listOf(CollectionRole.Viewer, CollectionRole.Helper)) {
            val session = session(role, Login("synthetic"))
            refused(session) { setLevel(id(1), ShelfLevel.Out) }
            refused(session) { add(id(20), "Labels") }
            refused(session) { save(SupplySheet.new().let { it.copy(fields = it.fields.copy(name = "Perlite")) }) }
            refused(session) { delete(id(1)) }
        }
        assertEquals(0, store.saves.get())
        assertEquals(0, sent)
    }

    @Test
    fun aFailedSaveAndASwitchedCollectionAreNotSent() {
        leca()
        store.fails = true
        refused { setLevel(id(1), ShelfLevel.Out) }
        store.fails = false
        current = false
        refused { setLevel(id(1), ShelfLevel.Out) }
        assertEquals(1, store.saves.get())
        assertEquals(0, sent)
        assertEquals(ShelfLevel.Have, row().level)
    }

    @Test
    fun quantitiesFollowTheWebDecimalBoxAndAPriceNeverGuessesThousands() {
        leca()
        for (danish in listOf(true, false)) {
            for ((typed, stored) in listOf("1.500" to "1.5", "1,500" to "1.5", ",5" to "0.5",
                "1,5" to "1.5", "1500.50" to "1500.5", "1500,50" to "1500.5")) {
                val bought = BoughtSheet.new(row(), danish).let { it.copy(fields = it.fields.copy(amount = typed, price = "7,50")) }
                run { save(bought) }
                val record = live("supplyEntries").single { it.text("id") == bought.key }
                assertEquals(stored, record.text("amount"))
                assertEquals("7.5", record.text("price"))
                val count = CountSheet.of(row(), danish).copy(amount = typed)
                run { save(count) }
                assertEquals(stored, live("supplyEntries").single { it.text("id") == count.key }.text("amount"))
            }
            for (typed in listOf("1.500", "1,500", "1.500,50", "1,500.50")) {
                val bought = BoughtSheet.new(row(), danish).let { it.copy(fields = it.fields.copy(price = typed)) }
                assertTrue(bought.priceWrong)
                assertTrue(refused { save(bought) } is IllegalArgumentException)
                assertFalse(live("supplyEntries").any { it.text("id") == bought.key })
            }
        }
    }

    @Test
    fun aNegativeNumberIsRefused() {
        leca()
        for (danish in listOf(true, false)) {
            val count = CountSheet.of(row(), danish).copy(amount = "-1")
            assertTrue(count.isWrong)
            assertNull(count.counted)
            val bought = BoughtSheet.new(row(), danish).let { it.copy(fields = it.fields.copy(amount = "-1", price = "-1.500")) }
            assertTrue(bought.amountWrong)
            assertTrue(bought.priceWrong)
        }
    }

    @Test
    fun aStoredNumberNobodyTouchedIsSavedAsItWas() {
        leca()
        put("supplyEntries", 11, """"supplyId":"${id(1)}","kind":"Counted","at":"2026-12-20T08:00:00Z","amount":1234.5678""")
        put("shoppingItems", 20, """"text":"Labels","boughtAt":"2026-12-21T08:00:00Z","amount":1234.5678,"price":1234.5678""")

        val count = CountSheet.of(row(), danish = true)
        assertEquals("1234,5678", count.amount)
        assertFalse(count.changed)
        run { save(count) }
        assertEquals("1234.5678", live("supplyEntries").single { it.text("id") == count.key }.text("amount"))

        val line = list().boughtToday.single()
        val bought = BoughtSheet.edit(line, session().boughtStart(line), null, danish = true)
        assertEquals("1234,5678", bought.fields.price)
        assertFalse(bought.changed)
        run { save(bought.copy(fields = bought.fields.copy(seller = "Plant shop"))) }
        val saved = rows("shoppingItems").single()
        assertEquals("1234.5678", saved.text("amount"))
        assertEquals("1234.5678", saved.text("price"))
    }

    @Test
    fun aPurchaseReadTheDayBeforeCanStillBeUndone() {
        leca()
        run { setLevel(id(1), ShelfLevel.Low) }
        run { add(id(20), "Labels") }
        for (line in list().toBuy) run { tick(line) }
        val yesterday = list().boughtToday
        assertEquals(2, yesterday.size)
        time += 1.days
        assertTrue(list().boughtToday.isEmpty())

        for (line in yesterday) run { undo(line) }
        assertEquals(listOf("LECA", "Labels"), list().toBuy.map { it.name })
        // Taken back already, as another device could have, so nothing more is written
        val before = store.saves.get()
        for (line in yesterday) run { undo(line) }
        assertEquals(before, store.saves.get())
    }

    @Test
    fun aPurchaseWhoseDayIsSpelledAnotherWayCanBeUndone() {
        run { add(id(20), "Labels") }
        run { tick(list().toBuy.single()) }
        val data = rows("shoppingItems").single()
        val spelled = JsonObject(data - "boughtAt" + ("BoughtAt" to data.getValue("boughtAt")))
        runBlocking { memory.saveLocal(listOf(RawRecord.read(space, "shoppingItems", spelled.toString()))) }

        run { undo(list().boughtToday.single()) }

        assertEquals(listOf("Labels"), list().toBuy.map { it.name })
    }
}
