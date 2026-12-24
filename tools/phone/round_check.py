"""The fixed checks of a round of trying the Android app, on an emulator or a real phone: update the app on
top of the one there, stop and open it again, turn the screen, dark mode, large text and the crash log.
It saves a picture of each and prints one line per check.

usage:
  python tools/phone/round_check.py --serial SERIAL [--apk APK] [--out phone-round-shots]

It never uninstalls the app or clears its data, so an APK signed with another key or older than the one
there only makes the update fail. The settings it changes are put back afterwards, also when a check fails.
A check passes when the app is still on the screen, doesn't say that something couldn't be read and
hasn't crashed. How the screens look is only in the pictures, so somebody has to look at them.
"""
import argparse
import os
import pathlib
import re
import shutil
import subprocess
import sys
import time

sys.path.insert(0, str(pathlib.Path(__file__).resolve().parent))
import emulator_check  # noqa: E402
from emulator_check import APP, CheckFailed  # noqa: E402

# Each setting that is changed, as settings' namespace and name
SETTINGS = (("system", "accelerometer_rotation"), ("system", "user_rotation"), ("system", "font_scale"))
LARGE_TEXT = "2.0"


class Phone(emulator_check.Emulator):
    """An emulator or a real phone. Unlike Emulator it takes both, since nothing here removes anything."""

    def __init__(self, serial, out):
        self.serial, self.out, self.last = serial, out, []

    def installed(self):
        """When the app was first installed and its version, or None when it isn't there."""
        info = self.shell(f"dumpsys package {APP}")
        first = re.search(r"firstInstallTime=(.+)", info)
        version = re.search(r"versionName=(\S+)", info)
        return (first[1].strip(), version[1] if version else "?") if first else None

    def wake(self):
        self.shell("input keyevent KEYCODE_WAKEUP")
        self.shell("wm dismiss-keyguard", check=False)

    def settings(self):
        """The settings as they are now, to be put back."""
        found = {(space, name): self.shell(f"settings get {space} {name}") for space, name in SETTINGS}
        night = self.shell("cmd uimode night").split(":")[-1].strip()
        return found, night

    def put_back(self, before):
        """Puts every setting back, also when one of them fails, and gives those that did."""
        found, night = before
        commands = [f"settings delete {space} {name}" if value == "null" else f"settings put {space} {name} {value}"
                    for (space, name), value in found.items()]
        # A mode Android 11 or later can have too, such as custom_bedtime
        if night != "unknown":
            commands.append(f"cmd uimode night {night}")
        failed = []
        for command in commands:
            try:
                self.shell(command)
            except (CheckFailed, subprocess.TimeoutExpired):
                failed.append(command)
        return failed


def failure_texts():
    return {emulator_check.texts(folder)[name]
            for folder, _ in emulator_check.LANGUAGES.values() for name in emulator_check.FAILED}


