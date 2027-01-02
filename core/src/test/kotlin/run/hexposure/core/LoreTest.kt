package run.hexposure.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The phone reads pages as the station does, so these are the examples of `station/tests/test_writer.py` too. */
class LoreTest {
    private val form = "# Angles\n<p align='center'>A LoRA for views.</p>\n\n" + "It was trained on many pictures. ".repeat(60) +
        "\n## Prompt format\n```\n<sks> [view] [distance]\n```\n```python\nimport torch\npipe = load('x')\n```\nUse `<sks> front view close-up`."
    private val sha = "a".repeat(64)
    private val ink = Installed("civitai_9/ink.safetensors", "Ink", Kind.LORA, "lora", "zimage", sha256 = sha, page = "https://civitai.com/models/9")

    @Test fun whatAPageSaysAboutWritingSurvives() {
        val text = Lore.plain(form, 600)
        assertTrue(text, text.length <= 610 && text.startsWith("Angles A LoRA for views.") && "Prompt format <sks> [view] [distance]" in text)
        for (gone in listOf("align", "torch", "load(")) assertFalse(text, gone in text)
        assertEquals("Ink & water. More", Lore.plain("<b>Ink</b> &amp; water. [More](https://x.y/z) <!-- no -->", 600))
    }

    @Test fun findsTheWordsThatStartIt() {
        assertEquals(listOf("<sks>"), Lore.called(form))
        assertEquals(listOf("inkdraw"), Lore.called("You should use `inkdraw` to trigger the picture."))
        assertEquals(listOf("r34l1sm"), Lore.called("Trigger word: **`r34l1sm`**"))
        assertEquals(emptyList<String>(), Lore.called("<div><div>A LoRA without any.</div></div>"))
        assertEquals(listOf("inkdraw", "<sks>", "ink"), Lore.tidy(listOf("inkdraw", "(inkdraw:1.2)", "<lora:x:1>", "  ", "<sks>", "<b>ink</b>")))
    }

    private fun civitai(adult: Boolean) = FakeHttp { url ->
        when {
            url.endsWith("/model-versions/by-hash/$sha") -> Triple(200, """{"modelId":9,"trainedWords":["inkdraw"],"description":"<p>Ink <b>drawings</b></p>","images":[{"nsfwLevel":1,"meta":{"prompt":"a dog, inkdraw"}},{"nsfwLevel":8,"meta":{"prompt":"not for all"}},{"nsfwLevel":1,"poi":true,"meta":{"prompt":"somebody"}}]}""", emptyMap())
            url.endsWith("/models/9") -> Triple(200, """{"nsfw":$adult,"tags":["style"],"description":"Use it at 0.7."}""", emptyMap())
            else -> Triple(404, "{}", emptyMap())
        }
    }

    @Test fun readsAPageOnCivitai() {
        val site = civitai(false)
        assertEquals(Lore(listOf("inkdraw"), listOf("style"), "Ink drawings Use it at 0.7.", listOf("a dog, inkdraw"), Lore.WAY), Lore.ask(site, ink))
        assertTrue(site.asked.all { it.startsWith("https://civitai.com/") })
        // Of a page for adults it takes only the words.
        assertEquals(Lore(listOf("inkdraw"), way = Lore.WAY), Lore.ask(civitai(true), ink))
        // The site doesn't know the file any more.
        assertEquals(Lore(way = Lore.WAY), Lore.ask(FakeHttp { Triple(404, "{}", emptyMap()) }, ink))
    }

    @Test fun readsAPageOnHuggingFace() {
        val site = FakeHttp { url ->
            when {
                url.endsWith("/api/models/some/inks") -> Triple(200, """{"tags":["lora"],"cardData":{"instance_prompt":"inkdraw","tags":["ink"],"widget":[{"text":"a dog in ink"}]}}""", emptyMap())
                url.endsWith("/some/inks/raw/main/README.md") -> Triple(200, "---\ntags: x\n---\n# Inks\nDrawings in black ink.", emptyMap())
                else -> Triple(404, "", emptyMap())
            }
        }
        val item = ink.copy(file = "some_inks/ink.safetensors", page = "https://huggingface.co/some/inks")
        assertEquals(Lore(listOf("inkdraw"), listOf("ink"), "Inks Drawings in black ink.", listOf("a dog in ink"), Lore.WAY), Lore.ask(site, item))
    }

    @Test fun asksNobodyAboutAFileThatCameAnotherWay() {
        val site = FakeHttp { error("asked $it") }
        for (page in listOf(null, "https://example.com/models/9", "https://civitai.com.example.com/models/9")) assertEquals(null, Lore.ask(site, ink.copy(page = page)))
    }

    @Test fun theWordsOfTheFileCountMoreThanThoseOfThePage() {
        val lore = Lore(listOf("from the page"), listOf("ink"), "About.", listOf("a dog"), Lore.WAY)
        assertEquals(listOf("inkdraw"), Writing.known(ink.copy(triggers = listOf("inkdraw"), lore = lore)).words)
        assertEquals(Writing.Known("Ink", listOf("from the page"), listOf("ink"), "About.", listOf("a dog")), Writing.known(ink.copy(lore = lore)))
        assertEquals(Writing.Known("Ink"), Writing.known(ink))
    }
}
