"""What happens to a wish before and after the language model. Nothing here needs one."""

import json
import sys
import unittest
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent.parent))

import lore  # noqa: E402
import writer  # noqa: E402
from tests import examples  # noqa: E402

FILM = ({"title": "Film grain", "words": ["35mm film grain", "old film"]}, 0.8)


class Guides(unittest.TestCase):
    def test_every_page_is_there_and_says_what_is_true_for_all(self):
        for page in writer.GUIDES.glob("*.md"):
            if page.stem != "all":
                self.assertIn("The wish comes first", writer.system(page.stem), page.stem)
                self.assertIn(page.stem, writer.LONG)

    def test_the_children_of_sdxl_read_different_things(self):
        sdxl = {"guide": "sdxl"}
        for model, page in (({"title": "WAI-Illustrious"}, "tags"), ({"base": "Pony", "title": "X"}, "pony"), ({"title": "Juggernaut"}, "sdxl"), (None, "sdxl")):
            self.assertEqual(writer.guide(sdxl, model), page)
        self.assertEqual(writer.guide({"guide": "ltx"}, None, start=True), "ltx-picture")
        self.assertEqual(writer.guide({"guide": "picture"}, None, start=True), "picture")


class Before(unittest.TestCase):
    def test_everything_known_is_told(self):
        text = writer.user(
            " a cat ", [({"title": "Ink", "words": ["inkdraw"], "tags": ["style", "ink"], "about": "Use it at 0.7.", "examples": ["a dog, inkdraw", "b", "c"]}, 0.7)], 5.0, "tall", "the first picture", {"title": "My Mix", "about": "Short sentences."},
        )
        for line in ("MODEL: My Mix", "WISH: a cat", "LENGTH: 5 seconds", "SHAPE: tall", "PICTURES: the first picture", "ADD-ON 1: Ink, strength 0.7", "  Words that start it: inkdraw", "  It is about: style, ink", "  Somebody wrote for it: a dog, inkdraw"):
            self.assertIn(line, text.split("\n"))
        self.assertNotIn("Somebody wrote for it: c", text)
        self.assertEqual(text.split("\n")[-1], "Now write for this, and for nothing else: a cat")
        self.assertEqual(writer.user("a cat").split("\n"), ["WISH: a cat"])


class Same(unittest.TestCase):
    def test_the_app_is_checked_with_what_is_true_here(self):
        """When this fails, run tests/examples.py, and then the app's own tests."""
        self.assertEqual(json.loads(examples.FILE.read_text(encoding="utf-8")), json.loads(json.dumps(examples.made())))


