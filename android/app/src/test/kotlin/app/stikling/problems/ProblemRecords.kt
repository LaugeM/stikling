package app.stikling.problems

import app.stikling.today.TodayRecords
import app.stikling.today.TodayRecords.day
import app.stikling.today.TodayRecords.id
import app.stikling.today.TodayRecords.put
import app.stikling.core.storage.RecordStore

/** A made-up collection with an open case, a resolved case and an open problem, on the Today tests' Thursday. */
internal object ProblemRecords {
    val room = id(500)
    val fern = id(1)
    val fig = id(2)
    val thrips = id(700)
    val oldMites = id(701)
    val yellow = id(800)

    suspend fun RecordStore.collection() {
        put("places", """{"id":"$room","name":"Living room"}""")
        put(
            "plants",
            """{"id":"$fern","nickname":"Fern","placeId":"$room"}""",
            """{"id":"$fig","nickname":"Fig","placeId":"$room"}""",
        )
        put(
            "pestCases",
            """{"id":"$thrips","pest":"Thrips","startedOn":"${day(-10)}","status":"Active","scope":"PickedPlants","plantIds":["$fern"],"foundOnPlantIds":["$fern"],"intervalDays":7,"notes":"On the new leaf","fromNewerVersion":true}""",
            """{"id":"$oldMites","pest":"SpiderMites","startedOn":"${day(-90)}","status":"Resolved","resolvedOn":"${day(-60)}","scope":"PickedPlants","plantIds":["$fig"],"intervalDays":5}""",
        )
        put(
            "problems",
            """{"id":"$yellow","subjectId":"$fern","startedOn":"${day(-5)}","signs":["YellowLeaves"],"note":"Two old leaves","fromNewerVersion":true}""",
        )
    }

    val today get() = TodayRecords.today
}
