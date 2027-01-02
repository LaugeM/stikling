package app.stikling.core.propagations

import app.stikling.core.plantform.FullPlantFormWrites
import app.stikling.core.plantform.PlantLine
import app.stikling.core.stock.roundedSize
import app.stikling.core.storage.RawRecord
import app.stikling.core.today.*
import kotlinx.datetime.*
import kotlinx.serialization.json.*

private fun arg(field:String, value:JsonElement) = buildJsonObject {
    for (name in listOf("text","enum","enums","number","day")) put(name,if(name == field) value else JsonNull)
}
internal fun historyNumber(n:Int) = arg("number",JsonPrimitive(n))
internal fun historyText(s:String) = arg("text",JsonPrimitive(s))
internal fun historyEnum(s:String) = arg("enum",JsonPrimitive(s))

internal fun OutcomeBatch.history(lines:List<PlantLine>, day:LocalDate? = null, id:String = raw.key.id,
                                  event:String? = null, count:Int? = null, price:JsonElement? = null,
                                  reason:OutcomeFailure? = null):RecordWrite.New {
    val moment = if (day == null) PlantLogMoment(ctx.now) else {
        val at = if(day == today) ctx.now else day.atTime(12,0).toInstant(ctx.zone, TransitionHandler.USE_OFFSET_BEFORE)
        PlantLogMoment(at, ctx.zone.offsetAt(at))
    }
    val plant = FullPlantFormWrites.entry(id,moment,"Change",lines,ctx,event=event).record
    val values = mapOf("subjectType" to JsonPrimitive("Propagation"), "count" to JsonPrimitive(count),
        "price" to (price ?: JsonNull), "failReason" to JsonPrimitive(reason?.name))
    return RecordWrite.New(RawRecord.read(ctx.space,"timeline",JsonObject(plant.data + values).toString()))
}

internal fun OutcomeBatch.closedLine():PlantLine? {
    if (active) return null
    val counts = listOf(Triple("Potted","potted up",num("pottedUpCount")),Triple("Given","given away",num("givenAwayCount")),
        Triple("Failed","failed",num("failedCount"))).filter { it.third > 0 }
    val suffix = when(counts.size) { 0 -> "Nothing"; 3 -> "All"; else -> counts.joinToString("") { it.first } }
    val words = counts.joinToString(", ") { "${it.third} ${it.second}" }.ifEmpty { "nothing yet" }
    return PlantLine("Finished$suffix","Finished: $words", *counts.map { historyNumber(it.third) }.toTypedArray())
}

internal fun failureLine(n:Int, reason:OutcomeFailure?, note:String?):PlantLine {
    val suffix = (if(reason == null) "" else "WithReason") + (if(note == null) "" else if(reason == null) "WithNote" else "Note")
    val detail = listOfNotNull(reason?.words, note)
    val english = "$n failed" + if(detail.isEmpty()) "" else ": " + detail.joinToString(", ")
    return PlantLine("Failed$suffix",english, *listOfNotNull(historyNumber(n),reason?.let { historyEnum("FailReason.$it") },note?.let(::historyText)).toTypedArray())
}
internal fun giftLine(n:Int, who:String?, price:JsonElement?):PlantLine {
    val amount = price?.let { roundedSize(it.jsonPrimitive.content) }
    val key = when { who != null && amount != null -> "SoldToWho"; amount != null -> "SoldCuttings"; who != null -> "GaveToWho"; else -> "GaveAway" }
    val text = when(key) { "SoldToWho" -> "Sold $n to $who for $amount"; "SoldCuttings" -> "Sold $n for $amount"; "GaveToWho" -> "Gave $n to $who"; else -> "Gave $n away" }
    return PlantLine(key,text,*listOfNotNull(historyNumber(n),who?.let(::historyText),price?.let { arg("number",it) }).toTypedArray())
}