class After(unittest.TestCase):
    def test_talk_around_the_text_goes_away(self):
        for said in ("A red bus waits.", '"A red bus waits."', "Here is the prompt: A red bus waits.", "**Prompt:** A red bus waits.", "<think>a bus?</think>\nA red bus waits.", '{"prompt": "A red bus waits."}', "```text\nA red bus waits.\n```"):
            self.assertEqual(writer.finish(said, "bus"), "A red bus waits.", said)

    def test_without_a_usable_text_it_is_the_wish(self):
        for said in ("", "I'm sorry, I can't help with that.", "No."):
            self.assertEqual(writer.finish(said, "a red bus in the rain"), "a red bus in the rain")

    def test_lost_letters_come_back(self):
        self.assertIn('"OPEN"', writer.finish("A small shop with a sign above the door.", 'a shop with a sign "OPEN"'))
        self.assertEqual(writer.finish('A small shop, a sign says "open" above it.', 'a shop with a sign "OPEN"').count("a shop with"), 0)

    def test_every_lora_gets_one_of_its_words(self):
        self.assertEqual(writer.finish("A tram in the snow.", "tram", [FILM]), "35mm film grain. A tram in the snow.")
        self.assertEqual(writer.finish("A tram in the snow, Old Film look.", "tram", [FILM]), "A tram in the snow, Old Film look.")
        self.assertTrue(writer.finish("tram, snow, night, street", "tram", [FILM], "tags").startswith("masterpiece, best quality, 35mm film grain, tram"))
        self.assertEqual(writer.finish("A tram in the snow.", "tram", [(FILM[0], 0)]), "A tram in the snow.")

    def test_tags_on_several_lines_stay_apart(self):
        self.assertEqual(writer.finish("A red fox asleep\nfox, sleeping,\nsnow", "fox", name="tags"), "masterpiece, best quality, A red fox asleep, fox, sleeping, snow")
        self.assertEqual(writer.finish("A red fox\nasleep in the snow.", "fox"), "A red fox asleep in the snow.")
        self.assertTrue(writer.finish("shop, sign, street", 'a shop with a sign "OPEN"', name="sdxl").startswith('a shop with a sign "OPEN", shop'))

    def test_a_list_does_not_contradict_itself(self):
        said = "fox, outdoors, night, fox, white background, daylight, snow"
        self.assertEqual(writer.agree(said, "a fox"), "fox, outdoors, night, snow")
        self.assertEqual(writer.agree(said, "a fox on a white background"), "fox, outdoors, night, white background, snow")
        self.assertEqual(writer.finish("A fox at night, with daylight from a window, and a fox.", "fox"), "A fox at night, with daylight from a window, and a fox.")

    def test_a_text_that_got_stuck_ends_before_that(self):
        self.assertEqual(writer.finish("A fox sleeps in the snow. Around it are glowing" + " mushrooms, glowing" * 40, "a fox"), "A fox sleeps in the snow.")
        self.assertEqual(writer.finish("very " * 50, "a fox in the snow"), "a fox in the snow")
        said = "Rows and rows of chairs. Rows of tables. A very, very long hall."
        self.assertEqual(writer.finish(said, "a hall"), said)

    def test_too_long_ends_with_a_sentence(self):
        text = writer.finish(" ".join(f"Tram {n} waits in the snow." for n in range(200)), "tram", name="edit-picture")
        self.assertLessEqual(len(text), 900)
        self.assertTrue(text.endswith("snow."))

    def test_marks_of_other_programs_go_away(self):
        self.assertEqual(writer.finish("A tram <lora:film:0.8> in the snow.", "tram"), "A tram in the snow.")
        self.assertEqual(lore.tidy(["inkdraw", "(inkdraw:1.2)", "<lora:x:1>", "  ", "<sks>", "<b>ink</b>"]), ["inkdraw", "<sks>", "ink"])


class Pages(unittest.TestCase):
    FORM = "# Angles\n<p align='center'>A LoRA for views.</p>\n\n" + "It was trained on many pictures. " * 60 + "\n## Prompt format\n```\n<sks> [view] [distance]\n```\n```python\nimport torch\npipe = load('x')\n```\nUse `<sks> front view close-up`."

    def test_what_it_says_about_writing_survives_a_long_page(self):
        text = lore.plain(self.FORM, 600)
        self.assertLessEqual(len(text), 610)
        self.assertTrue(text.startswith("Angles A LoRA for views."), text)
        self.assertIn("Prompt format <sks> [view] [distance]", text)
        for gone in ("align", "torch", "load("):
            self.assertNotIn(gone, text)

    def test_a_short_page_stays_as_it_is(self):
        self.assertEqual(lore.plain("<b>Ink</b> &amp; water. [More](https://x.y/z) <!-- no -->", 600), "Ink & water. More")

    def test_words_that_start_it_are_found_in_sentences(self):
        self.assertEqual(lore.called(self.FORM), ["<sks>"])
        self.assertEqual(lore.called("You should use `inkdraw` to trigger the picture."), ["inkdraw"])
        self.assertEqual(lore.called("Trigger word: **`r34l1sm`**"), ["r34l1sm"])
        self.assertEqual(lore.called("<div><div>A LoRA without any.</div></div>"), [])


if __name__ == "__main__":
    unittest.main()
