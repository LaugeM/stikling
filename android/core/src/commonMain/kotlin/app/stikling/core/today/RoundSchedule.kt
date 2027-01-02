package app.stikling.core.today

import app.stikling.core.care.*
import app.stikling.core.model.*
import kotlinx.datetime.*
import kotlin.uuid.Uuid

class PutOffs(saved: List<PutOff> = emptyList(), private val loadedOn: LocalDate = MIN_DAY) {
    private val ended = saved.filterNot { it.isDeleted }.groupBy { it.key }.mapValues { (_, rows) -> rows.maxOf { it.until } }
    private val savedWater = saved.filter { !it.isDeleted && it.key.startsWith("water:") }.associateBy { it.id }
    fun hasWaterReceipt(key: String, until: LocalDate?, stamp: String?) = savedWater[id(key)]?.let {
        it.key == key && it.until == until && it.updatedAt == stamp?.let { text -> runCatching { kotlin.time.Instant.parse(text) }.getOrNull() }
    } == true
    fun waterReceiptStamp(key: String, until: LocalDate): String? =
        savedWater[id(key)]?.takeIf { it.key == key && it.until == until }?.updatedAt?.toString()
    fun endedOn(key: String) = ended[key]

    /** Current postponed watering occurrences only. A later watering, changed expiry, or departed plant is not the same row. */
    fun waterEnds(data: TodayData, day: LocalDate): Map<String, Pair<String, LocalDate>> {
        val active = ended.filter { (key, until) -> key.startsWith("water:") && until > day && until > loadedOn }
        if (active.isEmpty()) return emptyMap()
        val ids = active.keys.mapTo(mutableSetOf()) { it.substringAfter(':').substringBefore(':') }
        return buildMap {
            for (p in data.activePlants) if (p.id in ids && p.wateringReminder) {
                val last = WateringGuess.waterings(p.care(), data.index.careLogsByPlant[p.id].orEmpty()).lastOrNull()
                val key = water(p.id, last)
                active[key]?.let { put(p.id, key to it) }
            }
        }
    }
    fun isPutOff(key: String, today: LocalDate) = ended[key]?.let { it > loadedOn && it > today } == true

    companion object {
        const val PHOTO_ROUND = "photos"
        const val DAILY_ROUND = "round"
        fun stocktake(day: LocalDate) = "stocktake:${day.toString().take(7)}"
        fun check(id: String) = "check:$id"
        fun flag(id: String, attention: Attention) = "attention:$id:${attention.since}"
        fun problem(id: String, since: LocalDate) = "problem:$id:$since"
        fun quarantine(id: String, since: LocalDate) = "quarantine:$id:$since"
        fun transition(id: String, lastNews: LocalDate) = "transition:$id:$lastNews"
        fun rest(id: String, start: LocalDate) = "rest:$id:$start"
        fun pollen(id: String, floweringStart: LocalDate) = "pollen:$id:$floweringStart"
        fun planStep(id: String, step: String, round: Int = 1) =
            if (round <= 1) "step:$id:$step" else "step:$id:$step:$round"
        fun planDone(id: String) = "plandone:$id"
        fun resolve(id: String) = "resolve:$id"
        fun water(id: String, last: LocalDate?) = "water:$id:${last ?: ""}"
        fun interval(id: String, plant: String, last: LocalDate?) = "interval:$id:$plant:${last ?: ""}"
        fun anniversary(id: String, year: Int) = "anniversary:$id:$year"
        fun backList(day: LocalDate) = "back:$day"
        fun round(id: String) = "round:$id"

        /**
         * The id of the put-off for a key, as `PutOff.IdFor`: a name-based UUID, so two devices putting off the
         * same thing make the same record. The first 16 bytes of the SHA-256 of the key's UTF-8, with the
         * version 5 and RFC 4122 variant bits, read in network order.
         */
        fun id(key: String): String {
            val hash = sha256(key.encodeToByteArray())
            hash[6] = (hash[6].toInt() and 0x0F or 0x50).toByte()
            hash[8] = (hash[8].toInt() and 0x3F or 0x80).toByte()
            return Uuid.fromByteArray(hash.copyOf(16)).toString()
        }
    }
}

