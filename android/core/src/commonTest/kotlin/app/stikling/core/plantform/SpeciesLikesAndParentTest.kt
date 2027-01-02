package app.stikling.core.plantform

import app.stikling.core.propagations.OtherParent
import app.stikling.core.storage.*
import app.stikling.core.sync.CollectionRole
import app.stikling.core.today.RecordWrite
import app.stikling.core.today.WriteContext
import kotlin.test.*
import kotlin.time.Instant
import kotlinx.datetime.TimeZone
import kotlinx.serialization.json.*

class SpeciesLikesAndParentTest {
    private fun id(n: Int) = "10000000-0000-0000-0000-" + n.toString().padStart(12,'0')
    private val space = RecordSpace(RecordOwner.Collection,"synthetic")
    private val ctx = WriteContext(space, Instant.parse("2026-03-08T10:00:00Z"), TimeZone.UTC, null) { id(99) }
    private fun plant(n: Int, extra: String, genus: String = "Hoya") = RawRecord.read(space,"plants",
        """{"id":"${id(n)}","genus":"$genus","species":"carnosa",$extra}""")

    @Test fun changingOneKindOfGoodMonthsPreservesAnUnrelatedConcurrentEditAndUnknownMonthKinds() {
        val before = plant(1,""" "goodMonths":{"Pruning":[2]} """)
        val saved = plant(1,""" "goodMonths":{"Pruning":[2],"Cuttings":[3,4]},"likesWater":"DryPartly" """)
        val other = plant(2,""" "nickname":"Pip","goodMonths":{"Pruning":[8],"FutureKind":[6]} """, "hoya")
        val outside = plant(3,""" "livesElsewhere":true """)
        val unknown = plant(4,""" "nameQualifier":"Unknown" """)
        val gone = plant(5,""" "deletedAt":"2026-02-01T10:00:00Z" """)
        val offer = assertNotNull(SpeciesLikesOffer.after(before.data,saved,listOf(other,outside,unknown,gone)))
        assertEquals(1,offer.count)
        assertEquals(listOf("Pip"),offer.names(listOf(saved,other),space))
        val current = plant(2,""" "nickname":"Pip","goodMonths":{"Pruning":[7],"FutureKind":[6]},"future":87 ""","hoya")
        val write = offer.writes(listOf(saved,current,outside,unknown,gone),CollectionRole.Editor,ctx).single() as RecordWrite.Edit
        val changed = current.editToSave(write.edits).data
        assertEquals("87",changed.getValue("future").toString())
        assertEquals(Json.parseToJsonElement("""{"Pruning":[7],"FutureKind":[6],"Cuttings":[3,4]}"""),changed["goodMonths"])
        assertEquals(JsonPrimitive("DryPartly"),changed["likesWater"])
        assertFailsWith<IllegalArgumentException> { offer.writes(listOf(saved,current),CollectionRole.Helper,ctx) }
        assertFailsWith<IllegalArgumentException> { offer.writes(listOf(saved,plant(2,""" "likesWater":"EvenlyMoist" """)),CollectionRole.Editor,ctx) }
        val nowWithLatePlant = listOf(saved,other,plant(6,""" "nickname":"Late" """))
        val renewed = assertNotNull(assertFailsWith<SpeciesLikesChanged> { offer.writes(nowWithLatePlant,CollectionRole.Editor,ctx) }.next)
        assertEquals(2, renewed.count)
        assertEquals(2, renewed.writes(nowWithLatePlant,CollectionRole.Editor,ctx).size)
    }

    @Test fun theOfferShowsBothCompleteSpecimenLabelsAndNeverRenamesThePlants() {
        val before = plant(1, """ "likesWater":"DryPartly" """)
        val saved = plant(1, """ "likesWater":"DryOut" """)
        val cf = plant(2, """ "nameQualifier":"Cf","cultivar":"Leaf","nameNote":"LM 17","likesWater":"EvenlyMoist" """)
        val aff = plant(3, """ "nameQualifier":"Aff","cultivar":"Leaf","nameNote":"LM 18","likesWater":"EvenlyMoist" """)
        val offer = assertNotNull(SpeciesLikesOffer.after(before.data, saved, listOf(cf, aff)))
        val rows = listOf(saved, cf, aff)
        assertEquals(listOf("Hoya cf. carnosa 'Leaf' LM 17", "Hoya aff. carnosa 'Leaf' LM 18"), offer.names(rows, space))
        val changes = offer.writes(rows, CollectionRole.Editor, ctx).map { it as RecordWrite.Edit }
        assertEquals(setOf(cf.key, aff.key), changes.map { it.key }.toSet())
        for (original in listOf(cf, aff)) {
            val result = original.editToSave(changes.single { it.key == original.key }.edits)
            for (field in listOf("genus", "species", "nameQualifier", "cultivar", "nameNote", "nickname"))
                assertEquals(original.data[field], result.data[field])
        }
        val renamed = plant(2, """ "nameQualifier":"Cf","cultivar":"Leaf","nameNote":"LM 19","likesWater":"EvenlyMoist" """)
        assertFailsWith<SpeciesLikesChanged> { offer.writes(listOf(saved, renamed, aff), CollectionRole.Editor, ctx) }
    }

    @Test fun aDuplicateOfAPlantHasNoOfferWithoutActualChangesAndRestAloneDoesNotChangeSummerlessPeers() {
        val saved = plant(1,""" "growingSeason":"Summer","restHow":"Drier" """)
        val other = plant(2,""" "nickname":"Pip" """)
        assertNull(SpeciesLikesOffer.after(saved.data,saved,listOf(other)))
        assertNull(SpeciesLikesOffer.after(plant(1,""" "growingSeason":"Summer" """).data,saved,listOf(other)))
    }

    @Test fun anOutsideParentIsOneIndependentPlantAndRetryCannotReviveOrOverwriteIt() {
        val parent = assertNotNull(OtherParent.of(id(8)," Hoya ","carnosa","","","A"))
        val writes = parent.createForPlant(null,CollectionRole.Editor,ctx)
        assertEquals(setOf("plants","timeline"),writes.map { (it as RecordWrite.New).record.key.kind }.toSet())
        val row = (writes.first() as RecordWrite.New).record
        assertEquals(id(8),row.key.id)
        assertEquals(JsonPrimitive(true),row.data["livesElsewhere"])
        assertEquals(JsonPrimitive("A"),row.data["livesWith"])
        assertTrue(parent.createForPlant(row,CollectionRole.Editor,ctx).isEmpty())
        fun change(k: String, v: String) = row.editToSave(listOf(JsonEdit.Set(listOf(JsonStep.Field(k)),JsonPrimitive(v))))
        assertFailsWith<IllegalArgumentException> { parent.createForPlant(change("livesWith","B"),CollectionRole.Editor,ctx) }
        assertFailsWith<IllegalArgumentException> { parent.createForPlant(change("deletedAt","2026-01-02T00:00:00Z"),CollectionRole.Editor,ctx) }
        assertFailsWith<IllegalArgumentException> { parent.createForPlant(null,CollectionRole.Viewer,ctx) }
    }
}
