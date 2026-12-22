package app.stikling.core.propagations

import app.stikling.core.plantform.*
import app.stikling.core.stock.roundedSize
import app.stikling.core.sync.string
import kotlinx.datetime.LocalDate
import kotlinx.datetime.daysUntil
import kotlinx.serialization.json.*

internal object PropagationFormHistory {
    // PlantChangeLines has private argument helpers. A history argument always carries these five fields.
    private fun arg(key: String, value: JsonElement) = buildJsonObject {
        for (k in listOf("text","enum","enums","number","day")) put(k, if (k == key) value else JsonNull)
    }
    fun text(s: String) = arg("text",JsonPrimitive(s))
    fun number(v: JsonElement) = arg("number",v)
    fun en(type: String, v: String) = arg("enum",JsonPrimitive("$type.$v"))
    val words = mapOf("AirLayer" to "Air layer", "Offset" to "Offset / pup", "OrchidBark" to "Orchid bark", "Leca" to "LECA",
        "Pon" to "PON", "Sphagnum" to "Sphagnum moss", "CormRiser" to "Corm riser", "RootingPowder" to "Rooting powder",
        "RootingGel" to "Rooting gel","WillowWater" to "Willow water","HumidityDome" to "Humidity dome or bag","HeatMat" to "Heat mat")

    fun changes(b: JsonObject, a: JsonObject, lookups: PlantLookups): List<PlantLine> = buildList {
        fun changed(k: String) = !PropagationFormRow.equal(k,b[k],a[k])
        if (changed("stage")) {
            val was = b.getValue("stage").jsonPrimitive; val now = a.getValue("stage").jsonPrimitive
            val english = if (was.isString && now.isString) "Stage: ${now.content} (was ${was.content})" else "StageChanged"
            add(PlantLine("StageChanged",english,en("PropagationStage",now.content),en("PropagationStage",was.content)))
        }
        for ((k,key,label) in listOf(Triple("initialCount","CountChanged","Count"),Triple("pottedUpCount","PottedUpChanged","Potted up"),
            Triple("givenAwayCount","GivenAwayChanged","Given away"),Triple("failedCount","FailedChanged","Failed"))) if (changed(k)) {
            val was = b.getValue(k); val now = a.getValue(k)
            add(PlantLine(key,"$label: $now (was $was)",number(now),number(was)))
        }
        val futureMedium = b["medium"].string == null || a["medium"].string == null
        fun shared(j: JsonObject) = PlantRow(j.filterKeys { it == "placeId" || it == "medium" && !futureMedium })
        addAll(PlantHistoryLines.changes(shared(b),shared(a),lookups))
        if (futureMedium && changed("medium")) {
            // The web history preserves the enum reference and falls back to the key for an unknown word.
            add(PlantLine("MediumChanged","MediumChanged",en("GrowingMedium",a.getValue("medium").jsonPrimitive.content),
                en("GrowingMedium",b.getValue("medium").jsonPrimitive.content)))
        }
        val setup = formText(a["container"].string)
        if (setup != null && !setup.equals(formText(b["container"].string),true)) add(PlantLine("NewSetup","New setup: $setup",text(setup)))
        for ((k,key,label) in listOf(Triple("firstRootOn","FirstRoot","First root"),Triple("firstLeafOn","FirstLeaf","First leaf"))) {
            if (!changed(k)) continue
            val date = a[k].string
            if (date == null) add(PlantLine(key+"Cleared","$label date cleared"))
            else {
                val days = LocalDate.parse(a["startedOn"].string!!).daysUntil(LocalDate.parse(date)).coerceAtLeast(0)
                add(PlantLine(key+"OnDay","$label on day $days",number(JsonPrimitive(days))))
            }
        }
        if (changed("seedsGerminated")) {
            val n = a.getValue("seedsGerminated"); val count = a.getValue("initialCount")
            add(if (n == JsonNull) PlantLine("SeedCountCleared","Seed count cleared")
                else PlantLine("SeedsCameUp","Seeds: $n of $count came up",number(n),number(count)))
        }
        if (changed("cormSizeMm")) {
            val size = a.getValue("cormSizeMm")
            add(if (size == JsonNull) PlantLine("CormSizeCleared","Corm size cleared")
                else PlantLine("CormSize","Corm size: "+roundedSize(size.jsonPrimitive.content)+" mm",number(size)))
        }
        fun sorted(j: JsonObject) = j.getValue("rootingAids").jsonArray.map { it.jsonPrimitive.content }.sortedBy {
            it.toIntOrNull() ?: PropagationFormRow.aids.indexOf(it)
        }
        val aids = sorted(a)
        if (aids != sorted(b)) add(if (aids.isEmpty()) PlantLine("NoRootingAids","No rooting aids")
            else PlantLine("RootingAids",if (aids.any { it !in PropagationFormRow.aids }) "RootingAids"
                else "Rooting aids: "+aids.joinToString(", ") { words[it] ?: it },
                arg("enums",JsonArray(aids.map { JsonPrimitive("RootingAid.$it") }))))
        if (changed("driedForHours")) {
            val hours = a["driedForHours"]?.jsonPrimitive?.intOrNull
            if (hours == null) add(PlantLine("CutEndNotDried","Cut end no longer dried first"))
            else {
                val days = hours >= 24 && hours % 24 == 0
                val n = if (days) hours/24 else hours
                val unit = if (days) "day" else "hour"
                add(PlantLine(if (days) "CutEndDriedDays" else "CutEndDriedHours",
                    "Cut end dried: $n "+unit+if (n == 1) "" else "s",number(JsonPrimitive(n))))
            }
        }
        fun verdict(j: JsonObject) = PlantRow(j.filterKeys { it == "verdict" || it == "verdictReason" || it == "verdictRating" })
        addAll(PlantHistoryLines.changes(verdict(b),verdict(a),lookups))
        if ((b["dormantSince"] == JsonNull) != (a["dormantSince"] == JsonNull) && a["stage"].string !in listOf("Done","Failed"))
            add(if (a["dormantSince"] == JsonNull) PlantLine("WokeUp","Woke up from dormancy") else PlantLine("WentDormant","Went dormant"))
        if (isNotEmpty() && changed("placeId")) addAll(PlantHistoryLines.lamps(b["placeId"].string,a["placeId"].string,lookups))
    }
}
