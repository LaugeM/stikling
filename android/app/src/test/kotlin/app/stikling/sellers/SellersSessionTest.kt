package app.stikling.sellers

import app.stikling.core.edits.AskFirst
import app.stikling.core.edits.EditAnswers
import app.stikling.core.edits.EditChoice
import app.stikling.core.edits.EditQuestion
import app.stikling.core.storage.webField
import app.stikling.ActiveRecords
import app.stikling.account.Login
import app.stikling.core.sellers.SellerKind
import app.stikling.core.storage.MainSpaces
import app.stikling.core.storage.RawRecord
import app.stikling.core.storage.RecordStore
import app.stikling.core.sync.CollectionRole
import app.stikling.storage.contract.MemoryRecordStore
import java.util.concurrent.atomic.AtomicInteger
import kotlin.time.Clock
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Instant
import kotlinx.coroutines.runBlocking
import kotlinx.datetime.TimeZone
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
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

class SellersSessionTest {
    private val memory = MemoryRecordStore()
    private val store = GatedStore(memory)
    private var current = true
    private var sent = 0
    private var time = Instant.parse("2026-12-21T12:00:00Z")
    private val clock = object : Clock {
        override fun now() = time
    }

    private fun session(role: CollectionRole = CollectionRole.Editor, login: Login? = null) = SellersSession(
        store, ActiveRecords(login = login, role = role), clock, TimeZone.UTC,
        isCurrent = { current }, saved = { sent++ },
    )

    private fun put(kind: String, n: Int, json: String) = runBlocking {
        memory.saveLocal(listOf(RawRecord.read(space, kind, """{"id":"${id(n)}",$json}""")))
    }

    private fun seller(n: Int, name: String, more: String = "") =
        put("sellers", n, """"name":"$name","kind":"Shop","createdAt":"2026-12-01T00:00:00.0000000+00:00","updatedAt":"2026-12-01T00:00:00.0000000+00:00","deletedAt":null$more""")

    private fun plant(n: Int, seller: Int, source: String, more: String = "") =
        put("plants", n, """"nickname":"P$n","source":"$source","sellerId":"${id(seller)}","origin":"Purchased","createdAt":"2026-12-01T00:00:00.0000000+00:00","updatedAt":"2026-12-01T00:00:00.0000000+00:00","deletedAt":null$more""")

    private fun propagation(n: Int, seller: Int, source: String, more: String = "") =
        put("propagations", n, """"nickname":"B$n","source":"$source","sellerId":"${id(seller)}","origin":"Purchased","createdAt":"2026-12-01T00:00:00.0000000+00:00","updatedAt":"2026-12-01T00:00:00.0000000+00:00","deletedAt":null$more""")

    private fun rows(kind: String): List<JsonObject> = runBlocking { memory.list(space, kind) }.map { it.data }
    private fun live(kind: String) = rows(kind).filter { it.text("deletedAt") == null }
    private fun JsonObject.text(field: String) = this[field]?.jsonPrimitive?.contentOrNull

    private fun load(sellerId: String? = null) = runBlocking { session().load("en", sellerId) }

    private fun opened(sellerId: String): OpenedSeller {
        val detail = load(sellerId).detail!!
        return OpenedSeller(detail.entry.seller.name, detail.entry.kind, detail.entry.notes, detail.row)
    }

    @Test
    fun aRenameAlsoRenamesItOnItsPlantsAndPropagations() {
        seller(1, "Plant shop")
        plant(11, 1, "Plant shop")
        propagation(21, 1, "Plant shop")
        val opened = opened(id(1))

        runBlocking {
            session().save(id(1), "Garden centre", SellerKind.Shop, null, opened)
        }

        assertEquals("Garden centre", live("sellers").single().text("name"))
        assertEquals("Garden centre", live("plants").single().text("source"))
        assertEquals("Garden centre", live("propagations").single().text("source"))
        assertEquals(id(1), live("plants").single().text("sellerId"))
        // The seller, the plant and the propagation in one single save
        assertEquals(1, store.saves.get())
        assertEquals(1, sent)
    }

    @Test
    fun aSecondSaveOfTheSameValuesWritesNothing() {
        seller(1, "Plant shop")
        val opened = opened(id(1))
        runBlocking { session().save(id(1), "Garden centre", SellerKind.Shop, "By the station", opened) }
        val stored = rows("sellers")
        time += 1.minutes

        // The slow second tap, from the form as it opened, and one from the form as it starts again.
        for (form in listOf(opened, opened(id(1)))) {
            runBlocking { session().save(id(1), "Garden centre", SellerKind.Shop, "By the station", form) }
        }

        assertEquals(stored, rows("sellers"))
        assertEquals(1, store.saves.get())
        assertEquals(1, sent)
    }

