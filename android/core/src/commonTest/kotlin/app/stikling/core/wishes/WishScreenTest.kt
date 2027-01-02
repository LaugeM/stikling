package app.stikling.core.wishes

import app.stikling.core.goldenVectors
import app.stikling.core.names.EverydayNameBook
import app.stikling.core.names.EverydayNames
import app.stikling.core.names.NameField
import app.stikling.core.names.NameInUse
import app.stikling.core.names.NameSuggester
import app.stikling.core.names.NameSuggestion
import app.stikling.core.names.PlantDictionary
import app.stikling.core.sync.CollectionRole
import app.stikling.core.sync.wireJson
import app.stikling.core.today.sortName
import kotlinx.datetime.TimeZone
import kotlinx.serialization.json.*
import kotlin.test.*

class WishScreenTest {
    private val zone = TimeZone.UTC
    private val labels = WishFallbacks("Unnamed wish", "Name lost")
    private val share = WishShareLabels("Plants I'm looking for","must have","maybe","Kept in Stikling, stikling.app") { "Would pay up to $it" }
    private fun JsonObject.word(name: String) = (get(name) as? JsonPrimitive)?.contentOrNull
    private fun JsonObject.ids(name: String) = getValue(name).jsonArray.map { it.jsonPrimitive.content }
    private fun JsonObject.rows(name: String) = getValue(name).jsonArray.map { it.jsonObject }
    private fun row(s: String) = wireJson.parseToJsonElement(s).jsonObject
    private fun id(n: Int) = "abcdef00-1234-4567-89ab-" + n.toString().padStart(12,'0')

    @Test
    fun matchesAllWordsAndSummarizesWhatTheCollectionHasAsCoreDoes() {
        val cases = wireJson.parseToJsonElement(goldenVectors("wish-screen")).jsonObject.rows("cases").filter { "query" in it.getValue("input").jsonObject }
        assertEquals(5,cases.size)
        for (c in cases) {
            val i = c.getValue("input").jsonObject
            val e = c.getValue("expected").jsonObject
            val s = WishScreenLoader.read(mapOf("wishes" to i.rows("wishes"),"plants" to i.rows("plants"),
                "propagations" to i.rows("batches")),zone,"en",labels)
            val q = i.word("query")!!
            val matching = s.wishes.filter { WishScreenRules.match(it.form,q,WishNames.None) }.sortedBy { it.title.sortName("en") }
            assertEquals(e.ids("matches"),matching.map { it.id },q)
            val listing = s.list("en",CollectionRole.Editor,q)
            assertEquals(e.ids("plants"),listing.plants.map { it.id },q)
            assertEquals(e.ids("batches"),listing.propagations.map { it.id },q)
            for ((index,w) in s.wishes.withIndex()) {
                val h = e.rows("have")[index]
                assertEquals(WishHave(h.word("same")!!.toInt(),h.word("anotherOf")),WishScreenRules.have(w.form,s.plants),q)
                assertEquals(e.ids("rank")[index].toInt(),WishScreenRules.priority(w.form).ordinal)
            }
            assertEquals(e.ids("warnings"),WishScreenRules.warnings(true,WishForm(name="Night bell"),s.plants,"en").map { it.id })
            assertEquals(e.word("basic"),WishScreenRules.share(s.wishes,"en",share))
            assertEquals(e.word("full"),WishScreenRules.share(s.wishes,"en",share,WishShareOptions(true,true,false,true)))
        }
    }

    @Test
    fun aPriceIsWrittenWithTheDecimalSignOfTheLanguageAndKeptAsItIsStored() {
        val stored = row("""{"id":"${id(1)}","name":"Hoya","mostToPay":79.50}""")
        val s = WishScreenLoader.read(mapOf("wishes" to listOf(stored)), zone, "da", labels)
        for ((language, price) in listOf("da" to "79,5", "en" to "79.5")) {
            assertEquals(price, s.list(language, CollectionRole.Editor).open.single().price)
            assertTrue(price in WishScreenRules.share(s.wishes, language, share, WishShareOptions(price = true)))
        }
        assertEquals("79.50", (s.wishes.single().form.mostToPay as JsonPrimitive).content)
    }

