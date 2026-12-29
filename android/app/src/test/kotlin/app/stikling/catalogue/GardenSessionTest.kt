package app.stikling.catalogue

import app.stikling.ActiveRecords
import app.stikling.account.Login
import app.stikling.core.feeds.*
import app.stikling.core.settings.DateStyle
import app.stikling.core.edits.*
import app.stikling.core.storage.*
import app.stikling.core.sync.CollectionRole
import app.stikling.storage.contract.MemoryRecordStore
import kotlin.time.Clock
import kotlin.time.Instant
import kotlinx.coroutines.runBlocking
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test

class GardenSessionTest {
    private val memory=MemoryRecordStore()
    private val space=MainSpaces.collection
    private var current=true
    private var failed=false
    private var saves=0
    private var notices=0
    private val db=object:RecordStore by memory {
        override suspend fun saveLocal(records:List<RawRecord>) {
            saves++; if(failed) error("synthetic write failure")
            memory.saveLocal(records)
        }
    }
    private val clock=object:Clock{override fun now()=Instant.parse("2026-12-01T10:00:00Z")}
    private val labels=FeedScreenLabels(emptyList(),"Unknown","Unnamed")
    private val editor=ActiveRecords()
    private fun session(owner:ActiveRecords=editor)=GardenSession(owner,db,clock,TimeZone.UTC,{current},{notices++})
    private fun id(n:Int)="11111111-2222-4333-a444-"+n.toString().padStart(12,'0')
    private fun raw(kind:String,n:Int,fields:JsonObject)=RawRecord.read(space,kind,buildJsonObject {
        put("id",id(n));put("createdAt","2026-12-01T10:00:00Z");put("updatedAt","2026-12-01T10:00:00Z")
        fields.forEach { (k,v)->put(k,v) };put("deletedAt",JsonNull)
    }.toString())
    private fun volume()=JsonPrimitive("1.5")
    private val date=LocalDate.parse("2026-12-01")
    @Test fun exactUnitAndDoseSemanticsSurviveTheRestoredRecipeDraft() {
        val source = Json.parseToJsonElement("""{"ingredients":[{"name":"A","amount":2,"unit":99,"perUnit":99},{"name":"B","amount":1,"unit":"Drops"}]}""").jsonObject
        val form = app.stikling.core.feeds.FeedScreenRules.initial(FeedCatalogue.TreatmentRecipe, source)
        val rows = form.rows("ingredients")
        val reordered = form.with("ingredients", JsonArray(listOf(rows[1],rows[0].with("name",JsonPrimitive("Renamed")))))
            .with("_origins", JsonArray(listOf(JsonPrimitive(1),JsonPrimitive(0))))
        val restored = Json.parseToJsonElement(reordered.toString()).jsonObject
        assertEquals(listOf(1,0), ingredientOrigins(restored, source))
        val row = restored.rows("ingredients").last()
        val rate = requireNotNull(FeedScreenRules.rate(row))
        assertEquals("Litres", displayWaterUnit(rate.perUnit))
        assertEquals("Millilitres", displayDoseUnit(rate.unit))
        assertEquals("1", FeedScreenRules.measure(row, JsonPrimitive("0.5"), places=28))
        assertEquals("1.01", measuredNumber("1.005"))
        assertEquals("99", row.txt("perUnit"))
    }

    @Test fun legacyRenamedRecipeDraftCannotEraseANewerIngredientExtension() = runBlocking {
        val page = FeedCatalogue.TreatmentRecipe
        val opened = raw(page.kind,90,Json.parseToJsonElement("""{"name":"Mix","ingredients":[{"name":"A","amount":2,"futureColumn":"before"}]}""").jsonObject)
        val latest = raw(page.kind,90,Json.parseToJsonElement("""{"name":"Mix","ingredients":[{"name":"A","amount":2,"futureColumn":"after"}]}""").jsonObject)
        memory.saveLocal(listOf(latest))
        val form = FeedScreenRules.initial(page,opened.data)
        val legacyDraft = Json.parseToJsonElement(form.with("ingredients",
            JsonArray(listOf(form.rows("ingredients").single().with("name",JsonPrimitive("X"))))).toString()).jsonObject
        assertNull(legacyDraft["_origins"])
        val furtherEdited = withIngredientRows(legacyDraft,opened.data,
            listOf(legacyDraft.rows("ingredients").single().with("amount",JsonPrimitive(3))),listOf(0))
        assertNull(furtherEdited["_origins"])
        assertNull(ingredientOrigins(furtherEdited,opened.data))
        val error = runCatching {
            session().commit(id(91)) {
                saveForm(page,opened.data,EditAnswers(),ingredientOrigins=ingredientOrigins(legacyDraft,opened.data)) {
                    feed.saveRecipe(legacyDraft,it)
                }
            }
        }.exceptionOrNull()
        assertTrue("An old rename without identity cannot silently write",error is EditsDontFit)
        assertEquals(listOf("LegacyIngredientRows"),(error as EditsDontFit).reasons)
        assertEquals(0,saves)
        assertEquals(0,notices)
        assertEquals(latest.data,memory.list(space,page.kind).single().data)
    }

