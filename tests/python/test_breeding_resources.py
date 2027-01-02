"""The cross comparison's phrase provider must never fall back to 'Not specified'."""
import re
import unittest
import xml.etree.ElementTree as ET
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
APP = ROOT / "android/app/src/main"
WEB = ROOT / "src/Stikling.Web/Resources"


def strings(path):
    return {entry.attrib["name"]: entry.text or "" for entry in ET.parse(path).findall("string")}


def web_strings(file, lang):
    return {entry.attrib["name"]: entry.findtext("value") for entry in ET.parse(WEB / (file + lang + ".resx")).findall("data")}


class BreedingResources(unittest.TestCase):
    def setUp(self):
        kotlin = (APP / "kotlin/app/stikling/crosses/BreedingText.kt").read_text(encoding="utf-8")
        self.ids = dict(re.findall(r'"(\w+)" to R\.string\.(\w+)', kotlin))

    def test_every_cross_comparison_phrase_is_present_in_both_languages(self):
        keys = set("""AgeStartedToday AgeDay CompareLeafLine VerdictRatingOf PairTook
            PhraseHeight PhraseWidth PhraseRootLength PhraseOwn AmountGrams AmountAbout""".split())
        for base in ["PairCrosses", "PairPods", "PhraseLeaves", "AmountSeeds"]:
            keys.update(base + suffix for suffix in ["_One", "_Other"])
        for prefix, cases in {
            "Count": "Sown CameUp Alive Kept Passed", "Verdict": "Kept Passed Undecided",
            "Stage": "Started Rooting Rooted Done Failed Sown Germinating Sprouted",
            "Status": "Active Died GivenAway Sold LivesWith NotYours PottedWithOther",
            "Variegation": "Reverted Low Medium High AllWhite",
        }.items():
            keys.update(prefix + token for token in cases.split())
        for folder in ["values", "values-da"]:
            actual = strings(APP / "res" / folder / "r7_crosses.xml")
            self.assertEqual([], sorted(k for k in keys if not actual.get(self.ids.get(k))))

    def test_the_form_hints_and_two_missing_comparison_labels_are_the_webs_text(self):
        forms = """CompareLeafLine WorkingNameHint WorkingNamePlaceholder NotePlaceholder LotNameHint
            LotCrossHint LotSourcePlaceholder LotUsedUpHint PollenGenusHint PollenGenus PollenCollectedOn
            PollenAmountPlaceholder PollenUsedUpHint MakeLotHint TypedNamePlaceholder OutcomeNotKnown""".split()
        for folder, lang in [("values", ""), ("values-da", ".da")]:
            actual = strings(APP / "res" / folder / "r7_crosses.xml")
            for file, keys in [("Crosses", forms), ("Labels", ["AgeStartedToday"])]:
                reference = web_strings(file, lang)
                for key in keys:
                    with self.subTest(folder=folder, key=key):
                        self.assertIn(key, self.ids)
                        self.assertEqual(reference[key], actual[self.ids[key]].replace("\\'", "'").replace('\\"', '"'))
