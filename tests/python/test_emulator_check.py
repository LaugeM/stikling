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
import time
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

MORE_PAGES = ROOT / "android" / "app" / "src" / "main" / "kotlin" / "app" / "stikling" / "MorePages.kt"
APPEARANCE = ROOT / "android" / "app" / "src" / "main" / "kotlin" / "app" / "stikling" / "AppearanceSettings.kt"


def more_rows():
    """The rows on More in the order the app draws them: the ones above the groups, then each group of
    moreEntries in the order MorePage goes through MoreGroup.entries."""
    pages = MORE_PAGES.read_text(encoding="utf-8")
    appearance = APPEARANCE.read_text(encoding="utf-8")
    body = appearance[appearance.index("fun MorePage("):]
    body = body[:body.index("fun AppearanceSettings(")]
    above = re.findall(r"HelpRow\(R\.string\.(\w+)", body)
    groups = re.findall(r"^\s*(\w+)\(R\.string\.", pages[pages.index("enum class MoreGroup"):], re.M)
    entries = re.findall(r"MoreEntry\(MoreGroup\.(\w+), R\.string\.(\w+)", pages)
    return above + [name for group, name in sorted(entries, key=lambda entry: groups.index(entry[0]))]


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

    def test_more_is_gone_through_in_the_order_the_app_draws_its_rows(self):
        rows = more_rows()
        keys = [row for _, row, _ in check.MORE]
        for key in keys:
            self.assertIn(key, rows, f"{key} is not a row on More in MorePages.kt")
        positions = [rows.index(key) for key in keys]
        self.assertEqual(sorted(set(positions)), positions,
                         "The rows in MORE are out of the order MorePage draws them")

    def test_the_screen_size_is_asked_for_once_until_the_phone_or_its_size_changes(self):
        phone = check.Emulator("emulator-5554", pathlib.Path("shots"))
        asked, turned = [], [False]

        def adb(*args, **more):
            if "dumpsys" in args[-1]:
                asked.append(args[-1])
                return "cur=2376x1080" if turned[0] else "cur=1080x2376"
            return ""

        phone.adb = adb
        with unittest.mock.patch.object(check.time, "sleep"):
            self.assertEqual((1080, 2376), phone.display_size())
            self.assertEqual((1080, 2376), phone.display_size())
            self.assertEqual(1, len(asked))
            turned[0] = True
            phone.turn(True)
            self.assertEqual((2376, 1080), phone.display_size())
            self.assertEqual(2, len(asked))
            phone.shell("wm size 1080x2376")
            phone.display_size()
            self.assertEqual(3, len(asked))
        # The size is kept on the class, so a phone that never asked for it, as round_check.py makes one, has none
        self.assertIsNone(check.Emulator._display_size)

    def test_a_text_at_the_edge_of_the_screen_is_taken_without_scrolling(self):
        phone = check.Emulator("emulator-5554", pathlib.Path("shots"))
        edge, calls = SCREEN.replace("[40,500][400,900]", "[40,100][400,200]"), []

        def adb(*args, **more):
            calls.append(args[-1])
            if "dumpsys" in args[-1]:
                return "cur=1080x2376"
            return edge

        phone.adb = adb
        with unittest.mock.patch.object(check.time, "sleep", lambda seconds: None):
            self.assertEqual(100, phone.find("Test fern", clear=False)["top"])
            self.assertEqual([], [call for call in calls if "swipe" in call])
            # It is scrolled only for a find that brings it away from the bars
            looked = len(calls)
            self.assertEqual(100, phone.find("Test fern")["top"])
        self.assertTrue(any("swipe" in call for call in calls[looked:]))

    def test_a_reading_that_nothing_has_changed_is_used_again(self):
        phone = check.Emulator("emulator-5554", pathlib.Path("shots"))
        now, reads = [100.0], []

        def adb(*args, **more):
            if "uiautomator" in args[-1]:
                reads.append(args[-1])
            if "dumpsys" in args[-1]:
                return "cur=1080x2376"
            return SCREEN

        phone.adb = adb
        with unittest.mock.patch.object(check.time, "monotonic", lambda: now[0]), \
                unittest.mock.patch.object(check.time, "sleep", lambda seconds: None):
            phone.screen()
            self.assertEqual(1, len(reads))
            # Nothing has happened since it was read, so it is the same screen
            phone.find("Test fern", clear=False)
            phone.to_top("Plants")
            self.assertEqual(1, len(reads))
            # A tap changes it, so it is read again
            phone.shell("input tap 1 1")
            now[0] = 150.0
            phone.find("Test fern", clear=False)
            self.assertEqual(2, len(reads))
            # Nothing has happened since that reading, so it is used again, also later on
            now[0] = 300.0
            phone.find("Test fern", clear=False)
            phone.to_top("Plants")
            self.assertEqual(2, len(reads))
            # A reading taken at the same moment as a tap is not one the tap has left alone
            phone.screen()
            self.assertEqual(3, len(reads))
            phone.shell("input tap 1 1")
            phone.find("Test fern", clear=False)
            self.assertEqual(4, len(reads))

    def test_a_page_that_stops_moving_is_left_without_waiting(self):
        phone = check.Emulator("emulator-5554", pathlib.Path("shots"))
        clock, calls = [0.0], []

        def adb(*args, **more):
            clock[0] += 1
            calls.append(args[-1])
            if "dumpsys" in args[-1]:
                return "cur=1080x2376"
            return SCREEN.replace("Photo of Test fern", "Other row")

        phone.adb = adb
        with unittest.mock.patch.object(check.time, "monotonic", lambda: clock[0]), \
                unittest.mock.patch.object(check.time, "sleep", lambda seconds: None):
            with self.assertRaises(check.CheckFailed):
                phone.find("Not there", wait=0)
        # It is swiped twice before the page is known to be at its end, not for the 30 seconds it is given
        self.assertEqual(2, len([call for call in calls if "swipe" in call]))
        self.assertLess(clock[0], 30)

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

    def scroll_page(self, at, rows):
        """A phone whose page shows three rows of its list from [at] on, three rows of 520 px, and where a swipe
        moves it by two rows. Each command takes a second, as on a slow emulator. The row at the top of the screen
        keeps its top under the header, where scrolling down takes it away, so the band a find keeps clear of the
        edges matters for it."""
        phone = check.Emulator("emulator-5554", pathlib.Path("shots"))
        clock, swipes = [0.0], []

        def adb(*args, **more):
            clock[0] += 1
            if "dumpsys" in args[-1]:
                return "cur=1080x2376"
            if "input swipe" in args[-1]:
                _, _, _, from_y, _, to_y, _ = args[-1].split()
                swipes.append((int(from_y), int(to_y)))
                at[0] = min(max(at[0] + (-2 if int(to_y) > int(from_y) else 2), 0), rows - 1)
                return ""
            shown = []
            for offset in range(3):
                row = at[0] + offset
                if row < rows:
                    top = 40 + offset * 600
                    shown.append(f'<node text="Row {row}." content-desc="" class="a" package="{check.APP}" '
                                 f'bounds="[40,{top}][1000,{top + 520}]" />')
            return ("<?xml version='1.0' encoding='UTF-8' standalone='yes' ?><hierarchy rotation=\"0\">"
                    f'<node text="" content-desc="" class="a" package="{check.APP}" bounds="[0,0][1080,2376]">'
                    + "".join(shown) + "</node></hierarchy>")

        phone.adb = adb
        self.enterContext(unittest.mock.patch.object(check.time, "monotonic", lambda: clock[0]))
        self.enterContext(unittest.mock.patch.object(check.time, "sleep", lambda seconds: None))
        return phone, swipes

    def test_a_text_at_the_top_edge_is_still_found_without_scrolling_past_it(self):
        # On Plants the stocktake row sits under the header at the top of the page, outside the middle band a find
        # keeps clear of the edges. Looking further down for it would only carry it out of view.
        phone, swipes = self.scroll_page([0], 6)
        self.assertEqual(40, phone.find("Row 0.")["top"])
        self.assertTrue(swipes)
        self.assertTrue(all(to > start for start, to in swipes), swipes)

    def test_a_text_above_the_place_the_page_opened_at_is_found_by_looking_from_the_top(self):
        # More opens where it was left, which can be below the row looked for. Swiping down first moves away from
        # it. The page is looked over from its top once, rather than only downwards.
        phone, swipes = self.scroll_page([5], 8)
        self.assertEqual(1240, phone.find("Row 2.", whole=True)["top"])
        # It went down first, and then up from the end of the page and down to the row again
        self.assertTrue(swipes[0][1] < swipes[0][0], swipes[0])
        self.assertTrue(any(to > start for start, to in swipes[1:]))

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
