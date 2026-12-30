package app.stikling.core.problems

import app.stikling.core.model.PestCase
import app.stikling.core.model.Plant
import app.stikling.core.model.Problem
import app.stikling.core.model.RecordReader
import app.stikling.core.storage.RecordSpace
import app.stikling.core.storage.RecordStore
import app.stikling.core.sync.RecordKinds
import kotlinx.datetime.TimeZone

/**
 * How many pest cases are open, and how many problems on plants still in the collection are. `PestCount` in the web app. A
 * problem on a plant that has left the collection is no longer anyone's to treat.
 */
suspend fun openCount(store: RecordStore, space: RecordSpace, zone: TimeZone): Int {
    val reader = RecordReader(zone)
    val cases = store.list(space, RecordKinds.pestCases.name).count { reader.decode<PestCase>(it.data)?.isOpen == true }
    val problems = store.list(space, RecordKinds.problems.name)
        .mapNotNull { reader.decode<Problem>(it.data) }.filter { it.closedOn == null }
    // Most often there are none, and then the plants needn't be read
    if (problems.isEmpty()) return cases
    val plants = store.list(space, RecordKinds.plants.name)
        .mapNotNull { reader.decode<Plant>(it.data) }.filter { it.inCollection }.mapTo(HashSet()) { it.id }
    return cases + problems.count { it.subjectId in plants }
}
