"""The nine offline guide targets and the words on their Android links must still exist in both languages."""
import json
import unittest
import xml.etree.ElementTree as ET
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
LINKS = {
    # Android string suffix: web resource key, guide id
    "aroids": ("LinkAroids", "aroids"),
    "begonias": ("LinkBegonias", "begonias"),
    "bromeliads": ("LinkBrom", "bromeliads"),
    "succulents": ("LinkSucc", "cacti-and-succulents"),
    "carnivorous": ("LinkCarniv", "carnivorous-plants"),
    "ferns": ("LinkFerns", "ferns"),
    "hoyas": ("LinkHoyas", "hoyas"),
    "orchids": ("LinkOrchids", "orchids"),
    "prayer": ("LinkPrayer", "prayer-plants"),
}


def web(name, lang):
    path = ROOT / "src/Stikling.Web/Resources" / (name + (".da" if lang == "da" else "") + ".resx")
    return {d.get("name"): d.findtext("value") for d in ET.parse(path).iter("data")}


class AndroidPlantGroupGuides(unittest.TestCase):
    def test_links_match_the_web_and_open_real_guides_in_each_language(self):
        for lang, values in (("en", "values"), ("da", "values-da")):
            path = ROOT / "android/app/src/main/res" / values / "plant_group_guide.xml"
            android = {s.get("name"): s.text for s in ET.parse(path).iter("string")}
            words = web("Guides", lang)
            with (ROOT / f"tools/app-text/generated/guides.{lang}.json").open() as f:
                guides = [g for group in json.load(f)["groups"] for g in group["guides"]]
            for key, (resource, guide_id) in LINKS.items():
                with self.subTest(lang=lang, guide=guide_id):
                    self.assertEqual(android["group_guide_" + key], words[resource])
                    actual = [g for g in guides if g["id"] == guide_id]
                    self.assertEqual(len(actual), 1)
                    self.assertTrue(actual[0]["title"] and actual[0]["blocks"])
            detail = web("PlantDetail", lang)
            self.assertEqual(android["group_guide_species"], detail["AboutSpecies"])
            self.assertEqual(android["group_guide_read_more"], detail["ReadMore"])
            self.assertEqual(android["group_guide_fact"], web("Dictionary", lang)["FactGuide"])
            self.assertEqual(android["group_guide_back_to"], words["BackTo"].replace("{0}", "%1$s"))
