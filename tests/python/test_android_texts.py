"""Tests for the Android app's string resources. Run from the repository root with: python -m unittest"""
import pathlib
import re
import unittest
import xml.etree.ElementTree as ET

ROOT = pathlib.Path(__file__).resolve().parents[2]
RES = ROOT / "android" / "app" / "src" / "main" / "res"
ALWAYS_WRONG_DA = ROOT / "docs" / "dev" / "always-wrong.da.txt"

# A placeholder like %1$s or %d. %% is handled separately before this is used.
PLACEHOLDER = re.compile(r"%(?:\d+\$)?[-+ 0,#]*\d*(?:\.\d+)?[sdf]")

ANDROID_ESCAPES = {
    "n": "\n",
    "t": "\t",
    "'": "'",
    '"': '"',
    "\\": "\\",
}

FORBIDDEN_SIGNS = {
    "–": "en dash",
    "—": "em dash",
    "→": "right arrow",
}


def load_folder(folder):
    """Read every <string> and <plurals> from all XML files in a folder.

    Returns a list of (name, kind, element, file_name) tuples, where kind is
    "string" or "plurals". Non-translatable strings are marked with kind
    "string-untranslated".
    """
    entries = []
    for path in sorted(folder.glob("*.xml")):
        for element in ET.parse(path).getroot():
            if element.tag == "string":
                kind = "string-untranslated" if element.get("translatable") == "false" else "string"
                entries.append((element.get("name"), kind, element, path.name))
            elif element.tag == "plurals":
                entries.append((element.get("name"), "plurals", element, path.name))
    return entries


def text_of(element):
    """The full text of an element, including any text inside child tags."""
    return "".join(element.itertext())


def plural_texts(element):
    """A dict of quantity to text for a <plurals> element."""
    return {item.get("quantity"): text_of(item) for item in element}


def placeholders(text):
    """The sorted list of placeholders in a text, ignoring %%."""
    return sorted(PLACEHOLDER.findall(text.replace("%%", "")))


def check_signs(text):
    """Return a list of forbidden signs in a text, allowing the documented exceptions."""
    stripped = text.strip()
    # A text that is only the sign itself is allowed.
    if stripped in FORBIDDEN_SIGNS:
        return []
    # An en dash between two digits, as in a range like 1–2, is allowed.
    remaining = re.sub(r"\d–\d", "", text)
    return [sign for sign in FORBIDDEN_SIGNS if sign in remaining]


def check_apostrophes(text):
    """Return True when every apostrophe is escaped or the text is in double quotes."""
    if text.startswith('"') and text.endswith('"'):
        return True
    return not re.search(r"(?<!\\)'", text)


def unescape_android(text):
    """Turn Android XML escapes like \\n and \\' into the characters the user sees."""
    return re.sub(r"\\(.)", lambda match: ANDROID_ESCAPES.get(match.group(1), match.group(1)), text)


def load_always_wrong(path):
    """Read (phrase, instead, line_number) tuples from an always-wrong list."""
    phrases = []
    for line_number, raw in enumerate(path.read_text(encoding="utf-8").splitlines(), 1):
        line = raw.strip()
        if not line or line.startswith("#"):
            continue
        parts = [part.strip() for part in line.split("|")]
        if len(parts) != 3 or not all(parts):
            raise ValueError(f"{path.name} line {line_number} should be: phrase | write instead | why")
        phrases.append((parts[0], parts[1], line_number))
    return phrases


def phrase_pattern(phrase):
    """Match a phrase as whole words, treating hyphens as part of a word, as TranslationFileTests does."""
    return re.compile(rf"(?<![\w-]){re.escape(phrase)}(?![\w-])", re.IGNORECASE)


ENGLISH = load_folder(RES / "values")
DANISH = load_folder(RES / "values-da")


def by_name(entries, kinds):
    """A dict of name to element for the given kinds. Duplicates are kept as a list."""
    result = {}
    for name, kind, element, _ in entries:
        if kind in kinds:
            result.setdefault(name, []).append(element)
    return result


EN_STRINGS = by_name(ENGLISH, {"string"})
DA_STRINGS = by_name(DANISH, {"string"})
EN_PLURALS = by_name(ENGLISH, {"plurals"})
DA_PLURALS = by_name(DANISH, {"plurals"})


class SameNames(unittest.TestCase):
    """Every name exists in both languages."""

    def test_every_name_exists_in_both_languages(self):
        en_names = set(EN_STRINGS) | set(EN_PLURALS)
        da_names = set(DA_STRINGS) | set(DA_PLURALS)
        missing_in_da = sorted(en_names - da_names)
        missing_in_en = sorted(da_names - en_names)
        problems = []
        if missing_in_da:
            problems.append(f"missing in Danish: {', '.join(missing_in_da)}")
        if missing_in_en:
            problems.append(f"missing in English: {', '.join(missing_in_en)}")
        self.assertEqual([], problems)


class NoDuplicates(unittest.TestCase):
    """No name is defined twice in the same language."""

    def test_no_name_is_defined_twice(self):
        for language, entries in (("English", ENGLISH), ("Danish", DANISH)):
            seen = {}
            duplicates = set()
            for name, kind, _, file_name in entries:
                if kind == "string-untranslated":
                    continue
                if name in seen:
                    duplicates.add(f"{name} (in {seen[name]} and {file_name})")
                else:
                    seen[name] = file_name
            self.assertEqual([], sorted(duplicates), f"{language} has duplicate names")


