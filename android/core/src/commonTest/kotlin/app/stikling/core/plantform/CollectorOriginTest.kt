package app.stikling.core.plantform

import app.stikling.core.storage.RawRecord
import app.stikling.core.storage.RecordOwner
import app.stikling.core.storage.RecordSpace
import kotlin.test.*

/** Mirrors LineageOrigins.For and SharingCode, with only synthetic local records. */
class CollectorOriginTest {
    private val space = RecordSpace(RecordOwner.Collection, "origin-tests")
    private fun id(n: Int) = "00000000-0000-0000-0000-${n.toString().padStart(12, '0')}"
    private fun row(kind: String, n: Int, fields: String = "") = RawRecord.read(space, kind,
        """{"id":"${id(n)}"${if (fields.isEmpty()) "" else ",$fields"}}""")
    private fun plant(n: Int, fields: String = "") = row("plants", n, fields)
    private fun parent(n: Int) = """"parentPlantId":"${id(n)}""""
    private val wild = """"raisedAs":"WildCollected""""
    private fun note(value: String) = """"nameNote":"$value""""
    private fun book(vararg plants: RawRecord) = LineageNotes(plants.toList(), emptyList(), emptyList(), emptyList())

    @Test fun ownWildPlantIsNotItsOwnAncestorAndMissingParentIsQuiet() {
        val b = book(plant(1, "$wild,${note("AA 1")}"), plant(2, parent(99)))
        assertNull(b.plant(id(1)).fact)
        assertNull(b.plant(id(2)).fact)
        assertNull(b.plant(id(88)).fact)
    }

    @Test fun nearestLocalityAndNearestCodeAreNotNecessarilyTheSameNote() {
        val b = book(plant(1, "$wild,${note(" HJ   19 ")}"), plant(2, "${parent(1)},${note(" Low hill ")}"),
            plant(3, parent(2)), plant(4, "${parent(2)},${note(" My  place ")}"))
        assertEquals(LineageNotes.Fact(true, "Low hill"), b.plant(id(3)).fact)
        assertEquals("HJ 19", b.plant(id(3)).code)
        assertEquals(LineageNotes.Fact(true, "My  place"), b.plant(id(4)).fact)
        assertEquals("HJ 19", b.plant(id(4)).code)
    }

    @Test fun wildWithNoNoteOrLocalityOnlyHasTheCorrectFact() {
        val b = book(plant(1, wild), plant(2, parent(1)), plant(3, note("ridge")), plant(4, parent(3)),
            plant(5, "${parent(3)},${note("my own")}"))
        assertEquals(LineageNotes.Fact(true, null), b.plant(id(2)).fact)
        assertEquals(LineageNotes.Fact(false, "ridge"), b.plant(id(4)).fact)
        assertNull(b.plant(id(5)).fact)
        assertTrue(b.sharing("ridge").isEmpty())
    }

    @Test fun guessedDeletedAndLoopEdgesAreNotEvidence() {
        val b = book(plant(1, "$wild,${parent(2)},${note("K 1")}"), plant(2, parent(1)),
            plant(3, "${parent(1)},\"ParentIsGuess\":true"), plant(4, "${parent(99)}"),
            plant(99, "$wild,\"DeletedAt\":\"2026-03-04T00:00:00Z\""), plant(5, "$wild,${parent(5)}"))
        assertNull(b.plant(id(1)).fact)
        assertEquals(LineageNotes.Fact(true, "K 1"), b.plant(id(2)).fact)
        for (i in listOf(3,4,5)) assertNull(b.plant(id(i)).fact)
    }

    @Test fun collectionCodesIncludeGoneExcludeElsewhereAndDeletedButPermitWildAncestorsElsewhere() {
        val b = book(plant(1, "$wild,${note(" A  9 ")},\"livesElsewhere\":true"), plant(2, parent(1)),
            plant(3, "${note("a 9")},\"status\":\"Sold\""), plant(4, "${note("A 9")},\"deletedAt\":\"x\""),
            plant(5, note("A 90")), plant(6, note(" a\\t9 ")))
        assertEquals(setOf(id(2),id(3),id(6)), b.sharing("   a  9 "))
        assertEquals(LineageNotes.Fact(true, "A 9"), b.plant(id(2)).fact)
    }

