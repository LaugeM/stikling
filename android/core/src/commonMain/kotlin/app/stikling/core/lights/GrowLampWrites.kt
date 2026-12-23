package app.stikling.core.lights

import app.stikling.core.measurements.*
import app.stikling.core.model.DotNetText
import app.stikling.core.model.Place
import app.stikling.core.model.PlantStatus
import app.stikling.core.model.PropagationStage
import app.stikling.core.plantform.*
import app.stikling.core.storage.*
import app.stikling.core.sync.guid
import app.stikling.core.sync.CollectionRole
import app.stikling.core.today.*
import kotlinx.serialization.json.*

private val lampFields = setOf("name","placeId","notes","watts","hoursPerDay")
private fun lamp(o: JsonObject, saving: Boolean): JsonObject {
    val name = o.text("name").orEmpty()
    val notes = o.text("notes")
    val watts = intValue(o,"watts")
    val hours = amount(o,"hoursPerDay")
    if (saving) {
        require(formText(name) != null)
        require(watts == null || watts in 1..5000)
        if (hours != null) {
            val h = hours.whole.toIntOrNull()
            val fraction = hours.fraction.trimEnd('0')
            require(!hours.negative && h != null && h <= 24 && (fraction.isEmpty() || fraction == "5" && h < 24))
        }
    }
    return buildJsonObject {
        put("name",if(saving) formText(name).orEmpty() else name)
        put("placeId",JsonPrimitive(o.idAt("placeId")))
        put("notes",JsonPrimitive(if(saving) formText(notes) else notes))
        put("watts",JsonPrimitive(watts)); put("hoursPerDay",hours?.json ?: JsonNull)
    }
}

/** Inputs for the history that changes when a lamp starts or stops lighting a room or spot. */
data class LitCollection(val places: List<RawRecord> = emptyList(), val plants: List<RawRecord> = emptyList(),
                         val propagations: List<RawRecord> = emptyList())

private class Affected(val c: WriteContext, val raw: LitCollection) {
    val places by lazy {
        Places(raw.places.scoped(c,"places").mapNotNull { r ->
            val o = r.data
            val merge = o.idAt("mergedIntoId")
            val alive = r.live(c)
            if (!alive && merge == null) null else Place(id=r.key.id,roomId=o.idAt("roomId"),
                mergedIntoId=merge,createdAt=o.instant("createdAt",c),deletedAt=if(alive) null else o.instant("deletedAt",c))
        })
    }

    private fun ordinal(o: JsonObject, name: String, names: List<String>): Int {
        val token = o.webField(name) ?: return 0
        val p = requireNotNull(token as? JsonPrimitive)
        val raw = DotNetText.trim(p.content)
        raw.toIntOrNull()?.let { return it }
        require(p.isString)
        return raw.split(',').fold(0) { bits, part ->
            val n = names.indexOfFirst { it.equals(DotNetText.trim(part),true) }
            require(n >= 0); bits or n
        }
    }

    fun history(at: String?, except: String?, added: Boolean, label: String): List<RecordWrite> {
        val source = places.find(at) ?: return emptyList()
        val key = if (added) "GotGrowLight" else "GrowLightRemoved"
        val arg = buildJsonObject {
            put("text",label); for (k in listOf("enum","enums","number","day")) put(k, JsonNull)
        }
        val line = PlantLine(key,(if(added) "Got a grow light: " else "Grow light removed: ") + label,arg)
        val result = mutableListOf<RecordWrite>()
        for ((kind,records) in listOf("plants" to raw.plants, "propagations" to raw.propagations)) {
            for (record in records.scoped(c,kind)) {
                val o = record.data
                val livesElsewhere = if (kind == "plants") {
                    require(o.webField("livesElsewhere") != JsonNull) { "Invalid livesElsewhere." }
                    o.bool("livesElsewhere") ?: false
                } else false
                if (!record.live(c)) continue
                val active = if(kind=="plants") ordinal(o,"status",PlantStatus.entries.map { it.name }) == 0 &&
                    o.idAt("pottedWithPlantId")==null && !livesElsewhere
                    else ordinal(o,"stage",PropagationStage.entries.map { it.name }) !in setOf(3,4)
                val where = o.idAt("placeId")
                if (!active || !places.isIn(where,source.id) || places.isIn(where,except)) continue
                val new = FullPlantFormWrites.entry(record.key.id,PlantLogMoment(c.now),"Change",listOf(line),c)
                result += if(kind=="plants") new else RecordWrite.New(new.record.edit(listOf(
                    JsonEdit.Set(listOf(JsonStep.Field("subjectType")), JsonPrimitive("Propagation")))))
            }
        }
        return result
    }
}

