package app.stikling.livesync

import app.stikling.core.care.AwayKind
import app.stikling.core.care.AwayWrites
import app.stikling.core.care.CareKind
import app.stikling.core.care.SubjectType
import app.stikling.core.care.WateringForm
import app.stikling.core.crosses.CrossWrites
import app.stikling.core.crosses.SeedRecordKind
import app.stikling.core.fields.FieldKind
import app.stikling.core.fields.OwnFieldWrites
import app.stikling.core.flowering.FlowerStage
import app.stikling.core.flowering.FloweringWrites
import app.stikling.core.measurements.MeasureKind
import app.stikling.core.measurements.MeasureValue
import app.stikling.core.measurements.MeasurementWrites
import app.stikling.core.model.Pest
import app.stikling.core.model.PestCaseStatus
import app.stikling.core.model.PestScope
import app.stikling.core.model.Plant
import app.stikling.core.model.PropagationCareKind
import app.stikling.core.model.PropagationStage
import app.stikling.core.orders.OrderLineDraft
import app.stikling.core.orders.OrderPageLoader
import app.stikling.core.orders.OrderPageRules
import app.stikling.core.orders.OrderRows
import app.stikling.core.orders.OrderWrites
import app.stikling.core.orders.ParcelChoice
import app.stikling.core.plantform.PlantFormOutcome
import app.stikling.core.plantform.PlantFormRecords
import app.stikling.core.pots.PotWrites
import app.stikling.core.promises.PromiseRecords
import app.stikling.core.promises.PromiseWrites
import app.stikling.core.propagations.BatchFormDraft
import app.stikling.core.propagations.BatchFormRequest
import app.stikling.core.propagations.BatchFormSave
import app.stikling.core.plantform.PlantFlag
import app.stikling.core.plantform.PlantVerdict
import app.stikling.core.propagations.BatchAction
import app.stikling.core.propagations.BatchActionPlan
import app.stikling.core.propagations.PotUpRequest
import app.stikling.core.propagations.PotUpWrites
import app.stikling.core.propagations.PropagationCareWrites
import app.stikling.core.propagations.PropagationWrites
import app.stikling.core.rooms.PlaceWrites
import app.stikling.core.sellers.SellerKind
import app.stikling.core.sellers.SellerWrites
import app.stikling.core.stock.PurchaseDetails
import app.stikling.core.stock.ShoppingLine
import app.stikling.core.stock.StockKind
import app.stikling.core.stock.StockMark
import app.stikling.core.stock.StockUnit
import app.stikling.core.stock.StockWrites
import app.stikling.core.stock.SupplyForm
import app.stikling.core.stock.SupplyScreenActions
import app.stikling.core.storage.RecordKey
import app.stikling.core.storage.RecordSpace
import app.stikling.core.sync.CollectionRole
import app.stikling.core.today.CaseForm
import app.stikling.core.today.CaseLogKind
import app.stikling.core.today.CaseWrites
import app.stikling.core.today.PlantCareEntry
import app.stikling.core.today.PlantCareWrites
import app.stikling.core.today.PlantLogWrites
import app.stikling.core.today.ProblemWrites
import app.stikling.core.today.RecordWrite
import app.stikling.core.today.RoundWrites
import app.stikling.core.today.TodayData
import app.stikling.core.today.WriteContext
import app.stikling.core.wishes.WishFallbacks
import app.stikling.core.wishes.WishForm
import app.stikling.core.wishes.WishScreenActions
import app.stikling.core.wishes.WishScreenLoader
import app.stikling.core.wishes.WishWrites
import kotlinx.coroutines.runBlocking
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.time.Clock
import kotlin.time.Duration.Companion.seconds

/**
 * The app's write rules against the real API: what a rule writes on one device reaches a second
 * device unchanged, and a second rule on the same record agrees on both.
 */
class WritesRoundTripTest : LiveTest() {

    /** The clock a rule writes with, a little in the past so the server never finds a time too far ahead. */
    private fun context(space: RecordSpace, personId: String?): WriteContext =
        WriteContext(space, Clock.System.now() - 30.seconds, TimeZone.UTC, personId) { newId() }

    private fun WriteContext.day(): LocalDate = now.toLocalDateTime(zone).date

    private fun LocalDate.addDays(days: Int): LocalDate = LocalDate.fromEpochDays(toEpochDays() + days)

    /** The keys a rule touched, in the order it wrote them. */
    private fun keys(writes: List<RecordWrite>): List<RecordKey> = writes.map {
        when (it) {
            is RecordWrite.New -> it.record.key
            is RecordWrite.Edit -> it.key
        }
    }