    @Test fun raisedMeansEffectiveNotStaleOrFutureEnum() {
        fun fact(extra: String) = book(plant(1, extra), plant(2, parent(1))).plant(id(2)).fact
        assertNull(fact("$wild,\"origin\":\"GrownFromSeed\""))
        assertNull(fact("$wild,\"origin\":1"))
        assertNull(fact("\"raisedAs\":4"))
        assertNull(fact("\"raisedAs\":\"Future\""))
        assertEquals(LineageNotes.Fact(true, null), fact("\"RaisedAs\":\"4\""))
    }

    private fun cross(seed: RawRecord, pollen: RawRecord?, extra: String): LineageNotes {
        val child = plant(3, "${parent(1)},\"fromPropagationId\":\"${id(1)}\"")
        // The propagation and its seed parent may have the very same id in distinct stores.
        val batch = row("propagations", 1, "${parent(1)},\"seedLotId\":\"${id(4)}\"")
        val lot = row("seedLots", 4, "\"crossId\":\"${id(5)}\"")
        val cross = row("crosses", 5, "\"podParentPlantId\":\"${id(1)}\",$extra")
        return LineageNotes(listOfNotNull(seed, pollen, child), listOf(batch), listOf(lot), listOf(cross))
    }

    private fun crossedPlant(n: Int, seed: Int, batch: Int) =
        plant(n, "${parent(seed)},\"fromPropagationId\":\"${id(batch)}\"")

    private fun crossings(plants: List<RawRecord>, pollenByBatch: Map<Int, Int>) = LineageNotes(
        plants,
        pollenByBatch.keys.map { row("propagations", it, "\"seedLotId\":\"${id(it)}\"") },
        pollenByBatch.keys.map { row("seedLots", it, "\"crossId\":\"${id(it)}\"") },
        pollenByBatch.map { (batch, pollen) -> row("crosses", batch, "\"pollenParentPlantId\":\"${id(pollen)}\"") },
    )

    @Test fun repeatedSiblingCrossesShareTheirAncestryAcrossTheCollection() {
        val plants = mutableListOf(plant(1, "$wild,${note("A 7")}"), plant(2, "$wild,${note("a 7")}"))
        val pollen = mutableMapOf<Int, Int>()
        for (generation in 1..25) {
            val seed = plants.size - 1
            pollen[generation] = seed + 1
            plants.add(crossedPlant(seed + 2, seed, generation))
            plants.add(crossedPlant(seed + 3, seed, generation))
        }
        val b = crossings(plants.reversed(), pollen)
        assertEquals(LineageNotes.Origin(true, "A 7", "A 7"), b.plant(id(plants.size)))
        assertEquals(plants.map { it.key.id }.toSet(), b.sharing("a 7"))
    }

    @Test fun pathsExcludingDifferentFoundersDoNotExpandEveryCombination() {
        for (codedSides in listOf(false, true)) {
            val plants = (1..48).mapTo(mutableListOf()) { plant(it, "$wild,${note("A 7")}") }
            val pollen = mutableMapOf<Int, Int>()
            fun cross(seed: Int, other: Int, own: String? = null): Int {
                val n = plants.size + 1
                pollen[n] = other
                val fields = "${parent(seed)},\"fromPropagationId\":\"${id(n)}\""
                plants.add(plant(n, if (own == null) fields else "$fields,${note(own)}"))
                return n
            }

            // Every path back to the same tree blocks a different set of its leaves.
            val founders = plants.indices.map { it + 1 }
            val code = if (codedSides) "A 7" else null
            var tree = founders
            while (tree.size > 1) {
                tree = tree.chunked(2).map { if (it.size == 1) it[0] else cross(it[0], it[1], code) }
            }
            var root = tree.single()
            for ((a, b) in founders.chunked(2)) {
                // With codes on the sides, even a non-wild seed can require checking pollen.
                val other = if (codedSides && b == founders.last()) "B 8" else code
                root = cross(cross(a, root, code), cross(b, root, other))
            }
            val child = plants.size + 1
            plants.add(plant(child, "${parent(root)},${note("Local 9")}"))
            val book = crossings(plants, pollen)
            assertEquals(LineageNotes.Origin(), book.plant(id(root)))
            assertEquals(LineageNotes.Origin(code = "Local 9", own = "Local 9"), book.plant(id(child)))
        }
    }

