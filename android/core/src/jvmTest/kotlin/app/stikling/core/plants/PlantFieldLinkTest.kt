package app.stikling.core.plants

import app.stikling.core.fields.FieldKind
import app.stikling.core.storage.*
import app.stikling.core.sync.CollectionRole
import app.stikling.core.today.TodayStore
import kotlinx.coroutines.test.runTest
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.serialization.json.JsonObject
import kotlin.test.*

class PlantFieldLinkTest {
    private fun field(value: String, kind: FieldKind? = FieldKind.Text, link: Boolean = true) =
        PlantFieldValue("Website", kind, value, link)

    @Test fun labelIsShortButTheTappedTargetKeepsTheWholeAddress() {
        val link = assertNotNull(PlantFieldLink.from(field("  HTTPS://www.example.test/plants/a%2Fb?sort=da#top  ")))
        assertEquals("example.test/plants/a%2Fb?sort=da#top", link.label)
        assertEquals("https://www.example.test/plants/a%2Fb?sort=da#top", link.address)
        val http = assertNotNull(PlantFieldLink.from(field("http://www.example.test:8080/")))
        assertEquals("example.test:8080", http.label)
        assertEquals("http://www.example.test:8080/", http.address)
    }

    @Test fun internationalNamesPathsAndIpv6AreParsedWithoutContactingTheHost() {
        val link = assertNotNull(PlantFieldLink.from(field("https://bøge.example.test/mit træ")))
        assertEquals("bøge.example.test/mit træ", link.label)
        assertEquals("https://bøge.example.test/mit%20tr%C3%A6", link.address)
        assertEquals("https://[2001:db8::1]:8443/p", PlantFieldLink.from(field("https://[2001:db8::1]:8443/p"))?.address)
    }

    @Test fun theDisplayedInternationalHostAndTheTargetAreTheSameHost() {
        val link = assertNotNull(PlantFieldLink.from(field("https://straße.example.test/plan")))
        assertEquals("straße.example.test/plan", link.label)
        // Uri.AbsoluteUri keeps this IRI; browsers use xn--strae-oqa, not strasse.
        assertEquals("https://straße.example.test/plan", link.address)
    }

    @Test fun decomposedPathQueryAndFragmentKeepTheirOriginalUtf8Bytes() {
        val word = "rose\u0301"
        val link = assertNotNull(PlantFieldLink.from(field("https://example.test/$word?q=$word#$word")))
        assertEquals("example.test/$word?q=$word#$word", link.label)
        assertEquals("https://example.test/rose%CC%81?q=rose%CC%81#rose%CC%81", link.address)
    }

    @Test fun plainOrNonTextFieldsNeverBecomeLinksEvenIfTheirValueLooksLikeOne() {
        for (f in listOf(field("https://example.test", link = false)) +
            listOf(FieldKind.Number, FieldKind.Choice, FieldKind.Date, null).map { field("https://example.test", it) })
            assertNull(PlantFieldLink.from(f))
    }

    @Test fun emptyRelativeAndOtherSchemesAreNotInteractive() {
        for (raw in listOf("", "   ", "a harmless note", "www.example.test", "//example.test/p", "/plant/2",
            "mailto:fern@example.test", "file:///test", "ftp://example.test", "content://example.test",
            "intent://example.test", "javascript:void(0)", "data:text/plain,note")) {
            assertNull(PlantFieldLink.from(field(raw)), raw)
        }
    }

    @Test fun malformedOrAmbiguousAddressesStayVisibleAsText() {
        for (raw in listOf("https:", "http:/example.test", "https:///no-host", "https://?q", "http://#f",
            "https://example.test:bad/", "https://example.test:65536", "https://example.test:",
            "https://has space.test", "https://bad_.test", "https://[::1", "https://example.test/%zz",
            "https://user@example.test/p", "https://example.test\\other.test/p", "https://example.test/one\ntwo", "https://example.test/\uD800")) {
            assertNull(PlantFieldLink.from(field(raw)), raw)
        }
    }

    @Test fun profileUsesOnlyThisPlantsNonemptyValuesAndLiveDefinitions() = runTest {
        val space = RecordSpace(RecordOwner.Collection, "trial")
        fun id(n: Int) = "00000000-0000-4000-8000-${n.toString().padStart(12, '0')}"
        val records = mutableListOf<RawRecord>()
        fun put(kind: String, n: Int, fields: String) {
            records += RawRecord.read(space, kind, """{"id":"${id(n)}",$fields}""")
        }
        put("plants", 1, """"nickname":"Fern","OwnFields":{"${id(10)}":"https://www.example.test/","${id(11)}":"https://plain.test","${id(12)}":"   ","${id(13)}":"https://gone.test","${id(14)}":"https://future.test","${id(15)}":"https://missing.test","${id(16)}":"https://numeric.test"}""")
        put("plants", 2, """"nickname":"Ivy"""")
        put("ownFields", 10, """"Name":"Book","IsLink":true""")
        put("ownFields", 11, """"name":"Caption","kind":"Text","isLink":false""")
        put("ownFields", 12, """"name":"Empty","kind":"Text","isLink":true""")
        put("ownFields", 13, """"name":"Gone","isLink":true,"deletedAt":"2026-01-01T10:00:00Z"""")
        put("ownFields", 14, """"name":"Future","kind":"Future","isLink":true""")
        put("ownFields", 16, """"name":"Measure","kind":1,"isLink":true""")
        var definitionReads = 0
        val store = object : RecordStore by TodayStore(JsonObject(emptyMap())) {
            override suspend fun list(space: RecordSpace, kind: String): List<RawRecord> {
                if (kind == "ownFields") definitionReads++
                return records.filter { it.key.space == space && it.key.kind == kind }
            }
        }
        val reader = PlantReader(store, space, TimeZone.UTC)
        suspend fun profile(n: Int, role: CollectionRole = CollectionRole.Viewer, language: String = "en") =
            assertNotNull(reader.page(id(n), language, null, role, LocalDate(2026, 12, 31))).ownFields
        assertTrue(profile(2).isEmpty())
        assertEquals(0, definitionReads)
        val fields = profile(1)
        assertEquals(1, definitionReads)
        assertEquals(listOf("Book", "Caption", "Future", "Measure"), fields.map { it.name })
        assertEquals(listOf("https://www.example.test/", null, null, null),
            fields.map { PlantFieldLink.from(it)?.address })
        for (role in CollectionRole.entries) assertEquals(fields, profile(1, role, "da"))
    }
}
