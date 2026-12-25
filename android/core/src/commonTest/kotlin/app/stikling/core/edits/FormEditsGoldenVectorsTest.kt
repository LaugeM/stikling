package app.stikling.core.edits

import app.stikling.core.goldenVectors
import app.stikling.core.sync.wireJson
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class FormEditsGoldenVectorsTest {
    private fun JsonElement?.texts() = this!!.jsonArray.map { it.jsonPrimitive.content }
    private fun texts(values: List<Any>) = JsonArray(values.map { JsonPrimitive(it.toString()) })
    private fun nameOf(conflict: EditConflict) = conflict.fields.first() + conflict.unit.key?.let { "/$it" }.orEmpty()

    @Test
    fun aFormIsPutTogetherWithANewerVersionAsCoreDoesIt() {
        val cases = wireJson.parseToJsonElement(goldenVectors("form-edits")).jsonObject.getValue("cases").jsonArray
        assertTrue(cases.size >= 20)
        for (case in cases) {
            val name = case.jsonObject.getValue("name").jsonPrimitive.content
            val input = case.jsonObject.getValue("input").jsonObject
            val shape = EditShape(input.getValue("groups").jsonArray.map { it.texts() }, input["sets"].texts().toSet(), input["keyed"].texts().toSet())
            val notBoth = input.getValue("notBoth").jsonArray.map { it.texts() }
            val opened = input.getValue("opened").jsonObject
            fun empty(value: JsonElement?) = value == null || value == JsonNull || value is JsonArray && value.isEmpty()
            fun wrong(row: JsonObject) = notBoth.filter { pair -> pair.none { empty(row[it]) } }.map { it.joinToString("+") }

            var answers = EditAnswers()
            var asked = emptyList<EditConflict>()
            val results = input.getValue("saves").jsonArray.map { it.jsonObject }.map { save ->
                for ((field, choice) in save.getValue("picks").jsonObject) {
                    answers = answers.pick(asked.single { nameOf(it) == field }, EditChoice.valueOf(choice.jsonPrimitive.content))
                }
                try {
                    val saved = shape.merge(opened, save.getValue("mine").jsonObject, save.getValue("newer").jsonObject, answers, errors = ::wrong)
                    buildJsonObject { put("saved", saved) }
                } catch (e: AskFirst) {
                    val question = e.question as EditQuestion.Newer
                    asked = question.conflicts
                    buildJsonObject {
                        put("asked", JsonArray(asked.sortedBy(::nameOf).map(::shown)))
                        put("reasons", texts(question.reasons))
                    }
                } catch (e: EditsDontFit) {
                    buildJsonObject { put("refused", texts(e.reasons)) }
                }
            }
            assertEquals(case.jsonObject.getValue("expected"), JsonArray(results), name)
        }
    }

    private fun shown(conflict: EditConflict) = buildJsonObject {
        fun differing(side: JsonObject) = JsonObject(conflict.fields.associateWith { side[it] ?: JsonNull })
        put("fields", texts(conflict.fields))
        put("key", JsonPrimitive(conflict.unit.key))
        put("mine", differing(conflict.mine))
        put("newer", differing(conflict.newer))
        put("wasTyped", JsonPrimitive(conflict.wasTyped))
        put("choice", JsonPrimitive(conflict.choice?.name))
    }
}