    @Test
    fun fieldsInAnotherLetterCaseAreReadAndWrittenAsThePagesReadThem() {
        put("sellers", 1, """"Name":"Plant shop","kind":"Shop","createdAt":"2026-12-01T00:00:00.0000000+00:00","updatedAt":"2026-12-01T00:00:00.0000000+00:00","deletedAt":null""")
        put("plants", 11, """"nickname":"P11","Source":"Plant shop","SellerId":"${id(1)}","origin":"Purchased","createdAt":"2026-12-01T00:00:00.0000000+00:00","updatedAt":"2026-12-01T00:00:00.0000000+00:00","deletedAt":null""")
        val opened = opened(id(1))

        runBlocking { session().save(id(1), "Garden centre", SellerKind.Shop, null, opened) }

        val seller = live("sellers").single()
        assertEquals("Garden centre", seller.webField("name")?.jsonPrimitive?.content)
        assertEquals(1, seller.keys.count { it.equals("Name", ignoreCase = true) })
        val plant = live("plants").single()
        assertEquals("Garden centre", plant.webField("source")?.jsonPrimitive?.content)
        assertEquals(1, plant.keys.count { it.equals("Source", ignoreCase = true) })
    }

    @Test
    fun aMergeIntoASellerThatIsGoneSavesNothing() {
        seller(1, "Plant shop")

        val refused = runCatching { runBlocking { session().merge(id(1), id(2)) } }

        assertTrue(refused.exceptionOrNull() is SellerTargetGoneException)
        assertEquals(0, store.saves.get())
        assertEquals(0, sent)
    }

