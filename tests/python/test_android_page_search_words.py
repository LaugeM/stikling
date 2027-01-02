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
    def test_empty_directory_and_no_result_actions_use_the_web_text_in_both_languages(self):
        for suffix, values in (("", "values"), (".da", "values-da")):
            web = ET.parse(ROOT / f"src/Stikling.Web/Resources/Shared{suffix}.resx")
            folder = ROOT / f"android/app/src/main/res/{values}"
            strings = {e.get("name"): e.text for name in ("search", "search_pages")
                       for e in ET.parse(folder / f"{name}.xml").findall("string")}
            for android, key in (("search_all_pages", "SearchAllPages"), ("search_help_button", "SearchHelpButton"),
                                 ("search_nothing", "SearchNothing"), ("search_nothing_hint", "SearchNothingHint")):
                with self.subTest(language=values, key=key):
                    expected = web.findtext(f"data[@name='{key}']/value").replace("{0}", "%1$s")
                    self.assertEqual(expected, strings[android].replace("\\'", "'"))

    def test_android_indexes_the_same_bilingual_terms_as_the_web(self):
        english, danish = web_words(""), web_words(".da")
        xml = ROOT / "android/app/src/main/res/values/page_search_words.xml"
        strings = ET.parse(xml).findall("string")
        self.assertTrue(strings)
        mapping = (ROOT / "android/app/src/main/kotlin/app/stikling/search/SearchPages.kt").read_text(encoding="utf-8")
        page_words = dict(re.findall(r"R\.string\.(\w+)\s*->\s*R\.string\.(search_words_\w+)", mapping))
        self.assertEqual({entry.get("name") for entry in strings}, set(re.findall(r"R\.string\.(search_words_\w+)", mapping)))
        # Omitting both the mapping and its word field must not hide a missing direct page.
        for title, words in (("more_all_supplies", "search_words_supplies"),
                             ("supplies_stock_shopping_page_title", "search_words_shopping_list"),
                             ("supplies_stock_shopping_stock_link", "search_words_stock")):
            with self.subTest(title=title):
                self.assertEqual(words, page_words.get(title))
        for entry in strings:
            name = entry.get("name")
            with self.subTest(name=name):
                key = "".join(word.title() for word in name.removeprefix("search_words_").split("_"))
                self.assertEqual("false", entry.get("translatable"))
                self.assertEqual(f"{english[key]} {danish[key]}", entry.text.replace("\\'", "'"))
