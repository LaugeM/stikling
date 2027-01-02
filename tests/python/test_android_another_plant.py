"""Cross-client source contracts for the two new-form entry points (no app execution)."""
from pathlib import Path
import re
import unittest
import xml.etree.ElementTree as ET


ROOT = Path(__file__).resolve().parents[2]
WEB = ROOT / "src/Stikling.Web"
PHONE = ROOT / "android/app/src/main"
CORE = ROOT / "android/core/src/commonMain/kotlin/app/stikling/core/plantform"
PAIRS = [
    ("PlantDetail", "CopyHintLink", "more_like_plant"),
    ("PlantDetail", "CopyHintShort", "more_like_plant_hint"),
    ("PlantEdit", "SameDateAs", "more_like_same_date"),
    ("AddPhotos", "NewPlant", "more_photos_new_plant"),
    ("AddPhotos", "NewPropagation", "more_photos_new_batch"),
]


class AnotherPlantCrossClientTest(unittest.TestCase):
    def test_exact_duplicate_allowlist_matches_the_current_csharp_implementation(self):
        web = (ROOT / "src/Stikling.Core/Models/Plant.cs").read_text(encoding="utf-8")
        body = web.partition("public Plant Duplicate() => new()")[2].partition("};")[0]
        self.assertIn("ParentIsGuess", body)
        fields = re.findall(r"^\s*([A-Z][A-Za-z0-9]+)\s*=", body, flags=re.MULTILINE)
        source = (CORE / "AnotherPlant.kt").read_text(encoding="utf-8").partition("private val duplicateFields = setOf(")[2].partition(")")[0]
        actual = re.findall(r'"([A-Za-z]+)"', source)
        self.assertEqual(len(actual), len(set(actual)))
        self.assertEqual({name[:1].lower() + name[1:] for name in fields}, set(actual))
        self.assertTrue({"id", "nickname", "notes", "count", "coverPhotoId", "favourite"}.isdisjoint(actual))

    def test_name_hints_ignore_inbox_but_not_copy_or_parent_in_both_clients(self):
        web = (WEB / "Pages/PlantEdit.razor").read_text(encoding="utf-8")
        phone = (PHONE / "kotlin/app/stikling/plantform/PlantFormFields.kt").read_text(encoding="utf-8")
        for hint in ("DiedBefore", "WouldNotGetAgain", "SameName"):
            self.assertIn(f"IsNew && CopyOfId is null && ParentId is null && PlantMatches.{hint}", web)
        self.assertIn("if (draft.isNew && !ui.isYoung && draft.copyOf == null) Others(ui)", phone)
        self.assertNotRegex(phone, r"fromInbox[^\n]*Others\(ui\)")

    def test_copy_canonicalizes_only_the_nullable_tolerant_choices_from_web_duplicate(self):
        web = (ROOT / "src/Stikling.Core/Models/Plant.cs").read_text(encoding="utf-8")
        duplicate = web.partition("public Plant Duplicate() => new()")[2].partition("};")[0]
        nullable_tolerant = re.findall(
            r"\[JsonConverter\(typeof\(TolerantNullableEnumConverter<[^>]+>\)\)\]\s+public \w+\? (\w+)",
            web,
        )
        expected = {p[:1].lower() + p[1:] for p in nullable_tolerant if f"{p} = {p}" in duplicate}
        self.assertEqual({"nameQualifier", "raisedAs", "waterType"}, expected)
        phone = (CORE / "AnotherPlant.kt").read_text(encoding="utf-8")
        found = re.findall(r'"(\w+)" to JsonPrimitive\(row\.tolerant\("(\w+)", \w+\.entries\)\?\.name\)', phone)
        self.assertEqual({(field, field) for field in expected}, set(found))
        self.assertIn("values.filterKeys { it in duplicateFields } + tolerantChoices", phone)

    def test_all_new_strings_match_live_web_in_both_languages(self):
        for suffix, folder in (("", "values"), (".da", "values-da")):
            phone = ET.parse(PHONE / "res" / folder / "another_plant.xml").getroot()
            self.assertEqual(len(PAIRS), len(phone))
            for table, key, local in PAIRS:
                with self.subTest(key=key, language=folder):
                    web = ET.parse(WEB / "Resources" / f"{table}{suffix}.resx")
                    expected = web.findtext(f"data[@name='{key}']/value").replace("{0}", "%1$s").replace("{1}", "%2$s")
                    self.assertEqual(expected, phone.findtext(f"string[@name='{local}']"))
