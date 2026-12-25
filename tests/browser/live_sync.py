"""The web app against the real API: signing in and out, two people on one device, lost membership, deleted accounts.

Start the API with `docker compose up --build` and the development web app, then run

    STIKLING_WEB=http://localhost:5170 python tests/browser/live_sync.py

Every test makes new test people and has a browser of its own, so they run at the same time. LIVE_SYNC_JOBS says how
many at once (3), and naming tests, like LiveSync.test_owner_signs_out_and_in, runs only those. Nothing here answers for the
API: what reached whose collection is asked of it. What a failed test looked like is left in LIVE_SYNC_RESULTS.
"""

import base64
import hashlib
import hmac
import json
import os
import re
import subprocess
import sys
import tempfile
import time
import unittest
import urllib.error
import urllib.request
from concurrent.futures import ThreadPoolExecutor
from pathlib import Path
from uuid import uuid4

from playwright.sync_api import expect, sync_playwright


ROOT = Path(__file__).resolve().parents[2]
WEB = os.environ["STIKLING_WEB"].rstrip("/")
API = os.environ.get("STIKLING_API", "http://localhost:5180").rstrip("/")
RESULTS = Path(os.environ.get("LIVE_SYNC_RESULTS", Path(tempfile.gettempdir()) / "stikling-live-sync"))
SETTINGS = "5e7a1c40-3b2d-4f86-9a17-6d0c8e2b4f51"
# The published key for test people, which only a local API takes
KEY = json.loads((ROOT / "src/Stikling.Api/appsettings.Development.json").read_text("utf-8-sig"))["TestSignIn"]["SigningKey"]
# The app starts slowly on a busy runner, and what is waited for here arrives or doesn't
expect.set_options(timeout=30000)


class Person:
    """A test person as the API sees them, asking it directly with a token like the one the app signs."""

    def __init__(self, role):
        self.name = f"{role}-{uuid4().hex[:12]}"

    def token(self):
        def encode(data):
            return base64.urlsafe_b64encode(data).rstrip(b"=")

        now = int(time.time())
        claims = dict(iss="stikling-test-sign-in", sub="test_" + self.name, azp=WEB, iat=now, nbf=now, exp=now + 60)
        unsigned = encode(b'{"alg":"HS256","typ":"JWT"}') + b"." + encode(json.dumps(claims).encode())
        return (unsigned + b"." + encode(hmac.new(base64.b64decode(KEY), unsigned, hashlib.sha256).digest())).decode()

    def ask(self, path, method="GET", body=None):
        """The status and what the API answered."""
        request = urllib.request.Request(API + path, method=method, headers={"Authorization": "Bearer " + self.token()})
        if body is not None:
            request.data = json.dumps(body).encode()
            request.add_header("Content-Type", "application/json")
        try:
            with urllib.request.urlopen(request, timeout=30) as answer:
                text = answer.read()
                return answer.status, json.loads(text) if text else None
        except urllib.error.HTTPError as error:
            return error.code, error.read().decode(errors="replace")

    def get(self, path, method="GET", body=None):
        status, answer = self.ask(path, method, body)
        if status >= 300:
            raise AssertionError(f"{method} {path} answered {status}: {answer}")
        return answer

    def own_collection(self):
        return next(c["id"] for c in self.get("/me")["collections"] if c["isOwner"])

    def plants(self, collection=None):
        """The nicknames of the plants in a collection by id, their own when none is given."""
        found, after = {}, 0
        while True:
            page = self.get(f"/collections/{collection or self.own_collection()}/records?after={after}")
            found.update({r["data"]["id"]: r["data"]["nickname"] for r in page["records"] if r["kind"] == "plants"})
            after = page["next"]
            if not page["more"]:
                return found

    def settings(self):
        return self.get("/me/settings")

    def save_settings(self, **fields):
        self.get("/me/settings", "PUT", settings_record(**fields))


def settings_record(**fields):
    return dict(dict(id=SETTINGS, createdAt="2026-01-01T00:00:00Z", updatedAt="2026-01-01T00:00:00Z"), **fields)


