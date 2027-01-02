"""Static guardrails for the Android app, checked as text so they stay fast. Run from the repository root with: python -m unittest"""
import functools
import os
import pathlib
import re
import unittest

ROOT = pathlib.Path(__file__).resolve().parents[2]
ANDROID = ROOT / "android"
APP_MAIN = ANDROID / "app" / "src" / "main" / "kotlin"
APP_TEST = ANDROID / "app" / "src" / "test"
CORE_MAIN = ANDROID / "core" / "src" / "commonMain" / "kotlin"
GOLDEN = ROOT / "tests" / "golden-vectors"

# The unkeyed viewModel(...) calls that exist on HEAD, as file: count, counted by
# unkeyed_viewmodel_lines. None exist now. A check fails when a file's count grows
# beyond its allowlisted count, so any new unkeyed call, here or elsewhere, fails the test.
UNKEYED_VIEWMODELS = {}

# The Thread.sleep(...) calls that exist on HEAD in android/app/src/test, as
# file: count, counted by thread_sleep_count on text with comments and strings stripped.
THREAD_SLEEPS = {
    "android/app/src/test/kotlin/app/stikling/AppUpdatedTest.kt": 2,
    "android/app/src/test/kotlin/app/stikling/NotificationSettingsChangesTest.kt": 1,
    "android/app/src/test/kotlin/app/stikling/SyncWorkTest.kt": 1,
    "android/app/src/test/kotlin/app/stikling/orders/OrdersViewModelTest.kt": 2,
    "android/app/src/test/kotlin/app/stikling/photos/PhotoRoundsTest.kt": 2,
    "android/app/src/test/kotlin/app/stikling/pots/PotsViewModelTest.kt": 1,
    "android/app/src/test/kotlin/app/stikling/propagations/PropagationActionsTest.kt": 3,
    "android/app/src/test/kotlin/app/stikling/rooms/PlaceWriterTest.kt": 1,
    "android/app/src/test/kotlin/app/stikling/round/OnePlantViewModelTest.kt": 1,
    "android/app/src/test/kotlin/app/stikling/round/RoundViewModelTest.kt": 1,
    "android/app/src/test/kotlin/app/stikling/today/TodayViewModelTest.kt": 5,
    "android/app/src/test/kotlin/app/stikling/transfer/PhoneTransferTest.kt": 3,
}

# The case-sensitive .data["..."] reads of the stamp fields outside storage/ that exist on
# HEAD, as file: count, counted by raw_field_reads.
RAW_FIELD_READS = {
    "android/core/src/commonMain/kotlin/app/stikling/core/plantform/FullPlantFormWrites.kt": 2,
    "android/core/src/commonMain/kotlin/app/stikling/core/plantform/PottedTogetherWrites.kt": 1,
    "android/core/src/commonMain/kotlin/app/stikling/core/sync/DeletedMedia.kt": 1,
    "android/core/src/commonMain/kotlin/app/stikling/core/tidy/RecentlyRemoved.kt": 1,
}

STAMP_FIELDS = {"deletedAt", "DeletedAt", "updatedAt", "UpdatedAt", "subjectId", "SubjectId"}
PARALLEL_KEYS = ("org.gradle.parallel", "maxParallelForks")

# Structural patterns, matched on text with comments and string contents stripped.
RAW_FIELD_READ = re.compile(r'\.data\s*\[\s*"([^"]*)"\s*\]')
ASSUMED_SKIP = re.compile(r"assumeTrue\s*\(|Assume\.")
THREAD_SLEEP = re.compile(r"Thread\.sleep\s*\(")
VIEWMODEL_NAME = re.compile(r"\bviewModel\b")
WHITESPACE = " \t\n\r"


def kotlin_files(folder):
    """Every .kt file under folder, skipping build output."""
    files = []
    for dirpath, dirnames, filenames in os.walk(folder):
        dirnames[:] = [d for d in dirnames if d not in ("build", ".gradle")]
        for filename in filenames:
            if filename.endswith(".kt"):
                files.append(pathlib.Path(dirpath) / filename)
    return sorted(files)


def kotlin_test_files():
    """Kotlin files under android/ in a folder that ends in Test or is test, as in test_golden_vectors.py."""
    files = []
    for dirpath, dirnames, filenames in os.walk(ANDROID):
        dirnames[:] = [d for d in dirnames if d not in ("build", ".gradle")]
        folders = pathlib.Path(dirpath).relative_to(ANDROID).parts
        if any(name.endswith("Test") or name == "test" for name in folders):
            for filename in filenames:
                if filename.endswith(".kt"):
                    files.append(pathlib.Path(dirpath) / filename)
    return sorted(files)


def relative(path):
    return path.relative_to(ROOT).as_posix()


