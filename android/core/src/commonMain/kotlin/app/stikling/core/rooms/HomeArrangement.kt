package app.stikling.core.rooms

import kotlin.math.sqrt
import kotlinx.serialization.Serializable

/** Coordinates used by HomeMap.cs: numbered rows, starting at the back. */
@Serializable
data class RoomPosition(val id: String, val row: Int, val column: Int, val turn: Int = 0)
enum class RoomMove { Left, Right, Back, Closer, Turn }
data class MapRoomSize(val id: String, val width: Double, val depth: Double, val outdoors: Boolean, val at: RoomPosition?)
data class FloorBox(val x: Double, val y: Double, val width: Double, val depth: Double)
data class ArrangedRoom(val at: RoomPosition, val box: FloorBox)

object HomeArrangement {
    private const val gap = 0.15
    fun turn(value: Int) = ((value % 4) + 4) % 4
    /** [input] is in creation and GUID order; rooms not placed on the web follow the arranged rooms. */
    fun draw(input: List<MapRoomSize>): List<ArrangedRoom> {
        val placed = input.filter { it.at != null }.sortedWith(compareBy({ it.at!!.row.coerceIn(0, 99) }, { it.at!!.column.coerceIn(0, 99) }))
        val rows = placed.groupBy { it.at!!.row.coerceIn(0, 99) }.values.map { it.toMutableList() }.toMutableList()
        fun w(it: MapRoomSize) = if (turn(it.at?.turn ?: 0) % 2 == 0) it.width else it.depth
        fun d(it: MapRoomSize) = if (turn(it.at?.turn ?: 0) % 2 == 0) it.depth else it.width
        val limit = maxOf(rows.maxOfOrNull { it.sumOf(::w) + gap * (it.size - 1) } ?: 0.0,
            input.maxOfOrNull(::w) ?: 0.0, 1.25 * sqrt(input.sumOf { w(it) * d(it) }))
        for (out in listOf(false, true)) {
            var row = mutableListOf<MapRoomSize>()
            var across = 0.0
            for (room in input.filter { it.at == null && it.outdoors == out }) {
                if (row.isEmpty() || row.size == 4 || across + gap + w(room) > limit + 1e-9) {
                    row = mutableListOf(); rows.add(row); across = 0.0
                }
                across += (if (row.isEmpty()) 0.0 else gap) + w(room)
                row.add(room)
            }
        }
        var y = 0.0
        return buildList {
            rows.forEachIndexed { rowIndex, row ->
                var x = 0.0
                row.forEachIndexed { col, r ->
                    add(ArrangedRoom(RoomPosition(r.id, rowIndex, col, turn(r.at?.turn ?: 0)), FloorBox(x,y,w(r),d(r))))
                    x += w(r) + gap
                }
                y += row.maxOf(::d) + gap
            }
        }
    }
    fun moved(input: List<RoomPosition>, id: String, how: RoomMove): List<RoomPosition> {
        val rows = input.sortedWith(compareBy({it.row},{it.column})).groupBy { it.row }.values.map { it.toMutableList() }.toMutableList()
        val r = rows.indexOfFirst { row -> row.any { it.id == id } }; if (r < 0) return input
        val row = rows[r]; val c = row.indexOfFirst { it.id == id }; val item = row[c]
        when (how) {
            RoomMove.Turn -> row[c] = item.copy(turn = turn(item.turn + 1))
            RoomMove.Left, RoomMove.Right -> {
                val to = c + if (how == RoomMove.Left) -1 else 1
                if (to !in row.indices) return input
                row[c] = row[to]; row[to] = item
            }
            RoomMove.Back, RoomMove.Closer -> {
                val back = how == RoomMove.Back
                if (row.size > 1) { row.removeAt(c); rows.add(if (back) r else r+1, mutableListOf(item)) }
                else {
                    val to = r + if (back) -1 else 1; if (to !in rows.indices) return input
                    rows[to].add(item); rows.removeAt(r)
                }
            }
        }
        return rows.flatMapIndexed { i, line -> line.mapIndexed { j, it -> it.copy(row=i, column=j) } }
    }
}