    @Test fun legacyReorderKeepsUniqueExistingRowsAndAReallyNewRowHasNoMetadata() = runBlocking {
        val page = FeedCatalogue.TreatmentRecipe
        val opened = raw(page.kind,92,Json.parseToJsonElement("""{"name":"Mix","ingredients":[{"name":"A","amount":2,"noteA":"original A"},{"name":"B","amount":3}]}""").jsonObject)
        val latest = raw(page.kind,92,Json.parseToJsonElement("""{"name":"Mix","ingredients":[{"Name":"A","Amount":"2.00","noteA":"new A"},{"name":"B","amount":3,"noteB":"new B"}]}""").jsonObject)
        memory.saveLocal(listOf(latest))
        val form = FeedScreenRules.initial(page,opened.data)
        val rows = form.rows("ingredients")
        val ordered = listOf(rows[1],FeedScreenRules.newIngredient("C").with("amount",JsonPrimitive(2)),rows[0])
        val draft = withIngredientRows(form,opened.data,ordered,listOf(1,null,0))
        assertNull(ingredientOrigins(draft,opened.data))
        suspend fun submit(source: JsonObject, wanted: JsonObject, request: Int) = session().commit(id(request)) {
            saveForm(page,source,EditAnswers(),ingredientOrigins=ingredientOrigins(wanted,source)) {
                feed.saveRecipe(wanted,it)
            }
        }
        // An apparent addition in an untracked draft is indistinguishable from a rename
        // followed by creation of a new row with the old name. Never infer that identity.
        val error = runCatching { submit(opened.data,draft,93) }.exceptionOrNull() as EditsDontFit
        assertEquals(listOf("LegacyIngredientRows"),error.reasons)
        assertEquals(0,saves)
        assertEquals(latest.data,memory.list(space,page.kind).single().data)
        submit(opened.data,withIngredientRows(form,opened.data,listOf(rows[1],rows[0]),listOf(1,0)),93)
        val reopened = memory.list(space,page.kind).single().data
        assertEquals(listOf("B","A"),reopened.rows("ingredients").map { it.txt("name") })
        // Reopening now gives actual origins. Add a new ingredient without borrowing metadata.
        val currentDraft = FeedScreenRules.initial(page,reopened)
            .with("_origins",JsonArray(listOf(JsonPrimitive(0),JsonPrimitive(1))))
        val tracked = currentDraft.rows("ingredients")
        val added = withIngredientRows(currentDraft,reopened,listOf(tracked[0],ordered[1],tracked[1]),listOf(0,null,1))
        assertEquals(listOf(0,null,1),ingredientOrigins(added,reopened))
        submit(reopened,added,96)
        val saved = memory.list(space,page.kind).single().data.rows("ingredients")
        assertEquals(listOf("B","C","A"),saved.map { it.txt("name") })
        assertEquals(JsonPrimitive("new B"),saved[0]["noteB"])
        assertNull(saved[1]["noteB"])
        assertNull(saved[1]["noteA"])
        assertEquals(JsonPrimitive("new A"),saved[2]["noteA"])
        assertEquals(JsonPrimitive("2.00"),saved[2]["Amount"])
        assertEquals(2,saves)
    }

    @Test fun legacyRenameAndReusingTheOriginalNameDoesNotPretendToKnowWhichRowSurvived() = runBlocking {
        val page = FeedCatalogue.TreatmentRecipe
        val opened = raw(page.kind,97,Json.parseToJsonElement("""{"name":"Mix","ingredients":[{"name":"A","amount":2}]}""").jsonObject)
        val latest = raw(page.kind,97,Json.parseToJsonElement("""{"name":"Mix","ingredients":[{"name":"A","amount":2,"extension":"new"}]}""").jsonObject)
        memory.saveLocal(listOf(latest))
        val form = FeedScreenRules.initial(page,opened.data)
        val old = form.rows("ingredients").single()
        val renamed = withIngredientRows(form,opened.data,listOf(old.with("name",JsonPrimitive("X")),old),listOf(0,null))
        val error = runCatching {
            session().commit(id(98)) {
                saveForm(page,opened.data,EditAnswers(),ingredientOrigins=ingredientOrigins(renamed,opened.data)) {
                    feed.saveRecipe(renamed,it)
                }
            }
        }.exceptionOrNull() as EditsDontFit
        assertEquals(listOf("LegacyIngredientRows"),error.reasons)
        assertEquals(0,saves)
        assertEquals(latest.data,memory.list(space,page.kind).single().data)
    }