    /**
     * Both devices hold the same records and nothing waits to be sent. The server strips a deleted
     * record to its id and dates, so for one only the dates must agree.
     */
    private suspend fun assertAgree(first: Device, second: Device, keys: List<RecordKey>, vararg spaces: RecordSpace) {
        for (key in keys.distinct()) {
            val a = requireNotNull(first.json(key)) { "Missing $key on the first device" }
            val b = requireNotNull(second.json(key)) { "Missing $key on the second device" }
            if (parse(a)["deletedAt"]?.let { it != JsonNull } == true) {
                assertEquals(parse(a)["deletedAt"], parse(b)["deletedAt"], "$key deletedAt")
                assertEquals(parse(a)["updatedAt"], parse(b)["updatedAt"], "$key updatedAt")
            } else {
                assertEquals(a, b, "$key")
            }
        }
        for (space in spaces) {
            assertEquals(emptyList(), first.pendingIds(space), "pending on the first device")
            assertEquals(emptyList(), second.pendingIds(space), "pending on the second device")
        }
    }

    private suspend fun assertDeleted(device: Device, key: RecordKey) {
        assertTrue(parse(requireNotNull(device.json(key)))["deletedAt"]?.let { it != JsonNull } == true, "$key is not deleted")
    }

    /** A batch with a name, which the propagation rules need before they will change it. */
    private fun batch(id: String, parentId: String, startedOn: LocalDate) =
        """{"id":"$id","createdAt":"${minute(0)}","updatedAt":"${minute(0)}","deletedAt":null,"nickname":"Cuttings",""" +
            """"parentPlantId":"$parentId","type":"Cutting","medium":"Water","startedOn":"$startedOn","initialCount":3,"stage":"Started"}"""

    @Test
    fun `care on a plant is logged, corrected and deleted on both devices`() = runBlocking<Unit> {
        val person = person()
        val space = collectionSpace(person.ownCollection())
        val first = device(person)
        val plantKey = first.create(space, "plants", plant(newId(), "Care plant"))
        val ctx = context(space, person.personId())
        val day = ctx.day()

        val logged = PlantCareWrites(ctx, CollectionRole.Editor, listOf(first.store.find(plantKey)!!))
            .log(plantKey.id, PlantCareEntry(day, CareKind.Watered))
        first.write(logged)
        val logKey = keys(logged).single()

        first.sync()
        val second = device(person)
        second.sync()
        assertAgree(first, second, keys(logged) + plantKey, space)

        val corrected = PlantCareWrites(context(space, person.personId()), CollectionRole.Editor,
            listOf(second.store.find(plantKey)!!, second.store.find(logKey)!!))
            .update(logKey.id, PlantCareEntry(day, CareKind.Watered, notes = "Half a litre"))
        second.write(listOf(corrected))
        second.sync()
        first.sync()
        assertAgree(first, second, keys(logged) + plantKey, space)

        val deleted = PlantCareWrites(context(space, person.personId()), CollectionRole.Editor,
            listOf(first.store.find(plantKey)!!, first.store.find(logKey)!!))
            .delete(logKey.id)
        first.write(deleted)
        first.sync()
        second.sync()
        assertAgree(first, second, keys(logged) + plantKey, space)
        assertDeleted(first, logKey)
        assertDeleted(second, logKey)
    }

    @Test
    fun `a note on a plant is written, corrected and deleted on both devices`() = runBlocking<Unit> {
        val person = person()
        val space = collectionSpace(person.ownCollection())
        val first = device(person)
        val plantKey = first.create(space, "plants", plant(newId(), "Note plant"))

        val written = PlantLogWrites(context(space, person.personId()), CollectionRole.Editor)
            .addNote(listOf(plantKey.id), "First leaf")
        first.write(written)
        val noteKey = keys(written).single()

        first.sync()
        val second = device(person)
        second.sync()
        assertAgree(first, second, keys(written) + plantKey, space)

        val ctxB = context(space, person.personId())
        val corrected = PlantLogWrites(ctxB, CollectionRole.Editor)
            .correctEntry(plantKey.id, second.store.find(noteKey)!!, "First leaf, opened", ctxB.day(), emptyList())
        second.write(corrected)
        second.sync()
        first.sync()
        assertAgree(first, second, keys(written) + keys(corrected) + plantKey, space)

        val deleted = PlantLogWrites(context(space, person.personId()), CollectionRole.Editor)
            .deleteEntry(plantKey.id, first.store.find(noteKey), listOf(first.store.find(plantKey)!!))
        first.write(deleted)
        first.sync()
        second.sync()
        assertAgree(first, second, keys(written) + plantKey, space)
        assertDeleted(first, noteKey)
        assertDeleted(second, noteKey)
    }

