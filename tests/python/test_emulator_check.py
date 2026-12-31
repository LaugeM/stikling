"""Tests for tools/phone/emulator_check.py: what it looks for in the Android app and how it reads the screen.
They need no emulator. Run from the repository root with: python -m unittest
"""
import contextlib
import datetime
import importlib.util
import io
import pathlib
import re
import tempfile
import unittest
import unittest.mock

ROOT = pathlib.Path(__file__).resolve().parents[2]
spec = importlib.util.spec_from_file_location("emulator_check", ROOT / "tools" / "phone" / "emulator_check.py")
check = importlib.util.module_from_spec(spec)
spec.loader.exec_module(check)

SCREEN = """UI hierarchy dumped to: /dev/tty
<?xml version='1.0' encoding='UTF-8' standalone='yes' ?><hierarchy rotation="0">
<node text="" content-desc="" class="a" package="app.stikling" bounds="[0,0][1080,2376]">
<node text="Plants" content-desc="" class="a" package="app.stikling" bounds="[270,2200][540,2300]" />
<node text="Plants" content-desc="" class="a" package="app.stikling" bounds="[40,300][400,400]" />
<node text="Plants" content-desc="" class="a" package="app.stikling" bounds="[0,0][0,0]" />
<node text="Plants" content-desc="" class="a" package="com.android.systemui" bounds="[0,0][90,90]" />
<node text="" content-desc="Photo of Test fern" class="a" package="app.stikling" bounds="[40,500][400,900]" />
</node></hierarchy>
"""


