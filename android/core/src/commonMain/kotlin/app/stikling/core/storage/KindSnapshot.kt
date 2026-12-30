package app.stikling.core.storage

import app.stikling.core.today.RecordWrite

/** Complete inputs for a bulk change, even when one kind was empty. Only records in this collection can be edited. */
class KindSnapshot(val space: RecordSpace, val kinds: Map<String, List<RawRecord>>) {
    val byKey: Map<RecordKey, RawRecord> = buildMap {
        require(kinds.isNotEmpty())
        for ((kind, rows) in kinds) for (row in rows) {
            require(row.key.space == space && row.key.kind == kind)
            require(put(row.key, row) == null)
        }
    }

    /** Do not retain both parsed trees and the exact text of every edited plant's notes during the bulk commit. */
    fun materialize(edits: List<RecordWrite.Edit>) = edits.map { byKey.getValue(it.key).editToSave(it.edits).textOnly() }

    fun checkEdits(rows: List<RawRecord>) {
        require(rows.all { it.key in byKey } && rows.distinctBy { it.key }.size == rows.size)
    }
}