/** Produces the light mutation followed by the same ordered plant and propagation entries as GrowLightService. */
class GrowLampWrites(private val c: WriteContext, private val role: CollectionRole) {
    fun save(key: String, fields: JsonObject, lights: List<RawRecord>, collection: LitCollection): List<RecordWrite> {
        authorize(c,role,"growLights")
        val id = id(key)
        val old = lights.scoped(c,"growLights").find { it.key.id == id }
        // Writing onto a light that was deleted elsewhere would look saved and stay deleted.
        require(old == null || old.live(c))
        return saveForm(id,fields,old,collection)
    }

    private fun saveForm(id: String, fields: JsonObject, old: RawRecord?, collection: LitCollection,
                         restoring: Boolean = false): List<RecordWrite> {
        val previous = old?.let { lamp(it.data,false) }
        val live = old?.live(c) == true
        val before = if(live) previous?.idAt("placeId") else null
        val values = lamp(draft(if(restoring) null else old,fields,lampFields),true)
        val after = if(old == null || live || restoring) values.idAt("placeId") else null
        val edits = if(restoring) buildJsonObject {
            put("deletedAt", JsonNull); put("createdAt",formStamp(c.now))
        } else JsonObject(emptyMap())
        var primary = storeForm("growLights",id,old,previous,values,c,edits)
        // SetLit constructs a fresh entity on a tombstone; it doesn't inherit the old skewed clock.
        if (restoring && primary is RecordWrite.Edit) {
            val row = requireNotNull(old)
            val actualKey = row.data.keys.lastOrNull { it.equals("updatedAt",true) } ?: "updatedAt"
            primary = primary.copy(edits=primary.edits + JsonEdit.Set(listOf(JsonStep.Field(actualKey)),JsonPrimitive(formStamp(c.now))))
        }
        val a = Affected(c,collection)
        if ((a.places.find(before)?.id ?: before) == (a.places.find(after)?.id ?: after)) return listOf(primary)
        val label = values.text("name").orEmpty()
        return listOf(primary) + a.history(before,after,false,previous?.text("name") ?: label) + a.history(after,before,true,label)
    }

    fun delete(key: String, lights: List<RawRecord>, collection: LitCollection): List<RecordWrite> {
        authorize(c,role,"growLights")
        val id = id(key)
        val row = lights.scoped(c,"growLights").find { it.key.id == id } ?: return emptyList()
        val light = lamp(row.data,false)
        return if (!row.live(c)) emptyList() else listOf(remove(row,c)) +
            Affected(c,collection).history(light.idAt("placeId"),null,false,light.text("name").orEmpty())
    }

    fun setLit(placeId: String, lit: Boolean, lights: List<RawRecord>, collection: LitCollection): List<RecordWrite> {
        authorize(c,role,"growLights")
        val place = requireNotNull(guid(placeId))
        val direct = lights.scoped(c,"growLights").filter {
            val light = lamp(it.data,false)
            it.live(c) && light.idAt("placeId") == place
        }
        if (!lit) return direct.flatMap { delete(it.key.id,lights,collection) }
        if (direct.isNotEmpty()) return emptyList()
        val key = PutOffs.id("growlight:$place")
        val old = lights.find { it.key.id == key }
        val dead = old != null && !old.live(c)
        val label = if(dead) null else old?.data?.text("name")
        val fields = buildJsonObject {
            put("placeId",place)
            if(formText(label)==null) put("name","Grow light")
        }
        return saveForm(key,fields,old,collection,restoring=dead)
    }
}