    @Test fun legacyReorderOfIndistinguishableRowsIsRefusedButAnUnrelatedEditCanSave() = runBlocking {
        val page = FeedCatalogue.TreatmentRecipe
        val opened = raw(page.kind,94,Json.parseToJsonElement("""{"name":"Mix","ingredients":[{"name":"A","extension":1},{"name":"A","extension":2},{"name":"B"}]}""").jsonObject)
        val latest = raw(page.kind,94,Json.parseToJsonElement("""{"name":"Mix","ingredients":[{"name":"A","extension":11},{"name":"A","extension":22},{"name":"B","extension":33}]}""").jsonObject)
        memory.saveLocal(listOf(latest))
        val form = FeedScreenRules.initial(page,opened.data)
        val rows = form.rows("ingredients")
        val reordered = form.with("ingredients",JsonArray(listOf(rows[1],rows[2],rows[0])))
        suspend fun submit(draft: JsonObject) = session().commit(id(95)) {
            saveForm(page,opened.data,EditAnswers(),ingredientOrigins=ingredientOrigins(draft,opened.data)) {
                feed.saveRecipe(draft,it)
            }
        }
        val error = runCatching { submit(reordered) }.exceptionOrNull() as EditsDontFit
        assertEquals(listOf("LegacyIngredientRows"),error.reasons)
        assertEquals(0,saves)
        assertEquals(latest.data,memory.list(space,page.kind).single().data)
        submit(form.with("method",JsonPrimitive("New method")))
        val saved = memory.list(space,page.kind).single().data
        assertEquals(JsonPrimitive("New method"),saved.value("method"))
        assertEquals(latest.data.value("ingredients"),saved.value("ingredients"))
        assertEquals(1,saves)
    }

    @Test fun removingLastBottleRechecksItsIdentityAndRetryCannotRemoveAnotherBottle() = runBlocking {
        val recipe = raw("treatmentRecipes",78,buildJsonObject { put("name","Synthetic mix") })
        memory.saveLocal(listOf(recipe))
        val session = session()
        suspend fun bottles() = session.load(FeedCatalogue.TreatmentRecipe,"da",labels,emptyList())
            .recipes!!.recipes.single().bottles
        session.saveCan(id(81),recipe.data,volume(),date,true)
        val displayed = bottles().single()
        session.saveCan(id(82),recipe.data,volume(),LocalDate.parse("2026-12-02"),true)
        val latest = bottles().first()
        val before = saves
        assertTrue(runCatching { session.removeShownMix(id(83),displayed,true,"da") }.exceptionOrNull() is GardenChanged)
        assertEquals(before,saves)
        assertEquals(listOf(latest,displayed),bottles())
        session.removeShownMix(id(84),latest,true,"en")
        session.removeShownMix(id(84),latest,true,"en")
        assertEquals(before+1,saves)
        assertEquals(listOf(displayed),bottles())
        assertTrue(memory.list(space,"supplyEntries").isEmpty())
    }

