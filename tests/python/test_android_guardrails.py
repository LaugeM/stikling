"""Static guardrails for the Android app, checked as text so they stay fast. Run from the repository root with: python -m unittest"""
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

# The unkeyed viewModel( calls that exist on HEAD (2b9cee1e), as file: count.
# SellersScreen.kt has one. Any new unkeyed call, in this file or another, fails the test.
UNKEYED_VIEWMODELS = {
    "android/app/src/main/kotlin/app/stikling/sellers/SellersScreen.kt": 1,
}

# The Thread.sleep( calls that exist on HEAD (2b9cee1e) in android/app/src/test, as file: count.
# Any new call, in these files or a new one, fails the test.
THREAD_SLEEPS = {
    "android/app/src/test/kotlin/app/stikling/AppUpdatedTest.kt": 2,
    "android/app/src/test/kotlin/app/stikling/BackupViewModelTest.kt": 1,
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
# HEAD (2b9cee1e), as file: count. Any new read, in these files or another, fails the test.
RAW_FIELD_READS = {
    "android/core/src/commonMain/kotlin/app/stikling/core/plantform/FullPlantFormWrites.kt": 2,
    "android/core/src/commonMain/kotlin/app/stikling/core/plantform/PottedTogetherWrites.kt": 1,
    "android/core/src/commonMain/kotlin/app/stikling/core/sync/DeletedMedia.kt": 1,
    "android/core/src/commonMain/kotlin/app/stikling/core/tidy/RecentlyRemoved.kt": 1,
    "android/core/src/commonMain/kotlin/app/stikling/core/tidy/RemovedPageLoader.kt": 2,
}

RAW_FIELD_READ = re.compile(
    r'\.data\[\s*"(deletedAt|DeletedAt|updatedAt|UpdatedAt|subjectId|SubjectId)"\s*\]'
)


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


def blanked(text):
    """The text with comments and the insides of string and char literals replaced by spaces.

    Positions and line breaks are kept, so what is found in the result lines up with the original,
    and brackets inside a string or a comment do not count.
    """
    out = []
    i = 0
    state = None
    while i < len(text):
        c = text[i]
        nxt = text[i + 1] if i + 1 < len(text) else ""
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
            out.append("\n" if c == "\n" else " ")
            i += 1
            continue
        quote = '"' if state == "string" else "'"
        if c == "\\":
            out.append(" \n" if nxt == "\n" else "  ")
            i += 2
            continue
        if c == quote:
            state = None
            out.append(c)
            i += 1
            continue
        out.append("\n" if c == "\n" else " ")
        i += 1
    return "".join(out)


def unkeyed_viewmodel_lines(path):
    """The line numbers of the viewModel( calls in the file whose arguments have no key =."""
    code = blanked(path.read_text(encoding="utf-8"))
    lines = []
    for match in re.finditer(r"viewModel\s*\(", code):
        depth = 1
        end = match.end()
        while end < len(code) and depth:
            if code[end] == "(":
                depth += 1
            elif code[end] == ")":
                depth -= 1
            end += 1
        if not re.search(r"\bkey\s*=", code[match.end():end - 1]):
            lines.append(code.count("\n", 0, match.start()) + 1)
    return lines


def reads_golden_vectors(text):
    """Whether a Kotlin test text references the golden vectors, by name or by file."""
    if "golden" in text.lower():
        return True
    return any(
        re.search(rf'"{re.escape(f.name)}"', text) for f in GOLDEN.glob("*.json")
    )


class AndroidGuardrails(unittest.TestCase):
    def test_no_assumed_skips_in_golden_vector_tests(self):
        wrong = []
        for path in kotlin_test_files():
            text = path.read_text(encoding="utf-8")
            if reads_golden_vectors(text) and ("assumeTrue(" in text or "Assume." in text):
                wrong.append(relative(path))
        self.assertEqual(
            [],
            wrong,
            f"A golden vector test must not skip itself with assumeTrue or Assume: {wrong}",
        )

    def test_no_ci_only_parallelism_in_gradle_properties(self):
        text = (ANDROID / "gradle.properties").read_text(encoding="utf-8")
        lines = [line for line in text.splitlines() if not line.lstrip().startswith("#")]
        wrong = [
            key
            for key in ("org.gradle.parallel", "maxParallelForks")
            if any(key in line for line in lines)
        ]
        self.assertEqual(
            [],
            wrong,
            f"Parallelism belongs on the CI command line, not in android/gradle.properties: {wrong}",
        )

    def test_every_viewmodel_call_is_keyed(self):
        wrong = {}
        for path in kotlin_files(APP_MAIN):
            lines = unkeyed_viewmodel_lines(path)
            if len(lines) > UNKEYED_VIEWMODELS.get(relative(path), 0):
                wrong[relative(path)] = lines
        self.assertEqual(
            {},
            wrong,
            f"viewModel( calls without key =, beyond the ones on HEAD: {wrong}",
        )

    def test_no_new_thread_sleep_in_app_tests(self):
        wrong = {}
        for path in kotlin_files(APP_TEST):
            count = path.read_text(encoding="utf-8").count("Thread.sleep(")
            if count > THREAD_SLEEPS.get(relative(path), 0):
                wrong[relative(path)] = count
        self.assertEqual(
            {},
            wrong,
            f"Thread.sleep( calls beyond the ones on HEAD: {wrong}",
        )

    def test_no_case_sensitive_raw_field_reads_outside_storage(self):
        wrong = {}
        for base in (APP_MAIN, CORE_MAIN):
            for path in kotlin_files(base):
                rel = relative(path)
                if "/storage/" in rel:
                    continue
                count = len(RAW_FIELD_READ.findall(path.read_text(encoding="utf-8")))
                if count > RAW_FIELD_READS.get(rel, 0):
                    wrong[rel] = count
        self.assertEqual(
            {},
            wrong,
            f'Reads of the stamp fields through .data["..."] beyond the ones on HEAD (use webField): {wrong}',
        )


if __name__ == "__main__":
    unittest.main()
