"""Opens the Android app on an emulator with example records in it, goes through its pages and saves
a picture of each. android/README.md says when CI runs it and how to run it by hand.

usage:
  python tools/phone/emulator_check.py APP_DEBUG_APK [--serial emulator-5554] [--out emulator-shots]
                                       [--only english-light form]

It fails when a page doesn't open, says that something couldn't be read, or the app crashes or stops
answering. It also types in the form for a new plant, turns the phone, lets Android stop the app, and
checks that the text is still there and that the saved plant survives a new start. How the pages look
is only in the pictures, so somebody has to look at them.

The app on the emulator is uninstalled first, along with what is in it. That is why it refuses to run
on a real phone. It needs a debug build, since only that can load records from a file, Android 13 or
later on the emulator, and adb on PATH.
"""
import argparse
import datetime
import functools
import json
import os
import pathlib
import queue
import re
import shutil
import subprocess
import sys
import tempfile
import threading
import time
import xml.etree.ElementTree as ET

ROOT = pathlib.Path(__file__).resolve().parents[2]
RES = ROOT / "android" / "app" / "src" / "main" / "res"
APP = "app.stikling"
LANGUAGES = {"en": ("values", "en-GB"), "da": ("values-da", "da-DK")}

PLANT, FLAGGED, CUTTING, ROOM, WISH = "Test fern", "Test palm", "Test cutting", "Test room", "Test wish"

# The rows on More from the top down, since More keeps its place and each is looked for from there, and what only the page behind each shows: a record, or the name of a text
MORE = [
    ("people", "people_title", "people_paste"),
    ("settings", "settings", "appearance"),
    ("help", "guides_help_help", "guides_help_help_intro"),
    ("week", "week_flowering_week_title", "week_flowering_going_away"),
    ("problems", "problems_pests_title", "problems_open_acase"),
    ("treatment-plans", "treatment_plans_plans_title", "treatment_plans_plans_none"),
    ("treatment-recipes", "feeds_treat_recipes_link", "feeds_recipes_intro"),
    ("away", "away_title", "away_empty"),
    ("sitter", "sitter_sheet_away_sitter_sheet", "sitter_sheet_intro"),
    ("wishlist", "wishes_wishlist_title", WISH),
    ("swap", "offer_swaptitle", "offer_intro"),
    ("propagation-results", "more_propagation_results", "plant_stats_stats_hint"),
    ("crosses", "breeding_nav_book", "r7_cross_log_title"),
    ("receive", "receive_title", "receive_intro"),
    ("scan", "scan_title", "scan_intro"),
    ("flowering", "prop_tl_kind_flowering", "week_flowering_flowering_empty_title"),
    ("collection", "collection_title", "dictionary_browse_link"),
    ("catalogue", "catalogueprint_heading", "catalogueprint_intro"),
    ("quick-add", "quick_title", "quick_hint"),
    ("stocktake", "today_stocktake", "stocktake_intro"),
    ("year", "more_year", "numbers_year_leave_out"),
    ("tags", "plant_form_tags", "tags_rooms_tags_hint"),
    ("recently-removed", "recently_removed_removed_title", "recently_removed_removed_empty"),
    ("compare", "r7_transfer_compare_entrylink", "r7_transfer_compare_intro"),
    ("rooms", "rooms_title", ROOM),
    # The fixture has one room: opening the home map takes its place with the room map.
    ("map", "map_home_title", "map_colours"),
    ("shelf-photos", "shelf_photos_list_title", "shelf_photos_empty_all"),
    ("moving-house", "r7_transfer_moving_rowtitle", "r7_transfer_moving_dayheading"),
    ("supplies", "more_all_supplies", "supplies_stock_stock_none"),
    ("orders", "orders_list_title", "orders_list_intro"),
    ("sellers", "promises_sellers_supplies_sellers_title", "promises_sellers_supplies_sellers_intro"),
    ("money", "money_title", "money_intro"),
    ("pots", "pots_title", "pots_intro"),
    ("soil-mixes", "soil_mixes_mixes_title", "soil_mixes_mixes_intro"),
    ("products", "feeds_products_title", "feeds_products_intro"),
    ("feeds", "feeds_feeds_title", "feeds_feeds_intro"),
    ("dictionary", "dictionary_title", "dictionary_groups_heading"),
    ("plant-names", "plant_names_title", "plant_names_hint"),
    ("guides", "guides_help_guides", "guides_help_guides_intro"),
    ("whats-new", "guides_help_whats_new", "guides_help_whats_new_intro"),
    ("care-kinds", "own_kinds_care_title", "own_kinds_care_hint"),
    ("care-intervals", "ci_title", "ci_add"),
    ("measure-kinds", "own_kinds_measure_title", "own_kinds_measure_hint"),
    ("own-fields", "plant_form_fields", "own_fields_hint"),
    ("public-page", "publish_title", "publish_intro"),
    ("tidy-up", "tidy_up_title", "tidy_up_intro"),
]
TABS = ("today", "plants", "propagate", "more")