    @Test fun failedProductSaveCanBeRetriedAfterRecreationAndDoubleSubmitOnlyQueuesOnce()=runBlocking {
        val request=id(1)
        suspend fun submit()=session().commit(request,"products") {
            listOf(feed.saveProduct(buildJsonObject {put("name","Synthetic product")},FeedNutrients(emptyList(),emptyMap()),null))
        }
        failed=true;assertTrue(runCatching {submit()}.isFailure);assertTrue(memory.list(space,"products").isEmpty());assertEquals(0,notices)
        failed=false;submit();submit()
        assertEquals(2,saves);assertEquals(1,notices)
        assertEquals("Synthetic product",session().load(FeedCatalogue.Product,"en",labels,emptyList()).products.single().product.txt("name"))
    }
    @Test fun changedNewProductRetryNeverClaimsAReceiptOrRewritesANewerVersion() = runBlocking {
        val request=id(88)
        suspend fun save(name:String) = session().commit(request) {
            saveForm(FeedCatalogue.Product,emptyForm,EditAnswers()) {
                feed.saveProduct(buildJsonObject {put("name",name)},FeedNutrients(emptyList(),emptyMap()),it)
            }
        }
        save("Initial"); save("Initial")
        assertEquals(1,notices)
        assertTrue(runCatching { save("Changed draft") }.exceptionOrNull() is GardenChanged)
        assertEquals("Initial",memory.list(space,"products").single().data.txt("name"))
        memory.saveLocal(listOf(raw("products",88,buildJsonObject {put("name","Synced name");put("extension",42)})))
        assertTrue(runCatching { save("Initial") }.exceptionOrNull() is GardenChanged)
        assertEquals(1,notices)
        val newer=memory.list(space,"products").single().data
        assertEquals("Synced name",newer.txt("name"));assertEquals(JsonPrimitive(42),newer["extension"])
    }
    @Test fun oldOwnerCannotWriteAndHelpersOrViewersMayReadRecipesButNotProductsOrSoil()=runBlocking {
        for(role in listOf(CollectionRole.Helper,CollectionRole.Viewer)) {
            val s=session(ActiveRecords(login=Login("synthetic"),role=role))
            assertTrue(s.load(FeedCatalogue.Feed,"en",labels,emptyList()).feeds!!.feeds.isEmpty())
            assertTrue(s.load(FeedCatalogue.TreatmentRecipe,"da",labels,emptyList()).recipes!!.recipes.isEmpty())
            for(p in listOf(FeedCatalogue.Product,FeedCatalogue.SoilMix))
                assertTrue(runCatching {s.load(p,"en",labels,emptyList())}.isFailure)
            var reachedBuilder=false
            assertTrue(runCatching {s.commit(id(1)){reachedBuilder=true;emptyList()}}.isFailure)
            assertFalse("Forbidden edits must not even construct a write",reachedBuilder)
        }
        current=false
        assertTrue(runCatching {session().commit(id(1)){ emptyList() }}.isFailure)
        assertEquals(0,saves)
    }
    @Test fun deletedRecipeCannotCreateBottleNorTakeStockAndTwoIdenticalMixesUseOneId()=runBlocking {
        val row=raw("treatmentRecipes",2,buildJsonObject {put("name","Synthetic bottle");put("ingredients",JsonArray(emptyList()))})
        memory.saveLocal(listOf(row))
        suspend fun mix(r:String)=session().commit(r,"feedMixings") {listOf(feed.newBottle(unchanged("treatmentRecipes",row.data),volume(),date))}
        mix(id(3));mix(id(3));assertEquals(1,memory.list(space,"feedMixings").size);assertTrue(memory.list(space,"supplyEntries").isEmpty())
        val deleted=RawRecord.read(space,"treatmentRecipes",row.data.with("deletedAt",JsonPrimitive("2026-12-02T10:00:00Z")).toString())
        memory.saveLocal(listOf(deleted))
        assertTrue(runCatching {mix(id(4))}.exceptionOrNull() is GardenGone)
        assertEquals(1,memory.list(space,"feedMixings").size)
    }
    @Test fun soilBatchAndTopUpUseIndependentStableIdsAndAnUnconfirmedStockSheetNeverWrites()=runBlocking {
        val row=raw("soilMixes",5,buildJsonObject {put("name","Synthetic soil");put("unit","Parts")
            put("ingredients",JsonArray(listOf(buildJsonObject{put("name","Perlite");put("amount",1)})))})
        memory.saveLocal(listOf(row))
        val s=session()
        suspend fun start()=s.commit(id(6),"soilBatches"){soil.batch.mix(unchanged("soilMixes",row.data),volume(),date)}
        start();start()
        val b=memory.list(space,"soilBatches").single()
        assertEquals(id(6),b.key.id); assertEquals(requestId(id(6),1),memory.list(space,"batchMixings").single().key.id)
        suspend fun top()=s.commit(id(7),"batchMixings"){soil.batch.topUp(b.key.id,volume(),date,live("soilBatches",b.key.id))}
        top();top()
        assertEquals(2,memory.list(space,"batchMixings").size);assertTrue(memory.list(space,"supplyEntries").isEmpty())
        assertEquals("3",s.load(FeedCatalogue.SoilMix,"en",labels,emptyList()).soil!!.mixes.single().batches.single().litres)
    }
    @Test fun smoothNonConflictingMergePreservesRemoteFieldsButNeverOverwritesAnOverlappingEdit() = runBlocking {
        val page=FeedCatalogue.Product
        val opened=raw("products",20,buildJsonObject {put("name","First");put("notes","v1")})
        fun row(name:String, note:String)=raw("products",20,buildJsonObject {put("name",name);put("notes",note);put("future",7)})
        suspend fun submit(answers:EditAnswers=EditAnswers()) = session().commit(id(21)) {
            saveForm(page,opened.data,answers) { before -> feed.saveProduct(buildJsonObject {put("name","Mine")},
                FeedScreenRules.productNutrients(opened.data),before) }
        }
        memory.saveLocal(listOf(row("First","remote"))); submit()
        val merged=memory.find(opened.key)!!
        assertEquals("Mine",merged.data.txt("name"));assertEquals("remote",merged.data.txt("notes"))
        assertEquals(JsonPrimitive(7),merged.data["future"]);assertEquals(1,notices)
        submit();assertEquals(1,notices)
        memory.saveLocal(listOf(row("Theirs","remote")))
        val failure=runCatching {submit()}.exceptionOrNull() as AskFirst
        val conflict=(failure.question as EditQuestion.Newer).conflicts.single()
        assertEquals("Theirs",memory.find(opened.key)!!.data.txt("name")); assertEquals(1,notices)
        submit(EditAnswers().pick(conflict,EditChoice.Newer));assertEquals(1,notices)
        submit(EditAnswers().pick(conflict,EditChoice.Mine));assertEquals(2,notices)
        assertEquals("Mine",memory.find(opened.key)!!.data.txt("name"))
    }