    @Test
    fun `the watering round reaches a second device and its log is deleted there`() = runBlocking<Unit> {
        val person = person()
        val space = collectionSpace(person.ownCollection())
        val first = device(person)
        val plantKey = first.create(space, "plants", plant(newId(), "Round plant"))
        val ctx = context(space, person.personId())

        val watered = RoundWrites.water(Plant(plantKey.id), WateringForm.TopWatered, ctx.day(), TodayData(), emptyList(), ctx)
        first.write(watered)
        val logKey = keys(watered).single()

        first.sync()
        val second = device(person)
        second.sync()
        assertAgree(first, second, keys(watered) + plantKey, space)

        val deleted = RoundWrites.delete(second.store.find(logKey)!!, context(space, person.personId()))
        second.write(deleted)
        second.sync()
        first.sync()
        assertAgree(first, second, keys(watered) + keys(deleted) + plantKey, space)
        assertDeleted(first, logKey)
        assertDeleted(second, logKey)
    }

    @Test
    fun `a pest case is opened, logged and closed on both devices`() = runBlocking<Unit> {
        val person = person()
        val space = collectionSpace(person.ownCollection())
        val first = device(person)
        val plantKey = first.create(space, "plants", plant(newId(), "Pest plant"))
        val ctx = context(space, person.personId())
        val day = ctx.day()

        val opened = CaseWrites.openCase(ctx, CollectionRole.Editor,
            CaseForm(Pest.SpiderMites, day, PestCaseStatus.Active, null, PestScope.Everywhere, null,
                emptyList(), listOf(plantKey.id), 4, null),
            setOf(plantKey.id))
        val caseKey = keys(opened).first()
        first.write(opened)
        val logged = ProblemWrites.log(first.store.find(caseKey)!!, ctx, CollectionRole.Editor,
            CaseLogKind.Treated, day, note = "Sprayed the leaves")
        first.write(listOf(logged))

        first.sync()
        val second = device(person)
        second.sync()
        assertAgree(first, second, keys(opened) + keys(listOf(logged)) + plantKey, space)

        val closed = CaseWrites.resolve(second.store.find(caseKey)!!, context(space, person.personId()), CollectionRole.Editor)
        second.write(listOf(closed))
        second.sync()
        first.sync()
        assertAgree(first, second, keys(opened) + keys(listOf(logged, closed)) + plantKey, space)
    }

    @Test
    fun `a propagation changes stage and logs care on both devices`() = runBlocking<Unit> {
        val person = person()
        val space = collectionSpace(person.ownCollection())
        val first = device(person)
        val plantKey = first.create(space, "plants", plant(newId(), "Parent plant"))
        val ctx = context(space, person.personId())
        val day = ctx.day()
        val batchKey = first.create(space, "propagations", batch(newId(), plantKey.id, day.addDays(-10)))

        val staged = PropagationWrites.setStage(first.store.find(batchKey)!!, PropagationStage.Rooting,
            false, CollectionRole.Editor, ctx)
        first.write(staged)
        val cared = PropagationCareWrites.log(first.store.find(batchKey)!!, PropagationCareKind.ChangedWater,
            day, null, null, emptyList(), CollectionRole.Editor, ctx)
        first.write(listOf(cared))

        first.sync()
        val second = device(person)
        second.sync()
        assertAgree(first, second, keys(staged) + keys(listOf(cared)) + batchKey + plantKey, space)

        val rooted = PropagationWrites.setStage(second.store.find(batchKey)!!, PropagationStage.Rooted,
            false, CollectionRole.Editor, context(space, person.personId()))
        second.write(rooted)
        second.sync()
        first.sync()
        assertAgree(first, second, keys(staged) + keys(listOf(cared)) + keys(rooted) + batchKey + plantKey, space)
    }

