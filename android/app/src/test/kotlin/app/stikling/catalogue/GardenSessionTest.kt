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
        val first=s.saveCan(req,f.data,JsonPrimitive(1),date,false)!!
        assertTrue(runCatching { s.saveCan(req,f.data,JsonPrimitive(5),date,false) }.exceptionOrNull() is GardenChanged)
        val newer=RawRecord.read(space,"feeds",f.data.with("products",JsonArray(listOf(dose.with("amount",JsonPrimitive(9))))).toString())
        memory.saveLocal(listOf(newer))
        val retried=s.saveCan(req,f.data,JsonPrimitive("1.0"),LocalDate.parse("2026-12-02"),false)!!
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
        s.saveSoilCopy(id(92),draft,"Dec 2026"); s.saveSoilCopy(id(92),draft,"Dec 2026")
        assertEquals(2,memory.list(space,"soilMixes").size)
        assertEquals(newer.data,memory.find(newer.key)!!.data)
        val copy=memory.find(RecordKey(space,"soilMixes",id(92)))!!.data
        assertEquals("2",copy.rows("ingredients").single().txt("amount"))
        assertEquals(1,notices)
        assertTrue(runCatching{ session(ActiveRecords(login=Login("synthetic"),role=CollectionRole.Helper))
            .saveSoilCopy(id(93),draft,"Dec 2026") }.isFailure)
        assertEquals(2,memory.list(space,"soilMixes").size)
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
