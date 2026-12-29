package app.stikling.core.measurements

/** Map a touch in the caller's coordinate system back to the diary entry painted at that point. */
fun GrowthChart.entryAt(radius: Float, distance: (Double, Double) -> Float): String? {
    var best = radius
    var entry: String? = null
    fun consider(id: String?, x: Double, y: Double) {
        val d = distance(x, y)
        if (d <= best) { // A tie belongs to the item drawn on top, also when it is not a link.
            best = d
            entry = id
        }
    }
    points.forEach { consider(it.entryId, it.x, it.y) }
    markers.forEach { consider(it.entryId, it.x, 95.0) }
    return entry
}
