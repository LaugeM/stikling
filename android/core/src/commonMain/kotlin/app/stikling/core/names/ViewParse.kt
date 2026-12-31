package app.stikling.core.names

import app.stikling.core.model.DotNetEnum
import app.stikling.core.model.DotNetText
import app.stikling.core.model.LightLevel
import app.stikling.core.model.PlantStatus
import app.stikling.core.sync.guid
import app.stikling.core.today.GoodMonthKind

/**
 * A saved view's filters read back from the text [ViewFilters.encode] and the web write, as
 * PlantListFilters.Parse in Core reads them. Null or blank gives the defaults, and a key or value
 * this version doesn't know is skipped, never an error, so a newer version can add filters.
 */
fun parseViewFilters(text: String?): ViewFilters {
    if (text == null || DotNetText.trim(text).isEmpty()) return ViewFilters()

    var search: String? = null
    var status = ViewStatus.Active
    var goneAs: PlantStatus? = null
    var room: String? = null
    var spot: String? = null
    var genus: String? = null
    var noGenus = false
    var likes: ViewLikes? = null
    val tags = mutableListOf<String?>()
    val picks = mutableListOf<ViewPick>()
    var quarantine = false
    var dormant = false
    var problem = false
    var growLight = false
    var lightAt: LightLevel? = null
    var goodFor: GoodMonthKind? = null

    for (part in text.split('&')) {
        val at = part.indexOf('=')
        if (at < 0) continue
        val key = part.substring(0, at)
        val value = unescape(part.substring(at + 1))
        when (key) {
            "q" -> clean(value)?.let { search = it }
            "status" -> DotNetEnum.parse(value, ViewStatus.entries, ignoreCase = true)?.let { status = it }
            "gone" -> DotNetEnum.parse(value, PlantStatus.entries, ignoreCase = true)?.let { goneAs = it }
            "room" -> guid(value)?.let { room = it }
            "spot" -> guid(value)?.let { spot = it }
            "genus" -> clean(value)?.let { genus = it }
            "nogenus" -> if (value == "1") noGenus = true
            "likes" -> DotNetEnum.parse(value, ViewLikes.entries, ignoreCase = true)?.let { likes = it }
            "tag" -> cleanTag(value)?.let { tags.add(it) }
            "raised" -> addPick(picks, ViewPick(null, value.ifEmpty { null }))
            "field" -> {
                val colon = value.indexOf(':')
                val id = guid(if (colon < 0) value else value.substring(0, colon))
                if (id != null) addPick(picks, ViewPick(id, if (colon < 0) null else value.substring(colon + 1)))
            }
            "quarantine" -> if (value == "1") quarantine = true
            "dormant" -> if (value == "1") dormant = true
            "problem" -> if (value == "1") problem = true
            "growlight" -> if (value == "1") growLight = true
            "light" -> DotNetEnum.parse(value, LightLevel.entries, ignoreCase = true)?.let { lightAt = it }
            "goodfor" -> DotNetEnum.parse(value, GoodMonthKind.entries, ignoreCase = true)?.let { goodFor = it }
        }
    }

    return ViewFilters(
        search = search, status = status, goneAs = goneAs, room = room, spot = spot, genus = genus,
        noGenus = noGenus, likes = likes, tags = tags, picks = picks, quarantine = quarantine,
        dormant = dormant, problem = problem, underGrowLight = growLight, lightAt = lightAt, goodFor = goodFor
    )
}

// A second pick for the same field replaces the first, as PlantListFilters.AddPick does.
private fun addPick(picks: MutableList<ViewPick>, pick: ViewPick) {
    picks.removeAll { it.fieldId == pick.fieldId }
    picks.add(pick)
}

/**
 * Uri.UnescapeDataString as Core reads it: each run of %XX escapes is decoded as UTF-8 bytes,
 * a broken escape stays as it stands, and a plus is a plus, not a space.
 */
private fun unescape(text: String): String {
    fun isHex(c: Char) = c in '0'..'9' || c in 'a'..'f' || c in 'A'..'F'
    fun digit(c: Char) = when (c) {
        in '0'..'9' -> c - '0'
        in 'a'..'f' -> c - 'a' + 10
        else -> c - 'A' + 10
    }
    fun escapedAt(i: Int) = i + 2 < text.length && text[i] == '%' && isHex(text[i + 1]) && isHex(text[i + 2])
    val out = StringBuilder(text.length)
    var i = 0
    while (i < text.length) {
        if (escapedAt(i)) {
            val bytes = mutableListOf<Byte>()
            while (escapedAt(i)) {
                bytes.add((digit(text[i + 1]) * 16 + digit(text[i + 2])).toByte())
                i += 3
            }
            out.append(bytes.toByteArray().decodeToString(throwOnInvalidSequence = false))
        } else {
            out.append(text[i])
            i++
        }
    }
    return out.toString()
}