# A page that says one of these has not opened, also when nothing crashed
FAILED = ("today_failed", "plants_failed", "plant_page_failed", "plant_form_failed", "prop_error", "rooms_failed",
          "ci_load_failed", "problems_app_read_failed", "synced_settings_unreadable",
          "supplies_failed", "away_failed", "tags_read_failed",
          "dictionary_could_not_load", "dictionary_collection_failed", "guides_help_failed")
OTHER_TEXTS = ("account", "plant_form_add", "plant_form_genus", "plants_back", "back",
               "tidy_up_removed_title", "tidy_screen_your_data")


class CheckFailed(Exception):
    """Something the app should have done didn't happen."""


@functools.lru_cache(maxsize=None)
def _read_texts(folder):
    found = {}
    for file in sorted((RES / folder).glob("*.xml")):
        for item in ET.parse(file).getroot().iter("string"):
            text = "".join(item.itertext()).strip().strip('"')
            found[item.get("name")] = re.sub(r"\\(['\"@?])", r"\1", text).replace("\\n", "\n")
    return tuple(found.items())


def texts(folder):
    """The app's plain texts by name, as they look on screen."""
    return dict(_read_texts(folder))


def example(now):
    """A small made up collection as a backup's data.json. The dates count back from today, so Today
    always has something on it."""
    def record(number, days=60, **fields):
        stamp = (now - datetime.timedelta(days=days)).isoformat()
        return {"id": f"abcdef00-1234-4567-89ab-{number:012d}", "createdAt": stamp, "updatedAt": stamp, **fields}

    def day(days):
        return (now - datetime.timedelta(days=days)).date().isoformat()

    room = record(1, name=ROOM)
    fern = record(10, nickname=PLANT, genus="Nephrolepis", species="exaltata", placeId=room["id"], waterAt=3)
    palm = record(11, nickname=FLAGGED, genus="Chamaedorea", placeId=room["id"], parentPlantId=fern["id"],
                  attention={"reason": "Yellow leaves", "since": day(3)})
    # The last one is added today, so the plant year has a card in it, also early in January
    more = [record(20 + n, days=0 if n == 11 else 60, nickname=f"Test plant {n + 1}", genus="Hoya",
                   cultivar="A long made up cultivar name")
            for n in range(12)]
    return {
        "version": 1,
        "app": "Stikling",
        "exportedAt": now.isoformat(),
        "places": [room, record(2, name="Test shelf", roomId=room["id"])],
        "plants": [fern, palm, *more],
        "careLogs": [record(100 + n, days=7 * n + 7, plantId=fern["id"], occurredOn=day(7 * n + 7), kind="Watered")
                     for n in range(5)],
        "propagations": [record(200, days=20, nickname=CUTTING, genus="Epipremnum", parentPlantId=fern["id"],
                                type="Cutting", medium="Water", startedOn=day(20), initialCount=3, stage="Started")],
        # Without a botanical name, since the list shows the everyday name for one that has it
        "wishes": [record(300, name=WISH)],
    }


def nodes(xml):
    """What uiautomator sees on the screen: the text, the app it belongs to and its place."""
    found = []
    for node in ET.fromstring(xml[xml.index("<?xml"):xml.rindex(">") + 1]).iter("node"):
        left, top, right, bottom = map(int, re.findall(r"-?\d+", node.get("bounds")))
        found.append({
            "texts": {t for t in (node.get("text"), node.get("content-desc")) if t},
            "app": node.get("package"), "class": node.get("class"),
            "left": left, "top": top, "right": right, "bottom": bottom,
        })
    return found


def matching(screen, text, whole=True):
    """The app's nodes with this text that take up room on the screen, from the top down."""
    return sorted(
        (n for n in screen
         if n["app"] == APP and n["right"] > n["left"] and n["bottom"] > n["top"]
         and any(text == t or not whole and text in t for t in n["texts"])),
        key=lambda n: n["top"],
    )


