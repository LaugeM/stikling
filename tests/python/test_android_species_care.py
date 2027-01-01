"""Both languages and the generated asset must stay in step with the web's curated care book."""
import json
from pathlib import Path
import re
import unittest
from urllib.parse import urlparse
import xml.etree.ElementTree as ET

ROOT = Path(__file__).resolve().parents[2]
APP = ROOT / "android/app"
DATA = ROOT / "src/Stikling.Web/wwwroot/data/plant-care.json"
SOURCES = {
    ("Web", "PlantDetail"): ["Pets"],
    ("Web", "PlantEdit"): ["LikesSuggestionAvailable"],
    ("Web", "Plants"): ["CareOfferFrom", "CareOfferUse"],
    ("Core", "Plants"): ("PetsBoth PetsNeither PetsCatsOnly PetsDogsOnly PetsCats PetsNotCats "
                         "PetsDogs PetsNotDogs PetsUnknown PeopleToxic PeopleNotToxic").split(),
    ("Web", "Labels"): ("UsuallyLikes LightLow LightMedium LightBrightIndirect LightDirectSun WaterDryOut "
                        "WaterDryPartly WaterEvenlyMoist HumidityLow HumidityMedium HumidityHigh SeasonRestsInWinter "
                        "SeasonRestsInSummer SeasonGrowsAllYear RestCooler RestDrier RestCoolerAndDrier RestDiesBack").split(),
}


def android_name(key):
    renamed = {"CareOfferFrom": "from", "CareOfferUse": "use", "UsuallyLikes": "likes",
               "LikesSuggestionAvailable": "suggestion_available"}
    return "species_care_" + renamed.get(key, re.sub(r"(?<!^)(?=[A-Z])", "_", key).lower())


class SpeciesCareAssets(unittest.TestCase):
    def labels(self, locale, res_dir):
        expected = {}
        for (project, book), keys in SOURCES.items():
            source = ET.parse(ROOT / f"src/Stikling.{project}/Resources/{book}{locale}.resx")
            for key in keys:
                value = source.find(f"data[@name='{key}']/value").text
                expected[android_name(key)] = value.replace("{0}", "%1$s")
        strings = ET.parse(APP / f"src/main/res/{res_dir}/species_care.xml")
        self.assertEqual(expected, {row.attrib["name"]: row.text.replace("\\'", "'") for row in strings.getroot()})

    def test_exact_english_web_words(self):
        self.labels("", "values")

    def test_exact_danish_web_words(self):
        self.labels(".da", "values-da")

    def test_bundled_book_is_the_web_file_not_a_phone_copy(self):
        self.assertFalse((APP / "src/main/assets/plant-care.json").exists())
        self.assertRegex((APP / "build.gradle.kts").read_text(), r'names\.from\(listOf\([^)]*"plant-care"')
        care = json.loads(DATA.read_text())
        self.assertGreater(len(care["plants"]), 0)
        hosts = {source["host"] for source in care["sources"]}
        for plant in care["plants"]:
            for key in ("petsFrom", "peopleFrom", "careFrom"):
                if key in plant:
                    link = urlparse(plant[key])
                    self.assertEqual(link.scheme, "https")
                    self.assertIn(link.hostname, hosts)

    def test_closed_likes_summary_reads_same_offer_and_keeps_filled_summary(self):
        kotlin = APP / "src/main/kotlin/app/stikling"
        more = (kotlin / "plantform/PlantFormMore.kt").read_text()
        text = (kotlin / "plantform/PlantFormText.kt").read_text()
        offer = (kotlin / "plantcare/SpeciesCareUi.kt").read_text()
        parts = (kotlin / "plantform/PlantFormParts.kt").read_text()
        self.assertIn("val hasCareOffer = careBook.find(ui.draft)?.fills(ui.draft)?.isNotEmpty() == true", more)
        self.assertIn("ui.text.summary(it, ui.draft, ui, hasCareOffer)", more)
        self.assertIn("Inside(it, ui, careBook, lightOffer)", more)
        self.assertIn("Fold.Likes -> Likes(ui, careBook)", more)
        self.assertIn("FormCareOffer(ui, careBook)", more)
        self.assertIn("val offered = care.fills(ui.draft)", offer)
        self.assertIn('Fold.Likes -> likes(draft).ifEmpty { if (hasCareOffer) text(R.string.species_care_suggestion_available) else "" }', text)
        self.assertIn("if (!open && summary.isNotEmpty()) Text(summary", parts)
        book = json.loads(DATA.read_text())
        trial = next(plant for plant in book["plants"] if plant["name"] == "Epipremnum aureum")
        self.assertEqual(["BrightIndirect", "DryOut", "High"], [trial.get(key) for key in ("light", "water", "humidity")])
        self.assertFalse(any(plant["name"].startswith("Testus") for plant in book["plants"]))
