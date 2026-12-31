@file:OptIn(kotlinx.serialization.ExperimentalSerializationApi::class)

package app.stikling.core.edits

import app.stikling.core.model.DotNetText
import kotlinx.serialization.KSerializer
import kotlinx.serialization.descriptors.PrimitiveKind
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.descriptors.SerialKind
import kotlinx.serialization.descriptors.StructureKind
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject

/** Whose value a field gets when it was changed both in the form and somewhere else. */
enum class EditChoice {
    /** What is in the form. */
    Mine,

    /** What was stored while the form was open. */
    Newer,
}

/** What is compared and chosen as one: a field, fields that only mean something together, or one entry of a field with keys. */
data class EditUnit(val fields: List<String>, val key: String? = null) {
    val name get() = fields.joinToString("+") + key?.let { "/$it" }.orEmpty()
}

/**
 * Something changed both in the form and somewhere else, to different values. [mine] and [newer] have the value of every
 * field in [unit], or the entry of [EditUnit.key] under the field's name.
 */
data class EditConflict(
    val unit: EditUnit,
    /** The fields that differ. */
    val fields: List<String>,
    val mine: JsonObject,
    val newer: JsonObject,
    /**
     * False for a value that is as it was when the form was opened, which is only asked about when the newer one doesn't
     * fit with what was typed elsewhere in the form.
     */
    val wasTyped: Boolean = true,
    /** What the person picked. Null until they have, since nothing is picked for them. */
    val choice: EditChoice? = null,
    /** What goes away with each choice though neither side removed it. See [EditShape.merge]. */
    val loses: Map<EditChoice, List<String>> = emptyMap(),
) {
    fun of(choice: EditChoice) = if (choice == EditChoice.Mine) mine else newer
}

/** An answer counts for the values it was given for, and for no more than [loses] going away with it. */
data class EditAnswer(val choice: EditChoice, val mine: JsonObject, val newer: JsonObject, val loses: List<String> = emptyList())

/** What the person has answered so far on one form. */
data class EditAnswers(
    val picks: Map<String, EditAnswer> = emptyMap(),
    /** The deleted record may come back with what they typed. */
    val bringBack: Boolean = false,
) {
    fun pick(conflict: EditConflict, choice: EditChoice) =
        copy(picks = picks + (conflict.unit.name to EditAnswer(choice, conflict.mine, conflict.newer, conflict.loses[choice].orEmpty())))

    // A newer value the person hasn't seen is asked about again, and so is something typed after they picked the newer one
    internal fun of(unit: EditUnit, mine: JsonObject, newer: JsonObject, loses: Map<EditChoice, List<String>>) = picks[unit.name]
        ?.takeIf { same(it.newer, newer) && (it.choice == EditChoice.Mine || same(it.mine, mine)) && it.loses.containsAll(loses[it.choice].orEmpty()) }
        ?.choice
}

/** What a form asks before it can be saved. */
sealed interface EditQuestion {
    /**
     * [reasons] is what would be wrong if the form and the newer version were put together as they are, in the form's own
     * type for what is wrong with it.
     */
    data class Newer(val conflicts: List<EditConflict>, val reasons: List<Any> = emptyList()) : EditQuestion

    /** The record was deleted while the form was open. */
    data object Deleted : EditQuestion

    /** The record was merged into another one, which [into] is the id of. It has gone on as that one, so it can't come back. */
    data class Merged(val into: String) : EditQuestion
}

/** Saving stopped to ask, and nothing was written. */
class AskFirst(val question: EditQuestion) : Exception()

/** The form and the newer version can't be put together, and nothing newer is to blame. */
class EditsDontFit(val reasons: List<Any>) : Exception()

/**
 * How the fields of a form go together. A field that is in none of these stands on its own, and is chosen as it is.
 *
 * @param groups Fields that only mean something together, so a record never gets half of them from each side.
 * @param sets Lists where the order means nothing, like tags. What each side added or took off goes together.
 * @param keyed Fields with an entry for each key, like the person's own fields.
 * @param explicitUnits Units deliberately changed even though their wanted value matches the one the form opened on.
 */