    @Test
    fun `what the menu of a propagation does reaches a second device, and it is deleted there`() = runBlocking<Unit> {
        val person = person()
        val space = collectionSpace(person.ownCollection())
        val first = device(person)
        val plantKey = first.create(space, "plants", plant(newId(), "Parent plant"))
        val day = context(space, person.personId()).day()
        val batchKey = first.create(space, "propagations", batch(newId(), plantKey.id, day.addDays(-10)))
        val touched = mutableListOf(plantKey, batchKey)
        suspend fun act(device: Device, vararg actions: BatchAction) = actions.forEach { action ->
            val writes = requireNotNull(BatchActionPlan.plan(action, device.store.find(batchKey)!!, CollectionRole.Editor, context(space, person.personId()))) { "$action" }
            device.write(writes)
            touched += keys(writes)
        }

        val flag = PlantFlag("Look closer", day.addDays(20).toString())
        act(first, BatchAction.Flag(null, flag), BatchAction.Verdict(PlantVerdict(), PlantVerdict("Keep", "Dark leaves", 4)),
            BatchAction.Spares(0, 2), BatchAction.Hide(true), BatchAction.Rest(day))
        first.sync()
        val second = device(person)
        second.sync()
        assertAgree(first, second, touched, space)

        act(second, BatchAction.Flag(flag, PlantFlag("Change the water"), day), BatchAction.WakeUp, BatchAction.Spares(2, 0))
        second.sync()
        first.sync()
        assertAgree(first, second, touched, space)

        act(first, BatchAction.ClearFlag(day, "Change the water"))
        first.sync()
        second.sync()
        assertAgree(first, second, touched, space)

        act(second, BatchAction.Delete)
        second.sync()
        first.sync()
        assertDeleted(first, batchKey)
        assertDeleted(second, batchKey)
        // Its parent and its history stay as they were
        assertAgree(first, second, touched, space)
    }

    @Test
    fun `a propagation is started in the form on one device and edited in it on the other`() = runBlocking<Unit> {
        val person = person()
        val space = collectionSpace(person.ownCollection())
        val first = device(person)
        val plantKey = first.create(space, "plants", plant(newId(), "Parent plant"))
        val ctx = context(space, person.personId())

        val settings = personSpace(person.personId())
        suspend fun Device.records(ctx: WriteContext) = PlantFormRecords.read(store, space, settings, ctx.zone, BatchFormSave.kindsToSave)
        suspend fun Device.save(draft: BatchFormDraft, ctx: WriteContext): List<RecordKey> {
            val outcome = BatchFormSave.plan(draft, records(ctx), emptyList(), CollectionRole.Editor, ctx, { "" })
            assertTrue(outcome is PlantFormOutcome.Save, "$outcome")
            store.saveLocal(outcome.records)
            return outcome.records.map { it.key }
        }

        val records = first.records(ctx)
        val request = BatchFormRequest(parentId = plantKey.id)
        val new = records.newBatch(newId(), checkNotNull(records.batch(request, ctx.now, "en")), request, ctx.now)
            .edit { it.write("nickname", "Cuttings").typeRoom("Kitchen") }.copy(container = "Jam jar").dry(first = true, amount = "2", inDays = true)
        val started = first.save(new, ctx)
        assertTrue(started.map { it.kind }.toSet().containsAll(setOf("propagations", "places", "pots", "timeline")))

        first.sync()
        val second = device(person)
        second.sync()
        assertAgree(first, second, started + plantKey, space)

        val ctxB = context(space, person.personId())
        val opened = checkNotNull(second.records(ctxB).batch(BatchFormRequest(id = new.id), ctxB.now, "en"))
        val edited = second.save(second.records(ctxB).editBatch(opened).edit { it.pick("medium", "Sphagnum").write("experiment", "Moss or water") }, ctxB)
        second.sync()
        first.sync()
        assertAgree(first, second, started + edited + plantKey, space)
    }

    @Test
    fun `potting up a batch writes several records that reach a second device`() = runBlocking<Unit> {
        val person = person()
        val space = collectionSpace(person.ownCollection())
        val first = device(person)
        val ctx = context(space, person.personId())
        val day = ctx.day()
        val plantKey = first.create(space, "plants", plant(newId(), "Parent plant"))
        val batchKey = first.create(space, "propagations", batch(newId(), plantKey.id, day.addDays(-10)))

        val potted = PotUpWrites(ctx, CollectionRole.Editor).potUp(first.store.find(batchKey)!!,
            PotUpRequest(2, day, "Sprig"), listOf(first.store.find(plantKey)!!), emptyList(), emptyList(), emptyList())
        first.write(potted)

        first.sync()
        val second = device(person)
        second.sync()
        assertAgree(first, second, keys(potted) + batchKey + plantKey, space)

        val ctxB = context(space, person.personId())
        val rest = PotUpWrites(ctxB, CollectionRole.Editor).potUp(second.store.find(batchKey)!!,
            PotUpRequest(1, ctxB.day(), "Sprig"), second.store.list(space, "plants"),
            emptyList(), emptyList(), second.store.list(space, "timeline"))
        second.write(rest)
        second.sync()
        first.sync()
        assertAgree(first, second, keys(potted) + keys(rest) + batchKey + plantKey, space)
    }