class Round:
    def __init__(self, phone, apk=None, settle=1.5):
        self.phone, self.apk, self.settle = phone, apk, settle
        self.failures = failure_texts()
        self.since = None

    def look(self, name):
        """Waits for the app, takes a picture and checks that it shows no fault."""
        time.sleep(self.settle)
        try:
            end = time.monotonic() + 20
            while not any(n["app"] == APP for n in self.phone.screen()):
                if time.monotonic() > end:
                    raise CheckFailed("the app is not on the screen")
                time.sleep(0.5)
        finally:
            self.phone.picture(name)
        for text in self.failures:
            if emulator_check.matching(self.phone.last, text):
                raise CheckFailed(f'the app says "{text}"')
        crash = self.phone.crash(self.since)
        if crash:
            raise CheckFailed("the app crashed\n" + crash)

    def open(self):
        self.phone.start()

    def update(self):
        before = self.phone.installed()
        if before:
            self.open()
            self.look("before-update")
        self.phone.adb("install", "-r", str(self.apk), timeout=300)
        after = self.phone.installed()
        if before and (not after or after[0] != before[0]):
            raise CheckFailed("the app was installed anew, so what was in it is gone")
        self.open()
        self.look("after-update")
        return f"{before[1]} to {after[1]}" if before else f"{after[1]}, it wasn't there before"

    def reopen(self):
        self.phone.shell(f"am force-stop {APP}")
        self.open()
        self.look("reopened")

    def turn(self):
        self.phone.turn(True)
        self.look("turned")
        self.phone.turn(False)
        self.look("turned-back")

    def dark(self):
        self.phone.shell("cmd uimode night yes")
        self.look("dark")
        self.phone.shell("cmd uimode night no")
        self.look("light")

    def large_text(self):
        self.phone.shell(f"settings put system font_scale {LARGE_TEXT}")
        self.look("large-text")

    def crash_log(self):
        """Every crash since the round began, also one between two checks."""
        crash = self.phone.crash(self.since)
        if crash:
            self.phone.out.mkdir(parents=True, exist_ok=True)
            (self.phone.out / "crash.txt").write_text(crash, encoding="utf-8")
            raise CheckFailed("the app crashed, see crash.txt\n" + crash)

    def checks(self):
        found = [("update", self.update)] if self.apk else []
        return found + [("reopen", self.reopen), ("turn", self.turn), ("dark mode", self.dark),
                        ("large text", self.large_text), ("crash log", self.crash_log)]

    def attempt(self, name, check):
        """Runs one check and prints its line. Gives whether it passed."""
        try:
            note = check()
        except (CheckFailed, subprocess.TimeoutExpired) as e:
            lines = str(e).splitlines()
            # A crash is told by its first lines, and the rest is in the log
            print(f"FAILED {name}: " + " / ".join(line.strip() for line in lines[:4])[:400], flush=True)
            return False
        print(f"ok     {name}" + (f": {note}" if note else ""), flush=True)
        return True

    def run(self):
        """Runs every check and gives whether all passed, with the settings put back."""
        self.phone.wake()
        # The phone's own clock, so older crashes don't count and the log doesn't have to be cleared
        self.since = self.phone.shell("date '+%m-%d %H:%M:%S.000'")
        before = self.phone.settings()
        passed = True
        try:
            # Every picture starts from the same place: upright, light and normal text
            self.phone.turn(False)
            self.phone.shell("cmd uimode night no")
            self.phone.shell("settings put system font_scale 1.0")
            for name, check in self.checks():
                passed = self.attempt(name, check) and passed
                # A failed update leaves the old app, which the rest says nothing about
                if name == "update" and not passed:
                    break
        finally:
            failed = self.phone.put_back(before)
            if failed:
                print("FAILED settings weren't put back: " + "; ".join(failed), flush=True)
                passed = False
        return passed


def add_adb_to_path():
    if shutil.which("adb"):
        return
    for sdk in (os.environ.get("ANDROID_HOME"),
                os.path.join(os.environ.get("LOCALAPPDATA", ""), "Android", "Sdk")):
        folder = pathlib.Path(sdk or "") / "platform-tools"
        if sdk and folder.is_dir():
            os.environ["PATH"] = f"{folder}{os.pathsep}{os.environ['PATH']}"
            return


def main():
    parser = argparse.ArgumentParser(description="The fixed checks of a round on a phone or an emulator.")
    parser.add_argument("--serial", required=True, help="as adb devices shows it")
    parser.add_argument("--apk", type=pathlib.Path, help="a signed APK to update the app with first")
    parser.add_argument("--out", type=pathlib.Path, default=pathlib.Path("phone-round-shots"))
    args = parser.parse_args()
    if args.apk and not args.apk.is_file():
        parser.error(f"there is no file {args.apk}")
    add_adb_to_path()
    phone = Phone(args.serial, args.out)
    try:
        if not args.apk and not phone.installed():
            raise CheckFailed("the app isn't installed, so give --apk")
        passed = Round(phone, args.apk).run()
    except (CheckFailed, subprocess.TimeoutExpired) as e:
        print(f"FAILED the round: {e}")
        return 1
    print(f"Pictures are in {args.out}")
    return 0 if passed else 1


if __name__ == "__main__":
    sys.exit(main())