def other_app_hangs(screen):
    """The Wait button when Android says that another app isn't responding. The setting that hides these
    dialogs comes too late for an app that hung while the emulator started. Nothing for the app itself,
    since that is a fault to be seen."""
    others = [n for n in screen if n["app"] != APP]
    hung = [t for n in others for t in n["texts"] if t.endswith("isn't responding")]
    if not hung or any(t.startswith("Stikling") for t in hung):
        return None
    return next((n for n in others if "Wait" in n["texts"]), None)


def newest(folder, pattern):
    """The file in the newest version of a part of the Android SDK, such as platforms/android-37.0/android.jar."""
    found = [(tuple(map(int, re.findall(r"\d+", file.relative_to(folder).parts[0]))), file)
             for file in folder.glob(pattern)]
    if not found:
        raise OSError(f"{folder} has no {pattern}")
    return max(found)[1]


class ScreenReader:
    """ScreenReader.java running on the emulator. It gives the same as uiautomator dump, which takes seconds to
    start each time, while this one answers at once."""

    JAR = "/data/local/tmp/stikling-screen.jar"

    def __init__(self, serial):
        self.device = ["adb", "-s", serial]
        with tempfile.TemporaryDirectory() as folder:
            subprocess.run([*self.device, "push", self.build(pathlib.Path(folder)), self.JAR],
                           check=True, capture_output=True, timeout=60)
        self.process = subprocess.Popen(
            [*self.device, "shell", "-T", f"CLASSPATH={self.JAR}:/system/framework/uiautomator.jar "
                                          "exec app_process / ScreenReader 2>&1"],
            stdin=subprocess.PIPE, stdout=subprocess.PIPE)
        self.lines = queue.Queue()
        threading.Thread(target=self.listen, daemon=True).start()
        try:
            said = []
            while (line := self.next(60)) != "ready":
                said.append(line)
        except OSError:
            self.close()
            raise OSError("it didn't start: " + " ".join(said)[-300:]) from None

    @staticmethod
    def build(folder):
        sdk = os.environ.get("ANDROID_HOME") or os.environ.get("ANDROID_SDK_ROOT")
        java, javac = shutil.which("java"), shutil.which("javac")
        if not (sdk and java and javac):
            raise OSError("ANDROID_HOME, java and javac are needed to build it")
        android = newest(pathlib.Path(sdk) / "platforms", "android-*/android.jar")
        d8 = newest(pathlib.Path(sdk) / "build-tools", "*/lib/d8.jar")
        source = pathlib.Path(__file__).with_name("ScreenReader.java")
        jar = folder / "reader.jar"
        for command in ([javac, "--release", "11", "-cp", android, "-d", folder, source],
                        [java, "-cp", d8, "com.android.tools.r8.D8", "--min-api", "26", "--lib", android,
                         "--output", jar, folder / "ScreenReader.class"]):
            done = subprocess.run(command, capture_output=True, timeout=120)
            if done.returncode:
                raise OSError(done.stderr.decode("utf-8", "replace")[-300:])
        return jar

    def listen(self):
        for line in self.process.stdout:
            self.lines.put(line.decode("utf-8", "replace").strip())
        self.lines.put(None)

    def next(self, seconds):
        try:
            line = self.lines.get(timeout=seconds)
        except queue.Empty:
            raise OSError(f"no answer in {seconds} s") from None
        if line is None:
            raise OSError("it stopped")
        return line

    def read(self):
        self.process.stdin.write(b"\n")
        self.process.stdin.flush()
        return self.next(30)

    def close(self):
        """Ends it on the emulator too, since only one program at a time can read the screen."""
        self.process.kill()
        subprocess.run([*self.device, "shell", f"pkill -f '[S]creenReader'; rm -f {self.JAR}"],
                       capture_output=True, timeout=60)