def blanked(text, keep_strings=False):
    """The text with comments blanked out, and the insides of string and char literals
    blanked out too, unless keep_strings is true.

    Positions and line breaks are kept, so what is found in the result lines up with the
    original, and brackets or patterns inside a comment or a string do not count.
    keep_strings keeps the literal text itself, for checks where a string is the thing
    being looked for; comments are always blanked.
    """

    def emit(ch):
        if keep_strings:
            return ch
        return "\n" if ch == "\n" else " "

    out = []
    i = 0
    state = None
    n = len(text)
    while i < n:
        c = text[i]
        nxt = text[i + 1] if i + 1 < n else ""
        if state is None:
            if c == "/" and nxt == "/":
                state = "line"
                out.append("  ")
                i += 2
                continue
            if c == "/" and nxt == "*":
                state = "block"
                out.append("  ")
                i += 2
                continue
            if text[i:i + 3] == '"""':
                state = "raw"
                out.append('"""')
                i += 3
                continue
            if c == '"':
                state = "string"
                out.append(c)
                i += 1
                continue
            if c == "'":
                state = "char"
                out.append(c)
                i += 1
                continue
            out.append(c)
            i += 1
            continue
        if state == "line":
            if c == "\n":
                state = None
                out.append(c)
            else:
                out.append(" ")
            i += 1
            continue
        if state == "block":
            if c == "*" and nxt == "/":
                state = None
                out.append("  ")
                i += 2
                continue
            out.append("\n" if c == "\n" else " ")
            i += 1
            continue
        if state == "raw":
            if text[i:i + 3] == '"""':
                state = None
                out.append('"""')
                i += 3
                continue
            out.append(emit(c))
            i += 1
            continue
        quote = '"' if state == "string" else "'"
        if c == "\\":
            out.append(emit(c) + (emit(nxt) if nxt else ""))
            i += 2 if nxt else 1
            continue
        if c == quote:
            state = None
            out.append(c)
            i += 1
            continue
        out.append(emit(c))
        i += 1
    return "".join(out)


def skip_whitespace(code, i):
    while i < len(code) and code[i] in WHITESPACE:
        i += 1
    return i


def viewmodel_arg_spans(code):
    """Yield (start, args) for each viewModel(...) call in blanked code.

    The name needs word boundaries on both sides, so previewModel() and viewModelScope are
    not calls, and generic calls like viewModel<Demo>(...) are matched. Whitespace before
    the type arguments and the opening bracket is allowed.
    """
    for match in VIEWMODEL_NAME.finditer(code):
        i = skip_whitespace(code, match.end())
        if i < len(code) and code[i] == "<":
            depth = 1
            i += 1
            while i < len(code) and depth:
                if code[i] == "<":
                    depth += 1
                elif code[i] == ">":
                    depth -= 1
                i += 1
            i = skip_whitespace(code, i)
        if i >= len(code) or code[i] != "(":
            continue
        depth = 1
        end = i + 1
        while end < len(code) and depth:
            c = code[end]
            if c in "([{":
                depth += 1
            elif c in ")]}":
                depth -= 1
            end += 1
        yield match.start(), code[i + 1:end - 1]


def has_top_level_key(args):
    """Whether the arguments hold a key = of their own, not one inside a nested call,
    lambda or index, like factory(key = x)."""
    depth = 0
    i = 0
    n = len(args)
    while i < n:
        c = args[i]
        if c in "([{":
            depth += 1
        elif c in ")]}":
            depth -= 1
        elif (
            depth == 0
            and args.startswith("key", i)
            and (i == 0 or not (args[i - 1].isalnum() or args[i - 1] == "_"))
        ):
            j = skip_whitespace(args, i + 3)
            if j < n and args[j] == "=":
                return True
        i += 1
    return False


def unkeyed_viewmodel_lines(text):
    """The line numbers of the viewModel(...) calls whose own arguments have no key =."""
    if "viewModel" not in text:
        return []
    code = blanked(text)
    lines = []
    for start, args in viewmodel_arg_spans(code):
        if not has_top_level_key(args):
            lines.append(code.count("\n", 0, start) + 1)
    return lines


def has_assumed_skip(text):
    """Whether the code, not a comment or a string, skips with assumeTrue or Assume."""
    if "assumeTrue" not in text and "Assume." not in text:
        return False
    return ASSUMED_SKIP.search(blanked(text)) is not None


def thread_sleep_count(text):
    """The Thread.sleep(...) calls in the code, not in comments or strings."""
    if "Thread.sleep" not in text:
        return 0
    return len(THREAD_SLEEP.findall(blanked(text)))