    @Test
    fun anEditKeepsAnUnknownField() {
        seller(1, "Plant shop", ""","future":"stays"""")
        val opened = opened(id(1))

        runBlocking {
            session().save(id(1), "Plant shop", SellerKind.OnlineShop, "New notes", opened)
        }

        val saved = live("sellers").single()
        assertEquals("OnlineShop", saved.text("kind"))
        assertEquals("New notes", saved.text("notes"))
        assertEquals("stays", saved.text("future"))
    }

    @Test
    fun anEditOnTopOfAnotherDevicesChangeKeepsWhatThePersonDidNotTouch() {
        seller(1, "Plant shop")
        val opened = opened(id(1))
        // Another device changed the notes while the form was open
        put("sellers", 1, """"name":"Plant shop","kind":"Shop","notes":"From another device","createdAt":"2026-12-01T00:00:00.0000000+00:00","updatedAt":"2026-12-21T11:00:00.0000000+00:00","deletedAt":null""")

        // The person changed only the name
        runBlocking {
            session().save(id(1), "Garden centre", SellerKind.Shop, null, opened)
        }

        val saved = live("sellers").single()
        assertEquals("Garden centre", saved.text("name"))
        assertEquals("From another device", saved.text("notes"))
    }

    @Test
    fun aSellerDeletedElsewhereIsAskedAbout() {
        seller(1, "Plant shop")
        val opened = opened(id(1))
        // Another device deleted the seller
        put("sellers", 1, """"name":"Plant shop","kind":"Shop","deletedAt":"2026-12-21T11:00:00.0000000+00:00","createdAt":"2026-12-01T00:00:00.0000000+00:00","updatedAt":"2026-12-21T11:00:00.0000000+00:00"""")

        assertEquals(EditQuestion.Deleted, (saving("Garden centre", null, opened) as AskFirst).question)
        assertEquals(0, store.saves.get())
        assertEquals(0, sent)

        val back = saving("Garden centre", null, opened, EditAnswers(bringBack = true))

        assertEquals(null, back)
        assertEquals("Garden centre", live("sellers").single().text("name"))
        assertEquals(1, store.saves.get())
    }

    @Test
    fun aSellerMissingElsewhereIsNotBroughtBack() {
        val refused = runCatching {
            runBlocking {
                session().save(id(9), "Garden centre", SellerKind.Shop, null,
                    OpenedSeller("Plant shop", SellerKind.Shop, null))
            }
        }

        assertTrue(refused.isFailure)
        assertTrue(refused.exceptionOrNull() is SellerGoneException)
        assertEquals(0, store.saves.get())
    }

    @Test
    fun mergeMovesEverythingAndTheOldIdOpensTheTarget() {
        seller(1, "Plant shop")
        seller(2, "Garden centre")
        plant(11, 1, "Plant shop")
        propagation(21, 1, "Plant shop")
        plant(12, 2, "Garden centre")

        runBlocking { session().merge(id(1), id(2)) }

        // The old seller is merged into the target and deleted
        val old = rows("sellers").first { it.text("id") == id(1) }
        assertEquals(id(2), old.text("mergedIntoId"))
        assertNotEquals(null, old.text("deletedAt"))

        // Everything moved to the target
        assertEquals(id(2), live("plants").first { it.text("id") == id(11) }.text("sellerId"))
        assertEquals("Garden centre", live("plants").first { it.text("id") == id(11) }.text("source"))
        assertEquals(id(2), live("propagations").single().text("sellerId"))
        assertEquals("Garden centre", live("propagations").single().text("source"))

        // The old id opens the target
        val pages = load(id(1))
        assertEquals(id(2), pages.redirect)
        assertEquals(1, sent)
    }

    @Test
    fun deleteUnlinksPlantsAndPropagationsAndDeletesTheSeller() {
        seller(1, "Plant shop")
        plant(11, 1, "Plant shop")
        propagation(21, 1, "Plant shop")

        runBlocking { session().remove(id(1), id(1)) }

        // The seller is deleted. A deleted stand-in with the same name is also written,
        // so the name is not reused for a different seller.
        val seller = rows("sellers").first { it.text("id") == id(1) }
        assertNotEquals(null, seller.text("deletedAt"))
        assertTrue(live("sellers").isEmpty())

        // The plants and propagations keep the name written on them but no longer link
        val plant = live("plants").single()
        assertNull(plant.text("sellerId"))
        assertEquals("Plant shop", plant.text("source"))
        val propagation = live("propagations").single()
        assertNull(propagation.text("sellerId"))
        assertEquals("Plant shop", propagation.text("source"))
        assertEquals(1, sent)
    }

    @Test
    fun aViewerAndAHelperCantWrite() {
        seller(1, "Plant shop")
        seller(2, "Garden centre")
        val opened = opened(id(1))
        for (role in listOf(CollectionRole.Viewer, CollectionRole.Helper)) {
            val session = session(role, Login("synthetic"))
            assertTrue(runCatching {
                runBlocking { session.save(id(1), "Garden centre", SellerKind.Shop, null, opened) }
            }.isFailure)
            assertTrue(runCatching {
                runBlocking { session.merge(id(1), id(2)) }
            }.isFailure)
            assertTrue(runCatching {
                runBlocking { session.remove(id(1), id(1)) }
            }.isFailure)
        }
        assertEquals(0, store.saves.get())
        assertEquals(0, sent)
    }

    @Test
    fun nothingIsSavedAfterAChangeOfCollection() {
        seller(1, "Plant shop")
        val opened = opened(id(1))
        current = false

        val refused = runCatching {
            runBlocking { session().save(id(1), "Garden centre", SellerKind.Shop, null, opened) }
        }

        assertTrue(refused.isFailure)
        assertEquals(0, store.saves.get())
        assertEquals(0, sent)
        assertEquals("Plant shop", live("sellers").single().text("name"))
    }

    @Test
    fun aSaveThatCantBeWrittenChangesNothing() {
        seller(1, "Plant shop")
        plant(11, 1, "Plant shop")
        val opened = opened(id(1))
        store.fails = true

        val refused = runCatching {
            runBlocking { session().save(id(1), "Garden centre", SellerKind.Shop, null, opened) }
        }

        assertTrue(refused.isFailure)
        assertEquals("Plant shop", live("sellers").single().text("name"))
        assertEquals("Plant shop", live("plants").single().text("source"))
        assertEquals(0, sent)
    }

    @Test
    fun theListShowsBothSellersWithTheSameName() {
        seller(1, "Plant shop")
        seller(2, "Plant shop")
        plant(11, 1, "Plant shop")

        val pages = load()
        assertEquals(2, pages.list.size)
        assertEquals(listOf(id(1), id(2)), pages.list.map { it.seller.id }.sorted())
    }

    @Test
    fun theListIsOrderedByHowManyPlantsAndPropagationsThenByName() {
        seller(1, "Zebra")
        seller(2, "Apple")
        seller(3, "Mango")
        plant(11, 1, "Zebra")
        plant(12, 1, "Zebra")
        plant(13, 2, "Apple")

        val pages = load()
        assertEquals(listOf(id(1), id(2), id(3)), pages.list.map { it.seller.id })
    }

    private fun changedElsewhere(n: Int, fields: String) = put("sellers", n,
        """$fields,"createdAt":"2026-12-01T00:00:00.0000000+00:00","updatedAt":"2026-12-21T11:00:00.0000000+00:00"""")

    private fun saving(name: String, notes: String?, opened: OpenedSeller, answers: EditAnswers = EditAnswers()) = runCatching {
        runBlocking { session().save(id(1), name, SellerKind.Shop, notes, opened, answers) }
    }.exceptionOrNull()

    @Test
    fun aFieldChangedHereAndElsewhereIsAskedAbout() {
        seller(1, "Plant shop")
        val opened = opened(id(1))
        changedElsewhere(1, """"name":"Theirs","kind":"Shop","notes":"New"""")

        val asked = saving("Mine", null, opened)

        assertEquals(listOf("name"), ((asked as AskFirst).question as EditQuestion.Newer).conflicts.map { it.unit.name })
        assertEquals("Theirs", live("sellers").single().text("name"))
        assertEquals(0, store.saves.get())
    }

    @Test
    fun whatWasTypedGoesToTheSellerItWasMergedInto() {
        seller(1, "Plant shop")
        seller(2, "Garden centre")
        val opened = opened(id(1))
        changedElsewhere(1, """"name":"Plant shop","kind":"Shop","mergedIntoId":"${id(2)}","deletedAt":"2026-12-21T11:00:00.0000000+00:00"""")

        assertEquals(null, saving("Plant shop", "By the station", opened))

        val target = live("sellers").single()
        assertEquals("Garden centre" to "By the station", target.text("name") to target.text("notes"))
    }

    @Test
    fun theAnswerDecidesWhichNameIsSaved() {
        for ((choice, wanted) in listOf(EditChoice.Mine to "Mine", EditChoice.Newer to "Theirs")) {
            seller(1, "Plant shop")
            val opened = opened(id(1))
            changedElsewhere(1, """"name":"Theirs","kind":"Shop","notes":"New"""")
            val conflict = ((saving("Mine", null, opened) as AskFirst).question as EditQuestion.Newer).conflicts.single()

            assertEquals(null, saving("Mine", null, opened, EditAnswers().pick(conflict, choice)))

            val saved = live("sellers").single()
            assertEquals(wanted to "New", saved.text("name") to saved.text("notes"))
        }
    }

    @Test
    fun aDeletionThatOnlyLeftTheIdComesBackWhole() {
        put("sellers", 1, """"name":"Plant shop","kind":"Person","notes":"By the station","future":"stays","createdAt":"2026-12-01T00:00:00.0000000+00:00","updatedAt":"2026-12-01T00:00:00.0000000+00:00","deletedAt":null""")
        val opened = opened(id(1))
        changedElsewhere(1, """"deletedAt":"2026-12-21T11:00:00.0000000+00:00"""")

        // Nothing is typed, so only the answer brings it back
        runBlocking { session().save(id(1), "Plant shop", SellerKind.Person, "By the station", opened, EditAnswers(bringBack = true)) }

        val saved = live("sellers").single()
        assertEquals(listOf("Plant shop", "Person", "By the station", "stays"), listOf("name", "kind", "notes", "future").map { saved.text(it) })
        assertTrue(saved.text("updatedAt")!! > "2026-12-21T11:00:00")
    }

    @Test
    fun aNameTypedForAMergedSellerIsAskedAboutOnTheOther() {
        seller(1, "Plant shop")
        seller(2, "Garden centre")
        val opened = opened(id(1))
        changedElsewhere(1, """"name":"Plant shop","kind":"Shop","mergedIntoId":"${id(2)}","deletedAt":"2026-12-21T11:00:00.0000000+00:00"""")

        val conflict = ((saving("Mine", null, opened) as AskFirst).question as EditQuestion.Newer).conflicts.single()

        assertEquals("Garden centre", conflict.newer["name"]?.jsonPrimitive?.content)
        assertEquals("Garden centre", live("sellers").single().text("name"))
    }

    @Test
    fun aSellerMergedIntoADeletedOneCanComeBack() {
        seller(1, "Plant shop")
        seller(2, "Garden centre")
        val opened = opened(id(1))
        changedElsewhere(1, """"name":"Plant shop","kind":"Shop","mergedIntoId":"${id(2)}","deletedAt":"2026-12-21T11:00:00.0000000+00:00"""")
        changedElsewhere(2, """"name":"Garden centre","kind":"Shop","deletedAt":"2026-12-21T11:00:00.0000000+00:00"""")

        assertEquals(EditQuestion.Deleted, (saving("Plant shop", "New", opened) as AskFirst).question)
        assertEquals(null, saving("Plant shop", "New", opened, EditAnswers(bringBack = true)))

        val saved = live("sellers").single()
        assertEquals(listOf(id(1), "New", null), listOf("id", "notes", "mergedIntoId").map { saved.text(it) })
    }
}
