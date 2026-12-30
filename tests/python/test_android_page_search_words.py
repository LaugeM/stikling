"""Public search words are bilingual even when the interface is in one language."""
import pathlib
import re
import unittest
import xml.etree.ElementTree as ET

ROOT = pathlib.Path(__file__).resolve().parents[2]


def web_words(language):
    path = ROOT / f"src/Stikling.Web/Resources/SearchWords{language}.resx"
    return {entry.get("name"): entry.findtext("value") for entry in ET.parse(path).findall("data")}


class PageSearchWordsTest(unittest.TestCase):
    def test_android_indexes_the_same_bilingual_terms_as_the_web(self):
        english, danish = web_words(""), web_words(".da")
        xml = ROOT / "android/app/src/main/res/values/page_search_words.xml"
        strings = ET.parse(xml).findall("string")
        self.assertTrue(strings)
        mapping = (ROOT / "android/app/src/main/kotlin/app/stikling/search/SearchPages.kt").read_text()
        self.assertEqual({entry.get("name") for entry in strings}, set(re.findall(r"R\.string\.(search_words_\w+)", mapping)))
        for entry in strings:
            name = entry.get("name")
            with self.subTest(name=name):
                key = "".join(word.title() for word in name.removeprefix("search_words_").split("_"))
                self.assertEqual("false", entry.get("translatable"))
                self.assertEqual(f"{english[key]} {danish[key]}", entry.text.replace("\\'", "'"))
