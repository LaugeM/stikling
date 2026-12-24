package app.stikling.core.measurements

import app.stikling.core.model.DotNetText
import app.stikling.core.storage.RawRecord
import app.stikling.core.sync.CollectionRole
import app.stikling.core.today.RecordWrite
import app.stikling.core.today.WriteContext
import app.stikling.core.today.compareNames
import io.ktor.util.sha1
import kotlinx.serialization.json.*
import kotlin.uuid.Uuid

/** The selected measurement kind and the local writes needed to create or restore it. */
data class MeasurementResult(val id: String?, val writes: List<RecordWrite>)

/** True when [a] and [b] are the same kind name in [danish], as the web compares them. */
fun sameMeasureName(a: String?, b: String, danish: Boolean): Boolean {
    val x = DotNetText.trim(a.orEmpty())
    val y = DotNetText.trim(b)
    fun expansions(s: String) = s.count { it in "ßẞÆæŒœĲĳ" }
    // ICU treats Danish aa as the historical spelling of å. The JVM collator does not.
    fun comparisonKey(name: String): String = DotNetText.lower(name).let { if (danish) it.replace("aa", "å") else it }
    return expansions(x) == expansions(y) && compareNames(comparisonKey(x), comparisonKey(y), danish) == 0
}

/** The names every version has, in the language of the view and as the enum names them. */
fun builtInMeasureNames(danish: Boolean): List<String> =
    (if (danish) listOf("Højde","Bredde","Blade","Rodlængde") else listOf("Height","Width","Leaves","Root length")) +
        MeasureKind.entries.map { it.name }

/** True when [name] is one of the kinds that are always there, so no own kind may take it. */
fun isBuiltInMeasureName(name: String, danish: Boolean): Boolean =
    builtInMeasureNames(danish).any { sameMeasureName(it, name, danish) }

class OwnMeasureKinds(private val c: WriteContext, private val role: CollectionRole, private val danish: Boolean = false) {
    private val store = "ownMeasureKinds"
    private fun rows(stored: List<RawRecord>) = stored.scoped(c, store)
    private fun trimmed(value: String?) = DotNetText.trim(value.orEmpty())
    private fun same(a: String?, b: String) = sameMeasureName(a, b, danish)

    private fun allowed(name: String) {
        require(builtInMeasureNames(danish).none { same(it, name) }) { "The name is already built in." }
    }

    /** The namespace, normalized name and UUID byte order match OwnMeasureKind.IdFor. */
    private fun nameId(name: String): String {
        val ns = Uuid.parse("a5202a7b-8512-455e-90e4-6eb1d3b4097f")
        // Invariant casing leaves dotted capital I unchanged in .NET.
        val normalized = name.split('İ').joinToString("İ", transform = DotNetText::lower)
        val hash = sha1(ns.toByteArray() + normalized.encodeToByteArray()).copyOf(16)
        hash[6] = (hash[6].toInt() and 15 or 0x50).toByte()
        hash[8] = (hash[8].toInt() and 63 or 0x80).toByte()
        return Uuid.fromByteArray(hash).toString()
    }

    fun add(stored: List<RawRecord>, text: String, isLength: Boolean): MeasurementResult {
        authorize(c, role, store)
        val name = trimmed(text)
        require(name.isNotEmpty())
        allowed(name)
        val kinds = rows(stored)
        kinds.firstOrNull { it.live(c) && same(it.data.text("name"), name) }?.let {
            return MeasurementResult(it.key.id, emptyList())
        }
        val preferred = nameId(name)
        val holder = kinds.find { it.key.id == preferred }
        if (holder != null && !holder.live(c)) {
            val fields = buildJsonObject {
                put("name", name)
                if ((holder.data.bool("isLength") ?: false) != isLength) put("isLength", isLength)
                put("deletedAt", JsonNull)
            }
            return MeasurementResult(preferred, listOf(edit(holder, fields, c)))
        }
        val key = if (holder == null) preferred else id(c.newId())
        require(kinds.none { it.key.id == key })
        return MeasurementResult(key, listOf(makeRecord(store, { put("name", name); put("isLength", isLength) }, key, c)))
    }

    fun rename(stored: List<RawRecord>, key: String, text: String): List<RecordWrite> {
        authorize(c, role, store)
        val kinds = rows(stored)
        val row = requireNotNull(kinds.find { it.key.id == id(key) && it.live(c) })
        val name = trimmed(text)
        require(name.isNotEmpty())
        if (row.data.text("name") == name) return emptyList()
        allowed(name)
        require(kinds.none { it.key != row.key && it.live(c) && same(it.data.text("name"), name) })
        return listOf(edit(row, buildJsonObject { put("name", name) }, c))
    }

    fun remove(stored: List<RawRecord>, key: String): List<RecordWrite> {
        authorize(c, role, store)
        val row = rows(stored).find { it.key.id == id(key) && it.live(c) } ?: return emptyList()
        return listOf(remove(row, c))
    }
}
