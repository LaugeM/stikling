"""Tests for tools/phone/round_check.py: what it asks the phone to do and what it puts back. They need no
phone. Run from the repository root with: python -m unittest
"""
import contextlib
import importlib.util
import io
import pathlib
import tempfile
import unittest
import unittest.mock

ROOT = pathlib.Path(__file__).resolve().parents[2]
spec = importlib.util.spec_from_file_location("round_check", ROOT / "tools" / "phone" / "round_check.py")
check = importlib.util.module_from_spec(spec)
spec.loader.exec_module(check)

XML = """<?xml version='1.0' ?><hierarchy rotation="0">
<node text="{text}" content-desc="" class="a" package="app.stikling" bounds="[0,0][1080,2376]" />
</hierarchy>"""


class FakePhone(check.Phone):
    """Answers as a phone with the app on it, and remembers what it was asked."""

    def __init__(self, out, text="Plants", install_fails=False, reinstalled=False, crash="", breaks=None):
        super().__init__("emulator-5554", out)
        self.text, self.install_fails, self.reinstalled = text, install_fails, reinstalled
        self.log, self.breaks, self.asked, self.installs = crash, breaks, [], 0

    def adb(self, *args, data=None, check=True, timeout=120):
        command = " ".join(args)
        self.asked.append(command)
        if self.breaks and self.breaks in command:
            raise check_module.CheckFailed("it broke")
        if args[0] == "install":
            if self.install_fails:
                raise check_module.CheckFailed("INSTALL_FAILED_UPDATE_INCOMPATIBLE")
            self.installs += 1
        if "dumpsys package" in command:
            first = 2 if self.reinstalled and self.installs else 1
            return f"    firstInstallTime=2026-12-0{first} 10:00:00\n    versionName=1.{self.installs}\n"
        if "settings get system font_scale" in command:
            return "1.3"
        if "settings get system user_rotation" in command:
            return "null"
        if "settings get" in command:
            return "1"
        if command == "shell cmd uimode night":
            return "Night mode: custom_bedtime"
        if "date" in command:
            return "12-24 10:00:00.000"
        if "uiautomator" in command:
            return XML.format(text=self.text)
        if args[0] == "logcat":
            return self.log
        return ""

    def picture(self, name):
        self.asked.append(f"picture {name}")


check_module = check.emulator_check

PUT_BACK = ["shell settings put system accelerometer_rotation 1", "shell settings delete system user_rotation",
            "shell settings put system font_scale 1.3", "shell cmd uimode night custom_bedtime"]


class RoundCheckTests(unittest.TestCase):
    def setUp(self):
        folder = tempfile.TemporaryDirectory()
        self.addCleanup(folder.cleanup)
        self.out = pathlib.Path(folder.name)
        sleep_patch = unittest.mock.patch.object(check_module.time, "sleep")
        sleep_patch.start()
        self.addCleanup(sleep_patch.stop)

    def run_round(self, apk=None, **phone):
        fake = FakePhone(self.out, **phone)
        printed = io.StringIO()
        with contextlib.redirect_stdout(printed):
            passed = check.Round(fake, apk, settle=0).run()
        return fake, passed, printed.getvalue().splitlines()

    def assert_nothing_removed(self, fake):
        for command in fake.asked:
            for word in ("uninstall", "pm clear", " rm ", "install -d"):
                self.assertNotIn(word, command)

    def test_a_good_round_prints_one_line_per_check_and_puts_the_settings_back(self):
        fake, passed, lines = self.run_round(apk="app.apk")
        self.assertTrue(passed)
        self.assertEqual(["ok     update: 1.0 to 1.1", "ok     reopen", "ok     turn", "ok     dark mode",
                          "ok     large text", "ok     crash log"], lines)
        self.assertEqual(PUT_BACK, fake.asked[-4:])
        self.assertIn("install -r app.apk", fake.asked)
        self.assert_nothing_removed(fake)

    def test_a_refused_update_stops_the_round_without_removing_the_app(self):
        fake, passed, lines = self.run_round(apk="app.apk", install_fails=True)
        self.assertFalse(passed)
        self.assertEqual(["FAILED update: INSTALL_FAILED_UPDATE_INCOMPATIBLE"], lines)
        self.assertEqual(PUT_BACK, fake.asked[-4:])
        self.assert_nothing_removed(fake)

    def test_an_app_installed_anew_fails_the_update(self):
        _, passed, lines = self.run_round(apk="app.apk", reinstalled=True)
        self.assertFalse(passed)
        self.assertIn("installed anew", lines[0])

    def test_a_crash_fails_and_is_saved(self):
        fake, passed, lines = self.run_round(crash="E/AndroidRuntime: Process: app.stikling, PID: 1\nboom")
        self.assertFalse(passed)
        self.assertTrue(lines[-1].startswith("FAILED crash log"))
        self.assertIn("boom", (self.out / "crash.txt").read_text(encoding="utf-8"))
        # Only the crashes since the round began count
        self.assertIn("-T '12-24 10:00:00.000'", " ".join(fake.asked))

    def test_a_page_that_says_it_failed_fails_the_check(self):
        text = check_module.texts("values-da")["plants_failed"]
        _, passed, lines = self.run_round(text=text.replace("&", "&amp;").replace('"', "&quot;"))
        self.assertFalse(passed)
        self.assertTrue(lines[0].startswith("FAILED reopen: the app says"))

    def test_the_settings_are_put_back_when_the_phone_stops_answering(self):
        fake = FakePhone(self.out, breaks="am force-stop")
        with contextlib.redirect_stdout(io.StringIO()):
            self.assertFalse(check.Round(fake, settle=0).run())
        self.assertEqual(PUT_BACK, fake.asked[-4:])

    def test_the_settings_are_put_back_when_the_round_is_stopped(self):
        fake = FakePhone(self.out)
        def stop():
            raise KeyboardInterrupt
        fake.start = stop
        with contextlib.redirect_stdout(io.StringIO()), self.assertRaises(KeyboardInterrupt):
            check.Round(fake, settle=0).run()
        self.assertEqual(PUT_BACK, fake.asked[-4:])


if __name__ == "__main__":
    unittest.main()
