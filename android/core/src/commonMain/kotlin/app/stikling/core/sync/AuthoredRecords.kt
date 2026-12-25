package app.stikling.core.sync

import kotlin.time.Instant

/** Records inferred from text keep the Unix epoch in createdAt, even after a person edits them. */
fun isInferredByCreatedAt(createdAt: Instant?): Boolean = createdAt == SyncRules.adoptedAt

/** Order person-created records before inferred records, then by the original creation time and id. */
fun <T> authoredFirstByCreatedAt(
    records: Iterable<T>,
    createdAt: (T) -> Instant?,
    id: (T) -> String,
): List<T> = records.sortedWith(compareBy<T>({ isInferredByCreatedAt(createdAt(it)) }, createdAt, id))
