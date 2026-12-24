"""Run with Playwright for Python and Chromium against the local development web app.

Pass its URL in STIKLING_WEB. All API responses come from this test.
"""

import os
import unittest
from urllib.parse import urlparse
from uuid import UUID, uuid4

from playwright.sync_api import expect, sync_playwright


WEB = os.environ["STIKLING_WEB"].rstrip("/")
PERSON, OTHER, X, Y = (str(UUID(int=n)) for n in range(1, 5))


def collection(key, role="Editor", owner=True):
    return dict(id=key, name="Kitchen" if key == X else "Garden", role=role, isOwner=owner)


class MainCollection(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        driver = sync_playwright().start()
        cls.addClassCleanup(driver.stop)
        cls.browser = driver.chromium.launch()
        cls.addClassCleanup(cls.browser.close)

    def setUp(self):
        self.person = PERSON
        self.collections = [collection(X)]
        self.pushed = []
        self.pulled = []
        self.offline = False
        page = self.browser.new_page(locale="en", service_workers="block")
        self.addCleanup(page.close)
        self.addCleanup(self.clear_device)
        self.page = page
        page.route("**/*", self.respond)
        page.set_default_timeout(15000)

    def clear_device(self):
        # This context belongs to just this test. Clear both the main and shared databases.
        self.page.evaluate("""async () => {
            localStorage.clear();
            for (const {name} of await indexedDB.databases()) indexedDB.deleteDatabase(name);
        }""")
        self.page.reload()

    def respond(self, route):
        request = route.request
        if request.url.startswith(WEB + "/"):
            return route.continue_()
        url = urlparse(request.url)
        if url.netloc != "localhost:5180":
            return route.abort()
        path = url.path
        if path == "/me":
            if self.offline:
                return route.abort()
            return route.fulfill(json=dict(personId=self.person, collections=self.collections))
        if path.endswith("/records"):
            key = path.split("/")[2]
            if request.method == "POST":
                for record in request.post_data_json["records"]:
                    self.pushed.append((key, record["data"]["id"]))
                return route.fulfill(json=dict(newer=[], refused=[]))
            self.pulled.append(key)
            return route.fulfill(json=dict(records=[], next=1, more=False))
        if path == "/me/settings":
            if request.method == "PUT":
                return route.fulfill(json=request.post_data_json)
            return route.fulfill(status=204)
        if path.endswith("/photos/usage"):
            return route.fulfill(json=dict(usedBytes=0, limitBytes=1000))
        if path.endswith(("/shares", "/invites", "/filtered")):
            return route.fulfill(json=[])
        for entry in self.collections:
            if path == "/collections/" + entry["id"]:
                return route.fulfill(json=dict(**entry, members=[], formerMembers=[]))
        return route.fulfill(status=404)

    def button(self, text):
        return self.page.get_by_role("button", name=text, exact=True)

    def sign_in(self):
        self.page.goto(WEB + "/sign-in?return=account")
        self.page.locator("#test-person").fill("first" if self.person == PERSON else "second")
        self.button("Sign in as a test person").click()
        self.page.wait_for_url(WEB + "/account")
        expect(self.button("Sync now")).to_be_enabled(timeout=10000)
        self.sync()

    def sync(self, button="Sync now"):
        # The button stays enabled until the browser grants the sync lock.
        with self.page.expect_request("**/me"):
            self.button(button).click()
        self.page.evaluate("""async () => {
            const db = await import('/js/db.js');
            await navigator.locks.request('stikling-sync-' + db.openDatabaseName(), () => {});
        }""")
        expect(self.button("Sync now")).to_be_enabled(timeout=10000)

    def sign_out(self):
        self.button("Sign out").click()
        expect(self.button("Keep and sign out")).to_be_enabled()
        self.button("Keep and sign out").click()
        expect(self.page.get_by_text("Not signed in", exact=True)).to_be_visible()
        self.page.wait_for_function("!localStorage.getItem('stikling-test-person')")

    def add_plant(self):
        key = str(uuid4())
        self.page.evaluate("""async id => {
            const db = await import('/js/db.js');
            const date = '2026-01-01T00:00:00Z';
            await db.put('plants', {id, nickname: 'Fern', createdAt: date, updatedAt: date});
        }""", key)
        return key

    def test_owner_resumes_without_a_question_or_republishing_old_records(self):
        self.sign_in()
        first = self.add_plant()
        self.sign_out()
        second = self.add_plant()
        self.sign_in()
        self.assertEqual(self.pushed, [(X, first), (X, second)])
        expect(self.page.get_by_text("Sync is paused.", exact=False)).to_have_count(0)

    def hand_over(self, role="Editor"):
        self.sign_in()
        key = self.add_plant()
        self.sync()
        self.assertIn((X, key), self.pushed)
        self.collections = [collection(Y), collection(X, role, owner=False)]
        self.sync()
        self.pushed.clear()

    def test_returning_editor_confirms_signed_out_work_for_the_original_collection(self):
        self.hand_over()
        self.sign_out()
        new = self.add_plant()
        self.sign_in()
        self.assertEqual(self.pushed, [])
        self.sync("Sync with “Kitchen”")
        self.assertEqual(self.pushed, [(X, new)])

    def open_garden(self):
        self.page.reload()
        self.page.locator(".people-row").filter(has_text="Garden").get_by_role("button", name="Open").click()
        self.page.wait_for_url(WEB + "/")
        self.page.goto(WEB + "/account")
        self.sync()
        self.assertEqual(self.pulled[-1], Y)

    def test_signing_out_in_another_collection_names_the_one_that_will_open(self):
        self.hand_over()
        self.open_garden()
        self.button("Sign out").click()
        expect(self.button("Keep and sign out")).to_be_enabled()
        expect(self.page.locator(".confirm-card")).to_contain_text("“Kitchen” opens")

    def test_lost_membership_while_another_collection_is_open_cannot_relabel_the_data(self):
        self.hand_over()
        self.open_garden()
        self.collections = [collection(Y, owner=False)]
        self.sync()
        self.button("Sign out").click()
        self.button("Keep and sign out").click()
        self.page.wait_for_url(WEB + "/")
        self.pulled.clear()
        self.sign_in()
        self.assertEqual(self.pulled, [])
        self.assertEqual(self.pushed, [])
        expect(self.button("Sync with “Garden”")).to_be_visible()

    def test_failed_registry_save_leaves_an_old_list_that_cannot_redirect_a_sync(self):
        self.hand_over()
        self.page.evaluate("""([person, garden]) => {
            const key = 'stikling-collections-' + person;
            const old = JSON.parse(localStorage.getItem(key));
            old.mainCollectionId = garden;
            localStorage.setItem(key, JSON.stringify(old));
            const save = Storage.prototype.setItem;
            Storage.prototype.setItem = function(k, v) {
                if (k === key) throw new DOMException('Full', 'QuotaExceededError');
                save.call(this, k, v);
            };
        }""", [PERSON, Y])
        self.sync()
        self.sign_out()
        self.pulled.clear()
        self.sign_in()
        self.assertEqual(set(self.pulled), {X})
        self.assertEqual(self.pushed, [])

    def test_a_sign_in_without_an_answer_from_me_is_not_forgotten(self):
        self.sign_in()
        self.sign_out()
        self.person = OTHER
        self.offline = True
        self.sign_in()
        self.add_plant()
        self.sign_out()
        self.person = PERSON
        self.offline = False
        self.sign_in()
        self.assertEqual(self.pushed, [])
        expect(self.button("Sync with “Kitchen”")).to_be_visible()

    def test_another_person_cannot_publish_the_kept_collection(self):
        self.sign_in()
        self.add_plant()
        self.sign_out()
        self.pushed.clear()
        self.person = OTHER
        self.collections = [collection(Y)]
        self.sign_in()
        self.assertEqual(self.pushed, [])
        expect(self.button("Sync with “Garden”")).to_be_visible()

    def test_unknown_records_wait_and_consent_cannot_follow_a_changed_destination(self):
        self.page.goto(WEB + "/account")
        self.add_plant()
        self.sign_in()
        self.assertEqual(self.pushed, [])
        self.collections = [collection(Y)]
        self.sync("Sync with “Kitchen”")
        expect(self.button("Sync with “Garden”")).to_be_visible()
        self.assertEqual(self.pushed, [])

    def check_restricted_role(self, role):
        self.collections = [collection(X, role, owner=False)]
        self.sign_in()
        self.sign_out()
        self.add_plant()
        self.sign_in()
        # Check the warning after a complete run, whether this version asks first or goes straight ahead.
        if self.button("Sync with “Kitchen”").is_visible():
            self.sync("Sync with “Kitchen”")
        self.sync()
        expect(self.page.locator(".settings-message").filter(has_text="because of your role")).to_be_visible()
        self.button("Sign out").click()
        expect(self.page.locator(".confirm-card")).to_contain_text("1 change made here")
        self.assertEqual(self.pushed, [])

    def test_viewer_without_their_own_collection_still_sees_the_unsent_change(self):
        self.check_restricted_role("Viewer")

    def test_helper_without_their_own_collection_still_sees_the_unsent_change(self):
        self.check_restricted_role("Helper")


if __name__ == "__main__":
    unittest.main()