class Emulator:
    # How long the app gets to react to a tap before the screen is read, so it isn't the old screen
    REACTS = 0.45
    # A page that hasn't changed for this long has loaded, so what isn't on it has to be further down
    STILL = 1.5
    reader = None
    acted = 0.0
    # The screen's size, which only changes when the phone is turned or its size is set, so it is asked for once
    _display_size = None
    # When the screen was last read, so a reading a tap has not changed is used again
    read_at = 0.0
    reads = 0
    swipes = 0

    def __init__(self, serial, out):
        if not re.fullmatch(r"emulator-\d+", serial):
            raise SystemExit(f"{serial} is not an emulator. This check removes the app and its records.")
        self.serial, self.out = serial, out
        # Reading the screen is what takes the time, so the last reading is used again while it is fresh
        self.last = []

    def adb(self, *args, data=None, check=True, timeout=120):
        done = subprocess.run(["adb", "-s", self.serial, *args], input=data, capture_output=True, timeout=timeout)
        answer = (done.stdout + (b"" if done.returncode == 0 else done.stderr)).decode("utf-8", "replace").strip()
        if check and done.returncode:
            raise CheckFailed(f"adb {' '.join(args)[:120]}: {answer[-400:]}")
        return answer

    def shell(self, command, **more):
        answer = self.adb("shell", command, **more)
        if command.startswith(("input ", "am ", "cmd ", "settings ", "wm ")):
            self.acted = time.monotonic()
            self.read_at = 0.0
        if command.startswith("input swipe "):
            self.swipes += 1
        if command.startswith("wm ") or "user_rotation" in command:
            self._display_size = None
        return answer

    def display_size(self):
        """The screen's width and height, kept until the phone is turned or its size is set."""
        if self._display_size is None:
            size = self.shell("dumpsys window displays | grep -oE 'cur=[0-9]+x[0-9]+' | head -1")
            dims = tuple(map(int, re.findall(r"\d+", size)))
            if len(dims) != 2:
                raise CheckFailed(f"couldn't read the screen size: {size!r}")
            self._display_size = dims
        return self._display_size

    def read_faster(self):
        """Reads the screen with ScreenReader from here on, when it can be built and started."""
        try:
            self.reader = ScreenReader(self.serial)
            print("The screen is read by ScreenReader")
        except (OSError, subprocess.SubprocessError) as error:
            print(f"The screen is read by uiautomator, which is slower. ScreenReader: {error}")

    def close(self):
        if self.reader:
            self.reader.close()
            self.reader = None

    def read(self):
        if self.reader:
            time.sleep(max(0.0, self.acted + self.REACTS - time.monotonic()))
            try:
                return self.reader.read()
            except OSError as error:
                print(f"ScreenReader failed, so uiautomator reads the screen: {error}")
                self.close()
        return self.adb("exec-out", "uiautomator dump --compressed /dev/tty", check=False)

    def screen(self):
        # It gives up while something moves, so it gets a few tries. ScreenReader can answer at once, so it gets time too.
        tries, end = 0, time.monotonic() + 25
        while tries < 8 or self.reader and time.monotonic() < end:
            tries += 1
            xml = self.read()
            if "<?xml" in xml and "</hierarchy>" in xml:
                self.last = nodes(xml)
                wait = other_app_hangs(self.last)
                if not wait:
                    self.read_at, self.reads = time.monotonic(), self.reads + 1
                    return self.last
                self.tap(wait)
            time.sleep(0.5)
        raise CheckFailed("the screen couldn't be read: " + xml[-200:])

    def wait_for(self, text, whole=True, seconds=30):
        end = time.monotonic() + seconds
        while True:
            found = matching(self.screen(), text, whole)
            if found:
                return found
            if time.monotonic() > end:
                seen = " | ".join(sorted({t for n in self.last for t in n["texts"]}))[:400]
                raise CheckFailed(f'"{text}" is not on the screen after {seconds} s. It has: {seen or "no text"}')
            time.sleep(0.3)

    def tap(self, node):
        self.shell(f"input tap {(node['left'] + node['right']) // 2} {(node['top'] + node['bottom']) // 2}")

    def wait_gone(self, text, seconds=30):
        end = time.monotonic() + seconds
        while matching(self.screen(), text):
            if time.monotonic() > end:
                raise CheckFailed(f'"{text}" is still on the screen after {seconds} s')
            time.sleep(0.3)

    def fresh(self):
        """The screen as it was read, without reading it again, when nothing has changed it since."""
        if self.last and self.read_at > self.acted:
            return self.last
        return self.screen()

    def find(self, text, whole=False, wait=4, clear=True):
        """Finds a text on the page, further down too, and moves it away from the bars at the edges.
        Pages open at the top, and More where it was left, so it looks downwards first. A text that is on the
        screen at the top edge is scrolled up into the middle, and a page that ends before the text is there is
        looked over once more from its top, since swipes can have carried it past a page that was still loading
        or still moving. On a page with two columns it only scrolls the one on the right. It gives up when the
        page has stood still for 30 seconds. Without clear it takes a text anywhere on the screen, so it isn't
        scrolled to the middle for nothing."""
        width, height = self.display_size()
        scroll = f"input swipe {width // 2} {int(height * 0.65)} {width // 2} {int(height * 0.3)} 560"
        back = f"input swipe {width // 2} {int(height * 0.3)} {width // 2} {int(height * 0.7)} 560"

        def middle(node):
            return (node["top"] + node["bottom"]) / 2

        before = None
        start = time.monotonic()
        end = start + 30
        # The page may still be loading, so it isn't scrolled at once unless the caller already waited for it
        screen = self.fresh()
        still, seen = time.monotonic(), screen
        while not matching(screen, text, whole):
            now = time.monotonic()
            if now >= start + wait or now >= still + self.STILL:
                break
            time.sleep(0.2)
            screen = self.screen()
            if screen != seen:
                still, seen = time.monotonic(), screen
        # How many swipes in a row have left the page where it was
        unchanged = 0
        # Whether a swipe has moved the page at all here, and whether it has been looked over from its top again
        changed, again = False, False
        while True:
            found = matching(screen, text, whole)
            in_view = [n for n in found if not clear or height * 0.15 < middle(n) < height * 0.75]
            if in_view:
                return in_view[0]
            now = time.monotonic()
            if screen != before:
                end = min(now + 30, start + 300)
            # The text is on the screen but up at the top edge, so looking further down would only take it out
            # of view again. Scrolling up brings it into the middle.
            if found and middle(found[0]) <= height * 0.15:
                if now > end or unchanged >= 2:
                    return found[0]
                before = screen
                self.shell(back)
                if not self.reader:
                    time.sleep(0.4)
                moved = self.screen()
                changed = changed or moved != screen
                unchanged = 0 if moved != screen else unchanged + 1
                screen = moved
                continue
            # A page that doesn't move is at its end, or not loaded yet
            if screen == before and found or now > end:
                break
            # With no wait the page has loaded, so two swipes that change nothing mean it is at its end
            if wait == 0 and unchanged >= 2:
                break
            # The page has moved and then stopped, though the text isn't there. It can have been carried past
            # while the page was loading or still moving, so it is looked over from its top once before the
            # end of the page is taken for the answer.
            if not found and changed and unchanged >= 2 and not again and wait > 0:
                again, unchanged = True, 0
                while unchanged < 2 and time.monotonic() <= end:
                    self.shell(back)
                    if not self.reader:
                        time.sleep(0.4)
                    moved = self.screen()
                    unchanged = 0 if moved != screen else unchanged + 1
                    screen = moved
                unchanged, before = 0, None
                continue
            before = screen
            self.shell(scroll)
            if not self.reader:
                time.sleep(0.4)
            moved = self.screen()
            changed = changed or moved != screen
            unchanged = 0 if moved != screen else unchanged + 1
            screen = moved
        # The end of the page, so what is there can't come further up
        if found:
            return found[0]
        raise CheckFailed(f'"{text}" is not on the page, also further down')

    def to_top(self, text, seconds=60):
        """Scrolls up until [text], which is at the top of the page, is on the screen."""
        width, height = self.display_size()
        end = time.monotonic() + seconds
        while not matching(self.fresh(), text):
            if time.monotonic() > end:
                raise CheckFailed(f'"{text}" is not at the top of the page after {seconds} s')
            self.shell(f"input swipe {width // 2} {int(height * 0.3)} {width // 2} {int(height * 0.7)} 200")
            if not self.reader:
                time.sleep(0.4)

    def picture(self, name):
        done = subprocess.run(["adb", "-s", self.serial, "exec-out", "screencap", "-p"], capture_output=True, timeout=60)
        self.out.mkdir(parents=True, exist_ok=True)
        (self.out / f"{name}.png").write_bytes(done.stdout)

    def running(self):
        return self.shell(f"pidof {APP}", check=False)

    def crash(self, since=None):
        """What the log says about a crash of the app, or that it stopped answering. Since is a time as
        logcat's -T takes it, for a log that may not be cleared."""
        after = ("-T", f"'{since}'") if since else ()
        log = self.adb("logcat", "-d", "-b", "crash,system", "-v", "brief", *after, check=False)
        lines = log.splitlines()
        for at, line in enumerate(lines):
            if f"Process: {APP}" in line or f"ANR in {APP}" in line:
                return "\n".join(lines[max(0, at - 1):at + 15])
        return None

    def start(self):
        self.shell(f"am start -W -a android.intent.action.MAIN -c android.intent.category.LAUNCHER -n {APP}/.MainActivity")

    def look(self, language, dark, size, side):
        self.shell(f"am force-stop {APP}")
        self.shell(f"cmd locale set-app-locales {APP} --user 0 --locales {LANGUAGES[language][1]}")
        self.shell(f"cmd uimode night {'yes' if dark else 'no'}")
        self.shell(f"settings put system font_scale {size}")
        self.turn(side)

    def turn(self, side):
        self.shell("settings put system accelerometer_rotation 0")
        self.shell(f"settings put system user_rotation {1 if side else 0}")
        self._display_size = None
        time.sleep(1)