    @Test
    fun suggestsNamesFromTheSameCatalogAndPersonalCollectionAsCore() {
        val c=wireJson.parseToJsonElement(goldenVectors("wish-screen")).jsonObject.rows("cases").single { "languages" in it.getValue("input").jsonObject }
        val i=c.getValue("input").jsonObject; val e=c.getValue("expected").jsonObject
        val s=WishScreenLoader.read(mapOf("plants" to i.rows("plants"),"propagations" to i.rows("batches")),zone,"da",labels)
        val catalog=catalog(i,"languages","da")
        val suggester=NameSuggester(PlantDictionary.read(i.getValue("book").toString()),
            (s.plants+s.batches).map { NameInUse(it.form.genus,it.form.species,it.form.cultivar) })
        fun choices(name: String)=e.rows(name).map { o -> NameSuggestion(o.word("genus")!!,o.word("species"),o.word("cultivar"),o.word("formerly")) }
        assertEquals(e.word("called"),catalog.everyday("Ficta","nova","Moon"))
        assertEquals("Ficta" to e.word("current"),catalog.current("Before","old"))
        assertEquals(choices("genus"),suggester.suggest(NameField.Genus,"fi",null,null))
        assertEquals(choices("species"),suggester.suggest(NameField.Species,"Ficta","n",null))
        assertEquals(choices("cultivar"),suggester.suggest(NameField.Cultivar,"Ficta","nova",null))
    }

    private fun catalog(input: JsonObject, files: String, language: String) = WishNameCatalog(
        PlantDictionary.read(input.getValue("book").toString()),
        EverydayNameBook(input.rows(files).map { EverydayNames.read(it.toString()) }, language))

    @Test
    fun followsOldNamesAndShowsEverydayNamesInTheWishlistAsCoreDoes() {
        val cases = wireJson.parseToJsonElement(goldenVectors("wish-screen")).jsonObject.rows("cases")
            .filter { "lookups" in it.getValue("input").jsonObject }
        assertEquals(listOf("da", "en"), cases.map { it.getValue("input").jsonObject.word("shown") })
        for (case in cases) {
            val input = case.getValue("input").jsonObject
            val expected = case.getValue("expected").jsonObject
            val catalog = catalog(input, "everyday", input.word("shown")!!)
            val lookups = input.rows("lookups")
            assertEquals(expected.rows("current").map { it.word("genus") to it.word("species") },
                lookups.map { catalog.current(it.word("genus"), it.word("species")) })
            assertEquals(expected.getValue("called").jsonArray.map { it.jsonPrimitive.contentOrNull },
                lookups.map { catalog.everyday(it.word("genus"), it.word("species"), it.word("cultivar")) })

            val data = WishScreenLoader.read(mapOf("wishes" to input.rows("wishes"), "plants" to input.rows("plants")), zone, "en", labels)
            for ((index, query) in input.ids("queries").withIndex()) {
                val found = expected.rows("found")[index]
                val list = data.list("en", CollectionRole.Editor, query, names = catalog)
                // The list has its own order, which is by priority
                assertEquals(found.ids("wishes").toSet(), list.open.map { it.wish.id }.toSet(), query)
                assertEquals(found.ids("plants").toSet(), list.plants.map { it.id }.toSet(), query)
            }
            val cards = data.list("en", CollectionRole.Editor, names = catalog).open.associate { it.wish.id to it.have }
            assertEquals(expected.rows("have").map { WishHave(it.word("same")!!.toInt(), it.word("anotherOf")) },
                data.wishes.map { cards.getValue(it.id) })
            assertEquals(expected.word("text"), WishScreenRules.share(data.wishes, "en", share, names = catalog))
        }
    }

