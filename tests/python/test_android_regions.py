"""The areas plants grow wild in have the same names in the Android app as in the web app."""
import unittest
import xml.etree.ElementTree as ET
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]


def web(name):
    tree = ET.parse(ROOT / "src/Stikling.Web/Resources" / name)
    return {data.get("name"): data.findtext("value") for data in tree.iter("data")}


def android(folder):
    tree = ET.parse(ROOT / "android/app/src/main/res" / folder / "dictionary_regions.xml")
    items = [item.text.replace("\\'", "'") for item in tree.iter("item")]
    return dict(item.split(" ", 1) for item in items), len(items)


class AndroidRegionsTest(unittest.TestCase):
    def test_the_names_are_the_same(self):
        for folder, resource in (("values", "Regions.resx"), ("values-da", "Regions.da.resx")):
            with self.subTest(folder):
                names, count = android(folder)
                self.assertEqual(count, len(names), "a code is there twice")
                self.assertEqual(web(resource), names)


if __name__ == "__main__":
    unittest.main()
