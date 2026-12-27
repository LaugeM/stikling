import json
from pathlib import Path
import runpy
import unittest


class FirstRootTests(unittest.TestCase):
    tools = Path(__file__).resolve().parents[2] / "tools/plant-names"
    generator = runpy.run_path(str(tools / "first-roots.py"))

    def test_bundle_matches_the_cited_rows(self):
        lines = (self.tools / "first-roots.txt").read_text(encoding="utf-8").splitlines()
        actual = self.generator["OUTPUT"].read_text(encoding="utf-8")
        self.assertEqual(self.generator["build"](lines), actual)
        rows = json.loads(actual)
        self.assertEqual({
            ("Epipremnum", "aureum", "Water", 7, 14),
            ("Monstera", "deliciosa", "Water", 14, 21),
            ("Tradescantia", "zebrina", "Water", 7, 14),
            ("Tradescantia", "zebrina", "Soil", 7, 14),
            ("Schlumbergera", "× buckleyi", "Perlite", 42, 56),
            ("Schlumbergera", "truncata", "Perlite", 42, 56),
        }, {(r["genus"], r["species"], r["medium"], r["earliest"], r["latest"]) for r in rows})

    def test_bad_rows_do_not_reach_the_app(self):
        row = "Monstera|deliciosa|Water|14|21|Source|https://example.org"
        for rows in ([row, row], [row.replace("https", "http")], [row.replace("14", "28")],
                     [row.replace("deliciosa", "")], [row.replace("Water", "Other")]):
            with self.assertRaises(ValueError):
                self.generator["build"](rows)