    @Test
    fun filtersOnlyOpenWishesAndKeepsDefaultPriorityUntouched() {
        val wishes = listOf(row("""{"id":"${id(1)}","name":"Earlier","priority":null,"createdAt":"2021-01-01T04:00:00+05:00"}"""),
            row("""{"id":"${id(2)}","name":"Must","priority":"MustHave"}"""),row("""{"id":"${id(3)}","name":"Got","gotOn":"2023-02-01","priority":"Maybe"}"""),
            row("""{"id":"${id(4)}","name":"Later","createdAt":"2020-12-31T23:30:00Z"}"""))
        val s = WishScreenLoader.read(mapOf("wishes" to wishes),zone,"en",labels)
        assertEquals(listOf(id(2),id(1),id(4)),s.list("en",CollectionRole.Helper).open.map { it.wish.id })
        val shown = s.list("da",CollectionRole.Helper,level=WishPriority.Want)
        assertFalse(shown.mayEdit); assertTrue(shown.showLevels); assertTrue(shown.shareAllowed)
        assertEquals(listOf(id(1),id(4)),shown.open.map { it.wish.id }); assertEquals(id(3),shown.got.single().wish.id)
        assertEquals(WishNotice.NoLevelMatch,s.list("da",CollectionRole.Viewer,level=WishPriority.Maybe).notice)
        assertEquals(WishNotice.NoMatch,s.list("en",CollectionRole.Editor,query="missing").notice)
        assertEquals(null,s.edit(CollectionRole.Viewer,id(2))); assertEquals(null,s.edit(CollectionRole.Editor,id(90)))
        val form=s.edit(CollectionRole.Editor,id(1))!!.form
        assertNull(form.priority); assertEquals(WishPriority.Want,WishScreenRules.priority(form))
        assertEquals(WishForm("Ficta","nova","Glow"),s.edit(CollectionRole.Editor,null," Ficta "," nova ","Glow ")!!.form)
        assertEquals(WishForm(),WishScreenRules.initial("  ","hidden","hidden"))
        assertEquals(listOf(WishError.NeedsName,WishError.QualifierNeedsSpecies,WishError.NegativePrice),
            WishScreenRules.errors(WishForm(nameQualifier="Aff",mostToPay=JsonPrimitive("-0.0000000000000000000000000001"))))
        assertTrue(WishScreenRules.errors(WishForm(nameQualifier="Unknown")).isEmpty())
    }

    @Test
    fun resolvesTheLatestOpenOrderAndKeepsListThumbnailsSeparateFromEditPhotos() {
        val w = id(1); val old = id(11); val fresh = id(12)
        val rows = mapOf("wishes" to listOf(row("""{"id":"$w","name":"Wrong","NAME":"Leaf","MOSTTOPAY":"2.50"}""")),
            "orders" to listOf(row("""{"id":"$old","orderedOn":"2025-01-02","sellerName":"Earlier"}"""),
                row("""{"id":"$fresh","orderedOn":"2025-01-03","sellerId":"${id(70)}"}""")),
            "sellers" to listOf(row("""{"id":"${id(70)}","deletedAt":"2026-01-01T00:00:00Z","mergedIntoId":"${id(71)}"}"""),
                row("""{"id":"${id(71)}","name":"Renamed"}""")),
            "orderItems" to listOf(row("""{"id":"${id(20)}","orderId":"$old","wishId":"$w"}"""),
                row("""{"id":"${id(21)}","orderId":"$fresh","wishId":"$w"}""")),
            "photos" to listOf(row("""{"id":"${id(31)}","subjectId":"$w","subjectType":"Wish","takenAt":"2025-01-01T12:00:00+02:00"}"""),
                row("""{"id":"${id(32)}","subjectId":"$w","subjectType":"Wish","takenAt":"2025-01-01T11:00:00Z"}"""),
                row("""{"id":"${id(33)}","subjectId":"$w","subjectType":"Plant","takenAt":"2025-01-01T12:00:00Z"}""")))
        val s=WishScreenLoader.read(rows,zone,"en",labels)
        val c=s.list("en",CollectionRole.Editor).open.single()
        assertEquals("2.5",c.price); assertEquals("Leaf",c.wish.title)
        assertEquals(fresh,c.onOrder?.id); assertEquals("Renamed",c.onOrder?.seller)
        // The newer photo belongs to a plant that happens to have the same id; it must not be offered for deletion.
        assertEquals(listOf(id(32),id(31)),s.edit(CollectionRole.Editor,w)!!.photos)
        assertEquals(id(32),c.wish.thumbnail)
    }

