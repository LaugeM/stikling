"""Tests for .github/scripts/ci_scope.py: which pull request diffs can skip .NET, Bicep and Docker checks."""
import contextlib
import importlib.util
import io
import pathlib
import subprocess
import tempfile
import unittest
from unittest import mock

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

    def test_paths_that_can_change_the_web_app_get_a_preview(self):
        must_preview = [
            ["src/Stikling.Web/Pages/Home.razor"],
            ["src/Stikling.Web/wwwroot/css/app.css"],
            ["src/Stikling.Core/Today/TodayService.cs"],
            ["tools/static-pages/render.cs"],
            [".github/workflows/deploy.yml"],
            [".github/workflows/preview.yml"],
            [".github/scripts/prepare-pages.py"],
            [".github/scripts/prepare-preview.py"],
            [".github/scripts/preview-comment.py"],
            [".github/scripts/llms.txt"],
            ["global.json"],
            ["Directory.Build.props"],
            ["android/README.md", "src/Stikling.Web/Resources/Help.resx"],
        ]
        for paths in must_preview:
            with self.subTest(paths=paths):
                self.assertTrue(ci_scope.needs_preview(paths))

    def test_paths_that_cannot_change_the_web_app_get_no_preview(self):
        no_preview = [
            ["src/Stikling.Api/Program.cs"],
            ["infra/main.bicep"],
            ["android/app/src/main/kotlin/app/stikling/MainActivity.kt"],
            ["README.md"],
            ["docs/dev/previews.md"],
            ["tests/Stikling.Core.Tests/PlantTests.cs"],
            ["tests/golden-vectors/today.json"],
            ["tools/plant-names/README.md"],
            [".github/workflows/android.yml"],
            [],
            ["", "   "],
        ]
        for paths in no_preview:
            with self.subTest(paths=paths):
                self.assertFalse(ci_scope.needs_preview(paths))

    def test_the_command_line_reads_a_diff_for_dotnet_checks_and_for_previews(self):
        with tempfile.TemporaryDirectory() as tmp:
            repo = pathlib.Path(tmp)
            env_args = {"cwd": repo, "check": True, "capture_output": True, "text": True}
            subprocess.run(["git", "init", "-q"], **env_args)
            subprocess.run(["git", "config", "user.name", "Test"], **env_args)
            subprocess.run(["git", "config", "user.email", "test@example.com"], **env_args)
            (repo / "README.md").write_text("notes\n", encoding="utf-8")
            subprocess.run(["git", "add", "."], **env_args)
            subprocess.run(["git", "commit", "-q", "-m", "initial"], **env_args)
            (repo / "android").mkdir()
            (repo / "android" / "Notes.md").write_text("notes\n", encoding="utf-8")
            subprocess.run(["git", "add", "."], **env_args)
            subprocess.run(["git", "commit", "-q", "-m", "android only"], **env_args)
            (repo / "src" / "Stikling.Web").mkdir(parents=True)
            (repo / "src" / "Stikling.Web" / "Pages.razor").write_text("<h1>Hi</h1>\n", encoding="utf-8")
            subprocess.run(["git", "add", "."], **env_args)
            subprocess.run(["git", "commit", "-q", "-m", "web"], **env_args)

            git_diff = ci_scope.changed_paths

            def answer(*args):
                out = io.StringIO()
                with contextlib.redirect_stdout(out), \
                        mock.patch.object(ci_scope, "changed_paths", lambda base, head: git_diff(base, head, cwd=repo)):
                    code = ci_scope.main(list(args))
                return code, out.getvalue().strip()

            # An Android-only diff skips the .NET steps and gets no preview
            self.assertEqual((0, "false"), answer("HEAD~2", "HEAD~1"))
            self.assertEqual((0, "false"), answer("--preview", "HEAD~2", "HEAD~1"))
            # A change to the web app runs the .NET steps and gets a preview
            self.assertEqual((0, "true"), answer("HEAD~1", "HEAD"))
            self.assertEqual((0, "true"), answer("--preview", "HEAD~1", "HEAD"))
            # A diff that cannot be read still runs the .NET steps, and gets no preview
            self.assertEqual((0, "true"), answer("no-such-commit", "HEAD"))
            self.assertEqual((0, "false"), answer("--preview", "no-such-commit", "HEAD"))
            # Bad arguments
            with contextlib.redirect_stderr(io.StringIO()):
                self.assertEqual(2, ci_scope.main([]))
                self.assertEqual(2, ci_scope.main(["HEAD"]))
                self.assertEqual(2, ci_scope.main(["--preview", "HEAD"]))
                self.assertEqual(2, ci_scope.main(["--preview", "HEAD~1", "HEAD", "extra"]))

    def test_non_ascii_paths_are_not_quoted_and_still_match_preview(self):
        with tempfile.TemporaryDirectory() as tmp:
            repo = pathlib.Path(tmp)
            env_args = {"cwd": repo, "check": True, "capture_output": True, "text": True}
            subprocess.run(["git", "init", "-q"], **env_args)
            subprocess.run(["git", "config", "user.name", "Test"], **env_args)
            subprocess.run(["git", "config", "user.email", "test@example.com"], **env_args)
            (repo / "README.md").write_text("notes\n", encoding="utf-8")
            subprocess.run(["git", "add", "."], **env_args)
            subprocess.run(["git", "commit", "-q", "-m", "initial"], **env_args)
            (repo / "src" / "Stikling.Web").mkdir(parents=True)
            (repo / "src" / "Stikling.Web" / "Frø.razor").write_text("<h1>Hi</h1>\n", encoding="utf-8")
            subprocess.run(["git", "add", "."], **env_args)
            subprocess.run(["git", "commit", "-q", "-m", "danish file"], **env_args)
            paths = ci_scope.changed_paths("HEAD~1", "HEAD", cwd=repo)
            self.assertEqual(["src/Stikling.Web/Frø.razor"], paths)
            self.assertTrue(ci_scope.needs_preview(paths))

    def test_preview_workflow_paths_match_preview_paths(self):
        lines = (ROOT / ".github" / "workflows" / "preview.yml").read_text(encoding="utf-8").splitlines()
        found, inside = [], False
        for line in lines:
            if line.strip() == "paths:":
                inside = True
                continue
            if inside:
                stripped = line.strip()
                if stripped.startswith("- "):
                    found.append(stripped[2:].strip().strip("'\""))
                elif stripped and not stripped.startswith("#"):
                    break
        self.assertEqual(list(ci_scope.PREVIEW_PATHS), found)

    def test_a_change_to_the_apps_own_ui_skips_the_core_js_job(self):
        self.assertFalse(ci_scope.needs_core_js([
            "android/app/src/main/kotlin/app/stikling/today/TodayScreen.kt",
            "android/app/src/main/res/values-da/strings.xml",
            "android/app/src/test/kotlin/app/stikling/today/TodayViewModelTest.kt",
            "android/app/proguard-rules.pro",
            "android/README.md",
            "tools/phone/emulator_check.py",
            "tools/app-text/generated/help.en.json",
            "src/Stikling.Web/wwwroot/data/plant-names.json",
            ".github/scripts/compare-apks.py",
            "docs/FEATURES.md",
            "AGENTS.md",
        ]))

    def test_the_shared_rules_and_what_builds_them_still_run_core_js(self):
        must_run = [
            ["android/core/src/commonMain/kotlin/app/stikling/core/today/TodayService.kt"],
            ["android/storage-contract/src/commonMain/kotlin/app/stikling/storage/PlantStore.kt"],
            ["android/app/build.gradle.kts"],
            ["android/build.gradle.kts"],
            ["android/settings.gradle.kts"],
            ["android/gradle/libs.versions.toml"],
            ["android/gradle.properties"],
            ["android/kotlin-js-store/yarn.lock"],
            ["tests/golden-vectors/today.json"],
            [".github/workflows/android.yml"],
            [".github/scripts/ci_scope.py"],
            ["android/app/src/main/kotlin/app/stikling/MainActivity.kt", "android/build.gradle.kts"],
        ]
        for paths in must_run:
            with self.subTest(paths=paths):
                self.assertTrue(ci_scope.needs_core_js(paths))

    def test_a_kotlin_rule_moved_into_the_app_still_runs_core_js(self):
        # Without rename detection a move is the old path too, and the rules are then no longer in :core
        self.assertTrue(ci_scope.needs_core_js([
            "android/core/src/commonMain/kotlin/app/stikling/core/Tidy.kt",
            "android/app/src/main/kotlin/app/stikling/Tidy.kt",
        ]))

    def test_empty_diff_defaults_to_running_core_js(self):
        self.assertTrue(ci_scope.needs_core_js([]))
        self.assertTrue(ci_scope.needs_core_js(["", "   "]))

    def test_the_command_line_reads_a_diff_for_the_core_js_job(self):
        with tempfile.TemporaryDirectory() as tmp:
            repo = pathlib.Path(tmp)
            env_args = {"cwd": repo, "check": True, "capture_output": True, "text": True}
            subprocess.run(["git", "init", "-q"], **env_args)
            subprocess.run(["git", "config", "user.name", "Test"], **env_args)
            subprocess.run(["git", "config", "user.email", "test@example.com"], **env_args)
            (repo / "README.md").write_text("notes\n", encoding="utf-8")
            subprocess.run(["git", "add", "."], **env_args)
            subprocess.run(["git", "commit", "-q", "-m", "initial"], **env_args)
            screen = repo / "android" / "app" / "src" / "main" / "kotlin" / "app" / "stikling"
            screen.mkdir(parents=True)
            (screen / "TodayScreen.kt").write_text("fun TodayScreen() {}\n", encoding="utf-8")
            subprocess.run(["git", "add", "."], **env_args)
            subprocess.run(["git", "commit", "-q", "-m", "a screen"], **env_args)
            (repo / "android" / "core").mkdir()
            (repo / "android" / "core" / "Today.kt").write_text("class Today\n", encoding="utf-8")
            subprocess.run(["git", "add", "."], **env_args)
            subprocess.run(["git", "commit", "-q", "-m", "a rule"], **env_args)

            git_diff = ci_scope.changed_paths

            def answer(*args):
                out = io.StringIO()
                with contextlib.redirect_stdout(out), \
                        mock.patch.object(ci_scope, "changed_paths", lambda base, head: git_diff(base, head, cwd=repo)):
                    code = ci_scope.main(list(args))
                return code, out.getvalue().strip()

            # A screen of the app skips the job, a shared rule runs it
            self.assertEqual((0, "false"), answer("--core-js", "HEAD~2", "HEAD~1"))
            self.assertEqual((0, "true"), answer("--core-js", "HEAD~1", "HEAD"))
            # A diff that cannot be read runs it, since there is nothing that says it can't
            self.assertEqual((0, "true"), answer("--core-js", "no-such-commit", "HEAD"))
            # The other modes still answer for the same commits as before, an Android-only diff skipping .NET
            self.assertEqual((0, "false"), answer("HEAD~1", "HEAD"))
            self.assertEqual((0, "false"), answer("--preview", "HEAD~2", "HEAD~1"))
            # Bad arguments
            with contextlib.redirect_stderr(io.StringIO()):
                self.assertEqual(2, ci_scope.main(["--core-js", "HEAD"]))

    def test_the_live_sync_workflow_leaves_out_only_the_apps_own_files(self):
        lines = (ROOT / ".github" / "workflows" / "android-live-sync.yml").read_text(encoding="utf-8").splitlines()
        # Both the pull request and the push start with everything under android/
        events, inside = [], False
        for line in lines:
            stripped = line.strip()
            if stripped in ("pull_request:", "push:"):
                events.append([])
            elif stripped == "paths:":
                inside = True
            elif events and inside:
                if stripped.startswith("- "):
                    events[-1].append(stripped[2:].strip().strip("'\""))
                elif stripped and not stripped.startswith("#"):
                    inside = False
        self.assertEqual(2, len(events))
        for paths in events:
            with self.subTest(paths=paths):
                self.assertEqual("android/**", paths[0])
                # The app's own files take nothing out of :core, and :app is always in the build
                self.assertEqual(["!android/app/src/**", "!android/app/proguard-rules.pro", "!android/README.md"],
                                 paths[1:4])
                self.assertNotIn("!android/app/build.gradle.kts", paths)


if __name__ == "__main__":
    unittest.main()
