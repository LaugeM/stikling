package app.stikling.core.propagations

import app.stikling.core.measurements.*
import app.stikling.core.measurements.text as webText
import app.stikling.core.model.*
import app.stikling.core.plantform.PlantLine
import app.stikling.core.plantform.formText
import app.stikling.core.stock.storedDecimal
import app.stikling.core.storage.RawRecord
import app.stikling.core.storage.webField
import app.stikling.core.sync.CollectionRole
import app.stikling.core.sync.wireJson
import app.stikling.core.today.RecordWrite
import app.stikling.core.today.WriteContext
import kotlinx.datetime.LocalDate
import kotlinx.serialization.json.*

enum class OutcomeFailure(val words:String) {
    Rotted("rotted"), DriedOut("dried out"), Pests("pests"), Mould("mould"), NeverRooted("never rooted"), DontKnow("don't know")
}
enum class BatchVerdict { Keep, Pass, Undecided }

/** Repository-free service outcomes. The caller applies the returned writes in order. */
class PropagationOutcomes(private val ctx:WriteContext, private val role:CollectionRole) {
    private fun batch(row:RawRecord) = OutcomeBatch(row,role,ctx)

    fun markFailed(row:RawRecord, count:Int, reason:OutcomeFailure? = null, note:String? = null, on:LocalDate? = null):List<RecordWrite> {
        val b = batch(row); val day = b.date(on)
        require(b.active && count in 1..b.remaining)
        b.set("failedCount",JsonPrimitive(b.num("failedCount") + count)); b.syncCounts(day)
        val lines = listOfNotNull(failureLine(count,reason,formText(note)),b.closedLine())
        return listOf(b.edited(),b.history(lines,day,event="Failed",count=count,reason=reason))
    }

    /** An editable decimal is supplied as text, never Double. */
    fun giveAway(row:RawRecord, count:Int, to:String? = null, on:LocalDate? = null, soldFor:String? = null):List<RecordWrite> {
        val price = soldFor?.let { outcomeDecimal(JsonPrimitive(it)) }.also { require(it?.jsonPrimitive?.content?.startsWith('-') != true) }
        val b = batch(row); val day = b.date(on)
        require(b.active && count in 1..b.remaining)
        b.set("givenAwayCount",JsonPrimitive(b.num("givenAwayCount")+count))
        if (b.num("spareCount") > 0) b.set("spareCount",JsonPrimitive(maxOf(0,b.num("spareCount")-count)))
        b.syncCounts(day)
        return listOf(b.edited(),b.history(listOfNotNull(giftLine(count,formText(to),price),b.closedLine()),day,event="GaveAway",count=count,price=price))
    }

    fun delete(row:RawRecord?):List<RecordWrite> {
        authorize(ctx,role,"propagations")
        if (row == null) return emptyList()
        listOf(row).scoped(ctx,"propagations")
        return if (!row.live(ctx)) emptyList() else listOf(remove(row,ctx))
    }