    @Test fun originalSavedFormSurvivesProcessStateRoundTripWithSameRequestAndNoNumericRounding() {
        val scope=formFor("measure",draft=volumeForm()).with("draft",buildJsonObject{put("volume","1,250");put("unit","Litres")})
        val restored=Json.parseToJsonElement(scope.toString()).jsonObject
        assertEquals(scope.txt("request"),restored.txt("request"));assertEquals("1.25",volume(restored.getValue("draft").jsonObject))
        assertTrue(runCatching{numeric("2,1.3")}.isFailure);assertTrue(runCatching{numeric("1e2")}.isFailure)
        assertTrue(runCatching{numeric("2.5",true)}.isFailure)
    }

    @Test fun anUppercaseWireIdCanBeEditedAndDeletedWithoutChangingItsSpelling()=runBlocking {
        val rawId="A1234567-0000-4000-ABCD-00000000A12D"
        val p=RawRecord.read(space,"products","""{"id":"$rawId","name":"Synthetic"}""")
        memory.saveLocal(listOf(p))
        session().commit(id(20)) {
            val current=unchanged("products",p.data)
            listOf(feed.saveProduct(buildJsonObject {put("notes","updated")},FeedScreenRules.productNutrients(current.data),current))
        }
        val updated=memory.find(p.key)!!
        assertEquals("updated", updated.data.txt("notes")); assertEquals(rawId,updated.data.txt("id"))
        session().commit(id(21)) { feed.delete(FeedCatalogue.Product,unchanged("products",updated.data)) }
        val removed=memory.find(p.key)!!
        assertEquals(rawId,removed.data.txt("id")); assertNotNull(removed.data.value("deletedAt")?.jsonPrimitive?.contentOrNull)
    }

    @Test fun aLostCanReceiptCannotChargeFiveLitresForOneAndUsesTheStoredDoseAndDay()=runBlocking {
        val product=raw("products",10,buildJsonObject { put("name","Synthetic product") })
        val dose=buildJsonObject { put("productId",product.key.id);put("name","Synthetic");put("amount",2)
            put("unit","Millilitres");put("per",1);put("perUnit","Litres") }
        val f=raw("feeds",11,buildJsonObject {put("name","Synthetic can");put("products",JsonArray(listOf(dose)))})
        val supply=raw("supplies",12,buildJsonObject {put("name","Synthetic stock");put("productId",product.key.id);put("unit","3")})
        memory.saveLocal(listOf(product,f,supply))
        val s=session(); val req=id(13)
        val first=requireNotNull(s.saveCan(req,f.data,JsonPrimitive(1),date,false).nextSheet)
        assertTrue(runCatching { s.saveCan(req,f.data,JsonPrimitive(5),date,false) }.exceptionOrNull() is GardenChanged)
        val newer=RawRecord.read(space,"feeds",f.data.with("products",JsonArray(listOf(dose.with("amount",JsonPrimitive(9))))).toString())
        memory.saveLocal(listOf(newer))
        val retried=requireNotNull(s.saveCan(req,f.data,JsonPrimitive("1.0"),LocalDate.parse("2026-12-02"),false).nextSheet)
        fun choices(sheet:JsonObject)=sheet.getValue("draft").jsonObject.rows("lines")
        assertEquals("2",choices(first).single().txt("amount"))
        assertEquals("2",choices(retried).single().txt("amount"))
        assertEquals(date.toString(),retried.getValue("source").jsonObject.txt("day"))
        assertEquals("Millilitres",choices(retried).single().txt("unit"))
        assertEquals(1,memory.list(space,"feedMixings").size)
        val src=retried.getValue("source").jsonObject
        val reqStock=id(14)
        val changedUnit=RawRecord.read(space,"supplies",supply.data.with("unit",JsonPrimitive("Grams")).toString())
        memory.saveLocal(listOf(changedUnit))
        assertTrue(runCatching { s.acceptStock(reqStock,src,choices(retried)) }.exceptionOrNull() is GardenChanged)
        assertTrue(memory.list(space,"supplyEntries").isEmpty())
        memory.saveLocal(listOf(supply))
        s.acceptStock(reqStock,src,choices(retried));s.acceptStock(reqStock,src,choices(retried))
        assertEquals("2",memory.list(space,"supplyEntries").single().data.txt("amount"))
    }

    @Test fun aRecoveredSoilBatchOrTopUpOnlyOffersItsActualMixing()=runBlocking {
        val supply=raw("supplies",30,buildJsonObject {put("name","Perlite");put("unit","3")})
        val mix=raw("soilMixes",31,buildJsonObject {put("name","Demo mix");put("unit","Parts")
            put("ingredients",JsonArray(listOf(buildJsonObject {put("name","Perlite");put("amount",1);put("supplyId",supply.key.id)})))})
        memory.saveLocal(listOf(supply,mix));val s=session()
        val created=s.saveSoilMixing(id(32),mix.data,null,JsonPrimitive(1),date,"en")!!
        assertEquals("1000",created.getValue("draft").jsonObject.rows("lines").single().txt("amount"))
        assertTrue(runCatching {s.saveSoilMixing(id(32),mix.data,null,JsonPrimitive(5),date,"en")}.exceptionOrNull() is GardenChanged)
        val batch=memory.list(space,"soilBatches").single().data
        val up=s.saveSoilMixing(id(33),mix.data,batch,JsonPrimitive(2),date,"en")!!
        assertEquals("2000",up.getValue("draft").jsonObject.rows("lines").single().txt("amount"))
        assertTrue(runCatching {s.saveSoilMixing(id(33),mix.data,batch,JsonPrimitive(9),date,"en")}.exceptionOrNull() is GardenChanged)
        assertEquals(2,memory.list(space,"batchMixings").size)
        assertTrue(memory.list(space,"supplyEntries").isEmpty())
    }

