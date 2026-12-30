"""Checks that the Android app's guides and Help answers only name what is in the app."""

import html
import json
import re
import unittest
import xml.etree.ElementTree as ET
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
GENERATED = ROOT / "tools/app-text/generated"
RES = ROOT / "android/app/src/main/res"
PLACEHOLDER = re.compile(r"%(?:\d+\$)?[sd]|\{\d\}")

# Bold words that aren't a name on a button, a heading or a page.
NOT_LABELS = {
    "en": {"Behind the sofa", "Monstera deliciosa", "cf.", "aff.", "sp.", "by Sam"},
    "da": {"Bag sofaen", "Monstera deliciosa", "cf.", "aff.", "sp.", "af Sam", "indkøbslisten", "behandlingsopskriften"},
}


def plain(text: str) -> str:
    return text.replace("’", "'").replace("\u00a0", " ").strip(" .:·").casefold()


def app_labels(language: str) -> tuple[set[str], list[re.Pattern[str]]]:
    """Every text in the app, and a pattern for each that has something filled in."""
    whole, filled = set(), []
    for path in sorted((RES / ("values" if language == "en" else f"values-{language}")).glob("*.xml")):
        for element in ET.parse(path).getroot().iter():
            if element.tag not in ("string", "item"):
                continue
            text = "".join(element.itertext()).replace("\\'", "'").replace('\\"', '"').strip().strip('"')
            # What follows the label, like a unit in brackets, a count or a name, isn't part of what people look for.
            tail = PLACEHOLDER.split(text)
            for label in {text, re.sub(r"\s*\([^()]*\)$", "", text), re.sub(r"\s*[:·]?\s*$", "", tail[0]) if len(tail) == 2 else text}:
                if not PLACEHOLDER.search(label):
                    whole.add(plain(label))
                elif re.search(r"\w{3}", PLACEHOLDER.sub("", label)):
                    filled.append(re.compile(".+".join(re.escape(plain(part)) for part in PLACEHOLDER.split(label))))
    return whole, filled


def texts(value):
    if isinstance(value, dict):
        for item in value.values():
            yield from texts(item)
    elif isinstance(value, list):
        for item in value:
            yield from texts(item)
    elif isinstance(value, str):
        yield value


class AppTextTests(unittest.TestCase):
    def test_help_only_names_what_the_app_has(self) -> None:
        for language in ("en", "da"):
            whole, filled = app_labels(language)
            topics = json.loads((GENERATED / f"help.{language}.json").read_text(encoding="utf-8"))["topics"]
            missing = [
                f"{entry['id']}: {bold}"
                for topic in topics for group in topic["groups"] for entry in group["entries"]
                for paragraph in entry["answer"] for bold in re.findall(r"<b>(.*?)</b>", paragraph)
                if html.unescape(bold) not in NOT_LABELS[language]
                and (label := plain(html.unescape(bold))) not in whole
                and not any(pattern.fullmatch(label) for pattern in filled)
            ]
            self.assertEqual([], missing, f"Help in the app ({language}) names something the app doesn't call that. "
                             "Correct it in tools/app-text/decisions/help.json, see tools/app-text/README.md.")

    def test_help_does_not_promise_the_webs_read_only_copy_after_removal(self) -> None:
        # AppSync.choose will not open a former membership. Leaving hides the local copy, not a device wipe.
        for language, unavailable, erased in (
            ("en", "stays on this device to look at", "goes from this phone"),
            ("da", "du kan stadig se den", "forsvinder den fra denne telefon"),
        ):
            with self.subTest(language=language):
                topics = json.loads((GENERATED / f"help.{language}.json").read_text(encoding="utf-8"))["topics"]
                answer = next(e["answer"] for t in topics for g in t["groups"] for e in g["entries"]
                              if e["id"] == "leave-collection")
                self.assertNotIn(unavailable, " ".join(answer))
                self.assertNotIn(erased, " ".join(answer))

    def test_both_languages_have_the_same_shape(self) -> None:
        def shape(value, key=""):
            if isinstance(value, dict):
                return {k: shape(v, k) for k, v in value.items()}
            if isinstance(value, list):
                return [shape(v, key) for v in value]
            return value if key in ("id", "page", "month", "file", "guides", "related") else type(value).__name__

        for name in ("guides", "help", "whats-new"):
            english, danish = (json.loads((GENERATED / f"{name}.{language}.json").read_text(encoding="utf-8"))
                               for language in ("en", "da"))
            self.assertEqual(shape(english), shape(danish), name)

    def test_nothing_is_empty(self) -> None:
        for path in GENERATED.glob("*.json"):
            self.assertNotIn("", [text.strip() for text in texts(json.loads(path.read_text(encoding="utf-8")))], path.name)


if __name__ == "__main__":
    unittest.main()