object RoundSchedule {
    fun isRoundDay(days: List<Weekday>?, day: LocalDate) = Weekday.entries[day.dayOfWeek.ordinal] in days.orEmpty()
    fun next(days: List<Weekday>?, day: LocalDate) = onOrAfter(days, day.plusDays(1))

    fun onOrAfter(days: List<Weekday>?, day: LocalDate): LocalDate? =
        if (days.isNullOrEmpty()) null else (0..6).map { day.plusDays(it) }.firstOrNull { isRoundDay(days, it) }

    fun longestGap(days: List<Weekday>?): Int {
        val sorted = days.orEmpty().map { it.ordinal }.distinct().sorted()
        if (sorted.isEmpty()) return 0
        return (sorted + (7 + sorted.first())).zipWithNext { a, b -> b - a }.max()
    }

    fun showOn(days: List<Weekday>?, due: LocalDate, earliest: LocalDate, usualDays: Int? = null): LocalDate {
        if (days.isNullOrEmpty() || (usualDays != null && usualDays < longestGap(days))) return due
        if (earliest > due) return onOrAfter(days, earliest) ?: due
        val halfway = earliest.plusDays(earliest.daysUntil(due) / 2)
        return (0..6).map { due.plusDays(-it) }.firstOrNull { it >= halfway && isRoundDay(days, it) } ?: due
    }
}

data class DailyRoundSuggestion(val room: Place, val plants: Int, val propagations: Int)

object DailyRound {
    fun suggest(data: TodayData, day: LocalDate, zone: TimeZone, language: String = "en"): DailyRoundSuggestion? {
        val days = data.settings.roundDays
        if (data.putOffs.isPutOff(PutOffs.DAILY_ROUND, day) ||
            (!days.isNullOrEmpty() && !RoundSchedule.isRoundDay(days, day))
        ) return null
        val last = mutableMapOf<String, LocalDate>()
        fun seen(room: String?, date: LocalDate) {
            if (room != null && date < day && date > (last[room] ?: MIN_DAY)) last[room] = date
        }
        val rooms = data.activePlants.associate { it.id to data.places.roomOf(it.placeId)?.id }
        data.careLogs.filterNot { it.isDeleted }.forEach { seen(rooms[it.plantId], it.occurredOn) }
        for (subject in data.subjects) {
            val moment = data.lastActivity[subject.id] ?: continue
            seen(data.places.roomOf(subject.placeId)?.id, moment.day(zone))
        }
        val plants = rooms.values.groupingBy { it }.eachCount()
        val cuttings = data.activeCuttings.groupingBy { data.places.roomOf(it.placeId)?.id }.eachCount()
        return data.places.currentRooms.filter {
            (it.id in plants || it.id in cuttings) && !data.putOffs.isPutOff(PutOffs.round(it.id), day)
        }.minWithOrNull(compareBy({ last[it.id] ?: MIN_DAY }, { it.name.sortName(language) }))?.let {
            DailyRoundSuggestion(it, plants[it.id] ?: 0, cuttings[it.id] ?: 0)
        }
    }

    fun dueIn(roomId: String, due: List<WateringDue>, places: Places) =
        due.count { it.dueNow && places.roomOf(it.plant.placeId)?.id == roomId }
}

