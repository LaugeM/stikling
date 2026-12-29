package app.stikling.core.compare

import app.stikling.core.goldenVectors
import app.stikling.core.names.*
import app.stikling.core.storage.*
import app.stikling.core.storage.RecordOwner
import app.stikling.core.sync.*
import app.stikling.core.today.*
import kotlinx.coroutines.test.runTest
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.serialization.json.*
import kotlin.test.*
import kotlin.time.Instant

class ComparePagesTest {
    private val space=RecordSpace(RecordOwner.Collection,"synthetic")
    private val dict=PlantDictionary(NameData(listOf(
        GenusData("Monstera",species=listOf("adansonii","deliciosa"),synonyms=mapOf("borsigiana" to "Monstera deliciosa"),cultivars=listOf(CultivarData("Albo","deliciosa"),CultivarData("Thai Constellation","deliciosa"))),
        GenusData("Hoya",species=listOf("carnosa","kerrii"),cultivars=listOf(CultivarData("Krimson Queen","carnosa"))),
        GenusData("Alocasia",species=listOf("zebrina")))))
    private val everyday=listOf(EverydayNames("en",listOf(EverydayPlant("Monstera","deliciosa",names=listOf("Swiss cheese plant")))))
    private fun JsonObject.str(k:String)=get(k)?.jsonPrimitive?.contentOrNull
    private fun JsonObject.rows(k:String)=getValue(k).jsonArray.map { it.jsonObject }
    private fun JsonObject.ss(k:String)=getValue(k).jsonArray.map { it.jsonPrimitive.content }
    private fun JsonObject.name()=CompareName(str("name").orEmpty(),str("genus"),str("species"),str("cultivar"))
    private fun JsonObject.mine(vararg kinds:String)=kinds.flatMap { k->rows(k).map { r-> RawRecord.read(space,k,r.toString()) } }
    private fun id(n:Int)="abcdef00-1234-4567-89ab-"+n.toString().padStart(12,'0')
    private fun row(kind:String,n:Int,vararg fields:Pair<String,JsonElement>)=RawRecord.read(space,kind,JsonObject(fields.toMap()+("id" to JsonPrimitive(id(n)))).toString())
    private fun p(s:String)=JsonPrimitive(s)
    private fun records(action:String)=wireJson.parseToJsonElement(goldenVectors("compare-screen")).jsonObject.rows("cases").filter { it.getValue("input").jsonObject.str("action")==action }
    @Test fun onlyRecognizedPublicAddressesAndContactsMatchTheReference() {
        for(c in records("address")) assertEquals(c["expected"]?.jsonPrimitive?.contentOrNull,CompareInput.address(c["input"]!!.jsonObject.str("address")),c.str("name"))
        for(c in records("contact")) assertEquals(c["expected"]!!.jsonPrimitive.boolean,CompareInput.contact(c["input"]!!.jsonObject.str("contact"))!=null,c.str("name"))
    }
    @Test fun bothLanguagesReadStructuredAndPlainListsLikeTheReference() {
        for(c in records("read")){
            val i=c.getValue("input").jsonObject;val e=c.getValue("expected").jsonObject;val m=c.str("name")
            val r=CompareInput.read(i.str("text"),dict,everyday)
            assertEquals(e.str("kind"),r.kind.name,m);assertEquals(e.ss("unreadLines"),r.unread,m)
            assertEquals(e.rows("plants").map { it.name() },r.plants.map { it.named },m);assertEquals(e.rows("wishes").map { it.name() },r.wishes,m)
            assertEquals(e.rows("plants").map { listOf(it.str("spare"),it.str("spareCount"),it.str("stage")) },r.plants.map { listOf(it.spare.name,it.count.toString(),it.stage) },m)
        }
    }
    @Test fun bothSidesExtrasAndTheCopyableReplyMatchTheActualService() {
        for(c in records("match")){
            val i=c.getValue("input").jsonObject;val e=c.getValue("expected").jsonObject;val f=i.getValue("friend").jsonObject
            val l=i.str("language")!!;val w=testWords(l)
            val friend=TheirList(plants=f.rows("plants").map {TheirPlant(it.name(),CompareSpare.valueOf(it.str("spare")!!),it.str("spareCount")!!.toInt(),it.str("stage"),it.str("type")=="Propagation")},
                wishes=f.rows("wishes").map { it.name() },wishlistShared=true)
            val result=MyCompareList(space,i.mine("plants","propagations","wishes"),l,CollectionRole.Editor).compare(friend,dict)
            assertEquals(e.rows("forYou").map { listOf(it.str("name"),it.str("wish"),it.str("kind"),it.str("difference")) },result.forYou.map { listOf(it.plant.named.name,it.wishId,it.match.name,it.difference(w)) },l)
            assertEquals(e.rows("forThem").map { listOf(it.str("id"),it.str("name"),it.str("kind"),it.str("difference"),it.str("isSpare"),it.str("canMarkUpForSwap")) },
                result.forThem.map { listOf(it.id,it.display,it.match.name,it.difference(w),it.spare.toString(),it.mayMark.toString()) },l)
            assertEquals(e.ss("more"),result.more.map { it.named.name },l)
            assertEquals(e.str("reply"),result.reply(w),l);assertEquals(e.str("counts"),result.counts(w),l)
        }
    }
    @Test fun parentPairHistoryIncludesReversedParentsAndAggregatesRealSeedCounts() {
        for(c in records("pair")){
            val i=c.getValue("input").jsonObject;val e=c.getValue("expected").jsonObject
            val pair=CrossComparison(space,i.mine("crosses","seedLots","propagations"),TimeZone.UTC,i.str("language")!!,CollectionRole.Helper).pair(i.str("id")!!)!!
            assertEquals(e.ss("rows"),pair.rows.map { it.id });assertEquals(e.str("count"),pair.count.toString());assertEquals(e.str("took"),pair.took.toString())
            assertEquals(listOf("sown","cameUp","alive","kept","passed").map { e.str(it) },pair.counts.run { listOf(sown,cameUp,alive,kept,passed).map(Int::toString) })
            assertNull(pair.rows.first().pods);assertEquals(0,pair.rows.last().pods)
        }
    }
    @Test fun onlySelectedDescendantsGetCardsAndInheritedLeavesStopOnTheLastDayOfTheMonth() {
        val today=LocalDate(2026,3,8)
        val rows=listOf(row("crosses",1,"name" to p("Family")),row("seedLots",2,"crossId" to p(id(1))),
            row("propagations",3,"seedLotId" to p(id(2)),"startedOn" to p("2026-03-08"),"type" to p("Seed")),
            row("plants",4,"fromPropagationId" to p(id(3)),"acquiredOn" to p("2026-02"),"nickname" to p("Child"),"coverPhotoId" to p(id(80)),
                "verdict" to p("Keep"),"verdictReason" to p("  green  "),"verdictRating" to JsonPrimitive(4)),
            row("plants",5),row("leaves",8,"subjectId" to p(id(3)),"on" to p("2026-02-28"),"rating" to p("Low")),
            row("leaves",9,"subjectId" to p(id(3)),"on" to p("2026-03-01"),"rating" to p("High")),
            row("photos",10,"subjectId" to p(id(3)),"takenAt" to p("2026-02-22T08:15:00Z")),
            row("photos",11,"subjectId" to p(id(3)),"takenAt" to p("2026-03-01T10:00:00Z"),"isReference" to JsonPrimitive(true)),
            row("timeline",12,"subjectId" to p(id(3))),row("timeline",13,"subjectId" to p(id(3)),"deletedAt" to p("2026-03-01T10:00:00Z")))
        fun meas(n:Int,entry:Int,stamp:String,value:Int)=row("measurements",n,"subjectId" to p(id(3)),"entryId" to p(id(entry)),"kind" to p("Height"),"value" to JsonPrimitive(value),"measuredAt" to p(stamp))
        val page=CrossComparison(space,rows+listOf(meas(15,12,"2026-03-01T08:00:00Z",17),meas(16,12,"2026-02-22T08:15:00Z",2),meas(17,13,"2026-03-02T08:00:00Z",99)),TimeZone.UTC,"en",CollectionRole.Helper)
        assertTrue(page.seedlings(id(1),id(5)+",bad",today).needTwo)
        val v=page.seedlings(id(1),listOf(id(4),id(5),id(3).uppercase(),id(4),"bad").joinToString(","),today)
        assertEquals(listOf(id(3),id(4)),v.columns.map { it.id });assertTrue(v.hasVerdictRow)
        val (batch,plant)=v.columns;assertEquals(id(10),batch.photoId);assertEquals("High",batch.leaf?.rating);assertEquals("StageSown",batch.status.key)
        assertEquals(id(80),plant.photoId);assertEquals("Low",plant.leaf?.rating);assertEquals("Child",plant.name);assertEquals("green",plant.verdict?.reason);assertNull(batch.verdict)
        assertEquals(listOf("17"),batch.measurements.map { it.value });assertTrue(plant.measurements.isEmpty())
    }
    @Test fun ownMeasurementKindsGoByTheirLastName() {
        val input=records("columns").single()
        val data=input.getValue("input").jsonObject
        val rows=data.mine("crosses","seedLots","propagations","timeline","measurements","ownMeasureKinds")
        val cards=CrossComparison(space,rows,TimeZone.UTC,"en",CollectionRole.Editor)
            .seedlings(data.str("crossId")!!,data.str("ids"),LocalDate(2026,10,14))
        assertEquals(input.getValue("expected").jsonArray.map { it.jsonObject.let { m->Triple(m.str("ownId"),m.str("ownName"),m.str("value")) } },
            cards.columns.single().measurements.map { Triple(it.ownId,it.ownName,it.value) })
    }
    @Test fun loadEachLocalCollectionOnceAndNeverAllowHelperWrites()=runTest {
        val reads=mutableListOf<String>()
        val store=object:RecordStore by TodayStore(buildJsonObject {}) {
            override suspend fun list(space:RecordSpace,kind:String):List<RawRecord> {reads.add(kind);return emptyList()}
        }
        val snap=FriendCompareLoader(store,space).load("da",CollectionRole.Helper)
        assertEquals(setOf("wishes","plants","propagations"),reads.toSet());assertEquals(3,reads.size);assertFalse(snap.mayEdit)
        val wish=TheirPlant(CompareName("Friend's fern"))
        assertFailsWith<IllegalArgumentException>{snap.addWish(wish,WriteContext(space,Instant.parse("2026-03-03T08:00:00Z"),TimeZone.UTC,null){id(50)})}
        val result=snap.compare(TheirList(plants=listOf(wish)));assertTrue(result.nothingMatches);assertEquals(listOf(wish),result.more)
        reads.clear();CrossComparisonLoader(store,space,TimeZone.UTC).load(false,"en",CollectionRole.Helper).pair(id(9))
        assertEquals(CrossComparison.base,reads);reads.clear();CrossComparisonLoader(store,space,TimeZone.UTC).load(true,"da",CollectionRole.Editor)
        assertEquals(CrossComparison.base+CrossComparison.details,reads)
        assertEquals(CompareLookup.NotFound,compareLookup(false,false,404));assertEquals(CompareLookup.Gone,compareLookup(false,false,410))
        val plain=CompareInput.read("Fern");assertFailsWith<IllegalArgumentException>{plain.choose()};assertTrue(plain.choose(false).wishlistShared);assertFalse(plain.choose(true).wishlistShared)
    }
    @Test fun changeOnlyTheOriginalSpellingsAndRespectAMoreRecentDeletion() {
        val ctx=WriteContext(space,Instant.parse("2026-03-03T08:00:00Z"),TimeZone.UTC,null){id(50)}
        val own=row("plants",7,"nickname" to p("old"),"Nickname" to p("Willow"),"Genus" to p("Hoya"),
            "spare" to p("UpForSwap"),"Spare" to JsonNull,"futureAmount" to p("2.50"))
        val page=MyCompareList(space,listOf(own),"en",CollectionRole.Editor)
        val theirs=TheirList(wishes=listOf(CompareName("Willow","Hoya")),wishlistShared=true)
        val hit=page.compare(theirs).forThem.single()
        assertTrue(hit.mayMark);assertEquals("Willow",hit.display)
        val edit=page.markForSwap(hit,ctx).single() as RecordWrite.Edit
        val changed=own.edit(edit.edits).data
        assertEquals("UpForSwap",changed.str("Spare"));assertEquals("2.50",changed.str("futureAmount"))
        assertEquals(own.data["futureAmount"],changed["futureAmount"]);assertEquals("old",changed.str("nickname"))
        val deleted=row("plants",7,"genus" to p("Hoya"),"DeletedAt" to p("2026-03-03T08:00:00Z"))
        assertTrue(MyCompareList(space,listOf(deleted),"en",CollectionRole.Editor).markForSwap(hit,ctx).isEmpty())
        val made=page.addWish(TheirPlant(CompareName("nickname", " Hoya "," carnosa ",null)),ctx) as RecordWrite.New
        assertEquals("Hoya",made.record.data.str("genus"));assertEquals("carnosa",made.record.data.str("species"))
        val bad=row("plants",7,"genus" to p("Hoya"),"spareCount" to p("not whole"),"livesElsewhere" to p("no"))
        assertFailsWith<IllegalArgumentException>{ MyCompareList(space,listOf(bad),"en",CollectionRole.Editor).markForSwap(hit,ctx) }
    }
    @Test fun aRepeatedWishCanMarkItsPlantOnceAndNeverAnotherMatchingPlant() {
        val friend = assertIs<ComparePageState.Result>(ComparePage.submit(
            "Planter jeg leder efter\n- Mynte\n- Mynte", dict, everyday)).list
        val plant = row("plants", 7, "nickname" to p("Mynte"), "otherData" to p("Keep"))
        fun mine(raw: RawRecord) = MyCompareList(space, listOf(raw), "da", CollectionRole.Editor)
        val before = mine(plant)
        val ctx = WriteContext(space, Instant.parse("2026-03-03T12:00:00Z"), TimeZone.UTC, null) { id(91) }
        val choices = before.compare(friend).forThem
        assertEquals(2, choices.size)
        assertTrue(choices.all { it.id == plant.key.id && it.mayMark })
        for (tapped in choices) {
            val current = assertNotNull(before.compare(friend).markablePlantFor(tapped))
            val write = assertIs<RecordWrite.Edit>(before.markForSwap(current, ctx).single())
            assertEquals(plant.key, write.key)
            val marked = plant.editToSave(write.edits)
            assertEquals("UpForSwap", marked.data.str("spare"))
            assertEquals("Keep", marked.data.str("otherData"))
            assertNull(mine(marked).compare(friend).markablePlantFor(tapped))
            val replacement = row("plants", 8, "nickname" to p("Mynte"))
            assertNull(mine(replacement).compare(friend).markablePlantFor(tapped))
        }
    }

