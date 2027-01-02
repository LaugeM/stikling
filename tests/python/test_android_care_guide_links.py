"""Local care-guide links must lead to the same content and use the same words as on web."""
import json
from pathlib import Path
import re
import unittest
from xml.etree import ElementTree as ET

ROOT = Path(__file__).resolve().parents[2]
APP = ROOT / "android/app/src/main"
BOOK = (ROOT / "src/Stikling.Core/Guides/GuideBook.cs").read_text(encoding="utf-8")
IDS = dict(re.findall(r'public const string (\w+) = "([^"]+)";', BOOK))
KEYS = {symbol: (title, link) for symbol, title, link in
        re.findall(r'new\((\w+), \w+, "(Title\w+)", "[^"]+", "[^"]+", (?:null|"[^"]+"), "(Link\w+)"', BOOK)}


def texts(lang):
    suffix = ".da" if lang == "da" else ""
    file = ROOT / f"src/Stikling.Web/Resources/Guides{suffix}.resx"
    return {entry.attrib["name"]: entry.findtext("value") for entry in ET.parse(file).findall("data")}


def app_text(lang, file, name):
    values = "values-da" if lang == "da" else "values"
    return ET.parse(APP / f"res/{values}/{file}.xml").findtext(f"string[@name='{name}']")


def guides(lang):
    shelf = json.loads((ROOT / f"tools/app-text/generated/guides.{lang}.json").read_text(encoding="utf-8"))
    return {guide["id"]: guide for group in shelf["groups"] for guide in group["guides"]}


class CareGuideContracts(unittest.TestCase):
    def test_care_targets_and_words_match_the_web_in_both_bundles(self):
        kotlin = (ROOT / "android/core/src/commonMain/kotlin/app/stikling/core/guides/CareGuide.kt").read_text(encoding="utf-8")
        routes = dict(re.findall(r'(\w+)\("([a-z-]+)"\)', kotlin))
        labels = {
            "Cutting": ("care_guide_links", "care_guide_cutting"),
            "Wick": ("wick_guide", "wick_guide_link"),
            "SemiHydro": ("care_guide_links", "care_guide_semi_hydro"),
            "Mixing": ("care_guide_links", "care_guide_mixing"),
            "CheckingForPests": ("problems", "problems_guide_checking_for_pests"),
        }
        self.assertEqual(routes.keys(), labels.keys())
        for lang in ("da", "en"):
            web, local = texts(lang), guides(lang)
            for name, actual_id in routes.items():
                with self.subTest(lang=lang, guide=name):
                    self.assertEqual(IDS[name], actual_id)
                    title_key, link_key = KEYS[name]
                    self.assertEqual(local[actual_id]["title"], web[title_key])
                    self.assertEqual(app_text(lang, *labels[name]), web[link_key])
            self.assertEqual(app_text(lang, "plant_group_guide", "group_guide_back_to"),
                             web["BackTo"].replace("{0}", "%1$s"))

    def test_each_selectable_pest_has_the_web_target_and_link_text(self):
        form = (APP / "kotlin/app/stikling/problems/PestCaseGuide.kt").read_text(encoding="utf-8")
        android = {pest: (target, key) for pest, target, key in
                   re.findall(r'Pest\.(\w+) -> "([a-z-]+)" to R\.string\.(\w+)', form)}
        switch = BOOK.split("public static string For(Pest pest)", 1)[1].split("};", 1)[0]
        per_pest = dict(re.findall(r"Pest\.(\w+) => (\w+)", switch))
        per_pest["Other"] = re.search(r"_ => (\w+)", switch)[1]
        self.assertEqual(android.keys(), per_pest.keys())
        for lang in ("da", "en"):
            web, local = texts(lang), guides(lang)
            for pest, name in per_pest.items():
                with self.subTest(lang=lang, pest=pest):
                    actual_id, key = android[pest]
                    self.assertEqual(actual_id, IDS[name])
                    title_key, link_key = KEYS[name]
                    self.assertEqual(local[actual_id]["title"], web[title_key])
                    self.assertEqual(app_text(lang, "problems", key), web[link_key])

    def test_contextual_start_methods_exist_in_each_language(self):
        for lang in ("en", "da"):
            shelf = guides(lang)
            for symbol, methods in (("Cutting", ["water", "mix", "sphagnum"]),
                                     ("Wick", ["soil", "semi-hydro"])):
                with self.subTest(lang=lang, guide=symbol):
                    switches = [b["methods"] for b in shelf[IDS[symbol]]["blocks"] if b["type"] == "methods"]
                    self.assertEqual([[m["id"] for m in choices] for choices in switches], [methods])
