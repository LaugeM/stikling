"""The plant profile uses the same family, range and expansion wording as PlantDetail."""
import unittest
import xml.etree.ElementTree as ET
from pathlib import Path


ROOT = Path(__file__).resolve().parents[2]


class PlantOriginTextTest(unittest.TestCase):
    def assert_profile_words(self, folder, locale):
        web = ET.parse(ROOT / "src/Stikling.Web/Resources" / f"PlantDetail{locale}.resx")
        source = {row.get("name"): row.findtext("value") for row in web.iter("data")}
        app = ET.parse(ROOT / "android/app/src/main/res" / folder / "plant_species_origin.xml")
        for key, name in (("heading", "AboutSpecies"), ("family", "BotanicalFamily"), ("areas", "NativeTo")):
            with self.subTest(word=key):
                self.assertEqual(source[name], app.findtext(f"string[@name='plant_species_origin_{key}']"))
        for quantity in ("one", "other"):
            with self.subTest(quantity=quantity):
                self.assertEqual(source["NativeMore_" + quantity.title()].replace("{0}", "%1$s"),
                                 app.findtext(f"plurals[@name='plant_species_origin_more']/item[@quantity='{quantity}']"))

    def test_danish_matches_plant_detail(self):
        self.assert_profile_words("values-da", ".da")

    def test_english_matches_plant_detail(self):
        self.assert_profile_words("values", "")


if __name__ == "__main__":
    unittest.main()