    @Test fun incomingLinkResultsCannotReplaceANewerAddressOrOpenAContactOnCopyFailure() {
        val old=ComparePage.submit("@ferns",dict,everyday)
        val newer=ComparePage.submit("@hoyas",dict,everyday)
        assertIs<ComparePageState.Loading>(newer)
        assertEquals(newer,ComparePage.accepted(newer,"@ferns",TheirList(),offline=false,code=200))
        assertEquals(old,ComparePage.accepted(old,"@ferns",TheirList(),offline=false,code=200,disposed=true))
        assertEquals(CompareLookup.Gone,(ComparePage.accepted(old,"@ferns",null,false,410) as ComparePageState.Failed).outcome)
        assertEquals(ReplyAction.CopyFailed,replyAction("guest@example.net",false))
        assertEquals(ReplyAction.Sheet,replyAction("javascript:alert(1)",true))
        assertEquals(ReplyAction.ComposeMailAfterCopy,replyAction("guest@example.net",true))
        assertEquals(ReplyAction.OpenHttpsAfterCopy,replyAction("https://example.net",true))
    }
    @Test fun aQuotedSeedAmountStaysExactAndPairNamesFollowDanishCulture() {
        val a=row("crosses",1,"podParentName" to p("Ål"),"pollenParentName" to p("Bud"),"seedAmount" to p("2.50"),"seedAmountUnit" to p("Grams"),"seedAmountIsAbout" to JsonPrimitive(true))
        val b=row("crosses",2,"podParentName" to p("BUD"),"pollenParentName" to p("Aal"))
        fun page(lang:String)=CrossComparison(space,listOf(a,b),TimeZone.UTC,lang,CollectionRole.Helper)
        assertEquals(2,page("da").pair(id(1))!!.count)
        assertEquals(1,page("en").pair(id(1))!!.count)
        val amount=page("da").pair(id(1))!!.rows.first {it.id==id(1)}.amount!!
        assertEquals("2.5",amount.value);assertTrue(amount.grams);assertTrue(amount.about)
        assertEquals("2.50",a.data.str("seedAmount"))
        val w=ComparePhrase { key,n,args -> when(key) {
            "AmountGrams"->args.first()+" g"; "AmountAbout"->"≈"+args.first()
            "AmountSeeds"->args.first()+if(n==1)" seed" else " seeds"
            "PhraseHeight"->args.first()+" tall"; "PhraseOwn"->args.joinToString(":")
            "PhraseLeaves"->args.first()+if(n==1) " leaf" else " leaves"
            else->error(key)
        }}
        assertEquals("≈2,5 g",amount.show(w,true))
        assertEquals("10 g",SeedQuantity("9.995",true,false).show(w,false))
        assertEquals("1 seeds",SeedQuantity("1.001",false,false).show(w,false))
        assertEquals("1 leaf",ComparedMeasure("Leaves",null,null,false,"1").show(w,false,false,"cm"))
        assertEquals("1 in tall",ComparedMeasure("Height",null,null,true,"2.54").show(w,true,false,"in"))

    }
    @Test fun markingForSwapCannotBeOverwrittenByAnEarlierPulledCopy() {
        val ctx=WriteContext(space,Instant.parse("2026-03-03T08:00:10Z"),TimeZone.UTC,null){id(50)}
        val theirs=TheirList(wishes=listOf(CompareName("Fern","Hoya")),wishlistShared=true)
        val oldPull=row("plants",7,"genus" to p("Hoya"),"updatedAt" to p("2026-03-03T08:00:05Z"))
        val common=arrayOf("genus" to p("Hoya"),"updatedAt" to p("2026-03-03T08:00:00Z"),
            "foreignField" to buildJsonObject { put("decimal","2.50"); put("note","keep") })
        for(extra in listOf(emptyArray<Pair<String,JsonElement>>(),
            arrayOf("UpdatedAt" to p("2026-03-03T08:00:03Z")),
            arrayOf("UPDATEDAT" to p("2026-03-03T08:00:20Z"),"UpdatedAt" to p("2026-03-03T08:00:03Z")))) {
            val own=row("plants",7,*common,*extra)
            val page=MyCompareList(space,listOf(own),"en",CollectionRole.Editor)
            val hit=page.compare(theirs).forThem.single()
            val plan=page.markForSwap(hit,ctx).single() as RecordWrite.Edit
            val result=own.edit(plan.edits)
            assertFalse(SyncRules.shouldApplyPull(oldPull.json,result.json,TimeZone.UTC),"older reply, fields="+extra.toList())
            assertEquals("UpForSwap",result.data.str("spare"))
            val stamp=assertNotNull(RecordStamp.read(result.json,TimeZone.UTC))
            val webStamp=timestamp(result.data.entries.last { it.key.equals("updatedAt",true) }.value.jsonPrimitive.content,TimeZone.UTC)
            assertEquals(stamp.updatedAt,webStamp)
            val before=(common+extra).filter { it.first.equals("updatedAt",true) }.maxOf { timeOf(it.second) }
            assertTrue(stamp.updatedAt>before)
            assertEquals(1,result.data.entries.filter { it.key.equals("updatedAt",true) }.map { timeOf(it.value) }.distinct().size)
            assertEquals(own.data["foreignField"],result.data["foreignField"])
        }
        val aliasOnly=row("plants",7,"genus" to p("Hoya"),"UpdatedAt" to p("2026-03-03T08:00:03Z"))
        val page=MyCompareList(space,listOf(aliasOnly),"en",CollectionRole.Editor)
        val edited=aliasOnly.edit((page.markForSwap(page.compare(theirs).forThem.single(),ctx).single() as RecordWrite.Edit).edits)
        assertFalse(SyncRules.shouldApplyPull(oldPull.json,edited.json,TimeZone.UTC))
        assertEquals(edited.data["updatedAt"],edited.data["UpdatedAt"])
        assertNotNull(RecordStamp.read(edited.json,TimeZone.UTC))
    }
    private fun timeOf(value:JsonElement)=Instant.parse(value.jsonPrimitive.content)

    @Test fun aCopiedCuttingListRecognizesHardSpacesWithoutRewritingTheName() {
        for(gap in listOf(" ","\u00A0","\u202F","\u2003","\t")) {
            val line="Hoya"+gap+"×"+gap+"3,"+gap+"rooted"
            val read=CompareInput.read("Available for swap\nCuttings\n"+line,dict,everyday)
            val plant=read.plants.single()
            assertEquals(CompareName("Hoya","Hoya"),plant.named,gap)
            assertEquals(3,plant.count,gap)
            assertEquals("Rooted",plant.stage,gap)
        }
    }
}