    @Test fun aSoilCopyDoesNotParseAnExtensionThatIsNumericInTheFeedEditor() = runBlocking {
        val page = FeedCatalogue.SoilMix
        for ((index, text) in listOf("007,50", "handful").withIndex()) {
            val row = buildJsonObject { put("name","Bark"); put("amount",2); put("per",text); put("extra","keep") }
            val original = raw(page.kind,110 + index,buildJsonObject {
                put("name","Before"); put("unit","Parts"); put("ingredients",JsonArray(listOf(row)))
            })
            memory.saveLocal(listOf(original))
            val draft = CatalogueFormEdits.fields(page,original.data).with("name",JsonPrimitive("After"))
            val request = id(120 + index)
            session().saveSoilCopy(request,original.data,tidyFields(FeedCatalogue.SoilMix,draft),"Dec 2026")
            val copy = memory.find(RecordKey(space,page.kind,request))!!.data
            assertEquals("Extension in soil is text, including its spelling",row["per"],copy.rows("ingredients").single()["per"])
            assertEquals("keep",copy.rows("ingredients").single().txt("extra"))
            assertEquals(original.data,memory.find(original.key)!!.data)
        }
    }

    @Test fun reviewingANewerMixAfterALostReceiptConfirmsTheSavedCanDayAndDosesInstead() = runBlocking {
        val page = FeedCatalogue.Feed
        val product = raw("products",131,buildJsonObject { put("name","Product") })
        val supply = raw("supplies",132,buildJsonObject { put("name","Bottle on shelf"); put("productId",product.key.id); put("unit","Millilitres") })
        fun feed(name: String, amount: Int) = raw(page.kind,133,buildJsonObject {
            put("name",name); put("products",JsonArray(listOf(buildJsonObject {
                put("productId",product.key.id); put("name","Product"); put("amount",amount)
                put("unit","Millilitres"); put("per",1); put("perUnit","Litres")
            })))
        })
        val old = feed("Old",2)
        memory.saveLocal(listOf(product,supply,old))
        val opened = formFor("measure",old.data,volumeForm()).with("draft",
            buildJsonObject { put("volume","1"); put("unit","Litres") })
        val restored = Json.parseToJsonElement(opened.toString()).jsonObject
        suspend fun save(form: JsonObject, day: LocalDate): GardenSave {
            val litres = requireNotNull(volume(form.getValue("draft").jsonObject))
            return session().saveCan(form.txt("request"),form.getValue("source").jsonObject,JsonPrimitive(litres),day,false)
        }
        // Database succeeded; restore the OS snapshot taken before it was acknowledged.
        val first = requireNotNull(save(opened,date).mixNotice)
        assertEquals("Old",first.txt("name")); assertEquals("false",first.txt("alreadySaved"))
        memory.saveLocal(listOf(feed("New",4)))
        val card = session().load(page,"en",labels,emptyList()).feeds!!.feeds.single()
        val reviewed = restored.with("source",card.feed)
        assertEquals("4",FeedScreenRules.measure(card.doses.single(),JsonPrimitive(1)))
        val result = save(reviewed,LocalDate.parse("2026-12-02"))
        val notice = requireNotNull(result.mixNotice)
        val stock = result.nextSheet
        val saved = memory.list(space,"feedMixings").single().data
        assertEquals("Old",saved.txt("feedName"))
        assertEquals("2",requireNotNull(stock).getValue("draft").jsonObject.rows("lines").single().txt("amount"))
        assertTrue(memory.list(space,"supplyEntries").isEmpty())
        assertEquals("The spoken confirmation must name the only saved can","Old",notice.txt("name"))
        assertEquals("1",notice.txt("litres"))
        assertEquals(date.toString(),notice.txt("mixedOn"))
        assertEquals(saved.value("doses"),notice.value("doses"))
        assertEquals("true",notice.txt("alreadySaved"))
        assertEquals(1,notices)
    }

