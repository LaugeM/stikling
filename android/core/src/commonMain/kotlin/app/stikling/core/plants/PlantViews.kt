package app.stikling.core.plants

import app.stikling.core.model.DotNetEnum
import app.stikling.core.storage.webField
import app.stikling.core.sync.string
import app.stikling.core.edits.EditAnswers
import app.stikling.core.edits.EditBase
import app.stikling.core.fields.FieldNames
import app.stikling.core.names.SavedViewWrites
import app.stikling.core.names.parseViewFilters
import app.stikling.core.storage.RawRecord
import app.stikling.core.sync.CollectionRole
import app.stikling.core.sync.timestamp
import app.stikling.core.today.RecordWrite
import app.stikling.core.today.WriteContext
import kotlinx.serialization.Serializable

@Serializable
data class PlantDisplay(
    val layout: PlantLayout = PlantLayout.List,
    val sort: PlantSort = PlantSort.Name,
    val columns: String? = null,
    val tableSort: String? = null,
) {
    fun table(list: PlantList) = TableSettings.parse(columns, tableSort, list.fields.mapTo(mutableSetOf()) { it.id })
    fun with(settings: TableSettings) = copy(columns = settings.columns.joinToString(","), tableSort = settings.sort)
}

class SavedPlantView(val record: RawRecord) {
    private val data = record.data
    val name = data.text("name").orEmpty()
    private val savedFilters = data.webField("filters").string.orEmpty()
    private val savedLayout = data.webField("layout").string
    private val savedSort = data.webField("sort").string
    val filters = parseViewFilters(savedFilters)

    // IsShowing compares the saved text exactly. Only absent choices are wildcards.
    fun matches(query: PlantQuery, display: PlantDisplay) = savedFilters == query.encode() &&
        (savedLayout == null || savedLayout == display.layout.name) &&
        (savedSort == null || savedSort == display.sort.name)

    fun apply(current: PlantDisplay) = PlantDisplay(
        savedLayout?.let { DotNetEnum.parse(it, PlantLayout.entries) } ?: current.layout,
        savedSort?.let { DotNetEnum.parse(it, PlantSort.entries) } ?: current.sort,
        data.webField("columns").string ?: current.columns,
        data.webField("tableSort").string ?: current.tableSort,
    )
}

class ViewChanged : Exception()

/** Recheck the version the person saw, including a view that appeared with the same name during a save. */
class PlantViews(private val rows: List<RawRecord>, private val danish: Boolean) {
    private val names = FieldNames(danish)
    val views = rows.filterNot { it.data.isDeleted() }.map(::SavedPlantView).filter { it.name.isNotBlank() }
        .sortedWith { a, b -> names.compare(a.name, b.name) }
    fun named(name: String) = views.firstOrNull { names.equal(it.name, name.trim()) }

    fun save(opened: RawRecord?, name: String, query: PlantQuery, display: PlantDisplay,
             context: WriteContext, role: CollectionRole): List<RecordWrite> {
        val matches = views.filter { names.equal(it.name, name.trim()) }
        if (matches.size > 1 || matches.singleOrNull()?.record != opened) throw ViewChanged()
        val table = display.layout == PlantLayout.Table
        return listOf(SavedViewWrites.save(rows, name, query, display.sort.name, display.layout.name,
            display.columns.takeIf { table }, display.tableSort.takeIf { table }, danish, context, role))
    }

    fun delete(opened: RawRecord, context: WriteContext, role: CollectionRole): List<RecordWrite> {
        if (opened.data.isDeleted() || opened !in rows) throw ViewChanged()
        return SavedViewWrites.delete(rows, opened.key.id, context, role)
    }

    /** Undo on the original id, even after sync stripped the deleted record down to its dates. */
    fun undo(opened: RawRecord, deleted: RawRecord, context: WriteContext, role: CollectionRole): List<RecordWrite> {
        require(role == CollectionRole.Editor && opened.key.space == context.space && opened.key.kind == "savedViews")
        val stored = rows.singleOrNull { it.key == opened.key } ?: throw ViewChanged()
        val whenDeleted = timestamp(deleted.data.text("deletedAt"), context.zone) ?: throw ViewChanged()
        if (deleted.key != opened.key || timestamp(stored.data.text("deletedAt"), context.zone) != whenDeleted ||
            named(SavedPlantView(opened).name) != null) throw ViewChanged()
        return EditBase.of(stored, opened, EditAnswers(bringBack = true), context).writes(emptyList(), context)
    }
}