class Walk:
    """One look at every page, in one language and one shape of the screen."""

    def __init__(self, phone, name, language):
        self.phone, self.name, self.text = phone, name, texts(LANGUAGES[language][0])
        self.count = 0
        self.tabs = {}
        # How long each page took, so the slowest ones can be named at the end
        self.timings = []

    def start(self):
        self.phone.start()
        # The menu isn't there to be tapped until the app has drawn it
        self.tabs = {}

    def tab(self, name):
        # The menu stays where it is while the phone isn't turned. A tab's name can also be a heading
        # on the page, and the menu is at the bottom.
        if not self.tabs:
            self.phone.wait_for(self.text[name])
            self.tabs = {tab: matching(self.phone.last, self.text[tab])[-1] for tab in TABS}
        self.phone.tap(self.tabs[name])

    def seen(self, page, text=None):
        """Finds what the page has to show, takes its picture and checks that it isn't an error."""
        self.count += 1
        started = time.monotonic()
        try:
            # The text is only looked for, so the page isn't scrolled to bring it to the middle
            self.phone.find(text, clear=False) if text else self.phone.screen()
        finally:
            self.phone.picture(f"{self.name}-{self.count:02d}-{page}")
            self.timings.append((page, time.monotonic() - started))
        screen = self.phone.last
        for failed in FAILED:
            if matching(screen, self.text[failed]):
                raise CheckFailed(f'{page} says "{self.text[failed]}"')
        if not any(n["app"] == APP for n in screen):
            raise CheckFailed(f"{page}: the app is not on the screen")

    def open_more(self):
        """Opens the list under More from another tab, which starts it at the top."""
        # The tab that is already open keeps its page, so go by another one
        self.tab("today")
        self.tab("more")

    def back_from(self, text):
        """Goes back from the page that shows [text], so the list it was opened from is where it was left."""
        self.phone.shell("input keyevent KEYCODE_BACK")
        self.phone.wait_gone(text)

    def open_more_at_top(self):
        self.open_more()
        self.phone.to_top(self.text["account"])

    def pages(self):
        self.start()
        self.seen("today", FLAGGED)
        self.tab("plants")
        self.seen("plants", PLANT)
        # The fixture has one named room and plants without a room, so the list starts at the room picker.
        self.phone.to_top(self.text["wp_water_title"])
        self.phone.tap(self.phone.find(self.text["wp_water_title"], whole=True))
        self.seen("water-rooms", self.text["wp_water_all_rooms"])
        self.phone.tap(self.phone.find(self.text["wp_water_all_rooms"], whole=True))
        self.seen("water-plants", self.text["wp_water_how_you_check"])
        self.phone.shell("input keyevent KEYCODE_BACK")
        self.phone.wait_for(self.text["wp_water_title"])
        self.phone.tap(self.phone.find(FLAGGED))
        # The list shows the name too, so it is the button back that proves that the page opened
        self.phone.wait_for(self.text["plants_back"])
        self.seen("plant", FLAGGED)
        # Story and family are on the plant's own page, not rows in More.
        self.phone.to_top(self.text["plants_back"])
        self.phone.tap(self.phone.wait_for(self.text["plant_form_actions"])[0])
        self.phone.tap(self.phone.find(self.text["story_share_and_print"]))
        self.phone.tap(self.phone.find(self.text["plant_story_menu_title"]))
        self.seen("plant-story", self.text["plant_story_your_words"])
        self.phone.shell("input keyevent KEYCODE_BACK")
        self.phone.wait_for(self.text["plants_back"])
        self.phone.tap(self.phone.find(self.text["story_family_tree_link"], whole=True))
        self.seen("plant-family", self.text["plant_story_family_title_of"].replace("%1$s", FLAGGED))
        self.phone.shell("input keyevent KEYCODE_BACK")
        self.phone.wait_for(self.text["plants_back"])
        self.tab("propagate")
        self.seen("propagations", CUTTING)
        self.phone.tap(self.phone.find(CUTTING))
        self.phone.wait_for(self.text["back"])
        self.seen("propagation", CUTTING)
        self.tab("more")
        self.seen("more", self.text["rooms_title"])
        self.open_more_at_top()
        for page, row, expected in MORE:
            # Back keeps the place on More, and the rows are in order, so the next one is on the screen or further down
            try:
                found = self.phone.find(self.text[row], whole=True, wait=0)
            except CheckFailed:
                # The place can have been lost, so look again from the top
                self.open_more_at_top()
                found = self.phone.find(self.text[row], whole=True, wait=0)
            self.phone.tap(found)
            shown = self.text.get(expected, expected)
            self.seen(page, shown)
            if page == "rooms":
                about = self.text["rooms_more_about"].replace("%1$s", ROOM)
                self.phone.tap(self.phone.find(ROOM))
                self.phone.tap(self.phone.wait_for(about)[0])
                self.phone.tap(self.phone.find(self.text["plant_story_spot_history_page_title"]))
                self.seen("spot-history", self.text["plant_story_spot_history_title"].replace("%1$s", ROOM))
                self.phone.shell("input keyevent KEYCODE_BACK")
                self.phone.wait_for(about)
                self.back_from(about)
            self.back_from(shown)

    def stocktake_tidy_back(self):
        """Uses real Back rather than starting a fresh More tab. The synthetic collection is never edited."""
        def back_to(opened, target):
            self.phone.shell("input keyevent KEYCODE_BACK")
            self.phone.wait_gone(self.text[opened])
            self.phone.wait_for(self.text[target])

        self.start()
        self.tab("plants")
        self.phone.tap(self.phone.find(self.text["today_stocktake"], whole=True))
        self.seen("stocktake-plants", self.text["stocktake_intro"])
        back_to("stocktake_intro", "today_stocktake")
        self.phone.wait_for(self.text["plant_form_add"])
        self.open_more_at_top()
        self.phone.tap(self.phone.find(self.text["today_stocktake"], whole=True))
        self.seen("stocktake", self.text["stocktake_intro"])
        back_to("stocktake_intro", "today_stocktake")  # The same row, with no swipe.
        self.phone.tap(self.phone.find(self.text["tidy_up_title"], whole=True))
        self.seen("tidy-up", self.text["tidy_up_intro"])
        self.phone.tap(self.phone.find(self.text["tidy_up_removed_title"], whole=True))
        self.phone.wait_for(self.text["recently_removed_removed_empty"])
        back_to("recently_removed_removed_empty", "tidy_up_removed_title")
        back_to("tidy_up_intro", "tidy_up_title")
        self.open_more_at_top()
        self.phone.tap(self.phone.find(self.text["settings"], whole=True))
        self.phone.wait_for(self.text["settings_part_nav"])
        self.phone.tap(self.phone.find(self.text["tidy_up_title"], whole=True))
        self.seen("tidy-settings", self.text["tidy_up_intro"])
        back_to("tidy_up_intro", "tidy_up_title")
        self.phone.wait_for(self.text["tidy_screen_your_data"])
        self.phone.tap(self.phone.find(self.text["recently_removed_removed_title"], whole=True))
        self.phone.wait_for(self.text["recently_removed_removed_empty"])
        back_to("recently_removed_removed_empty", "tidy_screen_your_data")

    def form(self):
        """A half typed plant survives a turn of the phone and a stop by Android, and then it is saved."""
        name, add = "Testgenus", self.text["plant_form_add"]
        self.start()
        self.tab("plants")
        self.phone.tap(self.phone.wait_for(add)[0])
        self.phone.tap(self.phone.wait_for(self.text["plant_form_genus"])[0])
        self.phone.shell(f"input text {name}")
        self.seen("typed", name)
        self.phone.turn(True)
        self.seen("turned", name)
        self.phone.turn(False)
        self.phone.find(name)
        self.phone.shell("input keyevent KEYCODE_HOME")
        end = time.monotonic() + 30
        while self.phone.running():
            # Android only stops an app that has been in the background for a moment
            time.sleep(1)
            self.phone.shell(f"am kill {APP}")
            if time.monotonic() > end:
                raise CheckFailed("Android didn't stop the app, so what it keeps wasn't tried")
        self.start()
        self.seen("after-a-stop", name)
        # The title says the same as the button at the bottom
        self.phone.tap(self.phone.wait_for(add)[-1])
        self.phone.wait_gone(add)
        self.phone.shell(f"am force-stop {APP}")
        self.start()
        self.tab("plants")
        self.seen("saved", name)