    fun setSpare(row:RawRecord,count:Int?):List<RecordWrite> {
        val b = batch(row)
        val value = count?.takeIf { it>0 }?.let { minOf(it.toLong(),b.remaining).takeIf { n->n>0 }?.toInt() }
        val old = b.data["spareCount"]?.jsonPrimitive?.intOrNull
        if (old == value) return emptyList()
        b.set("spareCount",JsonPrimitive(value)); return listOf(b.edited())
    }
    fun setHiddenFromPublicPage(row:RawRecord,hidden:Boolean):List<RecordWrite> {
        val b = batch(row)
        if ((b.data.bool("hiddenFromPublicPage") ?: false) == hidden) return emptyList()
        b.set("hiddenFromPublicPage",JsonPrimitive(hidden)); return listOf(b.edited())
    }
    fun setAttention(row:RawRecord,reason:String?,from:LooseDate? = null):List<RecordWrite> {
        val b = batch(row)
        val why = formText(reason); val current = row.data.webField("attention") as? JsonObject
        val since = current?.webText("since") ?: if (current != null) "0001-01-01" else b.today.toString()
        val flag = when { why == null -> JsonNull; current != null -> rewordFlag(current,why); else -> buildJsonObject { put("reason",why); put("since",since) } }
        // Keep the entire nested raw record; don't discard or rewrite unrelated nested extension fields.
        if (flag != (row.data.webField("attention") ?: JsonNull)) b.fields["attention"] = flag
        val later = if (why == null || from == null) JsonNull else
            renewedReminder(row.data.webField("attentionLater") as? JsonObject, since, from.text.trim())
        if (later != (row.data.webField("attentionLater") ?: JsonNull)) b.fields["attentionLater"] = later
        return listOf(b.edited())
    }
    fun setDormant(row:RawRecord,since:LocalDate?):List<RecordWrite> {
        val b = batch(row)
        if (b.str("dormantSince") == since?.toString()) return emptyList()
        b.setDay("dormantSince",since)
        return update(b, emptyList())
    }
    fun setVerdict(row:RawRecord,verdict:BatchVerdict?,reason:String?,rating:Int?):List<RecordWrite> {
        val b = batch(row); val old = b.str("verdict"); val was = b.str("verdictReason"); val stars = b.data["verdictRating"]?.jsonPrimitive?.intOrNull
        val why = if(verdict == null) null else formText(reason)?.take(200)?.trimEnd(DotNetText::isWhiteSpace)
        val picked = rating?.takeIf { verdict != null && it in 1..5 }
        if (old == verdict?.name && was == why && picked == stars) return emptyList()
        b.setText("verdict",verdict?.name); b.setText("verdictReason",why); b.set("verdictRating",JsonPrimitive(picked))
        val lines = buildList {
            if (verdict == null) { if (old != null) add(PlantLine("VerdictCleared","Keep or pass cleared")) }
            else {
                val word = when(verdict) { BatchVerdict.Keep -> "Kept"; BatchVerdict.Pass -> "Passed"; BatchVerdict.Undecided -> "Undecided" }
                if (old != verdict.name || formText(was) != why) add(if(why == null) PlantLine("Verdict${word}NoReason",word)
                    else PlantLine("Verdict$word","$word: $why",historyText(why)))
                if (picked != null && picked != stars) add(PlantLine("VerdictRated","Rated $picked of 5",historyNumber(picked)))
            }
        }
        return update(b,lines)
    }
    private fun update(b:OutcomeBatch,verdict:List<PlantLine>):List<RecordWrite> {
        val beforeStage = b.start.webText("stage")!!; val beforeDormant = b.start.webText("dormantSince") != null
        if (b.str("medium") != "Soil") { b.set("soilMixId",JsonNull); b.set("soilBatchId",JsonNull) }
        if (b.str("parentPlantId") == null && b.data.bool("parentIsGuess") == true) b.set("parentIsGuess",JsonPrimitive(false))
        b.syncCounts(b.today)
        if (b.str("firstRootOn") != null && b.str("stage") == "Started") b.setText("stage","Rooting")
        if (b.str("stage") == "Rooted" && b.str("rootedOn") == null) b.setDay("rootedOn",b.today)
        val stage = b.str("stage")!!
        val lines = buildList {
            if (stage != beforeStage) add(PlantLine("StageChanged","Stage: $stage (was $beforeStage)",historyEnum("PropagationStage.$stage"),historyEnum("PropagationStage.$beforeStage")))
            addAll(verdict)
            val dormant = b.str("dormantSince") != null && b.active
            if (b.active && beforeDormant != dormant) add(if(dormant) PlantLine("WentDormant","Went dormant") else PlantLine("WokeUp","Woke up from dormancy"))
        }
        return listOfNotNull(b.edited(),if(lines.isEmpty()) null else b.history(lines))
    }
    fun splitOff(row:RawRecord,count:Int,stage:PropagationStage,on:LocalDate?,newId:String,language:String = "en"):List<RecordWrite> =
        splitBatch(batch(row),count,stage,on,newId,language)

    /**
     * Deletes a history entry with its photos and, for an editor, its measurements, as the web's timeline does.
     * The batch loses a first root or leaf the entry told of, and its cover when that was one of the photos.
     * [row] is the batch, or null when it is gone. [stored] is a fresh read of the collection's photos and
     * measurements. A helper only deletes the photos they added and leaves the batch and the measurements,
     * so a cover that is gone is shown as the newest photo.
     */
    fun deleteEntry(row:RawRecord?,entry:RawRecord,stored:List<RawRecord>):RemovedBatchEntry =
        removeBatchEntry(row,entry,stored,role,ctx)
}
