"""What happens to a wish before and after the language model. Nothing here needs one."""

import sys
import unittest
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent.parent))

import lore  # noqa: E402
import writer  # noqa: E402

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

    def test_too_long_ends_with_a_sentence(self):
        text = writer.finish("A tram waits in the snow. " * 200, "tram", name="edit-picture")
        self.assertLessEqual(len(text), 900)
        self.assertTrue(text.endswith("snow."))

    def test_marks_of_other_programs_go_away(self):
        self.assertEqual(writer.finish("A tram <lora:film:0.8> in the snow.", "tram"), "A tram in the snow.")
        self.assertEqual(lore.tidy(["inkdraw", "(inkdraw:1.2)", "<lora:x:1>", "  "]), ["inkdraw"])


if __name__ == "__main__":
    unittest.main()
