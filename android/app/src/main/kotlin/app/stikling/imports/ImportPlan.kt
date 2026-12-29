package app.stikling.imports

import app.stikling.core.imports.*
import app.stikling.moving.TransferSession
import java.security.MessageDigest
import kotlinx.datetime.toLocalDateTime
import kotlinx.serialization.json.*

internal data class ImportPlan(
    val sheet: ImportSheet,
    val matches: List<ColumnMatch>,
    val dates: DateChoice,
    val rows: List<ImportRow>,
    val stamp: String,
)

internal fun readPhoneSheet(source: String, headings: Boolean) =
    ImportSheet.read(source, headings, maxRows = 2000, maxColumns = 100)

internal fun TransferSession.planImport(
    data: ImportData, source: String, headings: Boolean, custom: String, order: DateOrder, review: Boolean,
): ImportPlan {
    val sheet = readPhoneSheet(source, headings)
    val today = context().let { it.now.toLocalDateTime(it.zone).date }
    val matches = if (custom.isEmpty()) ImportColumns.suggest(data.kind, sheet, data.definitions, order, today, data.danish)
        else ImportColumns.currentTargets(Json.parseToJsonElement(custom).jsonArray.map(::decodeMatch), data.definitions, data.danish)
    require(matches.size == sheet.headings.size)
    val dates = ImportReview.dateChoice(sheet, matches, order, today)
    val rows = if (review) preview(data, sheet, matches, dates.order) else emptyList()
    return ImportPlan(sheet, matches, dates, rows, reviewStamp(rows, matches))
}

// The token survives recreation. Include resolved ids, including those of parents
// whose display names can be identical. A row number by itself is not approval.
internal fun reviewStamp(rows: List<ImportRow>, matches: List<ColumnMatch>): String {
    val digest = MessageDigest.getInstance("SHA-256")
    fun field(value: Any?) {
        digest.update(JsonPrimitive(value?.toString()).toString().toByteArray())
        digest.update(0.toByte())
    }
    matches.forEach { field(encodeMatch(it)) }
    for (row in rows) {
        field(row.id)
        field(row.fields)
        field(row.place)
        field(row.parent)
        field(row.parentName)
        field(row.looksLikeYours)
        field(row.alreadyAdded)
        field(row.cantAdd)
        field(row.care)
        field(row.own.size)
        row.own.forEach { (target, value) -> field(target.id); field(value) }
    }
    return digest.digest().joinToString("") { "%02x".format(it) }
}

internal fun ImportJournal.finishedOnEarlierVisit(stage: Int) =
    stage == 0 && (phase == ImportPhase.Imported || phase == ImportPhase.Undone)

internal fun importResultError(previous: String, recovery: ImportRecovery) =
    if (recovery == ImportRecovery.Imported && previous == "Account.ImportUndoFailed") previous else ""

internal fun emptySheetMessage(plants: Boolean) =
    if (plants) "Account.ImportNoPlantsInFile" else "Tidy.ImportNoRowsInFile"

internal fun pickedSheetError(text: String, plants: Boolean) =
    if (text.isBlank()) emptySheetMessage(plants) else null