    @Test
    fun anOrderFromADeletedSellerKeepsItsLastName() {
        val w = id(1); val order = id(11)
        fun seller(record: String): String? {
            val rows = mapOf("wishes" to listOf(row("""{"id":"$w","name":"Leaf"}""")),
                "orders" to listOf(row("""{"id":"$order","sellerId":"${id(70)}","sellerName":"Former"}""")),
                "sellers" to listOf(row(record)),
                "orderItems" to listOf(row("""{"id":"${id(20)}","orderId":"$order","wishId":"$w"}""")))
            return WishScreenLoader.read(rows,zone,"en",labels).list("en",CollectionRole.Editor).open.single().onOrder?.seller
        }
        assertEquals("Renamed",seller("""{"id":"${id(70)}","name":" Renamed ","deletedAt":"2026-01-01T00:00:00Z"}"""))
        assertEquals("Former",seller("""{"id":"${id(70)}","deletedAt":"2026-01-01T00:00:00Z"}"""))
    }

    @Test
    fun followsDictionaryNamesAndRestrictsPrivateTextToExplicitShareChoices() {
        val dic = object : WishNames {
            override fun current(genus: String?, species: String?) = if (genus == "Old") "New" to species else genus to species
            override fun everyday(genus: String?, species: String?, cultivar: String?) = if (genus=="New") "Star leaf" else null
        }
        val s=WishScreenLoader.read(mapOf("wishes" to listOf(row("""{"id":"${id(1)}","genus":"Old","species":"nova","notes":"private","mostToPay":19.99}""")),
            "plants" to listOf(row("""{"id":"${id(2)}","genus":"New","species":"nova"}"""))),zone,"en",labels)
        val c=s.list("en",CollectionRole.Viewer,query="star NEW",names=dic).open.single()
        assertEquals(1,c.have.same); assertNull(c.subtitle)
        val text=WishScreenRules.share(s.wishes,"en",share,names=dic)
        assertFalse("private" in text); assertFalse("19.99" in text); assertTrue(text.endsWith(share.appLine))
    }
}

class WishFormChoicesTest {
    @Test
    fun newPhotosAndExistingPhotosHaveDifferentLifetimes() {
        val existing = WishEditData(WishForm(nameQualifier="Unknown",nameNote="island"),false,true,listOf("existing"),emptyList())
        val choices = existing.choices(pickingPhotos=true)
        assertFalse(choices.showSpecies); assertTrue(choices.expandUncertainty)
        assertTrue(choices.showDelete); assertTrue(choices.deleteIncludesGotNote); assertTrue(choices.offerMorePhotos)
        assertFalse(choices.maySaveOrPickPhotos)
    }
}

class WishScreenWiringTest {
    @Test
    fun loadsEachCollectionOnceAndChangesOnlyTheWinningName() = kotlinx.coroutines.test.runTest {
        val id="abcdef00-1234-4567-89ab-000000000001"
        val json=wireJson.parseToJsonElement("""{"wishes":[{"id":"$id","name":"Earlier","NAME":"Current","MostToPay":"2.50","future":[true]}]}""").jsonObject
        val store=app.stikling.core.today.TodayStore(json)
        val data=WishScreenLoader(store,store.space,TimeZone.UTC).load("en",WishFallbacks("Unnamed","Unknown"))
        assertEquals(setOf("wishes","plants","propagations","photos","orders","orderItems","sellers"),store.reads)
        val form=data.edit(CollectionRole.Editor,id)!!.form
        val old=app.stikling.core.storage.RawRecord.read(store.space,"wishes",json["wishes"]!!.jsonArray.single().toString())
        val ctx=app.stikling.core.today.WriteContext(store.space,kotlin.time.Instant.parse("2025-01-02T10:00:00Z"),TimeZone.UTC,null) { id }
        val change=WishScreenActions.save(old,form.copy(name="Changed",mostToPay=JsonPrimitive(2.5)),ctx,CollectionRole.Editor)
            as app.stikling.core.today.RecordWrite.Edit
        val after=old.edit(change.edits).data
        assertEquals(JsonPrimitive("Changed"),after["NAME"]); assertEquals(JsonPrimitive("Earlier"),after["name"])
        assertEquals(JsonPrimitive("2.50"),after["MostToPay"]); assertEquals(old.data["future"],after["future"])
        assertFailsWith<IllegalArgumentException>{ WishScreenActions.save(old,form,ctx,CollectionRole.Helper) }
    }
}
