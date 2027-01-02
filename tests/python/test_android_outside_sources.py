"""The Android contextual links must resolve in the shipped shelf, not just resemble a URL in the docs."""
import json
from pathlib import Path
import re
import unittest
import xml.etree.ElementTree as ET

ROOT = Path(__file__).resolve().parents[2]
WEB = ROOT / "src/Stikling.Web/Resources"
CORE = ROOT / "src/Stikling.Core/Guides"
APP_CORE = ROOT / "android/core/src/commonMain/kotlin/app/stikling/core/guides"
RES = ROOT / "android/app/src/main/res"


def web_urls():
    source = (CORE / "OutsidePages.cs").read_text(encoding="utf-8")
    calls = re.findall(r'ForA(?:Pest|Group)\("([^"]+)"([^)]*)\)', source)
    return {key: re.findall(r'"(https://[^"]+)"', args) for key, args in calls}


def android_urls():
    source = (APP_CORE / "OutsideSources.kt").read_text(encoding="utf-8")
    entries = re.findall(r'^    (\w+)\(\s*"(https://[^"]+)"(?:,\s*"(https://[^"]+)")?\)', source, re.M)
    return {re.sub(r'(?<!^)(?=[A-Z])', '-', name).lower(): [url] + ([da] if da else []) for name, url, da in entries}


def resources(file):
    return {item.attrib["name"]: item.findtext("value") for item in ET.parse(file).iter("data")}


class OutsideSourcesTest(unittest.TestCase):
    def test_only_the_approved_contextual_pages_and_their_exact_alternatives(self):
        expected = web_urls()
        self.assertIn("houseplant-pests", expected)
        self.assertIn("venus-flytrap", expected)
        self.assertNotIn("cuttings", expected)
        self.assertEqual(expected, android_urls())

    def test_every_requested_address_resolves_once_in_the_correct_offline_language(self):
        for lang in ["en", "da"]:
            shelf = json.loads((ROOT / "tools/app-text/generated" / f"guides.{lang}.json").read_text(encoding="utf-8"))
            pages = [page for group in shelf["outside"] for page in group["pages"]]
            words = resources(WEB / ("OutsidePages.resx" if lang == "en" else "OutsidePages.da.resx"))
            for key, urls in android_urls().items():
                with self.subTest(lang=lang, key=key):
                    target = urls[-1] if lang == "da" else urls[0]
                    matches = [p for p in pages if p["url"] == target]
                    self.assertEqual(1, len(matches))
                    page = matches[0]
                    self.assertEqual(words[key + "_Title"], page["title"])
                    self.assertEqual(words[key + "_Line"], page["text"])
                    self.assertTrue(page["site"])
                    self.assertEqual(lang == "da" and len(urls) == 1, page["site"].endswith(", " + words["InEnglish"]))
                    if lang == "da" and len(urls) == 2:
                        self.assertEqual("Bolius", page["site"])

    def test_species_fold_and_read_more_are_the_webs_words(self):
        for folder, file in [("values", "PlantDetail.resx"), ("values-da", "PlantDetail.da.resx")]:
            web = resources(WEB / file)
            app = {s.attrib["name"]: s.text for s in ET.parse(RES / folder / "plant_group_guide.xml").iter("string")}
            self.assertEqual(web["AboutSpecies"], app["group_guide_species"])
            self.assertEqual(web["ReadMore"], app["group_guide_read_more"])