    @Test fun reviewingBeforeTheFirstBottleSaveCreatesItButAReplayOnlyReturnsThatBottle() = runBlocking {
        val page = FeedCatalogue.TreatmentRecipe
        fun recipe(name: String, amount: Int) = raw(page.kind,141,buildJsonObject {
            put("name",name); put("ingredients",JsonArray(listOf(buildJsonObject { put("name","Soap"); put("amount",amount) })))
        })
        val before = recipe("First version",1)
        memory.saveLocal(listOf(before))
        val form = formFor("measure",before.data,volumeForm()).with("draft",
            buildJsonObject { put("volume","375"); put("unit","Millilitres") })
        suspend fun save(shown: JsonObject, day: LocalDate) = session().saveCan(shown.txt("request"),
            shown.getValue("source").jsonObject,JsonPrimitive(requireNotNull(volume(shown.getValue("draft").jsonObject))),day,true)
        suspend fun review() = form.with("source",session().load(page,"en",labels,emptyList()).recipes!!.recipes.single().recipe)
        memory.saveLocal(listOf(recipe("Version at first save",2)))
        assertTrue(runCatching { save(form,date) }.exceptionOrNull() is GardenChanged)
        assertTrue(memory.list(space,"feedMixings").isEmpty())
        val first = save(review(),date)
        assertNull(first.nextSheet)
        val fresh = requireNotNull(first.mixNotice)
        assertEquals("false",fresh.txt("alreadySaved")); assertEquals("Version at first save",fresh.txt("name"))
        assertEquals("0.375",fresh.txt("litres"))
        memory.saveLocal(listOf(recipe("Later recipe",4)))
        val replay = save(review(),LocalDate.parse("2026-12-02"))
        assertNull(replay.nextSheet)
        val notice = requireNotNull(replay.mixNotice)
        assertEquals("true",notice.txt("alreadySaved")); assertEquals("Version at first save",notice.txt("name"))
        assertEquals(date.toString(),notice.txt("mixedOn")); assertEquals("0.375",notice.txt("litres"))
        // As on the web, a bottle records its recipe ID but no ingredient-dose snapshot.
        assertEquals(JsonArray(emptyList()),notice.value("doses"))
        assertEquals(before.key.id,memory.list(space,"feedMixings").single().data.txt("recipeId"))
        assertTrue(memory.list(space,"supplyEntries").isEmpty()); assertEquals(1,notices)
    }

    @Test fun eachEditorOnlyParsesItsOwnNumericInputsNotAnotherFormsFieldOrAnExtensionArray() {
        val extension = Json.parseToJsonElement("""["opaque",{"amount":"future format"}]""")
        val row = buildJsonObject {
            put("amount","2,50"); put("per","0,75"); put("defaultDose","future text"); put("products",extension)
        }
        val draft = buildJsonObject {
            put("ingredients",JsonArray(listOf(row))); put("products",JsonArray(listOf(row))); put("amount","future root")
            put("defaultDose","3,5"); put("per","0,5"); put("keepsMonths","07"); put("daysBeforeEating","03")
        }
        val product = tidyFields(FeedCatalogue.Product,draft)
        assertEquals(JsonPrimitive(3.5),product["defaultDose"]); assertEquals(JsonPrimitive(0.5),product["per"])
        assertEquals(draft["products"],product["products"]); assertEquals(JsonPrimitive("07"),product["keepsMonths"])
        val feed = tidyFields(FeedCatalogue.Feed,draft)
        assertEquals(JsonPrimitive(7),feed["keepsMonths"]); assertEquals(JsonPrimitive("03"),feed["daysBeforeEating"])
        val dose = feed.rows("products").single()
        assertEquals("2.50",dose.getValue("amount").toString()); assertEquals(JsonPrimitive(0.75),dose["per"])
        assertEquals(JsonPrimitive("future text"),dose["defaultDose"]); assertEquals(extension,dose["products"])
        val recipe = tidyFields(FeedCatalogue.TreatmentRecipe,draft)
        assertEquals(JsonPrimitive(3),recipe["daysBeforeEating"]); assertEquals(dose,recipe.rows("ingredients").single())
        val soil = tidyFields(FeedCatalogue.SoilMix,draft)
        assertEquals(row.with("amount",Json.parseToJsonElement("2.50")),soil.rows("ingredients").single())
        assertEquals(JsonPrimitive("future root"),soil["amount"]); assertEquals(draft["products"],soil["products"])
    }