# Each part by name: the language, dark mode, the text size, whether the phone is on its side, and what is done
RUNS = {
    "english-light": (("en", False, "1.0", False), Walk.pages),
    "danish-dark": (("da", True, "1.0", False), Walk.pages),
    "danish-large-text": (("da", False, "2.0", False), Walk.pages),
    "danish-large-text-on-its-side": (("da", True, "2.0", True), Walk.pages),
    "english-on-its-side": (("en", False, "1.0", True), Walk.pages),
    "stocktake-tidy-back": (("da", False, "1.0", False), Walk.stocktake_tidy_back),
    "form": (("en", False, "1.0", False), Walk.form),
}


def prepare(phone, apk):
    phone.shell("wm size 1080x2376")
    phone.shell("wm density 420")
    # The emulator's own apps can be slow to answer on a busy machine, and their dialog covers the app
    phone.shell("settings put global hide_error_dialogs 1")
    # An emulator counts as having a keyboard of its own, and then the one on the screen stays away
    phone.shell("settings put secure show_ime_with_hard_keyboard 1")
    phone.adb("uninstall", APP, check=False)
    phone.adb("install", str(apk), timeout=300)
    data = json.dumps(example(datetime.datetime.now(datetime.timezone.utc))).encode()
    phone.shell(f"run-as {APP} mkdir -p files/debug-import")
    phone.shell(f"run-as {APP} sh -c 'cat > files/debug-import/data.json'", data=data)
    phone.adb("logcat", "-b", "all", "-c", check=False)
    start = f"am start -W -n {APP}/{APP}.debug.DebugImportActivity"
    print(phone.shell(start), flush=True)
    try:
        phone.wait_for("Imported.", whole=False, seconds=60)
    except CheckFailed as e:
        phone.picture("import-FAILED")
        crash = phone.crash()
        if crash or "The import failed" in str(e):
            raise CheckFailed(f"{e}\n{crash or ''}") from e
        # An emulator that has just started sometimes never gets there, though nothing is wrong with the app
        print(f"The import is started again. {e}", flush=True)
        phone.shell(f"am force-stop {APP}")
        phone.shell(start)
        phone.wait_for("Imported.", whole=False, seconds=60)


