package app.stikling.core.plantform

import app.stikling.core.fields.FieldKind
import kotlinx.serialization.json.*
import kotlin.test.*

class OwnNumberInputTest {
    private val number = FormField("mine", "My number", FieldKind.Number, emptyList(), false, false)
    private val text = FormField("mine", "My name", FieldKind.Text, emptyList(), false, false)
    private fun opened(value: String) = PlantFormDraft.of("plant", buildJsonObject {
        put("ownFields", buildJsonObject { put(number.id, value) })
    }, null)

    @Test fun ownNumberReopensInDanishWithoutTurningIntoAnEdit() {
        val form = opened("7.5")
        assertEquals("7,5", form.ownFieldBox(number, true))
        assertEquals("7.5", form.ownFieldBox(number, false))
        val returned = form.typeOwnField(number, "8,0", true).typeOwnField(number, "7,5", true)
        assertFalse(returned.changed)
        assertEquals("7.5", returned.ownField(number.id))
        assertEquals("7.5", form.ownFieldBox(text, true))
        assertEquals("broken.value", opened("broken.value").ownFieldBox(number, true))
    }

    @Test fun preservesUnfinishedInputAndNeverInterpretsItAsClearingTheField() {
        for (danish in listOf(true, false)) for (typed in listOf("7,5", "7.5", "7,5,,", "", "-")) {
            val form = opened("8.5").typeOwnField(number, typed, danish)
            assertEquals(typed, form.ownFieldBox(number, danish))
            assertEquals("8.5", form.opened["ownFields"]!!.jsonObject.getValue("mine").jsonPrimitive.content)
            when (typed) {
                "7,5", "7.5" -> assertEquals("7.5", number.value(typed, danish))
                "" -> assertNull(number.value(typed, danish))
                else -> {
                    assertEquals(PlantFormProblem.NotANumber, number.problem(typed, danish))
                    assertFailsWith<IllegalArgumentException> { number.value(typed, danish) }
                }
            }
        }
    }
}