class EditShape(
    val groups: List<List<String>> = emptyList(), val sets: Set<String> = emptySet(), val keyed: Set<String> = emptySet(),
    private val explicitUnits: Set<String> = emptySet(),
) {
    private val grouped = groups.flatten().toSet()

    /**
     * [mine] put together with [newer], which was stored after the form read [opened]. A field changed in only one of them
     * keeps that change. One changed in both is asked about with [AskFirst]. A newer value that makes the result wrong is
     * asked about too, when keeping the form's value would put it right. It is `RecordEdit` in the web app's Core.
     *
     * When nothing changed elsewhere the result is [mine] as it is.
     *
     * @param loses For the name of a unit, what would go away with each choice though neither side removed it. Such a choice
     * is never made without asking.
     */
    fun merge(
        opened: JsonObject, mine: JsonObject, newer: JsonObject, answers: EditAnswers = EditAnswers(),
        loses: Map<String, Map<EditChoice, List<String>>> = emptyMap(), errors: (JsonObject) -> List<Any> = { emptyList() },
    ): JsonObject {
        if (newer == opened) return mine
        fun put(ask: Set<String> = emptySet(), keep: Set<String> = emptySet()) = together(opened, mine, newer, ask, loses) { unit, a, b ->
            if (unit.name in keep) EditChoice.Mine else answers.of(unit, a, b, loses[unit.name].orEmpty())
        }
        val first = put()
        if (!first.answered) throw AskFirst(EditQuestion.Newer(first.conflicts))
        val wrong = errors(first.values)
        if (wrong.isEmpty()) return first.values
        val solves = solving(first.onlyNewer) { errors(put(keep = it).values).isEmpty() }
        val second = if (solves.isEmpty()) first else put(ask = solves)
        if (second.conflicts.isEmpty()) throw EditsDontFit(wrong)
        // Also when all of them are answered and it is still wrong, so another answer can be picked
        throw AskFirst(EditQuestion.Newer(second.conflicts, wrong))
    }

    private class Together(val values: JsonObject, val conflicts: List<EditConflict>, val onlyNewer: List<String>) {
        val answered get() = conflicts.none { it.choice == null }
    }

    private fun together(
        opened: JsonObject, mine: JsonObject, newer: JsonObject, ask: Set<String>,
        loses: Map<String, Map<EditChoice, List<String>>>, answer: (EditUnit, JsonObject, JsonObject) -> EditChoice?,
    ): Together {
        val values = newer.toMutableMap()
        val conflicts = mutableListOf<EditConflict>()
        val onlyNewer = mutableListOf<String>()

        fun take(unit: EditUnit, was: JsonObject, typed: JsonObject, stored: JsonObject, useMine: () -> Unit) {
            if (same(typed, stored)) return
            val lost = loses[unit.name].orEmpty()
            if (same(stored, was) && lost[EditChoice.Mine].isNullOrEmpty()) return useMine()
            val wasTyped = unit.name in explicitUnits || !same(typed, was)
            val choice = answer(unit, typed, stored)
            if (!wasTyped && choice == null && unit.name !in ask && lost[EditChoice.Newer].isNullOrEmpty()) {
                onlyNewer += unit.name
                return
            }
            conflicts += EditConflict(unit, unit.fields.filter { !same(typed[it], stored[it]) }, typed, stored, wasTyped, choice, lost)
            if (choice == EditChoice.Mine) useMine()
        }

        fun takeEntries(field: String) {
            fun entries(of: JsonObject) = of[field] as? JsonObject ?: JsonObject(emptyMap())
            for (key in entries(opened).keys + entries(mine).keys + entries(newer).keys) {
                fun part(of: JsonObject) = JsonObject(mapOf(field to (entries(of)[key] ?: JsonNull)))
                take(EditUnit(listOf(field), key), part(opened), part(mine), part(newer)) {
                    val now = values[field] as? JsonObject ?: JsonObject(emptyMap())
                    values[field] = JsonObject(entries(mine)[key]?.let { now + (key to it) } ?: (now - key))
                }
            }
        }

        fun takeWhole(names: List<String>) {
            fun part(of: JsonObject) = JsonObject(names.associateWith { of[it] ?: JsonNull })
            take(EditUnit(names), part(opened), part(mine), part(newer)) {
                for (name in names) values[name] = mine[name] ?: JsonNull
            }
        }

        groups.forEach(::takeWhole)
        for (field in (newer.keys + mine.keys + opened.keys).filter { it !in grouped }) when {
            field in keyed -> takeEntries(field)
            // Only a list that both sides changed is put together. One changed elsewhere can be what doesn't fit, like any field.
            field in sets && !same(mine[field], opened[field]) && !same(newer[field], opened[field]) ->
                values[field] = combined(opened[field], mine[field], newer[field])
            else -> takeWhole(listOf(field))
        }
        return Together(JsonObject(values), conflicts, onlyNewer)
    }

    /**
     * Which newer values to ask about when they don't fit with the form: those that each put it right when the form's value
     * is kept instead, or else the fewest that do it together. Empty when none do.
     */
    private fun solving(onlyNewer: List<String>, isRight: (Set<String>) -> Boolean): Set<String> {
        val alone = onlyNewer.filter { isRight(setOf(it)) }.toSet()
        var together = onlyNewer.toSet()
        if (alone.isNotEmpty() || !isRight(together)) return alone
        for (unit in onlyNewer) if (isRight(together - unit)) together = together - unit
        return together
    }

    private fun combined(opened: JsonElement?, mine: JsonElement?, newer: JsonElement?): JsonArray {
        fun items(of: JsonElement?) = (of as? JsonArray).orEmpty()
        val (was, typed, stored) = Triple(items(opened), items(mine), items(newer))
        fun List<JsonElement>.has(item: JsonElement) = any { same(it, item) }
        return JsonArray(stored.filter { typed.has(it) || !was.has(it) } + typed.filter { !stored.has(it) && !was.has(it) })
    }
}

