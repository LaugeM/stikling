package app.stikling.storage

import app.cash.sqldelight.db.AfterVersion
import app.cash.sqldelight.db.QueryResult
import app.stikling.core.storage.subjectId
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject

// Runs inside the upgrade transaction. Older Android SQLite versions have no JSON functions.
// Close each bounded cursor before updating the table it reads. The row ids stay the same.
val backfillSubjects = AfterVersion(1) { driver ->
    var after = Long.MIN_VALUE
    while (true) {
        val rows = driver.executeQuery(
            null, "SELECT rowid, body FROM raw_record WHERE rowid >= ? ORDER BY rowid LIMIT 250",
            { cursor ->
                QueryResult.Value(buildList {
                    while (cursor.next().value) {
                        val row = checkNotNull(cursor.getLong(0))
                        val body = checkNotNull(cursor.getString(1))
                        val subject = try {
                            (Json.parseToJsonElement(body) as? JsonObject)?.subjectId()
                        } catch (_: IllegalArgumentException) {
                            // Leave unreadable records intact for a later sync to repair.
                            null
                        }
                        add(row to subject)
                    }
                })
            }, 1,
        ) { bindLong(0, after) }.value
        if (rows.isEmpty()) break
        for ((row, subject) in rows) {
            if (subject == null) continue
            driver.execute(null, "UPDATE raw_record SET subject_id = ? WHERE rowid = ?", 2) {
                bindString(0, subject)
                bindLong(1, row)
            }
        }
        val last = rows.last().first
        if (last == Long.MAX_VALUE) break
        after = last + 1
    }
}
