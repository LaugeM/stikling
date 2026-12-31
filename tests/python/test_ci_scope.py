"""Tests for .github/scripts/ci_scope.py: which pull request diffs can skip .NET, Bicep and Docker checks."""
import importlib.util
import pathlib
import subprocess
import tempfile
import unittest

ROOT = pathlib.Path(__file__).resolve().parents[2]
spec = importlib.util.spec_from_file_location("ci_scope", ROOT / ".github" / "scripts" / "ci_scope.py")
ci_scope = importlib.util.module_from_spec(spec)
spec.loader.exec_module(ci_scope)


class CiScopeTests(unittest.TestCase):
    def test_android_and_markdown_only_diffs_skip_dotnet(self):
        self.assertFalse(ci_scope.needs_dotnet([
            "android/app/src/main/kotlin/app/stikling/MainActivity.kt",
            "android/README.md",
            "tools/phone/emulator_check.py",
            "tools/phone/ScreenReader.java",
            "docs/FEATURES.md",
            "docs/dev/phone.md",
            "README.md",
            "AGENTS.md",
        ]))

    def test_always_wrong_word_lists_still_run_dotnet(self):
        # TranslationFileTests.AlwaysWrong.cs reads docs/dev/always-wrong.*.txt
        self.assertTrue(ci_scope.needs_dotnet([
            "android/app/src/main/res/values-da/strings.xml",
            "docs/dev/always-wrong.da.txt",
        ]))

    def test_shared_contracts_and_ci_files_still_run_dotnet(self):
        must_run = [
            ["tests/golden-vectors/today.json"],
            ["src/Stikling.Core/Today/TodayService.cs"],
            ["src/Stikling.Web/wwwroot/data/plant-names.json"],
            ["infra/main.bicep"],
            [".github/workflows/deploy.yml"],
            [".github/scripts/prepare-pages.py"],
            ["tools/static-pages/render.cs"],
            ["tests/python/test_android_texts.py"],
            ["Directory.Build.props"],
            ["global.json"],
            [".dockerignore"],
        ]
        for paths in must_run:
            with self.subTest(paths=paths):
                self.assertTrue(ci_scope.needs_dotnet(paths))

    def test_empty_diff_defaults_to_running_dotnet(self):
        self.assertTrue(ci_scope.needs_dotnet([]))
        self.assertTrue(ci_scope.needs_dotnet(["", "   "]))

    def test_renaming_a_dotnet_file_into_android_still_runs_dotnet(self):
        with tempfile.TemporaryDirectory() as tmp:
            repo = pathlib.Path(tmp)
            env_args = {"cwd": repo, "check": True, "capture_output": True, "text": True}
            subprocess.run(["git", "init", "-q"], **env_args)
            subprocess.run(["git", "config", "user.name", "Test"], **env_args)
            subprocess.run(["git", "config", "user.email", "test@example.com"], **env_args)
            (repo / "src").mkdir()
            (repo / "src" / "Foo.cs").write_text("class Foo {}\n", encoding="utf-8")
            subprocess.run(["git", "add", "."], **env_args)
            subprocess.run(["git", "commit", "-q", "-m", "initial"], **env_args)
            (repo / "android").mkdir()
            subprocess.run(["git", "mv", "src/Foo.cs", "android/Foo.cs"], **env_args)
            subprocess.run(["git", "commit", "-q", "-m", "move"], **env_args)
            paths = ci_scope.changed_paths("HEAD~1", "HEAD", cwd=repo)
            self.assertIn("src/Foo.cs", paths)
            self.assertIn("android/Foo.cs", paths)
            self.assertTrue(ci_scope.needs_dotnet(paths))


if __name__ == "__main__":
    unittest.main()