def raw_field_reads(text):
    """The stamp field names read case-sensitively through .data["..."] in the code.

    The shape is matched on text with string contents stripped, so a comment or a string
    holding the pattern does not count, and the field name is then read from the original
    text at the same position. Whitespace before the bracket and inside it is allowed.
    """
    if ".data" not in text:
        return []
    code = blanked(text)
    found = []
    for match in RAW_FIELD_READ.finditer(code):
        name = text[match.start(1):match.end(1)]
        if name in STAMP_FIELDS:
            found.append(name)
    return found


@functools.lru_cache(maxsize=1)
def golden_vector_names():
    """The names of the golden vector files, read once rather than for every Kotlin test."""
    return tuple(sorted(path.name for path in GOLDEN.glob("*.json")))


def reads_golden_vectors(text):
    """Whether a Kotlin test references the golden vectors.

    Comments are stripped, since a comment mentioning them is not a reference, but string
    literals are kept, since a test names its vector file and the folder in strings. The
    assumeTrue check itself runs on fully stripped text, so a pattern inside a comment or
    a string never fails a test.
    """
    code = blanked(text, keep_strings=True)
    if "golden" in code.lower():
        return True
    return any(re.search(rf'"{re.escape(name)}"', code) for name in golden_vector_names())


def ci_only_parallelism_keys(text):
    """The CI-only parallelism keys set as properties, ignoring # and ! comment lines.

    A key counts only at the start of a line, after optional whitespace, followed by =, :,
    whitespace or the end of the line, so a key named inside a value or a comment does not
    count.
    """
    found = set()
    for line in text.splitlines():
        stripped = line.lstrip()
        if not stripped or stripped[0] in "#!":
            continue
        for key in PARALLEL_KEYS:
            if re.match(rf"{re.escape(key)}(?=\s*[=:]|\s|$)", stripped):
                found.add(key)
    return sorted(found)


RAW_REGEX = re.compile(r'Regex\(\s*"""(.*?)"""', re.S)
FINE_IN_REGEX = re.compile(r"\\[pP]\{\w+\}|\\.|\[(?:\\.|[^\]\\])*\]|\{\d+(?:,\d*)?\}")


def loose_brace_patterns(text):
    """The raw regex patterns with a brace Android refuses. The JVM the tests run on takes them."""
    return [p for p in RAW_REGEX.findall(text) if re.search(r"[{}]", FINE_IN_REGEX.sub("", p))]


class AndroidGuardrails(unittest.TestCase):
    def test_no_regex_has_a_loose_brace(self):
        folders = (APP_MAIN, ANDROID / "core" / "src" / "commonMain", ANDROID / "storage" / "src" / "main")
        wrong = {}
        for path in (p for folder in folders for p in kotlin_files(folder)):
            patterns = loose_brace_patterns(path.read_text(encoding="utf-8"))
            if patterns:
                wrong[relative(path)] = patterns
        self.assertEqual({}, wrong, f"Write a brace in a regex as \\{{ or \\}}, or the page crashes on a phone: {wrong}")

    def test_a_loose_brace_is_found(self):
        self.assertEqual([r"\{(\d+)}"], loose_brace_patterns(r'''Regex("""\{(\d+)}""")'''))
        self.assertEqual([], loose_brace_patterns(r'''Regex("""\{\d{2,}[^}]+\p{L}\}""")'''))

    def test_no_assumed_skips_in_golden_vector_tests(self):
        wrong = []
        for path in kotlin_test_files():
            text = path.read_text(encoding="utf-8")
            if has_assumed_skip(text) and reads_golden_vectors(text):
                wrong.append(relative(path))
        self.assertEqual(
            [],
            wrong,
            f"A golden vector test must not skip itself with assumeTrue or Assume: {wrong}",
        )

    def test_no_ci_only_parallelism_in_gradle_properties(self):
        wrong = ci_only_parallelism_keys(
            (ANDROID / "gradle.properties").read_text(encoding="utf-8")
        )
        self.assertEqual(
            [],
            wrong,
            f"Parallelism belongs on the CI command line, not in android/gradle.properties: {wrong}",
        )

    def test_every_viewmodel_call_is_keyed(self):
        wrong = {}
        for path in kotlin_files(APP_MAIN):
            lines = unkeyed_viewmodel_lines(path.read_text(encoding="utf-8"))
            if len(lines) > UNKEYED_VIEWMODELS.get(relative(path), 0):
                wrong[relative(path)] = lines
        self.assertEqual(
            {},
            wrong,
            f"viewModel(...) calls without their own key =, beyond the ones on HEAD: {wrong}",
        )

    def test_no_new_thread_sleep_in_app_tests(self):
        wrong = {}
        for path in kotlin_files(APP_TEST):
            count = thread_sleep_count(path.read_text(encoding="utf-8"))
            if count > THREAD_SLEEPS.get(relative(path), 0):
                wrong[relative(path)] = count
        self.assertEqual(
            {},
            wrong,
            f"Thread.sleep(...) calls beyond the ones on HEAD: {wrong}",
        )

    def test_no_case_sensitive_raw_field_reads_outside_storage(self):
        wrong = {}
        for base in (APP_MAIN, CORE_MAIN):
            for path in kotlin_files(base):
                rel = relative(path)
                if "/storage/" in rel:
                    continue
                count = len(raw_field_reads(path.read_text(encoding="utf-8")))
                if count > RAW_FIELD_READS.get(rel, 0):
                    wrong[rel] = count
        self.assertEqual(
            {},
            wrong,
            f'Reads of the stamp fields through .data["..."] beyond the ones on HEAD (use webField): {wrong}',
        )


