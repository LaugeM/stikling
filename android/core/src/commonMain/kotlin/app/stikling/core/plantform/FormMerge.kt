package app.stikling.core.plantform

import app.stikling.core.edits.EditAnswers
import app.stikling.core.edits.EditShape
import app.stikling.core.edits.same
import app.stikling.core.sync.string
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/** Stands for a value nobody knows, which is like nothing that can be typed. */
private val unknown = JsonPrimitive("\u0000")

/**
 * The parts a merge starts from, for a form that was new when an earlier save of it went through and whose record was
 * changed since. What is as it is [stored] starts there, and the rest as it was [first] saved, if that is known.
 */
internal fun EditShape.madeFrom(stored: JsonObject, typed: JsonObject, first: JsonObject?): JsonObject {
    fun start(touched: Boolean, now: JsonElement?, sent: () -> JsonElement?): JsonElement =
        if (!touched) now ?: JsonNull else if (first == null) unknown else sent() ?: JsonNull

    val differs = typed.keys.filter { !same(typed[it], stored[it]) }.toSet()
    val touched = differs + groups.filter { group -> group.any { it in differs } }.flatten()
    return JsonObject(typed.mapValues { (key, _) ->
        // A list is put together with the stored one already
        if (key in sets) stored[key] ?: JsonNull
        else if (key !in keyed) start(key in touched, stored[key]) { first?.get(key) }
        else {
            fun entries(of: JsonObject?) = of?.get(key) as? JsonObject ?: JsonObject(emptyMap())
            val now = entries(stored)
            val mine = entries(typed)
            JsonObject((now.keys + mine.keys).associateWith { start(!same(now[it], mine[it]), now[it]) { entries(first)[it] } })
        }
    })
}

/**
 * The parts a merge starts from, where a room or a spot that was typed and is there by now is the same as picking it.
 * [place] says which place that is for the form it is given.
 */
internal fun JsonObject.withKnownPlace(form: PlantFormDraft, place: (PlantFormDraft) -> String?): JsonObject {
    if (this["newRoom"] == unknown) return this
    val was = form.copy(values = JsonObject(form.values + ("placeId" to (this["placeId"] ?: JsonNull))),
        newRoom = this["newRoom"].string, newSpot = this["newSpot"].string)
    val known = was.withKnownPlace(place)
    if (known == was) return this
    return JsonObject(this + mapOf("placeId" to JsonPrimitive(known.placeId), "newRoom" to JsonNull, "newSpot" to JsonNull))
}

internal fun PlantFormDraft.withKnownPlace(place: (PlantFormDraft) -> String?): PlantFormDraft =
    if (formText(newRoom) == null && formText(newSpot) == null) this else place(this)?.let(::pickPlace) ?: this

/** The parts with the room one goes by now, since a room that was merged into another one is still the same choice. */
internal fun JsonObject.withRoomAsNow(room: (String) -> String?): JsonObject {
    val id = this["placeId"].string ?: return this
    return JsonObject(this + ("placeId" to JsonPrimitive(room(id) ?: id)))
}

/**
 * [EditShape.merge], where two spellings of a word in a list are the same word. So a tag that was taken off here is also
 * taken off when it is spelled in another way by now.
 */
internal fun EditShape.mergeWords(
    opened: JsonObject, mine: JsonObject, newer: JsonObject, answers: EditAnswers, errors: (JsonObject) -> List<PlantFormError>,
): JsonObject {
    val merged = merge(opened, mine, newer, answers, errors = errors)
    fun words(of: JsonObject, key: String) = (of[key] as? JsonArray).orEmpty()
    val both = sets.filter { !same(mine[it], opened[it]) && !same(newer[it], opened[it]) }
    return JsonObject(merged + both.associateWith { PlantFormSave.merged(it, words(opened, it), words(mine, it), words(newer, it)) })
}