    @Test
    fun `rooms and spots are added, renamed and removed on both devices`() = runBlocking<Unit> {
        val person = person()
        val space = collectionSpace(person.ownCollection())
        val first = device(person)
        val ctx = context(space, person.personId())

        val added = PlaceWrites(emptyList(), CollectionRole.Editor, ctx).add("Kitchen", null)
        first.write(added.writes.map { RecordWrite.New(it) })
        val roomKey = RecordKey(space, "places", added.id)
        val spot = PlaceWrites(listOf(first.store.find(roomKey)!!), CollectionRole.Editor, ctx).add("Windowsill", added.id)
        first.write(spot.writes.map { RecordWrite.New(it) })
        val spotKey = RecordKey(space, "places", spot.id)

        first.sync()
        val second = device(person)
        second.sync()
        assertAgree(first, second, listOf(roomKey, spotKey), space)

        val renamed = PlaceWrites(second.store.list(space, "places"), CollectionRole.Editor, context(space, person.personId()))
            .rename(added.id, "Living room")
        second.write(renamed.map { RecordWrite.New(it) })
        second.sync()
        first.sync()
        assertAgree(first, second, listOf(roomKey, spotKey), space)

        val removed = PlaceWrites(first.store.list(space, "places"), CollectionRole.Editor, context(space, person.personId()))
            .remove(spot.id, emptyList(), emptyList())
        first.write(removed.map { RecordWrite.New(it) })
        first.sync()
        second.sync()
        assertAgree(first, second, listOf(roomKey, spotKey), space)
        assertDeleted(first, spotKey)
        assertDeleted(second, spotKey)
    }

    @Test
    fun `a pot is chosen on one device and deleted on the other`() = runBlocking<Unit> {
        val person = person()
        val space = collectionSpace(person.ownCollection())
        val first = device(person)
        val ctx = context(space, person.personId())

        val choice = PotWrites.chooseContainer("Clay pot", null, emptyList(), ctx, CollectionRole.Editor)
        first.write(choice.writes)
        val potKey = keys(choice.writes).single()

        first.sync()
        val second = device(person)
        second.sync()
        assertAgree(first, second, keys(choice.writes), space)

        val deletion = PotWrites.delete(choice.potId!!, second.store.find(potKey), emptyList(),
            context(space, person.personId()), CollectionRole.Editor)
        second.write(deletion.writes)
        second.sync()
        first.sync()
        assertAgree(first, second, keys(choice.writes) + keys(deletion.writes), space)
        assertDeleted(first, potKey)
        assertDeleted(second, potKey)
    }

    @Test
    fun `stock is saved, marked, corrected and deleted on both devices`() = runBlocking<Unit> {
        val person = person()
        val space = collectionSpace(person.ownCollection())
        val first = device(person)
        val ctx = context(space, person.personId())

        val stock = StockWrites(ctx, CollectionRole.Editor)
        val saved = stock.saveSupply(SupplyForm("Fern food", StockKind.Mixing, StockUnit.Packs))
        first.write(listOf(saved))
        val supplyKey = keys(listOf(saved)).single()
        val marked = stock.mark(supplyKey.id, StockMark.Bought, JsonPrimitive(2), JsonPrimitive(10))
        first.write(listOf(marked))

        first.sync()
        val second = device(person)
        second.sync()
        assertAgree(first, second, keys(listOf(saved, marked)), space)

        val corrected = StockWrites(context(space, person.personId()), CollectionRole.Editor)
            .saveSupply(SupplyForm("Fern food", StockKind.Mixing, StockUnit.Packs, notes = "Half left"),
                second.store.find(supplyKey))
        second.write(listOf(corrected))
        second.sync()
        first.sync()
        assertAgree(first, second, keys(listOf(saved, marked, corrected)), space)

        val deleted = StockWrites(context(space, person.personId()), CollectionRole.Editor)
            .deleteSupply(supplyKey.id, first.store.find(supplyKey), first.store.list(space, "supplyEntries"))
        first.write(deleted)
        first.sync()
        second.sync()
        assertAgree(first, second, keys(listOf(saved, marked, corrected)) + keys(deleted), space)
        assertDeleted(first, supplyKey)
        assertDeleted(second, supplyKey)
    }

