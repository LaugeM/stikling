package app.stikling.propagations

/** Index relative to the chart, not the top: optional latest note, history heading, then dated entries. */
internal fun batchGrowthTarget(id: String, latestNote: String?, remaining: List<String>): Int? {
    if (id == latestNote) return 1
    val index = remaining.indexOf(id)
    return if (index < 0) null else 2 + (if (latestNote == null) 0 else 1) + index
}