class DetectorEdgeCases(unittest.TestCase):
    """Regression tests for the detectors, on synthetic Kotlin text."""

    def test_generic_viewmodel_call_is_found(self):
        self.assertEqual([1], unkeyed_viewmodel_lines("val m = viewModel<Demo>(factory = F)\n"))
        self.assertEqual(
            [], unkeyed_viewmodel_lines('val m = viewModel<Demo>(key = "k", factory = F)\n')
        )

    def test_only_a_top_level_key_counts(self):
        self.assertEqual([1], unkeyed_viewmodel_lines("val m = viewModel(factory(key = x))\n"))
        self.assertEqual([1], unkeyed_viewmodel_lines("val m = viewModel(factory = F { key = x })\n"))
        self.assertEqual(
            [],
            unkeyed_viewmodel_lines('val m = viewModel(key = "k", factory = F(key = y))\n'),
        )

    def test_previewmodel_is_not_a_viewmodel_call(self):
        text = "val m = previewModel()\nval n = myviewModel()\nval s = viewModelScope\n"
        self.assertEqual([], unkeyed_viewmodel_lines(text))

    def test_viewmodel_in_comments_and_strings_is_ignored(self):
        text = (
            "// viewModel(factory = F)\n"
            "/* viewModel(factory = F) */\n"
            'val s = "viewModel(factory = F)"\n'
            'val m = viewModel(key = "k")\n'
        )
        self.assertEqual([], unkeyed_viewmodel_lines(text))

    def test_whitespace_before_the_paren(self):
        self.assertEqual([1], unkeyed_viewmodel_lines("val m = viewModel (factory = F)\n"))
        self.assertEqual([1], unkeyed_viewmodel_lines("val m = viewModel<Demo> (factory = F)\n"))

    def test_assumed_skip_edge_cases(self):
        self.assertTrue(has_assumed_skip("assumeTrue (false)"))
        self.assertTrue(has_assumed_skip("import org.junit.Assume.assumeTrue"))
        self.assertFalse(has_assumed_skip('// assumeTrue(false)\nval s = "Assume."\n'))

    def test_thread_sleep_edge_cases(self):
        self.assertEqual(1, thread_sleep_count("Thread.sleep (5)"))
        self.assertEqual(0, thread_sleep_count('// Thread.sleep(5)\nval s = "Thread.sleep(5)"\n'))

    def test_raw_field_read_edge_cases(self):
        self.assertEqual(["deletedAt"], raw_field_reads('record.data ["deletedAt"]'))
        self.assertEqual(
            ["UpdatedAt", "subjectId"],
            raw_field_reads('a.data["UpdatedAt"]\nb.data [ "subjectId" ]'),
        )
        self.assertEqual([], raw_field_reads('record.data["name"]'))
        self.assertEqual([], raw_field_reads('// record.data["deletedAt"]\n'))
        self.assertEqual([], raw_field_reads('val s = "record.data[\\"deletedAt\\"]"'))

    def test_golden_reference_edge_cases(self):
        self.assertTrue(reads_golden_vectors("import app.stikling.core.goldenVectors"))
        self.assertTrue(reads_golden_vectors('File(folder, "round-writes.json")'))
        self.assertFalse(reads_golden_vectors("// golden vectors\nclass PlainTest"))
        self.assertFalse(reads_golden_vectors("class PlainTest"))

    def test_gradle_properties_edge_cases(self):
        self.assertEqual(["org.gradle.parallel"], ci_only_parallelism_keys("org.gradle.parallel=true\n"))
        self.assertEqual(["maxParallelForks"], ci_only_parallelism_keys("  maxParallelForks = 4\n"))
        self.assertEqual(
            [],
            ci_only_parallelism_keys(
                "# org.gradle.parallel=true\n"
                "! maxParallelForks=4\n"
                "foo=org.gradle.parallel\n"
                "org.gradle.parallelX=1\n"
            ),
        )


if __name__ == "__main__":
    unittest.main()