class SamePlaceholders(unittest.TestCase):
    """The placeholders are the same in both languages."""

    def test_strings_have_the_same_placeholders(self):
        problems = []
        for name in sorted(set(EN_STRINGS) & set(DA_STRINGS)):
            en_text = text_of(EN_STRINGS[name][0])
            da_text = text_of(DA_STRINGS[name][0])
            if placeholders(en_text) != placeholders(da_text):
                problems.append(f"{name}: English {placeholders(en_text)} vs Danish {placeholders(da_text)}")
        self.assertEqual([], problems)

    def test_plurals_have_the_same_placeholders_per_quantity(self):
        problems = []
        for name in sorted(set(EN_PLURALS) & set(DA_PLURALS)):
            en_items = plural_texts(EN_PLURALS[name][0])
            da_items = plural_texts(DA_PLURALS[name][0])
            for quantity in sorted(set(en_items) & set(da_items)):
                en_ph = placeholders(en_items[quantity])
                da_ph = placeholders(da_items[quantity])
                if en_ph != da_ph:
                    problems.append(f"{name}[{quantity}]: English {en_ph} vs Danish {da_ph}")
        self.assertEqual([], problems)


class SameQuantities(unittest.TestCase):
    """Both languages have the same quantities in each plural."""

    def test_plurals_have_the_same_quantities(self):
        problems = []
        for name in sorted(set(EN_PLURALS) & set(DA_PLURALS)):
            en_quantities = set(plural_texts(EN_PLURALS[name][0]))
            da_quantities = set(plural_texts(DA_PLURALS[name][0]))
            if en_quantities != da_quantities:
                problems.append(f"{name}: English {sorted(en_quantities)} vs Danish {sorted(da_quantities)}")
            for language, quantities in (("English", en_quantities), ("Danish", da_quantities)):
                missing = {"one", "other"} - quantities
                if missing:
                    problems.append(f"{name} ({language}): missing {sorted(missing)}")
        self.assertEqual([], problems)


class CleanTexts(unittest.TestCase):
    """No text is empty or holds a forbidden sign."""

    def test_no_text_is_empty(self):
        problems = []
        for language, entries in (("English", ENGLISH), ("Danish", DANISH)):
            for name, kind, element, _ in entries:
                if kind == "string-untranslated":
                    continue
                if kind == "string":
                    if not text_of(element).strip():
                        problems.append(f"{language}: {name}")
                else:
                    for quantity, text in plural_texts(element).items():
                        if not text.strip():
                            problems.append(f"{language}: {name}[{quantity}]")
        self.assertEqual([], problems)

    def test_no_text_has_a_forbidden_sign(self):
        problems = []
        for language, entries in (("English", ENGLISH), ("Danish", DANISH)):
            for name, kind, element, _ in entries:
                if kind == "string-untranslated":
                    continue
                if kind == "string":
                    signs = check_signs(text_of(element))
                    if signs:
                        problems.append(f"{language}: {name}: {', '.join(FORBIDDEN_SIGNS[s] for s in signs)}")
                else:
                    for quantity, text in plural_texts(element).items():
                        signs = check_signs(text)
                        if signs:
                            problems.append(
                                f"{language}: {name}[{quantity}]: {', '.join(FORBIDDEN_SIGNS[s] for s in signs)}"
                            )
        self.assertEqual([], problems)


class EscapedApostrophes(unittest.TestCase):
    """An apostrophe is escaped as \\' or written as ’, unless the text is in double quotes."""

    def test_apostrophes_are_escaped(self):
        problems = []
        for language, entries in (("English", ENGLISH), ("Danish", DANISH)):
            for name, kind, element, _ in entries:
                if kind == "string-untranslated":
                    continue
                if kind == "string":
                    if not check_apostrophes(text_of(element)):
                        problems.append(f"{language}: {name}")
                else:
                    for quantity, text in plural_texts(element).items():
                        if not check_apostrophes(text):
                            problems.append(f"{language}: {name}[{quantity}]")
        self.assertEqual([], problems)


class AlwaysWrong(unittest.TestCase):
    """No Danish Android text holds a phrase from docs/dev/always-wrong.da.txt."""

    def test_no_danish_text_has_an_always_wrong_phrase(self):
        phrases = load_always_wrong(ALWAYS_WRONG_DA)
        self.assertTrue(phrases, f"{ALWAYS_WRONG_DA.name} has no phrases")
        compiled = [(phrase, instead, phrase_pattern(phrase)) for phrase, instead, _ in phrases]
        problems = []
        for name, kind, element, file_name in DANISH:
            if kind == "string-untranslated":
                continue
            items = [(name, text_of(element))] if kind == "string" else [
                (f"{name}[{quantity}]", text) for quantity, text in plural_texts(element).items()
            ]
            for label, raw in items:
                text = unescape_android(raw)
                for phrase, instead, pattern in compiled:
                    if pattern.search(text):
                        problems.append(f'{file_name} {label}: "{phrase}", write "{instead}"')
        self.assertEqual([], problems)

    def test_phrase_matches_whole_phrases_only(self):
        pattern = phrase_pattern("et plante")
        self.assertIsNotNone(pattern.search("Du har et plante her"))
        self.assertIsNotNone(pattern.search("Et plante."))
        self.assertIsNotNone(pattern.search(unescape_android(r"Linje 1\net plante")))
        self.assertIsNone(pattern.search("Et plantenavn"))
        self.assertIsNone(pattern.search("Det plantebord"))
        self.assertIsNone(pattern.search("Et plante-navn"))
        self.assertIsNone(pattern.search("Sæt plante"))
        self.assertIsNotNone(phrase_pattern("en billede").search("Så kom en billede på"))


if __name__ == "__main__":
    unittest.main()