class EmulatorCheckTests(unittest.TestCase):
    def test_every_text_it_looks_for_is_in_the_app_in_both_languages(self):
        names = {*check.TABS, *check.FAILED, *check.OTHER_TEXTS, *(row for _, row, _ in check.MORE),
                 *(shown for _, _, shown in check.MORE if shown not in (check.ROOM, check.WISH))}
        for folder, _ in check.LANGUAGES.values():
            texts = check.texts(folder)
            for name in names:
                with self.subTest(folder=folder, name=name):
                    self.assertTrue(texts.get(name))

    def test_texts_are_read_as_they_look_on_screen(self):
        self.assertEqual("Today couldn't be read. What you have saved is still on this device.",
                         check.texts("values")["today_failed"])

    def test_only_the_apps_own_texts_on_the_screen_count_from_the_top_down(self):
        found = check.matching(check.nodes(SCREEN), "Plants")
        self.assertEqual([300, 2200], [node["top"] for node in found])

    def test_a_description_counts_as_a_text(self):
        screen = check.nodes(SCREEN)
        self.assertEqual([], check.matching(screen, "Test fern"))
        self.assertEqual(1, len(check.matching(screen, "Test fern", whole=False)))

    def test_a_page_that_says_it_could_not_be_read_fails(self):
        failed = check.texts("values")["today_failed"].replace("'", "&apos;")
        phone = check.Emulator("emulator-5554", pathlib.Path("shots"))
        phone.picture = lambda name: None
        phone.adb = lambda *args, **more: SCREEN.replace("Photo of Test fern", failed)
        with self.assertRaisesRegex(check.CheckFailed, "today says"):
            check.Walk(phone, "look", "en").seen("today")

    def test_only_a_crash_of_the_app_itself_counts(self):
        phone = check.Emulator("emulator-5554", pathlib.Path("shots"))
        log = "E/AndroidRuntime( 99): FATAL EXCEPTION: main\nE/AndroidRuntime( 99): Process: {}, PID: 99\nE/AndroidRuntime( 99): Oh no"
        phone.adb = lambda *args, **more: log.format("com.android.phone")
        self.assertIsNone(phone.crash())
        phone.adb = lambda *args, **more: log.format("app.stikling")
        self.assertIn("Oh no", phone.crash())

    def test_a_dialog_about_another_app_is_answered_but_not_one_about_the_app_itself(self):
        def dialog(name):
            return SCREEN.replace("</node></hierarchy>", f"""
<node text="{name} isn't responding" content-desc="" class="a" package="android" bounds="[100,900][900,1000]" />
<node text="Wait" content-desc="" class="a" package="android" bounds="[100,1200][900,1300]" />
</node></hierarchy>""")

        for name, taps in (("Quickstep", ["input tap 500 1250"]), ("Stikling", [])):
            with self.subTest(name=name), unittest.mock.patch.object(check.time, "sleep"):
                phone = check.Emulator("emulator-5554", pathlib.Path("shots"))
                tapped = []
                phone.shell = lambda command, **more: tapped.append(command)
                phone.adb = lambda *args, **more: SCREEN if tapped else dialog(name)
                phone.screen()
                self.assertEqual(taps, tapped)

    def test_it_refuses_a_real_phone(self):
        for serial in ("192.0.2.7:5555", "1a2b3c4d", ""):
            with self.subTest(serial=serial), self.assertRaises(SystemExit):
                check.Emulator(serial, pathlib.Path("shots"))

    def test_it_refuses_a_real_phone_that_adb_calls_an_emulator(self):
        asked = []
        with unittest.mock.patch.object(check.Emulator, "adb", lambda phone, *args, **more: asked.append(args) or "qcom"), \
                unittest.mock.patch("sys.argv", ["emulator_check.py", "app.apk"]), self.assertRaises(SystemExit):
            check.main()
        # Nothing on it is changed, not even to tidy up
        self.assertEqual([("shell", "getprop ro.hardware")], asked)

    def test_the_reader_is_used_until_it_fails_and_waits_for_a_tap_to_work(self):
        phone = check.Emulator("emulator-5554", pathlib.Path("shots"))
        asked, slept = [], []
        phone.adb = lambda *args, **more: asked.append(args[-1]) or SCREEN
        phone.reader = reader = unittest.mock.Mock()
        reader.read.side_effect = ["something kept moving", SCREEN, OSError("it stopped")]
        with unittest.mock.patch.object(check.time, "monotonic", lambda: 50.0), \
                unittest.mock.patch.object(check.time, "sleep", slept.append), contextlib.redirect_stdout(io.StringIO()):
            phone.shell("input tap 1 1")
            self.assertEqual(check.nodes(SCREEN), phone.screen())
            self.assertAlmostEqual(phone.REACTS, slept[0])
            self.assertEqual(["input tap 1 1"], asked)
            self.assertEqual(check.nodes(SCREEN), phone.screen())
        self.assertIn("uiautomator", asked[-1])
        reader.close.assert_called_once()
        self.assertIsNone(phone.reader)

    def test_the_check_goes_on_when_the_reader_cannot_be_built(self):
        phone = check.Emulator("emulator-5554", pathlib.Path("shots"))
        said = io.StringIO()
        with unittest.mock.patch.dict("os.environ", {"ANDROID_HOME": "", "ANDROID_SDK_ROOT": ""}), \
                contextlib.redirect_stdout(said):
            phone.read_faster()
        self.assertIsNone(phone.reader)
        self.assertIn("ANDROID_HOME", said.getvalue())

    def test_the_newest_part_of_the_sdk_is_used(self):
        with tempfile.TemporaryDirectory() as folder:
            for version in ("9.0.0", "36.1.0", "37.0.0"):
                (pathlib.Path(folder) / version).mkdir()
                (pathlib.Path(folder) / version / "d8.jar").touch()
            self.assertEqual("37.0.0", check.newest(pathlib.Path(folder), "*/d8.jar").parent.name)
            with self.assertRaises(OSError):
                check.newest(pathlib.Path(folder), "*/other.jar")

    def test_a_page_that_loads_slowly_is_waited_for(self):
        phone = check.Emulator("emulator-5554", pathlib.Path("shots"))
        clock = [0.0]

        def adb(*args, **more):
            clock[0] += 1
            if "dumpsys" in args[-1]:
                return "cur=1080x2376"
            return SCREEN if clock[0] > 15 else SCREEN.replace("Photo of Test fern", "Loading")

        phone.adb = adb
        with unittest.mock.patch.object(check.time, "monotonic", lambda: clock[0]), \
                unittest.mock.patch.object(check.time, "sleep", lambda seconds: None):
            self.assertEqual(500, phone.find("Test fern")["top"])
            with self.assertRaises(check.CheckFailed):
                phone.find("Not there")

    def test_find_with_zero_wait_scrolls_immediately_without_waiting(self):
        phone = check.Emulator("emulator-5554", pathlib.Path("shots"))
        calls = []

        def adb(*args, **more):
            calls.append(args[-1])
            if "dumpsys" in args[-1]:
                return "cur=1080x2376"
            if any("input swipe" in c for c in calls):
                return SCREEN
            return SCREEN.replace("Photo of Test fern", "Other row")

        phone.adb = adb
        with unittest.mock.patch.object(check.time, "sleep", lambda seconds: None):
            self.assertEqual(500, phone.find("Test fern", wait=0)["top"])
        dumps = [c for c in calls if "uiautomator" in c]
        self.assertEqual(2, len(dumps))

    def long_page(self, rows):
        """A phone where each scroll shows the next row and every command takes two seconds."""
        phone = check.Emulator("emulator-5554", pathlib.Path("shots"))
        clock, at, reads = [0.0], [0], []

        def adb(*args, **more):
            clock[0] += 2
            if "dumpsys" in args[-1]:
                return "cur=1080x2376"
            if "input swipe" in args[-1]:
                at[0] = min(at[0] + 1, rows)
                return ""
            reads.append(at[0])
            return SCREEN.replace("Photo of Test fern", f"Row {at[0]}.")

        phone.adb = adb
        self.enterContext(unittest.mock.patch.object(check.time, "monotonic", lambda: clock[0]))
        self.enterContext(unittest.mock.patch.object(check.time, "sleep", lambda seconds: None))
        return phone, reads

    def test_a_long_page_is_scrolled_for_as_long_as_it_moves(self):
        phone, reads = self.long_page(40)
        self.assertEqual(500, phone.find("Row 40.", wait=0)["top"])
        self.assertEqual(list(range(41)), reads)
        with self.assertRaises(check.CheckFailed):
            phone.find("Not there", wait=0)

    def test_a_page_is_scrolled_up_until_its_top_shows(self):
        phone = check.Emulator("emulator-5554", pathlib.Path("shots"))
        clock, at, swipes = [0.0], [3], []

        def adb(*args, **more):
            clock[0] += 2
            if "dumpsys" in args[-1]:
                return "cur=1080x2376"
            if "input swipe" in args[-1]:
                _, _, _, start, _, stop, _ = args[-1].split()
                swipes.append(int(stop) - int(start))
                at[0] = max(at[0] - 1, 0)
                return ""
            return SCREEN.replace("Photo of Test fern", f"Row {at[0]}.")

        phone.adb = adb
        with unittest.mock.patch.object(check.time, "monotonic", lambda: clock[0]), \
                unittest.mock.patch.object(check.time, "sleep", lambda seconds: None):
            phone.to_top("Row 0.")
            self.assertEqual(3, len(swipes))
            self.assertTrue(all(way > 0 for way in swipes))
            with self.assertRaises(check.CheckFailed):
                phone.to_top("Not there")

    def walk_more(self, forgets):
        """Walks through More on a phone that keeps its place there, or loses it once by jumping to the end."""
        rows = [check.texts(check.LANGUAGES["en"][0])[row] for _, row, _ in check.MORE]
        opened, tops, tabs = [], [], []

        class Phone:
            place, forgotten = 5, not forgets

            def to_top(self, text):
                tops.append(text)
                if text == check.texts("values")["account"]:
                    self.place = 0

            def wait_for(self, text, **kwargs):
                return [text]

            def find(self, text, whole=False, wait=4):
                if text in rows and whole:
                    if rows.index(text) == 4 and not self.forgotten:
                        self.forgotten, self.place = True, len(rows)
                    if rows.index(text) < self.place:
                        raise check.CheckFailed(text)
                    self.place = rows.index(text)
                return text

            def tap(self, node):
                opened.append(node)

            def __getattr__(self, name):
                return lambda *args, **more: None

        walk = check.Walk(Phone(), "look", "en")
        walk.tab, walk.seen = tabs.append, lambda *args: None
        walk.pages()
        # A tab starts More over, so it is only used to begin at the top
        self.assertEqual(1 + tops.count(walk.text["account"]), tabs.count("more"))
        self.assertEqual(rows, [row for row in opened if row in rows])
        self.assertIn(walk.text["sitter_sheet_away_sitter_sheet"], opened)
        self.assertEqual([walk.text["wp_water_title"], walk.text["plants_back"]],
                         [top for top in tops if top != walk.text["account"]])
        water = [walk.text["wp_water_title"], walk.text["wp_water_all_rooms"]]
        self.assertEqual(water, [node for node in opened if node in water])
        self.assertEqual([
            walk.text["plant_form_actions"], walk.text["story_share_and_print"], walk.text["plant_story_menu_title"], walk.text["story_family_tree_link"],
            walk.text["rooms_more_about"].replace("%1$s", check.ROOM), walk.text["plant_story_spot_history_page_title"],
        ], [node for node in opened if node in {
            walk.text["plant_form_actions"], walk.text["story_share_and_print"], walk.text["plant_story_menu_title"], walk.text["story_family_tree_link"],
            walk.text["rooms_more_about"].replace("%1$s", check.ROOM), walk.text["plant_story_spot_history_page_title"],
        }])
        return tops.count(walk.text["account"])

    def test_more_is_gone_through_from_the_top_once_when_it_keeps_its_place(self):
        self.assertEqual(1, self.walk_more(forgets=False))

    def test_a_row_that_is_above_the_place_is_looked_for_from_the_top(self):
        self.assertEqual(2, self.walk_more(forgets=True))

    def test_the_import_is_started_once_more_but_not_when_the_app_failed(self):
        def prepare(first, crash=""):
            """What the first try shows. A second one works."""
            phone = check.Emulator("emulator-5554", pathlib.Path("shots"))
            phone.picture = lambda name: None
            clock, starts = [0.0], []

            def adb(*args, **more):
                clock[0] += 5
                if "DebugImportActivity" in args[-1]:
                    starts.append(args)
                if "crash,system" in args:
                    return crash
                return SCREEN.replace("Photo of Test fern", first if len(starts) == 1 else "Imported. 9 plants")

            phone.adb = adb
            with unittest.mock.patch.object(check.time, "monotonic", lambda: clock[0]), \
                    unittest.mock.patch.object(check.time, "sleep", lambda seconds: None), \
                    unittest.mock.patch("builtins.print"):
                check.prepare(phone, "app.apk")
            return len(starts)

        self.assertEqual(1, prepare("Imported. 9 plants"))
        self.assertEqual(2, prepare("Importing"))
        with self.assertRaisesRegex(check.CheckFailed, "The import failed: no room"):
            prepare("The import failed: no room")
        with self.assertRaisesRegex(check.CheckFailed, "Oh no"):
            prepare("Importing", "E/AndroidRuntime( 99): Process: app.stikling, PID: 99\nE/AndroidRuntime( 99): Oh no")

    def test_the_example_adds_a_plant_today_so_the_plant_year_has_cards_on_any_date(self):
        for month, date in ((1, 1), (1, 19), (7, 15), (12, 31)):
            now = datetime.datetime(2027, month, date, 12, tzinfo=datetime.timezone.utc)
            created = [plant["createdAt"][:10] for plant in check.example(now)["plants"]]
            self.assertIn(now.date().isoformat(), created)

    def test_propagation_results_is_known_by_a_text_that_shows_with_the_examples_cutting(self):
        self.assertTrue(check.example(datetime.datetime(2027, 3, 1, tzinfo=datetime.timezone.utc))["propagations"])
        looked_for = {route: text for route, _, text in check.MORE}
        self.assertEqual("plant_stats_stats_hint", looked_for["propagation-results"])

    def test_the_example_uses_the_backups_names_and_ids_of_its_own(self):
        example = check.example(datetime.datetime(2026, 11, 1, 12, tzinfo=datetime.timezone.utc))
        lists = (ROOT / "android/core/src/commonMain/kotlin/app/stikling/core/backup/BackupLists.kt").read_text(encoding="utf-8")
        records = {name: value for name, value in example.items() if isinstance(value, list)}
        self.assertEqual(set(), set(records) - set(re.findall(r'"(\w+)"', lists)))
        ids = [record["id"] for value in records.values() for record in value]
        self.assertEqual(len(ids), len(set(ids)))


if __name__ == "__main__":
    unittest.main()