private val sha256Constants = intArrayOf(
    0x428a2f98, 0x71374491, 0xb5c0fbcf.toInt(), 0xe9b5dba5.toInt(), 0x3956c25b, 0x59f111f1, 0x923f82a4.toInt(), 0xab1c5ed5.toInt(),
    0xd807aa98.toInt(), 0x12835b01, 0x243185be, 0x550c7dc3, 0x72be5d74, 0x80deb1fe.toInt(), 0x9bdc06a7.toInt(), 0xc19bf174.toInt(),
    0xe49b69c1.toInt(), 0xefbe4786.toInt(), 0x0fc19dc6, 0x240ca1cc, 0x2de92c6f, 0x4a7484aa, 0x5cb0a9dc, 0x76f988da,
    0x983e5152.toInt(), 0xa831c66d.toInt(), 0xb00327c8.toInt(), 0xbf597fc7.toInt(), 0xc6e00bf3.toInt(), 0xd5a79147.toInt(), 0x06ca6351, 0x14292967,
    0x27b70a85, 0x2e1b2138, 0x4d2c6dfc, 0x53380d13, 0x650a7354, 0x766a0abb, 0x81c2c92e.toInt(), 0x92722c85.toInt(),
    0xa2bfe8a1.toInt(), 0xa81a664b.toInt(), 0xc24b8b70.toInt(), 0xc76c51a3.toInt(), 0xd192e819.toInt(), 0xd6990624.toInt(), 0xf40e3585.toInt(), 0x106aa070,
    0x19a4c116, 0x1e376c08, 0x2748774c, 0x34b0bcb5, 0x391c0cb3, 0x4ed8aa4a, 0x5b9cca4f, 0x682e6ff3,
    0x748f82ee, 0x78a5636f, 0x84c87814.toInt(), 0x8cc70208.toInt(), 0x90befffa.toInt(), 0xa4506ceb.toInt(), 0xbef9a3f7.toInt(), 0xc67178f2.toInt(),
)

// Shared by the schedule's stable keys and transient plant selection revisions.
internal fun sha256(input: ByteArray): ByteArray {
    val padded = input.copyOf((input.size + 72) / 64 * 64)
    padded[input.size] = 0x80.toByte()
    val bits = input.size * 8L
    repeat(8) { padded[padded.lastIndex - it] = (bits ushr (8 * it)).toByte() }
    val state = intArrayOf(
        0x6a09e667, 0xbb67ae85.toInt(), 0x3c6ef372, 0xa54ff53a.toInt(), 0x510e527f, 0x9b05688c.toInt(), 0x1f83d9ab, 0x5be0cd19,
    )
    val w = IntArray(64)
    for (offset in padded.indices step 64) {
        for (i in 0..15) {
            var word = 0
            repeat(4) { word = (word shl 8) or (padded[offset + 4 * i + it].toInt() and 255) }
            w[i] = word
        }
        for (i in 16..63) {
            val s0 = w[i - 15].rotateRight(7) xor w[i - 15].rotateRight(18) xor (w[i - 15] ushr 3)
            val s1 = w[i - 2].rotateRight(17) xor w[i - 2].rotateRight(19) xor (w[i - 2] ushr 10)
            w[i] = w[i - 16] + s0 + w[i - 7] + s1
        }
        var a = state[0]
        var b = state[1]
        var c = state[2]
        var d = state[3]
        var e = state[4]
        var f = state[5]
        var g = state[6]
        var h = state[7]
        for (i in 0..63) {
            val s1 = e.rotateRight(6) xor e.rotateRight(11) xor e.rotateRight(25)
            val choose = (e and f) xor (e.inv() and g)
            val t1 = h + s1 + choose + sha256Constants[i] + w[i]
            val s0 = a.rotateRight(2) xor a.rotateRight(13) xor a.rotateRight(22)
            val majority = (a and b) xor (a and c) xor (b and c)
            val t2 = s0 + majority
            h = g
            g = f
            f = e
            e = d + t1
            d = c
            c = b
            b = a
            a = t1 + t2
        }
        state[0] += a
        state[1] += b
        state[2] += c
        state[3] += d
        state[4] += e
        state[5] += f
        state[6] += g
        state[7] += h
    }
    return ByteArray(32) { (state[it / 4] ushr (24 - 8 * (it % 4))).toByte() }
}