    @Test
    fun `a shopping line is ticked off here and gets its price and seller on a second device`() = runBlocking<Unit> {
        val person = person()
        val space = collectionSpace(person.ownCollection())
        val first = device(person)
        val stock = StockWrites(context(space, person.personId()), CollectionRole.Editor)

        val added = stock.addLine("Sticky traps")
        first.write(added)
        val lineKey = keys(added).single()
        first.write(listOf(stock.tick(first.store.find(lineKey)!!)))
        first.sync()
        val second = device(person)
        second.sync()
        assertAgree(first, second, listOf(lineKey), space)

        val ctx = context(space, person.personId())
        val seller = SellerWrites(emptyList(), ctx, CollectionRole.Editor).choose("Plant shop", SellerKind.Shop)
        val line = ShoppingLine("Sticky traps", null, second.store.find(lineKey)!!, null)
        val details = PurchaseDetails(ctx.day(), JsonPrimitive(4), JsonPrimitive(30), seller.sellerId)
        val priced = seller.writes +
            SupplyScreenActions(StockWrites(ctx, CollectionRole.Editor), ctx).details(line, details, pot = null)
        second.write(priced)
        second.sync()
        first.sync()
        assertAgree(first, second, keys(priced), space)
        assertEquals(JsonPrimitive(seller.sellerId), first.store.find(lineKey)!!.data["sellerId"])

        val removed = StockWrites(context(space, person.personId()), CollectionRole.Editor).deleteLine(first.store.find(lineKey))
        first.write(removed)
        first.sync()
        second.sync()
        assertDeleted(first, lineKey)
        assertDeleted(second, lineKey)
    }

    @Test
    fun `an order with a wish reaches a second device and the line is marked there`() = runBlocking<Unit> {
        val person = person()
        val space = collectionSpace(person.ownCollection())
        val first = device(person)
        val ctx = context(space, person.personId())
        val day = ctx.day()

        val wished = WishWrites.create(WishForm(genus = "Hoya", species = "carnosa"), ctx, CollectionRole.Editor)
        first.write(listOf(wished))
        val wishKey = keys(listOf(wished)).single()

        val orderId = newId()
        val ordered = OrderWrites.save(buildJsonObject {
            put("id", orderId)
            put("sellerName", "Rare plants")
            put("orderedOn", day.toString())
        }, emptyList(), emptySet(), OrderRows(), OrderRows(), ctx, CollectionRole.Editor)
        first.write(ordered)
        val orderKey = RecordKey(space, "orders", orderId)

        val link = OrderWrites.addWish(orderId, wishKey.id,
            OrderRows(orders = listOf(first.store.find(orderKey)!!), wishes = listOf(first.store.find(wishKey)!!)),
            ctx, CollectionRole.Editor)
        first.write(link.writes)
        val itemKey = RecordKey(space, "orderItems", link.itemId!!)

        first.sync()
        val second = device(person)
        second.sync()
        assertAgree(first, second, listOf(wishKey, orderKey, itemKey), space)

        val marked = OrderWrites.setDidNotCome(itemKey.id, true,
            OrderRows(items = listOf(second.store.find(itemKey)!!)), context(space, person.personId()), CollectionRole.Editor)
        second.write(marked)
        second.sync()
        first.sync()
        assertAgree(first, second, listOf(wishKey, orderKey, itemKey) + keys(marked), space)
    }

    @Test
    fun `an order from the form is unpacked on a second device and cannot be unpacked again on the first`() = runBlocking<Unit> {
        val person = person()
        val space = collectionSpace(person.ownCollection())
        val first = device(person)
        val ctx = context(space, person.personId())
        val day = ctx.day()
        val personId = person.personId()
        fun loader(device: Device) = OrderPageLoader(device.store, context(space, personId))
        suspend fun unpack(device: Device, orderId: String, choices: List<ParcelChoice>) = OrderPageRules.unpack(orderId, choices, day, "Kitchen",
            loader(device).records(), device.store.list(space, "photos"), context(space, person.personId()), CollectionRole.Editor)!!

        val opened = OrderPageRules.form(loader(first).load(CollectionRole.Editor, "en"), day, null, ::newId)!!
        val form = opened.copy(draft = opened.draft.copy(seller = "Rare plants", shipping = "39,5",
            lines = listOf(OrderLineDraft(newId(), "Fern", price = "12.5"), OrderLineDraft(newId(), genus = "Hoya"))))
        val ordered = OrderPageRules.save(form, loader(first).records().rows, ctx, CollectionRole.Editor)!!
        first.write(ordered)
        val orderId = form.draft.id
        first.sync()
        val second = device(person)
        second.sync()
        assertAgree(first, second, keys(ordered), space)

        val choices = OrderPageRules.startingChoices(loader(second).load(CollectionRole.Editor, "en").parcel(orderId)!!)
        val unpacked = unpack(second, orderId, listOf(choices[0], choices[1].copy(cutting = true)))
        second.write(unpacked.result.writes)
        second.sync()
        first.sync()
        assertAgree(first, second, keys(ordered) + keys(unpacked.result.writes), space)

        val again = unpack(first, orderId, choices)
        assertEquals(2, again.skipped)
        assertEquals(emptyList(), again.result.writes)
        assertEquals(1, first.store.list(space, "plants").size)
        assertEquals(1, first.store.list(space, "propagations").size)
    }