def restore(phone):
    """Puts the emulator's own settings back, for one that is used for other things too."""
    for command in ("wm size reset", "wm density reset", "settings delete global hide_error_dialogs",
                    "settings delete secure show_ime_with_hard_keyboard", "settings put system font_scale 1.0",
                    "cmd uimode night no", "settings put system user_rotation 0",
                    "settings put system accelerometer_rotation 1"):
        phone.shell(command, check=False)


def run(phone, args):
    """Runs the parts one by one and gives the names of those that failed."""
    prepare(phone, args.apk)
    problems = []
    for name in args.only:
        (language, dark, size, side), part = RUNS[name]
        started = time.monotonic()
        reads, swipes = phone.reads, phone.swipes
        walk = Walk(phone, name, language)
        problem = None
        try:
            phone.look(language, dark, size, side)
            part(walk)
        except (CheckFailed, subprocess.TimeoutExpired) as e:
            problem = str(e)
            phone.picture(f"{name}-FAILED")
        crash = phone.crash()
        if crash:
            problem = f"{problem or 'the app crashed'}\n{crash}"
            phone.adb("logcat", "-b", "all", "-c", check=False)
        print(f"{'FAILED' if problem else 'ok':6} {name} ({time.monotonic() - started:.0f} s)", flush=True)
        if walk.timings:
            pages = sorted(walk.timings, key=lambda timing: timing[1], reverse=True)[:5]
            print("       slowest: " + ", ".join(f"{page} {took:.1f} s" for page, took in pages)
                  + f"; {phone.reads - reads} reads, {phone.swipes - swipes} swipes", flush=True)
        if problem:
            print("       " + problem.replace("\n", "\n       "), flush=True)
            problems.append(name)
    return problems


def main():
    parser = argparse.ArgumentParser(description="Tries the Android app on an emulator.")
    parser.add_argument("apk", type=pathlib.Path)
    parser.add_argument("--serial", default="emulator-5554")
    parser.add_argument("--only", nargs="+", choices=RUNS, default=list(RUNS), help="the parts to run, all by default")
    parser.add_argument("--out", type=pathlib.Path, default=pathlib.Path("emulator-shots"))
    args = parser.parse_args()
    phone = Emulator(args.serial, args.out)
    # adb also calls a phone emulator-5554 when it is reached through a forwarded port
    if phone.shell("getprop ro.hardware") not in ("ranchu", "goldfish"):
        raise SystemExit(f"{phone.serial} is not an emulator. This check removes the app and its records.")
    phone.read_faster()
    try:
        problems = run(phone, args)
    finally:
        phone.close()
        restore(phone)
    print(f"Pictures are in {args.out}")
    return 1 if problems else 0


if __name__ == "__main__":
    sys.exit(main())
