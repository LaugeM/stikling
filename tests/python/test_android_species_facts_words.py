"""The two native plant-facts cards use the exact text/attribution of the live web contract."""
import re
import unittest
import xml.etree.ElementTree as ET
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]


class SpeciesFactsWords(unittest.TestCase):
    def compare_words(self, locale, folder):
        web = ROOT / "src/Stikling.Web"
        sheet = (web / "Components/SpeciesFactsSheet.razor").read_text(encoding="utf-8")
        link = (web / "Components/SpeciesFactsLink.razor").read_text(encoding="utf-8")
        # Read the screen's actual Common keys. The new-window hint is platform specific.
        wanted = set(re.findall(r"Strings\.Common\.(Facts\w+|AboutGenus|AboutSpecies)", sheet + link))
        original = {el.get("name"): el.findtext("value") for el in
                    ET.parse(web / "Resources" / ("Common" + locale + ".resx")).iter("data")}
        expected = {"species_facts_" + re.sub(r"(?<!^)(?=[A-Z])", "_", k.removeprefix("Facts")).lower():
                    original[k].replace("{0}", "%1$s") for k in wanted}
        translated = {el.get("name"): el.text.replace("\\'", "'") for el in
                      ET.parse(ROOT / "android/app/src/main/res" / folder / "species_facts.xml").iter("string")}
        self.assertEqual(expected, translated)
        self.assertIn("CC BY-SA 4.0", translated["species_facts_wikipedia_credit"])
        self.assertIn("CC BY 4.0", translated["species_facts_trefle_credit"])

    def test_english(self):
        self.compare_words("", "values")

    def test_danish(self):
        self.compare_words(".da", "values-da")