    @Test
    fun `a wish from the form is changed on both devices and deleted`() = runBlocking<Unit> {
        val person = person()
        val space = collectionSpace(person.ownCollection())
        val first = device(person)
        suspend fun form(device: Device, id: String) =
            WishScreenLoader(device.store, space, TimeZone.UTC).load("en", WishFallbacks("Unnamed", "Unknown"))
                .edit(CollectionRole.Editor, id)!!.form
        val typed = WishForm(genus = "Hoya", species = "carnosa", mostToPay = JsonPrimitive(149.5))
        val saved = WishScreenActions.save(null, typed, context(space, person.personId()), CollectionRole.Editor)
        first.write(listOf(saved))
        val wishKey = keys(listOf(saved)).single()
        first.sync()
        val second = device(person)
        second.sync()
        assertAgree(first, second, listOf(wishKey), space)

        // The form is open on the first device while the second changes another box
        val opened = form(first, wishKey.id)
        val there = second.store.find(wishKey)!!
        second.write(listOf(WishScreenActions.save(there, form(second, wishKey.id).copy(notes = "Look at the fair"),
            context(space, person.personId()), CollectionRole.Editor)))
        second.sync()
        first.sync()
        val here = first.store.find(wishKey)!!
        val merged = WishScreenActions.merged(here, opened, opened.copy(name = "Wax plant"))
        first.write(listOf(WishScreenActions.save(here, merged, context(space, person.personId()), CollectionRole.Editor)))
        first.sync()
        second.sync()
        assertAgree(first, second, listOf(wishKey), space)
        assertEquals(typed.copy(name = "Wax plant", notes = "Look at the fair"), form(second, wishKey.id))

        val deleted = WishScreenActions.delete(second.store.find(wishKey)!!, emptyList(),
            context(space, person.personId()), CollectionRole.Editor)
        second.write(deleted.writes)
        second.sync()
        first.sync()
        assertAgree(first, second, listOf(wishKey), space)
        assertDeleted(first, wishKey)
    }

    @Test
    fun `an away stretch is created on one device and edited on the other`() = runBlocking<Unit> {
        val person = person()
        val space = collectionSpace(person.ownCollection())
        val first = device(person)
        val ctx = context(space, person.personId())
        val day = ctx.day()

        val created = AwayWrites.create(day.addDays(2), day.addDays(9), AwayKind.Away, ctx, CollectionRole.Editor)
        first.write(listOf(created))
        val stretchKey = keys(listOf(created)).single()

        first.sync()
        val second = device(person)
        second.sync()
        assertAgree(first, second, listOf(stretchKey), space)

        val edited = AwayWrites.edit(second.store.find(stretchKey)!!, day.addDays(3), day.addDays(9), AwayKind.Away,
            context(space, person.personId()), CollectionRole.Editor)
        second.write(listOf(edited))
        second.sync()
        first.sync()
        assertAgree(first, second, listOf(stretchKey) + keys(listOf(edited)), space)
    }

    @Test
    fun `a seller and a promise reach a second device and are changed there`() = runBlocking<Unit> {
        val person = person()
        val space = collectionSpace(person.ownCollection())
        val first = device(person)
        val ctx = context(space, person.personId())
        val day = ctx.day()
        val plantKey = first.create(space, "plants", plant(newId(), "Promised plant"))

        val choice = SellerWrites(emptyList(), ctx, CollectionRole.Editor).choose("Rare plants", SellerKind.Shop)
        first.write(choice.writes)
        val promised = PromiseWrites(ctx, CollectionRole.Editor,
            PromiseRecords(emptyList(), listOf(first.store.find(plantKey)!!)))
            .create(buildJsonObject {
                put("of", "Plant")
                put("subjectId", plantKey.id)
                put("to", "Rae")
                put("madeOn", day.toString())
                put("state", "Reserved")
                put("count", 1)
            })
        first.write(promised)
        val promiseKey = keys(promised).first()

        first.sync()
        val second = device(person)
        second.sync()
        assertAgree(first, second, keys(choice.writes) + keys(promised) + plantKey, space, personSpace(person.personId()))

        val renamed = SellerWrites(second.store.list(space, "sellers"), context(space, person.personId()), CollectionRole.Editor)
            .update(choice.sellerId!!, "Rare plants north", SellerKind.Shop, null,
                second.store.list(space, "plants"), emptyList())
        second.write(renamed)
        second.sync()
        first.sync()
        assertAgree(first, second, keys(choice.writes) + keys(promised) + keys(renamed) + plantKey,
            space, personSpace(person.personId()))

        val deleted = PromiseWrites(context(space, person.personId()), CollectionRole.Editor,
            PromiseRecords(first.store.list(space, "promises"), first.store.list(space, "plants")))
            .delete(promiseKey.id)
        first.write(deleted)
        first.sync()
        second.sync()
        assertAgree(first, second, keys(choice.writes) + keys(promised) + keys(renamed) + keys(deleted) + plantKey,
            space, personSpace(person.personId()))
        assertDeleted(first, promiseKey)
        assertDeleted(second, promiseKey)
    }