    @Test fun pollenCannotBorrowTheSeedEvenWhenAnotherCrossCanReachIt() {
        for (cycle in listOf(false, true)) {
            val seed = plant(1, "$wild,${note("A 7")}" + if (cycle) ",${parent(2)}" else "")
            val parents = listOf(seed, plant(2, parent(1)), plant(3, "$wild,${note("A 7")}"))
            val children = listOf(crossedPlant(4, 1, 4), crossedPlant(5, 3, 5))
            for (order in listOf(children, children.reversed())) {
                val b = crossings(order + parents, mapOf(4 to 2, 5 to 2))
                assertEquals(LineageNotes.Origin(), b.plant(id(4)))
                assertEquals(LineageNotes.Origin(true, "A 7", "A 7"), b.plant(id(5)))
                assertEquals(setOf(id(1), id(2), id(3), id(5)), b.sharing("A 7"))
            }
        }
    }

    @Test fun twoSidesMustBothBeWildAndMustMatchCodeIndependently() {
        val seed = plant(1, "$wild,${note("A 7")}")
        for ((pollen, fact, code) in listOf(
            Triple(plant(2, "$wild,${note("A  7")}"), LineageNotes.Fact(true,"A 7"), "A 7"),
            Triple(plant(2, "$wild,${note("B 8")}"), LineageNotes.Fact(true,null), null),
            Triple(plant(2, note("a 7")), LineageNotes.Fact(false,"A 7"), "A 7"),
            Triple(plant(2, note("b 8")), null, null),
            Triple(null,null,null))) {
            val b = cross(seed,pollen,"\"pollenParentPlantId\":\"${id(2)}\"")
            for (origin in listOf(b.plant(id(3)), b.propagation(id(1)))) {
                assertEquals(fact,origin.fact)
                assertEquals(code,origin.code)
            }
        }
    }

    @Test fun pollenNamedOnlyIsUnknownAndSelfingIsOneLine() {
        val seed = plant(1, "$wild,${note("A 7")}")
        assertNull(cross(seed,null,"\"pollenParentName\":\"outside\"").propagation(id(1)).fact)
        assertEquals(LineageNotes.Fact(true, "A 7"),
            cross(seed,null,"\"pollenParentPlantId\":\"${id(1)}\"").propagation(id(1)).fact)
    }

    @Test fun aCycleViaPollenTerminatesWithoutBorrowingTheChild() {
        val b = cross(plant(1, wild), null, "\"pollenParentPlantId\":\"${id(3)}\"")
        assertNull(b.plant(id(3)).fact)
        assertNull(b.propagation(id(1)).fact)
    }

    @Test fun conflictingWebIdCannotProduceADeadLinkOrAttachToAnUnrelatedProfile() {
        val b = book(plant(1, "$wild,${note("A 7")},\"Id\":\"${id(4)}\""), plant(2,parent(1)), plant(3,parent(4)))
        assertNull(b.plant(id(2)).fact); assertNull(b.plant(id(3)).fact); assertTrue(b.sharing("A 7").isEmpty())
    }

    @Test fun unicodeSpaceDigitsAndSimpleUppercaseFollowDotNetCodeKey() {
        assertEquals("S ١", LineageNotes.codeKey("  ſ\u0085\u00a0١ "))
        assertEquals("ß7", LineageNotes.codeKey("ß7"))
        assertNull(LineageNotes.codeKey("Sumatra"))
    }
}
