"""Tests for the golden vector files shared by the C# and Kotlin tests. Run from the repository root with: python -m unittest"""
import json
import os
import pathlib
import re
import unittest

ROOT = pathlib.Path(__file__).resolve().parents[2]
GOLDEN = ROOT / "tests" / "golden-vectors"
CS_DIR = ROOT / "tests" / "Stikling.Core.Tests" / "GoldenVectors"
ANDROID = ROOT / "android"


def golden_files():
    """The JSON files in tests/golden-vectors, listed when the tests run."""
    return sorted(GOLDEN.glob("*.json"))


def kotlin_test_texts():
    """The text of every Kotlin file under android/ in a folder that ends in Test or is test."""
    texts = []
    for dirpath, dirnames, filenames in os.walk(ANDROID):
        dirnames[:] = [d for d in dirnames if d not in ("build", ".gradle")]
        folders = pathlib.Path(dirpath).relative_to(ANDROID).parts
        if any(name.endswith("Test") or name == "test" for name in folders):
            for filename in filenames:
                if filename.endswith(".kt"):
                    texts.append((pathlib.Path(dirpath) / filename).read_text(encoding="utf-8"))
    return texts


def quoted(text, name):
    """Whether the name stands between double quotes in the text."""
    return re.search(rf'"{re.escape(name)}"', text) is not None


class GoldenVectors(unittest.TestCase):
    def test_every_file_is_written_by_a_csharp_test(self):
        cs = "\n".join(f.read_text(encoding="utf-8") for f in CS_DIR.glob("*.cs"))
        wrong = [f.name for f in golden_files() if f.name not in cs]
        self.assertEqual([], wrong, f"No C# test writes: {wrong}")

    def test_every_file_is_read_by_a_kotlin_test(self):
        kt = "\n".join(kotlin_test_texts())
        wrong = [
            f.name
            for f in golden_files()
            if not quoted(kt, f.stem) and not quoted(kt, f.name)
        ]
        self.assertEqual([], wrong, f"No Kotlin test reads: {wrong}")

    def test_every_file_is_valid_json_with_at_least_one_case(self):
        wrong = []
        for f in golden_files():
            try:
                data = json.loads(f.read_text(encoding="utf-8"))
            except json.JSONDecodeError as e:
                wrong.append(f"{f.name}: {e}")
                continue
            cases = data.get("cases") if isinstance(data, dict) else None
            if not isinstance(cases, list) or not cases:
                wrong.append(f"{f.name}: no cases")
        self.assertEqual([], wrong, f"Invalid JSON or no cases: {wrong}")

    def test_every_file_is_named_in_the_readme(self):
        readme = (GOLDEN / "README.md").read_text(encoding="utf-8")
        wrong = [f.name for f in golden_files() if f.name not in readme]
        self.assertEqual([], wrong, f"Not named in README.md: {wrong}")

    def test_no_two_cases_in_a_file_have_the_same_name(self):
        wrong = []
        for f in golden_files():
            try:
                data = json.loads(f.read_text(encoding="utf-8"))
            except json.JSONDecodeError:
                continue
            cases = data.get("cases", []) if isinstance(data, dict) else []
            names = [
                case["name"]
                for case in cases
                if isinstance(case, dict) and "name" in case
            ]
            seen = set()
            dupes = set()
            for name in names:
                if name in seen:
                    dupes.add(name)
                seen.add(name)
            if dupes:
                wrong.append(f"{f.name}: {sorted(dupes)}")
        self.assertEqual([], wrong, f"Duplicate case names: {wrong}")


if __name__ == "__main__":
    unittest.main()