    @Test
    fun `a flowering mark and a cross reach a second device and are changed there`() = runBlocking<Unit> {
        val person = person()
        val space = collectionSpace(person.ownCollection())
        val first = device(person)
        val ctx = context(space, person.personId())
        val day = ctx.day()
        val plantKey = first.create(space, "plants", plant(newId(), "Flowering plant"))

        val marked = FloweringWrites(ctx, CollectionRole.Editor).mark(first.store.find(plantKey)!!, FlowerStage.InFlower, day)
        first.write(marked)
        val markKey = keys(marked).last()
        val crossed = CrossWrites.save(SeedRecordKind.Cross, null, buildJsonObject {
            put("podParentName", "Seed mother")
            put("pollenParentName", "Pollen father")
            put("pollinatedOn", day.toString())
        }, ctx, CollectionRole.Editor)
        first.write(listOf(crossed))
        val crossKey = keys(listOf(crossed)).single()

        first.sync()
        val second = device(person)
        second.sync()
        assertAgree(first, second, keys(marked) + keys(listOf(crossed)) + plantKey, space)

        val noted = CrossWrites.save(SeedRecordKind.Cross, second.store.find(crossKey)!!,
            buildJsonObject { put("note", "It took") }, context(space, person.personId()), CollectionRole.Editor)
        second.write(listOf(noted))
        second.sync()
        first.sync()
        assertAgree(first, second, keys(marked) + keys(listOf(crossed, noted)) + plantKey, space)

        val removed = FloweringWrites(context(space, person.personId()), CollectionRole.Editor)
            .remove(first.store.find(markKey)!!, first.store.list(space, "timeline"))
        first.write(removed)
        first.sync()
        second.sync()
        assertAgree(first, second, keys(marked) + keys(listOf(crossed, noted)) + keys(removed) + plantKey, space)
        assertDeleted(first, markKey)
        assertDeleted(second, markKey)
    }

    @Test
    fun `a measurement and an own field reach a second device and are corrected there`() = runBlocking<Unit> {
        val person = person()
        val space = collectionSpace(person.ownCollection())
        val first = device(person)
        val ctx = context(space, person.personId())
        val plantKey = first.create(space, "plants", plant(newId(), "Measured plant"))

        val added = OwnFieldWrites(emptyList(), listOf(first.store.find(plantKey)!!), ctx, CollectionRole.Editor)
            .add("Leaf span", FieldKind.Number)
        first.write(added.writes)
        val fieldKey = RecordKey(space, "ownFields", added.id)

        val valued = OwnFieldWrites(listOf(first.store.find(fieldKey)!!), listOf(first.store.find(plantKey)!!),
            ctx, CollectionRole.Editor).setValue(added.id, listOf(plantKey.id), "12")
        first.write(valued.writes)

        val measured = MeasurementWrites(ctx, CollectionRole.Editor)
            .add(SubjectType.Plant, plantKey.id, listOf(MeasureValue(MeasureKind.Height, null, JsonPrimitive(30))), emptyList())
        first.write(measured.writes)
        val entryKey = RecordKey(space, "timeline", measured.id!!)

        first.sync()
        val second = device(person)
        second.sync()
        assertAgree(first, second, keys(added.writes) + keys(valued.writes) + keys(measured.writes) + plantKey, space)

        val corrected = MeasurementWrites(context(space, person.personId()), CollectionRole.Editor)
            .set(second.store.find(entryKey)!!, listOf(MeasureValue(MeasureKind.Height, null, JsonPrimitive(35))),
                second.store.list(space, "measurements"), emptyList())
        second.write(corrected)
        second.sync()
        first.sync()
        assertAgree(first, second,
            keys(added.writes) + keys(valued.writes) + keys(measured.writes) + keys(corrected) + plantKey, space)
    }
}