    @Test fun copyingTheProjectedEditorFormPreservesUnknownFieldsButGetsFreshStamps() = runBlocking {
        val future = Json.parseToJsonElement("""{"deep":[null,{"text":" 7,5 "}]}""")
        val source = raw("soilMixes", 99, buildJsonObject {
            put("NaMe","Before"); put("Unit","Parts"); put("FutureMix",future)
            put("createdAt","2020-01-02T00:00:00Z"); put("UPDATEDAT","2021-02-03T00:00:00Z")
            put("RetiredOn","2022-03-04")
            put("Ingredients",JsonArray(listOf(buildJsonObject { put("name","Bark"); put("amount",1); put("futureIngredient",future) })))
        })
        memory.saveLocal(listOf(source))
        val draft = CatalogueFormEdits.fields(FeedCatalogue.SoilMix,source.data).with("name",JsonPrimitive("After"))
        session().saveSoilCopy(id(100),source.data,tidyFields(FeedCatalogue.SoilMix,draft),"Dec 2026")
        val copy = memory.list(space,"soilMixes").single { it.key != source.key }.data
        assertEquals(future,copy["FutureMix"])
        assertEquals(future,copy.rows("ingredients").single()["futureIngredient"])
        assertEquals("After (Dec 2026)",copy.txt("name"))
        assertEquals(id(100),copy.txt("id"))
        assertNotEquals(source.data.txt("createdAt"),copy.txt("createdAt"))
        assertNotEquals(source.data.txt("updatedAt"),copy.txt("updatedAt"))
        assertEquals(JsonNull,copy.value("retiredOn"))
        assertEquals(JsonNull,copy.value("deletedAt"))
        assertEquals(source.data,memory.find(source.key)!!.data)
    }

    @Test fun saveSoilAsNewKeepsRemotelyEditedOriginalAndOnlyCreatesOneCopy()=runBlocking {
        val opened=raw("soilMixes",91,buildJsonObject {
            put("name","Synthetic mix");put("notes","Opened note");put("unit","Parts")
            put("ingredients",JsonArray(listOf(buildJsonObject { put("name","Bark");put("amount",1) })))
        })
        memory.saveLocal(listOf(opened))
        val draft=opened.data.with("ingredients",JsonArray(listOf(buildJsonObject { put("name","Bark");put("amount",2) })))
        val newer=RawRecord.read(space,"soilMixes",opened.data.with("notes",JsonPrimitive("Remote note"))
            .with("future",JsonPrimitive(42)).with("updatedAt",JsonPrimitive("2026-12-01T10:01:00Z")).toString())
        memory.saveLocal(listOf(newer))
        val s=session()
        s.saveSoilCopy(id(92),opened.data,draft,"Dec 2026"); s.saveSoilCopy(id(92),opened.data,draft,"Dec 2026")
        assertEquals(2,memory.list(space,"soilMixes").size)
        assertEquals(newer.data,memory.find(newer.key)!!.data)
        val copy=memory.find(RecordKey(space,"soilMixes",id(92)))!!.data
        assertEquals("2",copy.rows("ingredients").single().txt("amount"))
        assertEquals(1,notices)
        assertTrue(runCatching{ session(ActiveRecords(login=Login("synthetic"),role=CollectionRole.Helper))
            .saveSoilCopy(id(93),opened.data,draft,"Dec 2026") }.isFailure)
        assertEquals(2,memory.list(space,"soilMixes").size)
    }

    @Test fun storedDoseUsesTheReadersDecimalSeparatorWithoutChangingPrecisionOrHalfTypedText() {
        val stored = Json.parseToJsonElement("""{"amount":7.500,"per":0.75}""").jsonObject
        assertEquals("7,500",stored.numberField("amount","da"))
        assertEquals("0,75",stored.numberField("per","da-DK"))
        assertEquals("7.500",stored.numberField("amount","en"))
        val bad = stored.with("amount",JsonPrimitive("7,5,,"))
        assertEquals("7,5,,",bad.numberField("amount","da"))
        assertTrue(runCatching { tidyFields(FeedCatalogue.Feed,buildJsonObject { put("products",JsonArray(listOf(bad))) }) }.isFailure)
        assertEquals("7.500",stored.txt("amount"))
    }

    @Test fun catalogueFollowsPersonDateStyleInBothLanguagesWithoutChangingWireDates()=runBlocking {
        val iso="2026-09-19"
        val styles=listOf(DateStyle.DayFirst,DateStyle.MonthFirst,DateStyle.YearFirst)
        val expected=listOf(listOf("19 Sep 2026","19. sep. 2026"),listOf("Sep 19, 2026","sep. 19, 2026"),listOf(iso,iso))
        fun prefs(dates:DateStyle)=RawRecord.read(editor.person,"settings",
            buildJsonObject { put("id",id(100));put("updatedAt","2026-12-01T10:00:00Z");put("dates",dates.name) }.toString())
        val s=session()
        assertEquals(DateStyle.DayFirst,s.load(FeedCatalogue.Feed,"en",labels,emptyList()).dateStyle)
        for ((i,style) in styles.withIndex()) {
            memory.saveLocal(listOf(prefs(style)))
            for (page in listOf(FeedCatalogue.Feed,FeedCatalogue.Product,FeedCatalogue.TreatmentRecipe,FeedCatalogue.SoilMix))
                for ((j,language) in listOf("en-GB","da-DK").withIndex()) {
                    val data=s.load(page,language,labels,emptyList())
                    assertEquals(style,data.dateStyle)
                    assertEquals(expected[i][j],dayText(iso,language,data.dateStyle))
                }
        }
        assertEquals("YearFirst",memory.list(editor.person,"settings").single().data.txt("dates"))
    }
}