class LiveSync(unittest.TestCase):
    def setUp(self):
        driver = sync_playwright().start()
        self.addCleanup(driver.stop)
        browser = driver.chromium.launch()
        self.addCleanup(browser.close)
        self.context = browser.new_context(locale="en", service_workers="block", viewport=dict(width=412, height=907))
        self.context.tracing.start(screenshots=True, snapshots=True)
        self.log = []
        self.context.on("console", lambda message: self.log.append(f"{message.type}: {message.text}"))
        self.context.on("response", lambda response: response.url.startswith(API) and self.log.append(
            f"{response.status} {response.request.method} {response.url.removeprefix(API)}"))
        # Nobody but the app and its API is needed, so nothing outside can hold a test up
        self.context.route(lambda url: not url.startswith((WEB + "/", API + "/")), lambda route: route.abort())
        self.addCleanup(self.keep_what_failed)
        self.page = self.context.new_page()
        self.page.set_default_timeout(30000)
        self.page.goto(WEB + "/account")
        expect(self.page.get_by_text("Not signed in", exact=True)).to_be_visible(timeout=60000)

    def keep_what_failed(self):
        outcome = self._outcome.result
        failed = [error for test, error in outcome.failures + outcome.errors if test is self]
        if not failed:
            return
        kept = RESULTS / self._testMethodName
        kept.mkdir(parents=True, exist_ok=True)
        for number, page in enumerate(self.context.pages):
            page.screenshot(path=kept / f"page-{number}.png", full_page=True)
        self.context.tracing.stop(path=kept / "trace.zip")
        (kept / "log.txt").write_text("\n".join(self.log), "utf-8")

    # What the person does

    def button(self, text, page=None):
        return (page or self.page).get_by_role("button", name=text, exact=True)

    def card(self, page=None):
        return (page or self.page).locator(".confirm-card")

    def sign_in(self, person):
        self.page.goto(WEB + "/sign-in")
        self.page.locator("#test-person").fill(person.name)
        self.button("Sign in as a test person").click()
        self.page.wait_for_url(WEB + "/account")
        self.settle()
        self.sync()

    def settle(self, page=None):
        """Waits for the sync that is running, and any waiting for it."""
        page = page or self.page
        expect(self.button("Sync now", page)).to_be_enabled()
        page.evaluate("""async () => {
            const db = await import('/js/db.js');
            await navigator.locks.request('stikling-sync-' + db.openDatabaseName(), () => {});
        }""")
        expect(self.button("Sync now", page)).to_be_enabled()

    def sync(self, button=None, page=None):
        page = page or self.page
        with page.expect_response(lambda response: response.url == API + "/me"):
            (button or self.button("Sync now", page)).click()
        self.settle(page)

    def sync_with(self):
        self.sync(self.page.get_by_role("button", name=re.compile("^Sync with")))

    def expect_no_question(self):
        expect(self.page.get_by_text("Sync is paused", exact=False)).to_have_count(0)

    def sign_out(self, remove=False):
        separate = self.open_database() != "stikling"
        self.button("Sign out").click()
        choice = self.button("Remove and sign out" if remove else "Keep and sign out")
        expect(choice).to_be_enabled()
        if separate or remove:
            # The app reloads to the main database
            with self.page.expect_navigation(url=WEB + "/"):
                choice.click()
            self.page.goto(WEB + "/account")
        else:
            choice.click()
        expect(self.page.get_by_text("Not signed in", exact=True)).to_be_visible()

    def delete_account(self, remove=False):
        self.button("Delete account").click()
        if remove:
            self.page.locator("#delete-here-too").check()
        with self.page.expect_response(lambda response: response.url == API + "/me" and response.request.method == "DELETE"):
            self.button("Delete account").click()

    # What is on the device

    def db(self, script, argument=None, page=None):
        return (page or self.page).evaluate(
            "async argument => { const db = await import('/js/db.js'); " + script + " }", argument)

    def add_plant(self, name, page=None):
        key = str(uuid4())
        self.db("""const now = new Date().toISOString();
            await db.put('plants', { ...argument, createdAt: now, updatedAt: now });""", dict(id=key, nickname=name), page)
        return key

    def rename_plant(self, key, name):
        self.db("""const plant = await db.get('plants', argument.key);
            await db.put('plants', { ...plant, nickname: argument.name, updatedAt: new Date().toISOString() });""", dict(key=key, name=name))

    def choose_settings(self, **fields):
        self.db("""const now = new Date().toISOString();
            const before = await db.get('settings', argument.id) ?? { createdAt: now };
            await db.put('settings', { ...before, ...argument, updatedAt: now });""", dict(id=SETTINGS, **fields))

    def settings_here(self):
        return self.db("return await db.get('settings', argument) ?? {};", SETTINGS)

    def plants_here(self, page=None):
        return self.db("return Object.fromEntries((await db.getAll('plants')).map(p => [p.id, p.nickname]));", page=page)

    def open_database(self):
        return self.db("return db.openDatabaseName();")

    def databases(self):
        return self.page.evaluate("async () => (await indexedDB.databases()).map(d => d.name)")

    def expect_nobody_remembered(self):
        """The app says that nobody is signed in before it has finished clearing up, so this waits for it."""
        self.page.wait_for_function(
            "() => !Object.keys(localStorage).some(key => /collections-|current-person|account-deleted/.test(key))")

    # The cases

    def test_owner_signs_out_and_in(self):
        owner = Person("owner")
        first = self.add_plant("Fern")
        self.choose_settings(theme="Dark")
        self.sign_in(owner)
        self.sync_with()
        self.expect_no_question()
        self.assertEqual(owner.plants(), {first: "Fern"})
        self.assertEqual(owner.settings()["theme"], "Dark")

        self.sign_out()
        self.rename_plant(first, "Tall fern")
        second = self.add_plant("Ivy")
        self.choose_settings(textSize="Larger")
        self.sign_in(owner)

        self.expect_no_question()
        self.assertEqual(owner.plants(), {first: "Tall fern", second: "Ivy"})
        for settings in owner.settings(), self.settings_here():
            self.assertEqual((settings["theme"], settings["textSize"]), ("Dark", "Larger"))

    def test_owner_who_signed_in_with_the_wrong_account_first_keeps_their_settings(self):
        wrong, right = Person("wrong"), Person("right")
        plant = self.add_plant("Fern")
        self.choose_settings(theme="Dark")
        self.sign_in(wrong)
        expect(self.card()).to_contain_text("Sync is paused")
        self.sign_out()
        self.sign_in(right)
        self.sync_with()

        self.assertEqual(right.plants(), {plant: "Fern"})
        self.assertEqual(right.settings()["theme"], "Dark")
        self.assertEqual(self.settings_here()["theme"], "Dark")
        self.assertEqual(wrong.plants(), {})
        self.assertIsNone(wrong.settings())

    def choose_a_look(self):
        """What the app leaves on the device when somebody picks a look: their settings, and the copies the first paint uses."""
        self.choose_settings(theme="Dark", textSize="Largest", highContrast=True, language="en")
        self.page.evaluate("""() => {
            stiklingTheme.setMode('dark');
            stiklingTheme.setLook({ text: 'largest', contrast: true });
            stiklingLanguage.set('en');
        }""")

    def look(self):
        """The copies of the theme, of the text size and contrast, and of the language."""
        return self.page.evaluate(
            "['stikling-theme', 'stikling-look', 'stikling-language'].map(key => localStorage.getItem(key))")

    def leave_plants(self, person):
        """The person syncs a plant and their settings, changes both without a connection, and signs out keeping them."""
        self.sign_in(person)
        sent = self.add_plant("Sent")
        self.choose_settings(theme="Dark")
        self.sync()
        self.assertEqual(person.plants(), {sent: "Sent"})
        self.context.route(API + "/**", lambda route: route.abort())
        unsent = self.add_plant("Never sent")
        self.choose_a_look()
        self.sign_out()
        self.assertNotIn(None, self.look())
        self.context.unroute(API + "/**")
        return sent, unsent

    def test_second_person_keeps_the_plants_apart(self):
        anna, bo = Person("anna"), Person("bo")
        plain = self.look()
        sent, unsent = self.leave_plants(anna)
        self.sign_in(bo)
        expect(self.card()).to_contain_text("Some settings on this device haven't been sent")
        with self.page.expect_navigation(url=WEB + "/"):
            self.page.get_by_role("button", name=re.compile("^Keep")).click()
        self.page.goto(WEB + "/account")
        self.settle()
        his = self.add_plant("Bo's")
        self.sync()

        self.assertEqual(bo.plants(), {his: "Bo's"})
        self.assertIsNone(bo.settings())
        self.assertEqual(anna.plants(), {sent: "Sent"})
        self.assertIsNone(anna.settings().get("textSize"))
        # He has chosen nothing, so the app looks as it does from new
        self.assertEqual(self.look(), plain)

        # She gets hers back, with what she had not sent. Somebody else has been signed in with her plants open, so she
        # is asked too, but not about the settings, which are hers
        self.sign_out()
        self.sign_in(anna)
        expect(self.card()).to_contain_text("Sync is paused")
        expect(self.card()).not_to_contain_text("settings")
        self.assertEqual(anna.plants(), {sent: "Sent"})
        self.sync_with()
        self.assertEqual(anna.plants(), {sent: "Sent", unsent: "Never sent"})
        self.assertEqual((anna.settings()["theme"], anna.settings()["textSize"]), ("Dark", "Largest"))
        self.assertEqual(bo.plants(), {his: "Bo's"})

    def test_second_person_syncs_with_the_plants(self):
        anna, bo = Person("anna"), Person("bo")
        sent, unsent = self.leave_plants(anna)
        bo.get("/me")
        bo.save_settings(theme="Light")
        self.sign_in(bo)
        self.assertEqual(bo.plants(), {})
        expect(self.card()).to_contain_text("Some settings on this device haven't been sent")
        self.sync_with()

        self.assertEqual(bo.plants(), {sent: "Sent", unsent: "Never sent"})
        self.assertEqual(anna.plants(), {sent: "Sent"})
        self.assertEqual((anna.settings()["theme"], anna.settings().get("textSize")), ("Dark", None))
        for settings in bo.settings(), self.settings_here():
            self.assertEqual((settings["theme"], settings.get("textSize")), ("Light", None))
        self.assertEqual(self.look()[0], "light")
        self.assertIsNone(self.look()[2])

    def test_second_person_is_asked_when_only_unsent_settings_are_left(self):
        anna, bo = Person("anna"), Person("bo")
        self.sign_in(anna)
        self.context.route(API + "/**", lambda route: route.abort())
        self.choose_a_look()
        self.sign_out()
        self.context.unroute(API + "/**")
        self.sign_in(bo)
        expect(self.card()).to_contain_text("Do you want to sync this device with")
        expect(self.card()).to_contain_text("Some settings on this device haven't been sent")
        self.assertEqual(self.settings_here()["theme"], "Dark")

        self.sign_out()
        self.sign_in(anna)
        self.expect_no_question()
        self.assertEqual(anna.settings()["theme"], "Dark")
        self.assertIsNone(bo.settings())

    def test_own_look_stays_when_signing_out_from_a_shared_collection(self):
        anna, bo = Person("anna"), Person("bo")
        self.open_shared(anna, bo)
        self.choose_a_look()
        chosen = self.look()
        self.sync()
        self.assertEqual(bo.settings()["textSize"], "Largest")
        self.sign_out()
        self.assertEqual(self.open_database(), "stikling")
        self.assertEqual(self.look(), chosen)

    def open_shared(self, anna, bo):
        """Bo joins Anna's collection and opens it, beside his own in the main database."""
        shared = anna.own_collection()
        for person, name in (anna, "Anna"), (bo, "Bo"):
            person.get("/me")
            person.get("/me/name", "PUT", dict(name=name))
        anna.get(f"/collections/{shared}/name", "PUT", dict(name="Greenhouse"))
        invite = anna.get(f"/collections/{shared}/invites", "POST", dict(role="Editor", managesPeople=False))
        bo.get(f"/invites/{invite['token']}/accept", "POST")

        self.sign_in(bo)
        with self.page.expect_navigation(url=WEB + "/"):
            self.page.locator(".people-row").filter(has_text="Greenhouse").get_by_role("button", name="Open").click()
        self.page.goto(WEB + "/account")
        self.settle()
        return shared

    def lose_membership(self):
        """Bo opens and changes a collection Anna shares with him, and then she takes him out of it."""
        anna, bo = Person("anna"), Person("bo")
        shared = self.open_shared(anna, bo)
        plant = self.add_plant("Orchid")
        self.sync()
        self.assertEqual(anna.plants(shared), {plant: "Orchid"})

        anna.get(f"/collections/{shared}/members/{bo.get('/me')['personId']}", "DELETE")
        self.sync()
        expect(self.page.get_by_text("You're no longer in it", exact=False).first).to_be_visible()
        self.assertEqual(self.plants_here(), {plant: "Orchid"})
        return anna, bo, shared, plant

    def wait_until_gone(self, name):
        self.page.wait_for_function("async name => !(await indexedDB.databases()).some(d => d.name === name)", arg=name)

    def test_removed_member_removes_the_lost_collection(self):
        anna, bo, shared, plant = self.lose_membership()
        self.button("Remove from this device").click()
        expect(self.card()).to_contain_text("This may be the last copy")
        with self.page.expect_navigation(url=WEB + "/"):
            self.button("Remove").click()
        self.wait_until_gone("stikling-" + shared)

        self.page.goto(WEB + "/account")
        self.settle()
        expect(self.page.get_by_text("Greenhouse")).to_have_count(0)
        self.expect_no_question()
        self.assertEqual(anna.plants(shared), {plant: "Orchid"})
        self.assertEqual(bo.plants(), {})

    def test_removed_member_signs_out_with_remove(self):
        anna, _, shared, plant = self.lose_membership()
        self.button("Sign out").click()
        expect(self.button("Remove and sign out")).to_be_enabled()
        expect(self.card().locator("li").filter(has_text="Greenhouse")).to_contain_text("You're no longer in it")
        expect(self.card()).to_contain_text("may be the last copy")
        with self.page.expect_navigation(url=WEB + "/"):
            self.button("Remove and sign out").click()
        self.wait_until_gone("stikling-" + shared)

        self.page.goto(WEB + "/account")
        expect(self.page.get_by_text("Not signed in", exact=True)).to_be_visible()
        self.assertEqual(self.plants_here(), {})
        self.expect_nobody_remembered()
        self.assertEqual(anna.plants(shared), {plant: "Orchid"})

    def sync_a_plant_and_settings(self, person):
        self.sign_in(person)
        plant = self.add_plant("Fern")
        self.choose_settings(theme="Dark")
        self.sync()
        self.assertEqual(person.plants(), {plant: "Fern"})
        return plant

    def test_deleted_account_keeps_the_plants_and_the_next_person_takes_over(self):
        gone, following = Person("gone"), Person("following")
        plant = self.sync_a_plant_and_settings(gone)
        self.delete_account()
        expect(self.page.get_by_text("account is deleted", exact=False)).to_be_visible()
        self.assertEqual(gone.ask("/me")[0], 410)
        self.assertEqual(self.plants_here(), {plant: "Fern"})
        self.expect_nobody_remembered()

        self.sign_in(following)
        self.assertEqual(following.plants(), {})
        expect(self.card()).to_contain_text("The settings on this device come from the account that was deleted")
        self.sync_with()
        self.assertEqual(following.plants(), {plant: "Fern"})
        self.assertEqual(following.settings()["theme"], "Dark")

    def test_settings_of_a_deleted_account_give_way_to_the_next_persons_own(self):
        gone, following = Person("gone"), Person("following")
        plant = self.sync_a_plant_and_settings(gone)
        self.choose_a_look()
        self.sync()
        self.delete_account()
        expect(self.page.get_by_text("account is deleted", exact=False)).to_be_visible()
        following.get("/me")
        # Older than what is on the device
        following.save_settings(theme="Light")

        self.sign_in(following)
        self.sync_with()
        self.assertEqual(following.plants(), {plant: "Fern"})
        self.assertEqual(following.settings()["theme"], "Light")
        self.assertEqual(self.settings_here()["theme"], "Light")
        # And nothing of the look from before, also what the person never chose themselves
        self.assertEqual(self.look()[0], "light")
        self.assertIsNone(self.look()[2])

    def test_deleted_account_removes_the_plants(self):
        gone = Person("gone")
        self.sync_a_plant_and_settings(gone)
        with self.page.expect_navigation(url=WEB + "/"):
            self.delete_account(remove=True)
        self.assertEqual(gone.ask("/me")[0], 410)
        self.page.goto(WEB + "/account")
        expect(self.page.get_by_text("Not signed in", exact=True)).to_be_visible()
        self.assertEqual(self.plants_here(), {})
        self.assertEqual(self.settings_here(), {})
        self.expect_nobody_remembered()

    def test_account_deleted_on_another_device(self):
        gone, following = Person("gone"), Person("following")
        plant = self.sync_a_plant_and_settings(gone)
        gone.get("/me", "DELETE")
        self.assertEqual(gone.ask("/me")[0], 410)
        self.sync()
        expect(self.page.get_by_text("This account has been deleted", exact=False)).to_be_visible()
        self.sign_out()
        self.assertEqual(self.plants_here(), {plant: "Fern"})
        self.expect_nobody_remembered()

        self.sign_in(following)
        self.assertEqual(following.plants(), {})
        self.sync_with()
        self.assertEqual(following.plants(), {plant: "Fern"})

    def test_signing_out_with_remove_while_another_tab_syncs(self):
        owner = Person("owner")
        plant = self.sync_a_plant_and_settings(owner)
        other = self.context.new_page()
        other.set_default_timeout(30000)
        other.goto(WEB + "/account")
        self.settle(other)

        self.button("Sign out").click()
        remove = self.button("Remove and sign out")
        expect(remove).to_be_enabled()
        # The other tab is in the middle of a sync, with an answer still on its way
        held = []
        other.route(re.compile(re.escape(API) + r"/collections/[^/]+/records\?"), lambda route: held.append(route))
        self.button("Sync now", other).click()
        for _ in range(100):
            if held:
                break
            other.wait_for_timeout(50)
        self.assertTrue(held)
        with self.page.expect_navigation(url=WEB + "/"):
            remove.click(no_wait_after=True)
            self.page.wait_for_timeout(300)
            for route in held:
                route.continue_()
            other.unroute_all(behavior="ignoreErrors")

        self.page.goto(WEB + "/account")
        expect(self.page.get_by_text("Not signed in", exact=True)).to_be_visible()
        expect(other.get_by_text("Not signed in", exact=True)).to_be_visible()
        # Long enough for a late answer to be written, had it been
        other.wait_for_timeout(1000)
        self.assertEqual(self.plants_here(), {})
        self.assertIsNone(self.db("return await db.getSyncState();"))
        self.expect_nobody_remembered()
        self.assertEqual(owner.plants(), {plant: "Fern"})

        # And everything comes back
        self.sign_in(owner)
        self.expect_no_question()
        self.assertEqual(self.plants_here(), {plant: "Fern"})
        self.assertEqual(self.settings_here()["theme"], "Dark")


def run_side_by_side():
    names = [f"LiveSync.{name}" for name in unittest.defaultTestLoader.getTestCaseNames(LiveSync)]

    def run(name):
        began = time.monotonic()
        done = subprocess.run([sys.executable, __file__, name], capture_output=True, text=True, encoding="utf-8")
        return name, done, time.monotonic() - began

    failed = 0
    with ThreadPoolExecutor(int(os.environ.get("LIVE_SYNC_JOBS", "3"))) as pool:
        for name, done, seconds in pool.map(run, names):
            print(f"{'ok    ' if done.returncode == 0 else 'FAILED'} {name} ({seconds:.0f} s)", flush=True)
            if done.returncode:
                failed += 1
                print(done.stdout + done.stderr, flush=True)
    print(f"{len(names) - failed} of {len(names)} passed")
    return 1 if failed else 0


if __name__ == "__main__":
    if len(sys.argv) > 1:
        unittest.main()
    sys.exit(run_side_by_side())
