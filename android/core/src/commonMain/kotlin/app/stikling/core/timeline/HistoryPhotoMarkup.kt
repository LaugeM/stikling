package app.stikling.core.timeline

import app.stikling.core.measurements.*
import app.stikling.core.model.DotNetEnum
import app.stikling.core.model.DotNetText
import app.stikling.core.storage.RawRecord
import app.stikling.core.storage.RecordOwner
import app.stikling.core.storage.webField
import app.stikling.core.sync.CollectionRole
import app.stikling.core.sync.string
import app.stikling.core.today.RecordWrite
import app.stikling.core.today.WriteContext
import kotlinx.serialization.json.*
import kotlin.math.*

enum class HistoryMarkupShape { Circle, Arrow }
data class MarkPoints(val x1: Double, val y1: Double, val x2: Double, val y2: Double) {
    fun drawable(shape: HistoryMarkupShape) = !tidy().tooSmall(shape)
    internal fun tidy(): MarkPoints {
        fun point(v: Double) = if (v.isFinite()) round(v.coerceIn(0.0,1.0)*10000.0)/10000.0 else .5
        return MarkPoints(point(x1),point(y1),point(x2),point(y2))
    }
    internal fun tooSmall(shape: HistoryMarkupShape) = when(shape) {
        HistoryMarkupShape.Circle -> x1 == x2 && y1 == y2
        HistoryMarkupShape.Arrow -> sqrt((x2-x1)*(x2-x1)+(y2-y1)*(y2-y1)) < .01
    }
    internal fun inside() = listOf(x1,y1,x2,y2).all { it in 0.0..1.0 }
}
data class HistoryMarkupResult(val id: String?, val writes: List<RecordWrite>)

/** Drawings are metadata. These actions never read or rewrite the picture itself. */
class HistoryPhotoMarkup(private val c: WriteContext, private val role: CollectionRole) {
    init { require(c.space.owner == RecordOwner.Collection) }
    private val store = "photoMarkups"
    private val nothing = HistoryMarkupResult(null, emptyList())
    private fun shape(row: RawRecord) = row.data.webField("shape").string?.let { DotNetEnum.parse(it,HistoryMarkupShape.entries) }
    private fun find(rows: List<RawRecord>, key: String): RawRecord? {
        val wanted = id(key)
        return rows.historyRows(c,store).firstOrNull { it.key.id == wanted && it.live(c) && shape(it) != null }
    }

    private fun JsonObject.coord(key: String): Double {
        val v = webField(key) ?: return 0.0
        val p = requireNotNull(v as? JsonPrimitive)
        val text = p.content
        require(text == text.trim() && (text.matches(Regex("""[+-]?(?:[0-9]+(?:\.[0-9]*)?|\.[0-9]+)(?:[eE][+-]?[0-9]+)?""")) ||
            p.isString && text in setOf("NaN","Infinity","-Infinity")))
        return requireNotNull(text.toDoubleOrNull())
    }
    private fun points(row: RawRecord) = row.data.let { MarkPoints(it.coord("x1"),it.coord("y1"),it.coord("x2"),it.coord("y2")) }
    internal fun tidyLabel(text: String?) = text?.let(DotNetText::trim)?.ifEmpty { null }
        ?.take(40)?.dropLastWhile(DotNetText::isWhiteSpace)
    private fun valid(row: RawRecord, p: MarkPoints, label: String?) {
        require(row.data.idAt("photoId") !in listOf(null,EMPTY) && p.inside() && (label?.length ?: 0) <= 40)
    }

    private fun JsonObjectBuilder.putPoints(p: MarkPoints, old: MarkPoints? = null) {
        fun putOne(key: String, value: Double, oldValue: Double?) {
            if (value != oldValue) {
                // Tidy limits stored coordinates to four places. Keep the same decimal spelling on JVM and JS.
                val scaled = (value * 10000.0).roundToInt()
                val fraction = (scaled % 10000).toString().padStart(4,'0').trimEnd('0')
                val spelling = (scaled / 10000).toString() + if (fraction.isEmpty()) "" else ".$fraction"
                put(key,app.stikling.core.sync.wireJson.parseToJsonElement(spelling))
            }
        }
        putOne("x1",p.x1,old?.x1); putOne("y1",p.y1,old?.y1); putOne("x2",p.x2,old?.x2); putOne("y2",p.y2,old?.y2)
    }

    fun add(photoId: String, shape: HistoryMarkupShape, points: MarkPoints, label: String? = null): HistoryMarkupResult {
        val tidy = points.tidy()
        if (tidy.tooSmall(shape)) return nothing
        val photo = id(photoId)
        authorize(c,role,store)
        val key = id(c.newId())
        val row = makeRecord(store,{
            put("photoId",photo); put("shape",shape.name); putPoints(tidy); put("label",JsonPrimitive(tidyLabel(label)))
        },key,c)
        return HistoryMarkupResult(key,listOf(row))
    }

    /** The mark as it is drawn now, also in another shape, and also when it was deleted since. */
    internal fun redraw(row: RawRecord, photoId: String, shape: HistoryMarkupShape, points: MarkPoints, label: String?): List<RecordWrite> {
        val tidy = points.tidy()
        if (tidy.tooSmall(shape)) return emptyList()
        authorize(c,role,store)
        return listOf(edit(row,buildJsonObject {
            // A deleted mark can have been stripped down to its dates
            put("photoId",id(photoId)); put("shape",shape.name); putPoints(tidy)
            put("label",JsonPrimitive(tidyLabel(label))); put("deletedAt",JsonNull)
        },c))
    }

    fun move(rows: List<RawRecord>, key: String, points: MarkPoints): HistoryMarkupResult {
        val row = find(rows,key) ?: return nothing
        val tidy = points.tidy()
        val previous = points(row)
        if (tidy.tooSmall(requireNotNull(shape(row)))) return nothing
        authorize(c,role,store)
        valid(row,tidy,row.data.text("label"))
        return HistoryMarkupResult(row.key.id,listOf(edit(row,buildJsonObject { putPoints(tidy,previous) },c)))
    }

    fun setLabel(rows: List<RawRecord>, key: String, label: String?): HistoryMarkupResult {
        val row = find(rows,key) ?: return nothing
        val text = tidyLabel(label)
        authorize(c,role,store)
        valid(row,points(row),text)
        row.data.text("label")
        return HistoryMarkupResult(row.key.id,listOf(edit(row,buildJsonObject { put("label",JsonPrimitive(text)) },c)))
    }

    fun remove(rows: List<RawRecord>, key: String): List<RecordWrite> {
        val row = find(rows,key) ?: return emptyList()
        authorize(c,role,store)
        // The repository reads the record before marking it deleted.
        points(row); row.data.idAt("photoId"); row.data.text("label")
        return listOf(remove(row,c))
    }
}
