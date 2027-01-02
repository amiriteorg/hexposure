package run.hexposure.core

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class WritingTest {
    private val cases = Json.parseToJsonElement(javaClass.getResourceAsStream("/writing.json")!!.readBytes().decodeToString()).jsonObject

    private fun JsonObject.text(name: String) = this[name]?.takeIf { it !is JsonNull }?.jsonPrimitive?.content
    private fun JsonObject.list(name: String) = this[name]?.jsonArray.orEmpty().map { it.jsonPrimitive.content }
    private fun known(o: JsonObject) = Writing.Known(o.text("title")!!, o.list("words"), o.list("tags"), o.text("about").orEmpty(), o.list("examples"))
    private fun loras(o: JsonObject) = o["loras"]!!.jsonArray.map { it as JsonArray }.map { known(it[0].jsonObject) to it[1].jsonPrimitive.content.toDouble() }

    @Test fun `the phone tells the model the same as the computer`() {
        for (case in cases["told"]!!.jsonArray.map { it.jsonObject }) {
            val model = (case["model"] as? JsonObject)?.let(::known)
            assertEquals(case.text("text"), Writing.user(case.text("wish")!!, loras(case), case.text("seconds")?.toDouble(), case.text("shape"), case.text("pictures").orEmpty(), model))
        }
    }

    @Test fun `the phone makes the same of an answer as the computer`() {
        for (case in cases["said"]!!.jsonArray.map { it.jsonObject }) assertEquals(case.text("text"), Writing.finish(case.text("said")!!, case.text("wish")!!, loras(case), case.text("guide")!!))
    }

    @Test fun `each kind of model gets its own kind of text`() {
        fun model(title: String, base: String? = null) = Installed("a.safetensors", title, role = "model", base = base)
        assertEquals("tags", Writing.guide("sdxl", model("WAI-Illustrious"), false))
        assertEquals("pony", Writing.guide("sdxl", model("X", "Pony"), false))
        assertEquals("sdxl", Writing.guide("sdxl", model("Juggernaut"), false))
        assertEquals("ltx-picture", Writing.guide("ltx", null, true))
        assertEquals("picture", Writing.guide(null, null, true))
    }

    @Test fun `typing changes only the end of the question`() {
        val ink = listOf(Writing.Known("Ink", listOf("inkdraw"), about = "A long page.") to 0.8)
        val (one, two) = listOf("a red", "a red fox").map { Writing.goOn("picture", it, ink, Writing.Known("Z-Image")) }
        assertEquals(one.head, two.head)
        assertTrue("  Words that start it: inkdraw\n" in one.head)
        assertFalse("A long page" in one.head)
        assertTrue(two.tail.startsWith("WISH: a red fox<|im_end|>"))
        assertTrue(Writing.goOn("picture", "a", emptyList(), Writing.Known("Z-Image")).head.endsWith("user\n"))
    }

    @Test fun `only guesses that help are shown`() {
        assertEquals(" in the snow", Writing.guess(" in the snow\nand more", "a fox"))
        assertEquals("in the snow", Writing.guess(" in the snow", "a fox "))
        assertEquals("ping in the snow", Writing.guess("ping in the snow", "a fox slee"))
        assertEquals(" one two three four five six seven", Writing.guess(" one two three four five six seven eight nine", "a"))
        assertEquals(" with lanterns", Writing.guess(" with lanterns and glowing mushrooms", "a forest with glowing mushrooms"))
        assertEquals(" in a field", Writing.guess(" in a field with a", "a fox"))
        assertEquals("rooms", Writing.guess("rooms and glowing mushrooms", "glowing mushrooms and glowing mush"))
        for (bad in listOf("", "  ", " …", " a fox", " and the", " and a fox")) assertNull(bad, Writing.guess(bad, "a fox"))
    }
}