/** [EditShape] for what a form holds as a type. Its lists of plain values are sets and its maps have keys. */
class FormEdits<T>(private val serializer: KSerializer<T>, vararg groups: List<String>) {
    private val shape = with(serializer.descriptor) {
        val fields = (0 until elementsCount).map { getElementName(it) to getElementDescriptor(it) }
        require(groups.all { group -> group.all { name -> fields.any { it.first == name } } }) { "A group names a field the form doesn't have." }
        EditShape(groups.toList(), fields.filter { it.second.isSet() }.map { it.first }.toSet(),
            fields.filter { it.second.kind == StructureKind.MAP }.map { it.first }.toSet())
    }

    fun merge(
        opened: T, mine: T, newer: T, answers: EditAnswers = EditAnswers(),
        loses: Map<String, Map<EditChoice, List<String>>> = emptyMap(), errors: (T) -> List<Any> = { emptyList() },
    ): T {
        if (newer == opened) return mine
        return read(shape.merge(json(opened), json(mine), json(newer), answers, loses) { errors(read(it)) })
    }

    private fun json(value: T) = format.encodeToJsonElement(serializer, value).jsonObject
    private fun read(value: JsonObject) = format.decodeFromJsonElement(serializer, value)

    private companion object {
        val format = Json { encodeDefaults = true }

        fun SerialDescriptor.isSet() = kind == StructureKind.LIST && getElementDescriptor(0).kind.let {
            it is PrimitiveKind || it == SerialKind.ENUM
        }
    }
}

/**
 * Whether two values mean the same. Nothing, an empty text and an empty list are alike, so a field that was opened and left
 * empty isn't a change, and spaces around a text don't count.
 */
internal fun same(a: JsonElement?, b: JsonElement?): Boolean {
    if (isNothing(a) || isNothing(b)) return isNothing(a) && isNothing(b)
    return when {
        a is JsonObject && b is JsonObject -> (a.keys + b.keys).all { same(a[it], b[it]) }
        a is JsonArray && b is JsonArray -> a.size == b.size && a.indices.all { same(a[it], b[it]) }
        a is JsonPrimitive && b is JsonPrimitive ->
            if (a.isString && b.isString) tidy(a.content) == tidy(b.content)
            else a == b || !a.isString && !b.isString && sameNumber(a.content, b.content)
        else -> false
    }
}

private val number = Regex("(-?)([0-9]+)(?:\\.([0-9]+))?(?:[eE]([+-]?[0-9]+))?")

/** Whether two numbers are the same whatever way they are written, like 5 and 5.0. */
private fun sameNumber(a: String, b: String): Boolean {
    /** The sign, the digits without the zeros at either end, and the power of ten they are multiplied by. */
    fun parts(text: String): Triple<String, String, Long>? {
        val (sign, whole, fraction, exponent) = (number.matchEntire(text) ?: return null).destructured
        val digits = (whole + fraction).trimStart('0')
        val shown = digits.trimEnd('0')
        if (shown.isEmpty()) return Triple("", "0", 0)
        val power = if (exponent.isEmpty()) 0 else exponent.toLongOrNull() ?: return null
        return Triple(sign, shown, power - fraction.length + (digits.length - shown.length))
    }
    val value = parts(a)
    return value != null && value == parts(b)
}

private fun tidy(text: String) = DotNetText.trim(text).replace("\r\n", "\n").replace('\r', '\n')

private fun isNothing(value: JsonElement?): Boolean = when (value) {
    null, JsonNull -> true
    is JsonArray -> value.isEmpty()
    is JsonObject -> value.isEmpty()
    is JsonPrimitive -> value.isString && DotNetText.trim(value.content).isEmpty()
}
