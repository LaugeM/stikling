"""Run with Playwright for Python and Chromium against the local development web app.

Pass its URL in STIKLING_WEB. All API responses come from this test.
"""

import itertools
import os
import re
import unittest
from urllib.parse import urlparse
from uuid import UUID, uuid4

from playwright.sync_api import expect, sync_playwright


WEB = os.environ["STIKLING_WEB"].rstrip("/")
SETTINGS = "5e7a1c40-3b2d-4f86-9a17-6d0c8e2b4f51"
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
        self.list_down = False
        self.settings = []
        self.settings_on_server = None
        self.name = None
        self.account_deleted = False
        self.context = self.browser.new_context(locale="en", service_workers="block")
        self.addCleanup(self.context.close)
        page = self.context.new_page()
        self.addCleanup(self.clear_device)
        self.page = page
        page.route(re.compile(r"^https?://(?!" + re.escape(urlparse(WEB).netloc) + r"/)"), self.respond)
        page.set_default_timeout(30000)

    def clear_device(self):
        # This context belongs to just this test. Clear both the main and shared databases.
        self.page.evaluate("""async () => {
            localStorage.clear();
            for (const {name} of await indexedDB.databases()) indexedDB.deleteDatabase(name);
        }""")
        self.page.reload()

    def respond(self, route):
        request = route.request
        url = urlparse(request.url)
        if url.netloc != "localhost:5180":
            return route.abort()
        path = url.path
        if path == "/me":
            if self.offline or (self.list_down and request.method == "GET"):
                return route.abort()
            if self.account_deleted:
                return route.fulfill(status=410)
            return route.fulfill(json=dict(personId=self.person, name=self.name, collections=self.collections))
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
                self.settings.append(request.post_data_json)
                return route.fulfill(json=request.post_data_json)
            if self.settings_on_server:
                return route.fulfill(json=self.settings_on_server)
            return route.fulfill(status=204)
        if path.endswith("/leave"):
            self.collections = [c for c in self.collections if c["id"] != path.split("/")[2]]
            return route.fulfill(status=204)
        if path.endswith("/files/stored"):
            return route.fulfill(json=dict(files=[]))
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

    def sign_in(self, name=None):
        self.page.goto(WEB + "/sign-in")
        self.page.locator("#test-person").fill(name or ("first" if self.person == PERSON else "second"))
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
        separate = self.open_database() != "stikling"
        self.button("Keep and sign out").click()
        if separate:
            # The app reloads to the main database
            self.page.wait_for_url(WEB + "/")
            return
        expect(self.page.get_by_text("Not signed in", exact=True)).to_be_visible()
        self.page.wait_for_function("!localStorage.getItem('stikling-test-person')")

    def add_plant(self, **fields):
        key = str(uuid4())
        self.page.evaluate("""async plant => {
            const db = await import('/js/db.js');
            const date = '2026-01-01T00:00:00Z';
            await db.put('plants', {nickname: 'Fern', createdAt: date, updatedAt: date, ...plant});
        }""", dict(id=key, **fields))
        return key

    def databases(self):
        return self.page.evaluate("async () => (await indexedDB.databases()).map(d => d.name)")

    def wait_until_gone(self, name):
        # Its records go in one step, and the empty database once nothing holds on to it
        self.page.wait_for_function(
            "async name => !(await indexedDB.databases()).some(d => d.name === name)", arg=name, timeout=5000)

    def people_row(self, name):
        return self.page.locator(".people-row").filter(has_text=name)

    def end_the_session(self):
        """Points the development sign-in at a session that expired between launches."""
        def expired(route):
            response = route.fetch()
            body = re.sub(r'("./js/test-account.js": )"./js/test-account[^"]+"', r'\1"./expired.js"', response.text())
            route.fulfill(response=response, body=body)

        self.page.route(WEB + "/account", expired)
        self.page.route(WEB + "/expired.js", lambda route: route.fulfill(
            content_type="text/javascript", body="export function load() { return { signedIn: false }; }"))

    def test_expired_session_leaves_a_photo_shared_to_the_app(self):
        self.sign_in()
        self.page.evaluate("""async () => {
            const cache = await caches.open('stikling-share-inbox');
            await cache.put('/share-inbox/new', new Response('photo'));
        }""")

        self.end_the_session()
        self.page.reload()
        expect(self.page.get_by_text("Not signed in", exact=True)).to_be_visible(timeout=15000)
        self.page.wait_for_function("async () => !!await (await import('/js/db.js')).get('syncState', 'kept')")
        self.page.evaluate("async () => navigator.locks.request('stikling-sync-stikling', () => {})")
        self.assertTrue(self.page.evaluate("async () => !!(await caches.match('/share-inbox/new'))"))

    def test_failed_sign_in_marker_reports_storage_and_stops_sync(self):
        self.sign_in()
        self.pulled.clear()
        self.page.add_init_script("""const read = IDBObjectStore.prototype.get;
            IDBObjectStore.prototype.get = function(key) {
                if (this.name === 'syncState' && key === 'firstSignIn')
                    throw new DOMException('Full', 'QuotaExceededError');
                return read.call(this, key);
            };""")
        self.page.reload()
        expect(self.page.get_by_text("Couldn't access storage", exact=False)).to_be_visible(timeout=15000)
        self.assertEqual(self.pulled, [])

    def test_storage_failure_during_removal_keeps_data_and_explains_why(self):
        self.sign_in()
        plant = self.add_plant()
        self.button("Sign out").click()
        expect(self.button("Remove and sign out")).to_be_enabled()
        self.page.evaluate("""() => {
            const put = IDBObjectStore.prototype.put;
            IDBObjectStore.prototype.put = function(value, ...args) {
                if (this.name === 'syncState' && value.id === 'kept') this.transaction.abort();
                else return put.call(this, value, ...args);
            };
        }""")
        self.button("Remove and sign out").click()
        expect(self.page.get_by_text("Couldn't access storage", exact=False)).to_be_visible()
        self.assertTrue(self.page.evaluate("async id => !!await (await import('/js/db.js')).get('plants', id)", plant))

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
        self.people_row("Garden").get_by_role("button", name="Open").click()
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
        self.collections = [collection(Y, "Viewer", owner=False)]
        pending = self.add_plant()
        self.sync()
        self.button("Sign out").click()
        self.button("Keep and sign out").click()
        self.page.wait_for_url(WEB + "/")
        self.pulled.clear()
        self.sign_in()
        self.assertEqual(self.pulled, [])
        self.assertEqual(self.pushed, [])
        expect(self.button("Sync with “Garden”")).to_be_visible()
        self.button("Sign out").click()
        expect(self.page.locator(".confirm-card")).to_contain_text("only copy")
        expect(self.page.locator(".confirm-card li").filter(has_text="Garden")).to_contain_text("1 change hasn't been sent")
        self.page.goto(WEB + "/plants/new")
        expect(self.page.get_by_text("“Garden” is kept separately on this device", exact=False)).to_be_visible(timeout=15000)
        self.page.get_by_role("main").get_by_role("link", name="Account", exact=True).click()
        self.page.wait_for_url(WEB + "/account")
        self.collections = [collection(Y)]
        self.sync()
        self.open_garden()
        self.assertEqual(self.pushed, [(Y, pending)])

    def test_removal_includes_the_separate_database_after_membership_is_lost(self):
        self.hand_over()
        self.open_garden()
        self.collections = [collection(Y, "Viewer", owner=False)]
        self.add_plant()
        self.button("Sign out").click()
        self.button("Keep and sign out").click()
        self.page.wait_for_url(WEB + "/")
        self.sign_in()
        self.button("Sign out").click()
        expect(self.page.locator(".confirm-card")).to_contain_text("1 change hasn't been sent")
        self.button("Remove and sign out").click()
        self.page.wait_for_url(WEB + "/")
        self.wait_until_gone("stikling-" + Y)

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

    def forget_new_metadata(self):
        self.page.evaluate("""() => new Promise((resolve, reject) => {
            const request = indexedDB.open('stikling');
            request.onsuccess = () => {
                const db = request.result;
                const tx = db.transaction('syncState', 'readwrite');
                for (const id of ['destination', 'kept', 'firstSignIn', 'differentSignIn'])
                    tx.objectStore('syncState').delete(id);
                tx.oncomplete = () => { db.close(); resolve(); };
                tx.onabort = () => reject(tx.error);
            };
        })""")

    def test_updating_while_signed_in_continues_the_same_collection(self):
        self.sign_in()
        self.add_plant()
        self.sync()
        self.forget_new_metadata()
        self.pulled.clear()
        self.pushed.clear()
        self.page.reload()
        self.sync()
        self.assertEqual(set(self.pulled), {X})
        self.assertEqual(self.pushed, [])

    def update_with_an_unsent_change(self):
        """Leaves the device as an older version did, with a plant saved offline in the same session."""
        self.sign_in()
        self.sync()
        self.forget_new_metadata()
        self.pulled.clear()
        self.pushed.clear()
        return self.add_plant()

    def expect_question_after_update(self):
        self.page.reload()
        expect(self.button("Sync with “Kitchen”")).to_be_visible(timeout=15000)
        self.page.reload()
        expect(self.button("Sync with “Kitchen”")).to_be_visible(timeout=15000)
        self.assertEqual(self.pushed, [])
        self.assertEqual(self.pulled, [])

    def test_updating_with_an_unsent_change_continues_for_the_same_owner(self):
        plant = self.update_with_an_unsent_change()
        self.page.reload()
        self.sync()
        self.assertEqual(self.pushed, [(X, plant)])
        expect(self.page.get_by_text("Sync is paused.", exact=False)).to_have_count(0)

    def test_updating_offline_first_still_continues_for_the_same_owner(self):
        plant = self.update_with_an_unsent_change()
        self.offline = True
        self.page.reload()
        self.sync()
        self.offline = False
        self.page.reload()
        self.sync()
        self.assertEqual(self.pushed, [(X, plant)])

    def test_updating_with_an_unsent_change_asks_another_person(self):
        self.update_with_an_unsent_change()
        self.person = OTHER
        self.expect_question_after_update()

    def test_updating_with_an_unsent_change_asks_in_a_shared_collection(self):
        self.collections = [collection(X, owner=False)]
        self.update_with_an_unsent_change()
        self.expect_question_after_update()

    def test_updating_with_an_unsent_change_asks_after_a_later_sign_in(self):
        self.update_with_an_unsent_change()
        self.page.evaluate("localStorage.setItem('stikling-test-signed-in-at', new Date().toISOString())")
        self.expect_question_after_update()

    def test_updating_with_an_unsent_change_asks_without_a_registry(self):
        self.update_with_an_unsent_change()
        self.page.evaluate("localStorage.removeItem('stikling-current-person')")
        self.expect_question_after_update()

    def plant_before_first_sign_in(self):
        self.page.goto(WEB + "/account")
        expect(self.page.get_by_text("Not signed in", exact=True)).to_be_visible(timeout=15000)
        return self.add_plant()

    def open_own_collection(self, name="Kitchen"):
        with self.page.expect_navigation(url=WEB + "/account"):
            self.people_row(name).get_by_role("button", name="Open").click()
        expect(self.button("Sync with “" + name + "”")).to_be_visible(timeout=15000)

    def test_opening_your_own_collection_first_keeps_the_plants_and_the_question(self):
        plant = self.plant_before_first_sign_in()
        self.sign_in()
        self.open_own_collection()
        self.sign_out()
        self.sign_in()
        self.open_own_collection()
        self.assertEqual(self.pushed, [])
        self.assertEqual(self.databases(), ["stikling"])
        self.assertTrue(self.page.evaluate("async id => !!await (await import('/js/db.js')).get('plants', id)", plant))

        # The list follows the answer without the page being opened again
        self.sync("Sync with “Kitchen”")
        self.assertEqual(self.pushed, [(X, plant)])
        expect(self.people_row("Kitchen")).to_contain_text("Open now")
        expect(self.people_row("Kitchen").get_by_role("button", name="Open", exact=True)).to_have_count(0)
        expect(self.page.get_by_role("heading", name="Members")).to_be_visible()

    def test_choosing_your_own_collection_after_an_invited_one_leads_to_the_question(self):
        self.collections = [collection(X), collection(Y, owner=False)]
        plant = self.plant_before_first_sign_in()
        self.sign_in()
        self.people_row("Garden").get_by_role("button", name="Open").click()
        self.page.wait_for_url(WEB + "/")
        self.page.locator(".open-collection-line button").click()
        self.page.locator(".switcher-button").filter(has_text="Kitchen").click()
        self.page.wait_for_url(WEB + "/account")
        self.sync("Sync with “Kitchen”")
        self.assertEqual(self.pushed, [(X, plant)])
        self.wait_until_gone("stikling-" + X)

    def test_a_new_account_after_a_deleted_one_can_get_the_kept_plants(self):
        self.sign_in()
        plant = self.add_plant()
        self.sync()
        self.button("Delete account").click()
        self.button("Delete account").click()
        expect(self.page.get_by_text("account is deleted", exact=False)).to_be_visible()
        self.pushed.clear()
        self.person = OTHER
        self.collections = [collection(Y)]
        self.sign_in()
        self.open_own_collection("Garden")
        self.assertEqual(self.pushed, [])
        self.sync("Sync with “Garden”")
        self.assertEqual(self.pushed, [(Y, plant)])

    def test_keep_apart_opens_a_separate_database_and_the_main_question_remains_available(self):
        plant = self.plant_before_first_sign_in()
        self.sign_in()
        expect(self.button("Sync with “Kitchen”")).to_be_visible()
        separate = "Keep these plants apart and open “Kitchen”"
        expect(self.button(separate)).to_be_visible()
        self.assertEqual(self.pushed, [])

        self.button(separate).click()
        self.page.wait_for_url(WEB + "/")
        self.assertEqual(self.page.evaluate("async () => (await import('/js/db.js')).openDatabaseName()"), "stikling-" + X)
        self.assertIn("stikling", self.databases())
        self.assertEqual(self.pushed, [])
        self.assertTrue(self.page.evaluate("""async id => {
            const request = indexedDB.open('stikling');
            const db = await new Promise((resolve, reject) => {
                request.onsuccess = () => resolve(request.result);
                request.onerror = () => reject(request.error);
            });
            const record = await new Promise((resolve, reject) => {
                const get = db.transaction('plants').objectStore('plants').get(id);
                get.onsuccess = () => resolve(get.result);
                get.onerror = () => reject(get.error);
            });
            db.close();
            return !!record;
        }""", plant))

        self.page.goto(WEB + "/account")
        self.sign_out()
        self.sign_in()
        expect(self.button("Sync with “Kitchen”")).to_be_visible()
        expect(self.button(separate)).to_be_visible()
        self.assertEqual(self.pushed, [])
        self.assertTrue(self.page.evaluate("""async id => {
            const db = await import('/js/db.js');
            await db.openCollection(null);
            return !!await db.get('plants', id);
        }""", plant))

    def open_database(self):
        return self.page.evaluate("async () => (await import('/js/db.js')).openDatabaseName()")

    def has_plant(self, key):
        return self.page.evaluate("async id => !!await (await import('/js/db.js')).get('plants', id)", key)

    def return_with_unsent_work_in_a_separate_copy(self):
        main_plant = self.plant_before_first_sign_in()
        self.sign_in()
        self.button("Keep these plants apart and open “Kitchen”").click()
        self.page.wait_for_url(WEB + "/")
        self.page.goto(WEB + "/account")
        self.sync()
        self.offline = True
        separate_plant = self.add_plant()
        self.sign_out()
        self.offline = False
        self.sign_in()
        self.assertEqual(self.pushed, [])
        return main_plant, separate_plant

    def claim_main_beside_an_unsent_separate_copy(self):
        main_plant, separate_plant = self.return_with_unsent_work_in_a_separate_copy()
        self.sync("Sync with “Kitchen”")
        self.assertEqual(self.pushed, [(X, main_plant)])
        return main_plant, separate_plant

    def test_the_question_says_that_the_separate_copy_stays(self):
        self.return_with_unsent_work_in_a_separate_copy()
        expect(self.page.locator(".confirm-card")).to_contain_text("The copy of “Kitchen” you kept apart stays on this device")

    def test_unsent_work_in_a_separate_copy_can_be_opened_and_sent_after_main_is_claimed(self):
        main_plant, separate_plant = self.claim_main_beside_an_unsent_separate_copy()
        self.button("Open the other copy").click()
        self.page.wait_for_url(WEB + "/")
        self.page.goto(WEB + "/account")
        self.assertEqual(self.open_database(), "stikling-" + X)
        self.assertTrue(self.has_plant(separate_plant))
        self.sync()
        self.assertIn((X, separate_plant), self.pushed)
        self.button("Open the other copy").click()
        self.page.wait_for_url(WEB + "/")
        self.assertEqual(self.open_database(), "stikling")
        self.assertTrue(self.has_plant(main_plant))

    def test_signing_out_warns_about_a_separate_copy_after_main_is_claimed(self):
        self.claim_main_beside_an_unsent_separate_copy()
        self.button("Sign out").click()
        expect(self.button("Remove and sign out")).to_be_enabled()
        card = self.page.locator(".confirm-card")
        copies = card.locator("li").filter(has_text="Kitchen")
        expect(copies).to_have_count(2)
        expect(copies.filter(has_text="1 change hasn't been sent")).to_have_count(1)
        expect(card).to_contain_text("open the collection first, and sync it or save a backup there")

    def test_removing_the_data_deletes_a_separate_copy_after_main_is_claimed(self):
        self.claim_main_beside_an_unsent_separate_copy()
        self.assertIn("stikling-" + X, self.databases())
        self.button("Sign out").click()
        self.button("Remove and sign out").click()
        self.page.wait_for_url(WEB + "/")
        self.wait_until_gone("stikling-" + X)
        self.assertEqual(self.page.evaluate("async () => (await (await import('/js/db.js')).getAll('plants')).length"), 0)

    def test_a_separate_copy_stays_in_reach_when_membership_is_lost_after_main_is_claimed(self):
        main_plant, separate_plant = self.claim_main_beside_an_unsent_separate_copy()
        self.collections = [collection(Y)]
        self.sync()
        self.people_row("Kitchen").get_by_role("button", name="Open").click()
        self.page.wait_for_url(WEB + "/")
        self.assertEqual(self.open_database(), "stikling-" + X)
        self.assertTrue(self.has_plant(separate_plant))
        self.page.goto(WEB + "/account")
        self.button("Remove from this device").click()
        self.button("Remove").click()
        self.page.wait_for_url(WEB + "/")
        self.wait_until_gone("stikling-" + X)
        self.assertEqual(self.open_database(), "stikling")
        self.assertTrue(self.has_plant(main_plant))
        self.assertNotIn(Y, [key for key, _ in self.pushed])

    def test_deleting_the_account_names_the_separate_copies_it_removes(self):
        plant = self.plant_before_first_sign_in()
        self.sign_in()
        self.button("Keep these plants apart and open “Kitchen”").click()
        self.page.wait_for_url(WEB + "/")
        self.page.goto(WEB + "/account")
        self.add_plant()
        self.sync()
        self.sign_out()
        self.sign_in()
        self.button("Delete account").click()
        card = self.page.locator(".confirm-card-danger")
        expect(card.locator("li").filter(has_text="Kitchen")).to_have_count(1)
        expect(card.locator("li").filter(has_text="Plants that aren't in a collection")).to_have_count(1)
        expect(card).not_to_contain_text("keeps what it has")
        self.button("Delete account").click()
        expect(self.page.get_by_text("The plants you see now are still on this device", exact=False)).to_be_visible()
        self.wait_until_gone("stikling-" + X)
        self.assertTrue(self.has_plant(plant))

    def test_deleting_the_account_says_that_a_separate_copy_has_unsent_work(self):
        self.return_with_unsent_work_in_a_separate_copy()
        self.button("Delete account").click()
        card = self.page.locator(".confirm-card-danger")
        expect(card).to_contain_text("open the collection and save a backup first")
        expect(card.locator("li").filter(has_text="Kitchen")).to_contain_text("1 change hasn't been sent")

    def delete_before_the_list_is_fetched(self):
        self.list_down = True
        self.sign_in()
        self.button("Delete account").click()
        self.button("Delete account").click()
        expect(self.page.get_by_text("account is deleted", exact=False)).to_be_visible()
        self.assertIsNone(self.page.evaluate("async () => (await import('/js/db.js')).mainCollectionId()"))

    def test_deleting_the_account_releases_main_when_the_list_is_another_persons(self):
        self.sign_in()
        plant = self.add_plant()
        self.sync()
        self.sign_out()
        self.person, self.collections = OTHER, [collection(Y)]
        self.sign_in()
        self.sign_out()
        self.person, self.collections = PERSON, [collection(X)]
        self.delete_before_the_list_is_fetched()
        self.assertTrue(self.has_plant(plant))

    def test_deleting_the_account_releases_main_when_there_is_no_list(self):
        self.sign_in()
        plant = self.add_plant()
        self.sync()
        self.sign_out()
        self.page.evaluate("""() => {
            const keys = Object.keys(localStorage).filter(key => /collections-|current-person/.test(key));
            if (keys.length !== 2) throw new Error('Expected a list to remove: ' + keys);
            for (const key of keys) localStorage.removeItem(key);
        }""")
        self.delete_before_the_list_is_fetched()
        self.assertTrue(self.has_plant(plant))

    def test_deleting_an_account_leaves_main_with_the_person_it_belongs_to(self):
        self.sign_in()
        self.add_plant()
        self.sync()
        self.sign_out()
        self.person, self.collections = OTHER, [collection(Y)]
        self.sign_in()
        self.button("Delete account").click()
        self.button("Delete account").click()
        expect(self.page.get_by_text("account is deleted", exact=False)).to_be_visible()
        self.assertEqual(self.page.evaluate("async () => (await import('/js/db.js')).mainCollectionId()"), X)

    def leave_a_separate_copy(self, key, name, unsent=True):
        """The person keeps the plants in main apart, opens their own collection and signs out."""
        self.collections = [collection(key)]
        self.sign_in()
        self.button("Keep these plants apart and open “" + name + "”").click()
        self.page.wait_for_url(WEB + "/")
        self.page.goto(WEB + "/account")
        self.sync()
        self.offline = unsent
        plant = self.add_plant()
        if not unsent:
            self.sync()
        self.sign_out()
        self.offline = False
        return plant

    def in_database(self, name, key):
        return self.page.evaluate("""async ([name, key]) => {
            if (!(await indexedDB.databases()).some(d => d.name === name)) return false;
            const db = await new Promise((resolve, reject) => {
                const request = indexedDB.open(name);
                request.onsuccess = () => resolve(request.result);
                request.onerror = () => reject(request.error);
            });
            try {
                return await new Promise((resolve, reject) => {
                    const request = db.transaction('plants').objectStore('plants').get(key);
                    request.onsuccess = () => resolve(!!request.result);
                    request.onerror = () => reject(request.error);
                });
            } finally { db.close(); }
        }""", [name, key])

    def copy_row(self, name):
        return self.page.locator(".copy-rows > li").filter(has_text=name)

    def test_a_copy_can_be_opened_saved_and_removed_after_its_account_is_deleted_elsewhere(self):
        main_plant, plant = self.return_with_unsent_work_in_a_separate_copy()
        self.account_deleted = True
        self.sync()
        expect(self.page.get_by_text("This account has been deleted", exact=False)).to_be_visible()
        self.sign_out()
        self.account_deleted = False

        row = self.copy_row("Kitchen")
        expect(row).to_contain_text("1 change hasn't been sent")
        row.get_by_role("button", name="Open", exact=True).click()
        self.page.wait_for_url(WEB + "/")
        expect(self.page.locator(".open-collection-line")).to_contain_text("only looking at Kitchen", timeout=15000)
        self.assertEqual(self.open_database(), "stikling-" + X)
        self.assertTrue(self.has_plant(plant))
        self.page.goto(WEB + "/plants/new")
        expect(self.page.get_by_text("only open to look at", exact=False)).to_be_visible(timeout=15000)

        self.page.goto(WEB + "/account")
        with self.page.expect_download():
            self.button("Save a backup").click()
        self.button("Close it").click()
        self.page.wait_for_url(WEB + "/")
        self.assertEqual(self.open_database(), "stikling")

        # Another person who signs in finds it too, and can take it off the device
        self.person, self.collections = OTHER, [collection(Y)]
        self.sign_in()
        row = self.copy_row("Kitchen")
        row.get_by_role("button", name="Remove from this device").click()
        expect(row.locator(".confirm-card")).to_contain_text("What hasn't been sent is lost")
        self.button("Remove").click()
        expect(row).to_have_count(0)
        self.wait_until_gone("stikling-" + X)
        self.assertTrue(self.has_plant(main_plant))

    def test_a_copy_open_to_look_at_is_never_changed_or_synced(self):
        _, plant = self.return_with_unsent_work_in_a_separate_copy()
        self.sign_out()
        self.copy_row("Kitchen").get_by_role("button", name="Open", exact=True).click()
        self.page.wait_for_url(WEB + "/")
        self.assertRaises(Exception, self.add_plant)
        self.person, self.collections = OTHER, [collection(Y)]
        self.pushed.clear()
        self.sign_in()
        self.assertEqual(self.pushed, [])
        self.assertEqual(self.open_database(), "stikling-" + X)

        # The person it belongs to signs in, and it goes on as their open collection
        self.sign_out()
        self.page.goto(WEB + "/account")
        self.copy_row("Kitchen").get_by_role("button", name="Open", exact=True).click()
        self.page.wait_for_url(WEB + "/")
        self.person, self.collections = PERSON, [collection(X)]
        self.sign_in()
        self.assertEqual(self.pushed, [(X, plant)])

    def test_someone_who_kept_apart_can_remove_only_their_own_data(self):
        self.name = "Anna"
        self.sign_in()
        first = self.add_plant()
        self.sign_out()
        self.person, self.name = OTHER, "Bo"
        self.leave_a_separate_copy(Y, "Garden", unsent=False)
        self.sign_in()
        self.people_row("Garden").get_by_role("button", name="Open").click()
        self.page.wait_for_url(WEB + "/")
        self.page.goto(WEB + "/account")
        self.sync()
        self.button("Sign out").click()
        expect(self.button("Keep and sign out")).to_be_enabled()
        expect(self.button("Remove and sign out")).to_be_enabled()
        copies = self.page.locator(".confirm-card li")
        expect(copies).to_have_count(2)
        expect(copies.nth(0)).to_contain_text("Garden")
        expect(copies.nth(1)).to_contain_text("Anna kept it on this device")
        self.button("Remove and sign out").click()
        self.page.wait_for_url(WEB + "/")
        self.wait_until_gone("stikling-" + Y)
        self.assertTrue(self.in_database("stikling", first))

    def test_deleting_the_account_takes_the_right_copies_when_the_list_is_another_persons(self):
        nobodys = self.plant_before_first_sign_in()
        self.leave_a_separate_copy(X, "Kitchen")
        self.person = OTHER
        theirs = self.leave_a_separate_copy(Y, "Garden")
        self.person, self.collections = PERSON, [collection(X)]
        self.delete_before_the_list_is_fetched()
        self.assertTrue(self.in_database("stikling-" + Y, theirs))
        self.wait_until_gone("stikling-" + X)
        self.assertTrue(self.in_database("stikling", nobodys))

    def test_removing_the_data_leaves_another_persons_copy_of_the_same_collection(self):
        self.name = "Anna"
        self.hand_over()
        self.sign_out()
        self.person, self.name = OTHER, "Bo"
        self.collections = [collection(Y), collection(X, owner=False)]
        self.sign_in()
        self.people_row("Kitchen").get_by_role("button", name="Open").click()
        self.page.wait_for_url(WEB + "/")
        self.page.goto(WEB + "/account")
        self.sync()
        self.offline = True
        theirs = self.add_plant()
        self.sign_out()
        self.offline = False
        self.person, self.name, self.collections = PERSON, "Anna", [collection(X)]
        self.sign_in()
        self.button("Sign out").click()
        expect(self.button("Remove and sign out")).to_be_enabled()
        card = self.page.locator(".confirm-card")
        expect(card).not_to_contain_text("made here")
        self.button("Remove and sign out").click()
        self.page.wait_for_url(WEB + "/")
        self.assertTrue(self.in_database("stikling-" + X, theirs))
        self.page.goto(WEB + "/account")
        expect(self.copy_row("Kitchen")).to_contain_text("Bo kept it on this device")

    def test_the_question_returns_while_main_holds_a_lost_collection(self):
        self.hand_over()
        self.open_garden()
        self.collections = [collection(Y)]
        self.sign_out()
        for _ in range(2):
            self.sign_in()
            expect(self.button("Sync with “Garden”")).to_be_visible()
            expect(self.button("Keep these plants apart and open “Garden”")).to_be_visible()
            self.sign_out()
        self.sign_in()
        self.button("Keep these plants apart and open “Garden”").click()
        self.page.wait_for_url(WEB + "/")
        self.assertEqual(self.open_database(), "stikling-" + Y)

    def test_main_can_be_opened_after_membership_of_its_collection_is_lost(self):
        main_plant, _ = self.claim_main_beside_an_unsent_separate_copy()
        self.collections = [collection(Y)]
        self.sync()
        self.people_row("Kitchen").get_by_role("button", name="Open").click()
        self.page.wait_for_url(WEB + "/")
        self.page.goto(WEB + "/account")
        self.sync()
        self.button("Open the other copy").click()
        self.page.wait_for_url(WEB + "/")
        self.assertEqual(self.open_database(), "stikling")
        self.assertTrue(self.has_plant(main_plant))

    def test_opening_your_own_collection_leads_to_main_while_it_holds_a_lost_one(self):
        main_plant, _ = self.claim_main_beside_an_unsent_separate_copy()
        self.collections = [collection(Y)]
        self.sync()
        self.people_row("Kitchen").get_by_role("button", name="Open").click()
        self.page.wait_for_url(WEB + "/")
        self.page.goto(WEB + "/account")
        self.sync()
        with self.page.expect_navigation():
            self.people_row("Garden").get_by_role("button", name="Open").click()
        self.assertEqual(self.open_database(), "stikling")
        self.wait_until_gone("stikling-" + Y)
        expect(self.button("Sync with “Garden”")).to_be_visible(timeout=15000)

    def test_work_saved_by_another_person_in_an_older_version_is_asked_about(self):
        self.sign_in()
        self.add_plant()
        self.sync()
        self.sign_out()
        self.pushed.clear()
        # An older version leaves no sign-in in the database, only whose list it used last
        self.page.evaluate("person => localStorage.setItem('stikling-current-person', person)", OTHER)
        self.add_plant()
        self.sign_in()
        self.assertEqual(self.pushed, [])
        expect(self.button("Sync with “Kitchen”")).to_be_visible()

    def test_deleting_an_account_names_what_stays_and_never_calls_the_device_empty(self):
        self.name = "Anna"
        self.sign_in()
        self.offline = True
        self.add_plant()
        self.sign_out()
        self.offline = False
        self.person, self.name, self.collections = OTHER, "Bo", [collection(Y)]
        self.sign_in()
        self.button("Delete account").click()
        card = self.page.locator(".confirm-card-danger")
        expect(card).to_be_visible()
        expect(card).not_to_contain_text("empty afterwards")
        expect(card.locator("li")).to_contain_text("Anna kept it on this device")
        expect(card.locator("li")).to_contain_text("1 change hasn't been sent")

    def test_a_removal_that_fails_after_signing_out_says_so_and_can_be_tried_again(self):
        self.sign_in()
        plant = self.add_plant()
        self.sync()
        self.button("Sign out").click()
        expect(self.button("Remove and sign out")).to_be_enabled()
        self.page.evaluate("""() => {
            const clear = IDBObjectStore.prototype.clear;
            IDBObjectStore.prototype.clear = function() { this.transaction.abort(); };
            window.repair = () => IDBObjectStore.prototype.clear = clear;
        }""")
        self.button("Remove and sign out").click()
        expect(self.page.get_by_text("Not signed in", exact=True)).to_be_visible()
        expect(self.page.get_by_text("Couldn't finish signing out", exact=False)).to_have_count(0)
        card = self.page.locator(".confirm-card")
        expect(card).to_contain_text("You're signed out, but this is still on the device")
        expect(card).to_contain_text("Kitchen")
        expect(card).not_to_contain_text("kept it on this device")
        self.assertTrue(self.has_plant(plant))
        self.page.evaluate("() => { window.repair(); }")
        self.button("Try to remove it again").click()
        self.page.wait_for_url(WEB + "/")
        self.assertFalse(self.has_plant(plant))

    def go_to(self, path):
        """Moves on inside the app, so what it holds in memory is kept."""
        self.page.evaluate("path => Blazor.navigateTo(path)", path)
        self.page.wait_for_url(WEB + path)

    def plant_named(self, name, page=None):
        return (page or self.page).get_by_role("main").get_by_text(name, exact=True).filter(visible=True)

    def test_another_tab_stops_showing_plants_that_are_removed(self):
        self.sign_in()
        self.add_plant()
        self.sync()
        other = self.context.new_page()
        other.route(re.compile(r"^https?://(?!" + re.escape(urlparse(WEB).netloc) + r"/)"), self.respond)
        other.goto(WEB + "/plants")
        expect(self.plant_named("Fern", other).first).to_be_visible(timeout=15000)

        self.button("Sign out").click()
        self.button("Remove and sign out").click()
        self.page.wait_for_url(WEB + "/")

        expect(self.plant_named("Fern", other)).to_have_count(0, timeout=10000)
        other.close()

    def test_a_removal_that_fails_never_shows_the_plants_of_the_other_copy(self):
        self.name = "Anna"
        self.sign_in()
        self.add_plant(nickname="Anna's fern")
        self.sign_out()
        self.person, self.name = OTHER, "Bo"
        self.leave_a_separate_copy(Y, "Garden", unsent=False)
        self.sign_in()
        self.people_row("Garden").get_by_role("button", name="Open").click()
        self.page.wait_for_url(WEB + "/")
        self.page.goto(WEB + "/plants")
        expect(self.plant_named("Fern").first).to_be_visible(timeout=15000)
        self.go_to("/account")
        self.button("Sign out").click()
        expect(self.button("Remove and sign out")).to_be_enabled()
        self.page.evaluate("() => { IDBObjectStore.prototype.clear = function() { this.transaction.abort(); }; }")
        self.button("Remove and sign out").click()
        expect(self.page.locator(".confirm-card")).to_contain_text("You're signed out, but this is still on the device")

        self.go_to("/plants")
        expect(self.plant_named("Anna's fern").first).to_be_visible(timeout=15000)
        expect(self.plant_named("Fern")).to_have_count(0)

    def test_removing_a_lost_collection_mentions_what_was_never_sent(self):
        self.claim_main_beside_an_unsent_separate_copy()
        self.collections = [collection(Y)]
        self.sync()
        self.people_row("Kitchen").get_by_role("button", name="Open").click()
        self.page.wait_for_url(WEB + "/")
        self.page.goto(WEB + "/account")
        self.button("Remove from this device").click()
        expect(self.page.locator(".confirm-card-danger")).to_contain_text("1 change hasn't been sent")

    def lose_garden(self):
        """Everything in Garden is sent, and then the person is no longer in it."""
        self.hand_over()
        self.open_garden()
        self.add_plant(nickname="Orchid")
        self.sync()
        self.collections = [c for c in self.collections if c["id"] != Y]
        self.sync()

    def test_removing_a_lost_collection_never_asks_about_the_plants_in_main(self):
        self.lose_garden()
        self.button("Remove from this device").click()
        card = self.page.locator(".confirm-card-danger")
        expect(card).to_contain_text("Garden")
        # The reload that follows is answered with nothing, so the page stays and what it shows until then can be seen
        reloads = []

        def stay(route):
            reloads.append(route.request.url)
            route.fulfill(status=204)

        self.page.route(WEB + "/", stay)
        self.button("Remove").click()
        self.wait_until_gone("stikling-" + Y)
        for _ in range(100):
            if reloads:
                break
            self.page.wait_for_timeout(50)
        self.page.wait_for_timeout(500)
        self.assertEqual(len(reloads), 1)
        expect(card).to_have_count(0)
        self.page.unroute(WEB + "/")

    def kept_about(self, *names):
        return self.page.evaluate("names => Object.keys(localStorage).filter(key => names.some(name => key.includes(name)))", list(names))

    def test_deleting_the_account_and_keeping_the_plants_forgets_the_list(self):
        self.sign_in()
        self.add_plant()
        self.sync()
        self.page.evaluate("() => localStorage.setItem('stikling-page-tag-renames', '[]')")
        self.assertEqual(len(self.kept_about("collections-", "current-person")), 2)
        self.button("Delete account").click()
        self.button("Delete account").click()
        expect(self.page.get_by_text("account is deleted", exact=False)).to_be_visible()
        self.assertEqual(self.kept_about("collections-", "current-person", "page-tag-renames"), [])

    def expect_a_lost_copy_in_the_question(self, name):
        self.button("Sign out").click()
        expect(self.button("Remove and sign out")).to_be_enabled()
        card = self.page.locator(".confirm-card")
        expect(card.locator("li").filter(has_text=name)).to_contain_text("You're no longer in it")
        expect(card).to_contain_text("may be the last copy")
        expect(card).not_to_contain_text("What's synced stays on the Stikling server and comes back")

    def test_signing_out_says_that_a_lost_collection_does_not_come_back(self):
        self.lose_garden()
        self.expect_a_lost_copy_in_the_question("Garden")

    def test_signing_out_says_that_a_lost_collection_in_main_does_not_come_back(self):
        self.sign_in()
        self.add_plant()
        self.sync()
        self.collections = [collection(Y)]
        self.sync()
        self.expect_a_lost_copy_in_the_question("Kitchen")

    def test_signing_out_says_which_kept_copy_opens_by_itself(self):
        self.name = "Anna"
        self.sign_in()
        self.add_plant()
        self.sync()
        self.sign_out()
        self.person, self.name = OTHER, "Bo"
        self.leave_a_separate_copy(Y, "Garden")
        self.person, self.name, self.collections = str(UUID(int=9)), "Cy", [collection(str(UUID(int=10)))]
        self.sign_in(name="third")
        self.button("Sign out").click()
        expect(self.button("Keep and sign out")).to_be_enabled()
        card = self.page.locator(".confirm-card")
        expect(card.locator("li")).to_have_count(2)
        expect(card).to_contain_text("“Kitchen” opens by itself once you've signed out")

    def test_removing_a_copy_takes_the_tag_renames_that_waited_for_it(self):
        self.lose_garden()
        self.page.evaluate("key => localStorage.setItem('stikling-page-tag-renames-' + key, '[]')", Y)
        self.button("Remove from this device").click()
        self.button("Remove").click()
        self.page.wait_for_url(WEB + "/")
        self.assertEqual(self.kept_about("page-tag-renames"), [])

    def test_the_next_person_never_gets_settings_or_tag_renames_of_the_one_before(self):
        self.sign_in()
        self.add_plant()
        self.sync()
        self.offline = True
        self.page.evaluate("""async () => {
            localStorage.setItem('stikling-page-tag-renames', '[{"from":"rare","to":"Rare"}]');
            const db = await import('/js/db.js');
            await db.put('settings', {id: '5e7a1c40-3b2d-4f86-9a17-6d0c8e2b4f51', latitude: 55.5,
                createdAt: '2026-01-01T00:00:00Z', updatedAt: '2026-01-01T00:00:00Z'});
        }""")
        self.sign_out()
        self.offline = False
        self.settings.clear()
        self.person, self.collections = OTHER, [collection(Y)]
        self.sign_in()
        self.sync("Sync with “Garden”")
        self.assertIn(Y, self.pulled)
        self.assertEqual(self.settings, [])
        self.assertEqual(self.kept_about("page-tag-renames"), [])
        self.assertIsNone(self.page.evaluate(
            "async () => await (await import('/js/db.js')).get('settings', '5e7a1c40-3b2d-4f86-9a17-6d0c8e2b4f51') ?? null"))

    def settings_record(self, **fields):
        return dict(id=SETTINGS, createdAt="2026-01-01T00:00:00Z", updatedAt="2026-01-01T00:00:00Z", **fields)

    def choose_a_look(self):
        """What the app leaves on the device when somebody picks a look: their settings, and the copies the first paint uses."""
        self.page.evaluate("""async settings => {
            await (await import('/js/db.js')).put('settings', settings);
            stiklingTheme.setMode('dark');
            stiklingTheme.setLook({ text: 'largest', contrast: true });
            stiklingLanguage.set('en');
        }""", self.settings_record(theme="Dark", textSize="Largest", highContrast=True, language="en"))

    def look(self):
        return self.page.evaluate("""() => [document.documentElement.dataset.theme ?? null,
            ...['stikling-theme', 'stikling-look', 'stikling-language'].map(key => localStorage.getItem(key))]""")

    def saved_settings(self):
        return self.page.evaluate("async id => await (await import('/js/db.js')).get('settings', id) ?? null", SETTINGS)

    def leave_a_look(self):
        self.sign_in()
        self.add_plant()
        self.sync()
        self.plain = self.look()
        self.choose_a_look()
        self.assertNotIn(None, self.look()[1:])
        self.offline = True
        self.sign_out()
        self.offline = False
        self.settings.clear()
        self.person, self.collections = OTHER, [collection(Y)]

    def test_the_next_person_does_not_get_the_look_of_the_one_whose_plants_they_take_over(self):
        self.leave_a_look()
        self.sign_in()
        card = self.page.locator(".confirm-card")
        expect(card).to_contain_text("Some settings on this device haven't been sent")
        self.sync("Sync with “Garden”")
        self.assertEqual(self.look(), self.plain)

    def test_the_next_person_does_not_get_the_look_of_the_one_whose_plants_they_keep_apart(self):
        self.leave_a_look()
        self.sign_in()
        self.button("Keep these plants apart and open “Garden”").click()
        self.page.wait_for_url(WEB + "/")
        self.page.goto(WEB + "/account")
        self.sync()
        self.assertEqual(self.open_database(), "stikling-" + Y)
        self.assertEqual(self.look(), self.plain)

    def test_a_language_does_not_stay_when_the_next_person_has_settings_without_one(self):
        self.leave_a_look()
        self.settings_on_server = self.settings_record(theme="Light")
        self.sign_in()
        self.button("Keep these plants apart and open “Garden”").click()
        self.page.wait_for_url(WEB + "/")
        self.page.goto(WEB + "/account")
        self.sync()
        self.assertEqual(self.look()[1], "light")
        self.assertIsNone(self.look()[3])

    def open_a_shared_collection_with_a_look(self):
        self.collections = [collection(X), collection(Y, "Editor", owner=False)]
        self.sign_in()
        self.add_plant()
        self.sync()
        self.assertIsNone(self.saved_settings())
        self.people_row("Garden").get_by_role("button", name="Open").click()
        self.page.wait_for_url(WEB + "/")
        self.page.goto(WEB + "/account")
        self.sync()
        self.assertEqual(self.open_database(), "stikling-" + Y)
        self.choose_a_look()
        return self.look()

    def test_the_look_stays_when_signing_out_from_a_shared_collection_to_ones_own(self):
        chosen = self.open_a_shared_collection_with_a_look()
        self.sign_out()
        self.page.goto(WEB + "/account")
        expect(self.page.get_by_text("Not signed in", exact=True)).to_be_visible(timeout=15000)
        self.assertEqual(self.open_database(), "stikling")
        self.assertIsNone(self.saved_settings())
        self.assertEqual(self.look(), chosen)

    def test_a_session_that_ends_by_itself_does_not_leave_a_look_on_somebody_elses_plants(self):
        self.sign_in()
        self.add_plant()
        self.sync()
        plain = self.look()
        self.sign_out()
        self.person, self.collections = OTHER, [collection(Y)]
        self.sign_in()
        self.button("Keep these plants apart and open “Garden”").click()
        self.page.wait_for_url(WEB + "/")
        self.page.goto(WEB + "/account")
        self.sync()
        self.choose_a_look()
        self.page.evaluate("""() => {
            localStorage.removeItem('stikling-test-signed-in-at');
            window.dispatchEvent(new StorageEvent('storage', { key: 'stikling-test-signed-in-at', newValue: null }));
        }""")
        expect(self.page.get_by_text("Not signed in", exact=True)).to_be_visible(timeout=15000)
        # The look goes back right away. The page stays with the database it was opened with, and the next one opens the main database
        self.page.wait_for_function("theme => localStorage.getItem('stikling-theme') === theme", arg=plain[1])
        self.assertNotEqual(self.open_database(), "stikling")
        self.page.evaluate("Blazor.navigateTo('/plants')")
        self.page.wait_for_function("() => localStorage.getItem('stikling-open-collection') === null")
        self.page.wait_for_load_state()
        self.assertEqual(self.open_database(), "stikling")
        self.assertEqual(self.look(), plain)

    def test_a_form_that_is_open_when_the_session_ends_is_saved_before_the_main_database_opens(self):
        self.sign_in()
        self.add_plant()
        self.sync()
        self.sign_out()
        self.person, self.collections = OTHER, [collection(Y)]
        self.sign_in()
        self.button("Keep these plants apart and open “Garden”").click()
        self.page.wait_for_url(WEB + "/")
        self.page.goto(WEB + "/account")
        self.sync()
        plant = self.add_plant()
        self.sync()
        self.pushed.clear()
        self.page.goto(WEB + "/plants/" + plant + "/edit")
        self.page.locator("#nickname").fill("Moss")

        other = self.context.new_page()
        other.goto(WEB + "/js/db.js")
        other.evaluate("""() => {
            localStorage.removeItem('stikling-test-person');
            localStorage.removeItem('stikling-test-signed-in-at');
        }""")
        other.close()
        self.page.wait_for_function("() => !localStorage.getItem('stikling-signed-in')")
        expect(self.page.locator("#nickname")).to_have_value("Moss")
        self.assertEqual(self.open_database(), "stikling-" + Y)

        self.button("Save").click()
        note = self.page.get_by_role("status").filter(has_text="You've been signed out")
        expect(note).to_be_visible(timeout=15000)
        self.assertEqual(self.open_database(), "stikling")
        note.get_by_role("link", name="Account", exact=True).click()
        self.page.wait_for_url(WEB + "/account")
        expect(note).to_have_count(0)
        expect(self.page.locator(".copy-line")).to_contain_text("Garden")
        self.page.evaluate("Blazor.navigateTo('/plants')")
        note.get_by_role("link", name="Sign in", exact=True).click()
        self.page.wait_for_url(WEB + "/sign-in**")

        self.sign_in()
        expect(note).to_have_count(0)
        self.open_garden()
        self.assertEqual(self.pushed, [(Y, plant)])
        self.assertEqual(self.page.evaluate(
            "async id => (await (await import('/js/db.js')).get('plants', id)).nickname", plant), "Moss")

    def leave_only_settings(self):
        self.sign_in()
        self.choose_a_look()
        self.offline = True
        self.sign_out()
        self.offline = False
        self.settings.clear()
        self.person, self.collections = OTHER, [collection(Y)]
        self.sign_in()
        card = self.page.locator(".confirm-card")
        expect(card).to_contain_text("Do you want to sync this device with “Garden”?")
        expect(card).to_contain_text("Some settings on this device haven't been sent")
        expect(card).to_contain_text("To keep them, open the collection by itself")
        expect(card).not_to_contain_text("plants")
        self.assertEqual(set(self.pulled), {X})

    def test_only_unsent_settings_of_somebody_else_are_asked_about(self):
        self.leave_only_settings()
        self.sync("Sync with “Garden”")
        self.assertEqual(set(self.pulled), {X, Y})
        self.assertIsNone(self.saved_settings())
        self.assertEqual(self.settings, [])

    def test_only_unsent_settings_of_somebody_else_can_be_kept(self):
        self.leave_only_settings()
        self.button("Open “Garden” by itself").click()
        self.page.wait_for_url(WEB + "/")
        self.page.goto(WEB + "/account")
        self.sync()
        self.assertEqual(self.open_database(), "stikling-" + Y)
        self.sign_out()

        # She gets them back without a question
        self.person, self.collections = PERSON, [collection(X)]
        self.sign_in()
        expect(self.page.locator(".confirm-card")).to_have_count(0)
        self.assertEqual([s["theme"] for s in self.settings], ["Dark"])

    def test_removing_the_data_takes_the_look_with_it(self):
        self.sign_in()
        self.add_plant()
        self.sync()
        plain = self.look()
        self.choose_a_look()
        self.button("Sign out").click()
        expect(self.button("Remove and sign out")).to_be_enabled()
        self.button("Remove and sign out").click()
        self.page.wait_for_url(WEB + "/")
        self.page.wait_for_function("!localStorage.getItem('stikling-test-person')")
        self.assertEqual(self.look(), plain)

    def test_a_look_chosen_before_signing_in_stays_with_the_person(self):
        self.plant_before_first_sign_in()
        self.choose_a_look()
        chosen = self.look()
        self.person, self.collections = OTHER, [collection(Y)]
        self.sign_in()
        self.sign_out()
        self.person, self.collections = PERSON, [collection(X)]
        self.sign_in()
        self.settings.clear()
        self.sync("Sync with “Kitchen”")
        self.assertEqual(self.look()[:3], chosen[:3])
        self.assertEqual([s["theme"] for s in self.settings], ["Dark"])

    def delete_the_account_and_keep_a_look(self):
        self.sign_in()
        self.add_plant()
        self.sync()
        self.choose_a_look()
        self.sync()
        self.button("Delete account").click()
        self.button("Delete account").click()
        expect(self.page.get_by_text("account is deleted", exact=False)).to_be_visible()
        self.settings.clear()
        self.person, self.collections = OTHER, [collection(Y)]

    def test_settings_of_a_deleted_account_follow_a_person_who_has_none(self):
        self.delete_the_account_and_keep_a_look()
        self.sign_in()
        self.open_own_collection("Garden")
        expect(self.page.locator(".confirm-card")).to_contain_text("The settings on this device come from the account that was deleted")
        self.sync("Sync with “Garden”")
        self.assertEqual([s["theme"] for s in self.settings], ["Dark"])

    def test_settings_of_a_deleted_account_never_replace_the_ones_the_next_person_has(self):
        self.delete_the_account_and_keep_a_look()
        self.settings_on_server = self.settings_record(theme="Light", language="en")
        self.settings_on_server["updatedAt"] = "2025-01-01T00:00:00Z"
        self.sign_in()
        self.open_own_collection("Garden")
        self.sync("Sync with “Garden”")
        self.assertEqual(self.settings, [])
        self.assertEqual(self.saved_settings()["theme"], "Light")
        self.assertEqual(self.look()[1:3], ["light", None])

    def test_the_language_of_a_deleted_account_goes_when_the_next_persons_settings_have_none(self):
        self.delete_the_account_and_keep_a_look()
        self.settings_on_server = self.settings_record(theme="Light")
        self.sign_in()
        self.open_own_collection("Garden")
        self.sync("Sync with “Garden”")
        self.assertEqual(self.look()[1], "light")
        self.assertIsNone(self.look()[3])

    def test_signing_out_after_the_account_is_deleted_elsewhere_forgets_the_list(self):
        self.sign_in()
        self.add_plant()
        self.sync()
        self.account_deleted = True
        self.sync()
        expect(self.page.get_by_text("This account has been deleted", exact=False)).to_be_visible()
        self.sign_out()
        self.page.wait_for_function("() => !Object.keys(localStorage).some(key => /collections-|current-person|account-deleted/.test(key))")

    def test_a_session_that_ends_by_itself_after_the_account_is_deleted_forgets_the_list(self):
        self.sign_in()
        self.add_plant()
        self.sync()
        self.account_deleted = True
        self.sync()
        expect(self.page.get_by_text("This account has been deleted", exact=False)).to_be_visible()
        self.end_the_session()
        self.page.reload()
        expect(self.page.get_by_text("Not signed in", exact=True)).to_be_visible(timeout=15000)
        self.page.wait_for_function("() => !Object.keys(localStorage).some(key => /collections-|current-person|account-deleted/.test(key))")

    def test_signing_out_does_not_wait_for_a_whole_sync_in_another_tab(self):
        self.sign_in()
        self.button("Sign out").click()
        expect(self.button("Keep and sign out")).to_be_enabled()

        # Another tab is in a long sync, where each page of records takes a second and there is always one more
        other = self.context.new_page()
        other.add_init_script("""const ask = window.fetch;
            window.fetch = async (request, ...rest) => {
                if ((request.url ?? String(request)).includes('/records?'))
                    await new Promise(resolve => setTimeout(resolve, 1000));
                return ask(request, ...rest);
            };""")

        pages = itertools.count(100)

        def respond(route):
            if route.request.method == "GET" and "/records?" in route.request.url:
                # A sync gives up when the server's position stands still
                route.fulfill(json=dict(records=[], next=next(pages), more=True))
            else:
                self.respond(route)

        other.route(re.compile(r"^https?://(?!" + re.escape(urlparse(WEB).netloc) + r"/)"), respond)
        with other.expect_request("**/records*"):
            other.goto(WEB + "/account")
        self.button("Keep and sign out").click()
        expect(self.page.get_by_text("Not signed in", exact=True)).to_be_visible(timeout=10000)
        other.close()

    def test_a_member_can_leave_the_collection_main_holds(self):
        self.collections = [collection(X, owner=False)]
        self.sign_in()
        plant = self.add_plant()
        self.sync()
        expect(self.button("Leave this collection")).to_be_visible()
        self.button("Leave this collection").click()
        expect(self.button("Leave")).to_be_enabled()
        self.button("Leave").click()
        self.page.wait_for_url(WEB + "/")
        self.assertFalse(self.has_plant(plant))

    def test_sync_goes_on_when_the_session_could_not_be_ended(self):
        self.sign_in()
        self.page.evaluate("""() => {
            const locks = navigator.locks;
            const request = locks.request.bind(locks);
            locks.request = (name, ...args) => name === 'stikling-session' && typeof args[0] === 'function'
                ? Promise.reject(new DOMException('session lock failed', 'AbortError'))
                : request(name, ...args);
        }""")
        self.button("Delete account").click()
        self.button("Delete account").click()
        expect(self.page.locator(".settings-message")).to_contain_text("Couldn't delete your account")
        self.sync()
        self.button("Cancel").click()
        self.button("Sign out").click()
        self.button("Keep and sign out").click()
        expect(self.page.locator(".settings-message")).to_contain_text("Couldn't finish signing out")
        self.sync()

    def test_sellers_are_made_while_signed_out_only_for_an_owner(self):
        for owner in (True, False):
            with self.subTest(owner=owner):
                self.collections = [collection(X, "Editor" if owner else "Viewer", owner)]
                self.sign_in()
                self.sign_out()
                self.add_plant(source="Flower shop")
                pending = "async () => (await import('/js/db.js')).countPending()"
                before = self.page.evaluate(pending)
                self.page.reload()
                expect(self.page.get_by_text("Not signed in", exact=True)).to_be_visible(timeout=15000)
                if owner:
                    self.page.wait_for_function("async () => (await (await import('/js/db.js')).getAll('sellers')).length === 1")
                else:
                    self.page.wait_for_timeout(1500)
                    self.assertEqual(self.page.evaluate(pending), before)
                self.clear_device()

    def test_first_sign_in_with_only_settings_needs_no_question(self):
        self.page.goto(WEB + "/account")
        self.page.evaluate("""async () => {
            const db = await import('/js/db.js');
            await db.put('settings', {id: '00000000-0000-0000-0000-000000000001',
                createdAt: '2026-01-01T00:00:00Z', updatedAt: '2026-01-01T00:00:00Z'});
        }""")
        self.sign_in()
        self.assertEqual(set(self.pulled), {X})

    def test_offline_owner_with_an_established_destination_gets_no_false_warning(self):
        self.sign_in()
        self.add_plant()
        self.sync()
        self.offline = True
        self.page.reload()
        self.button("Sign out").click()
        expect(self.button("Remove and sign out")).to_be_enabled()
        expect(self.page.locator(".confirm-card")).not_to_contain_text("only copy")

    def test_offline_sign_out_warns_about_legacy_data_with_empty_queues(self):
        self.sign_in()
        self.add_plant()
        self.sign_out()
        self.forget_new_metadata()
        self.offline = True
        self.sign_in()
        self.button("Sign out").click()
        expect(self.page.locator(".confirm-card")).to_contain_text("only copy")

    def test_callback_reports_a_full_device_before_sync(self):
        def script(route):
            route.fulfill(content_type="text/javascript", headers={"Access-Control-Allow-Origin": "*"}, body="""
                window.Clerk = {
                    load: async () => {},
                    addListener: callback => window.changed = callback,
                    mountSignIn: () => {},
                    unmountSignIn: () => {}
                };
            """)

        self.page.route("**/npm/@clerk/**", script)
        self.page.goto(WEB + "/sign-in")
        self.page.wait_for_function("!!window.changed")
        self.page.evaluate("""async () => {
            const read = IDBObjectStore.prototype.get;
            IDBObjectStore.prototype.get = function(key) {
                if (this.name === 'syncState' && key === 'firstSignIn')
                    throw new DOMException('Full', 'QuotaExceededError');
                return read.call(this, key);
            };
            window.Clerk.user = {id: 'first'};
            await window.changed();
        }""")
        expect(self.page.get_by_text("Couldn't access storage", exact=False)).to_be_visible()
        self.assertEqual(self.pulled, [])

    def test_forbidden_file_stays_visible_across_a_reload(self):
        self.sign_in()
        key = str(uuid4())
        self.page.route("**/files/" + key, lambda route: route.fulfill(status=403))
        self.page.evaluate("""async id => {
            const db = await import('/js/db.js');
            await db.putFileBytes(id, new Blob(['pending']));
        }""", key)
        self.sync()
        expect(self.page.get_by_text("still waiting to sync", exact=False)).to_be_visible()
        self.collections = [collection(X, "Viewer", owner=False)]
        self.page.reload()
        self.sync()
        expect(self.page.get_by_text("still waiting to sync", exact=False)).to_be_visible()

    def test_viewer_sees_an_upload_waiting_even_without_pending_records(self):
        self.collections = [collection(X, "Viewer", owner=False)]
        self.sign_in()
        self.page.evaluate("""async id => {
            const db = await import('/js/db.js');
            await db.putFileBytes(id, new Blob(['pending']));
        }""", str(uuid4()))
        self.sync()
        expect(self.page.get_by_text("still waiting to sync", exact=False)).to_be_visible()
        expect(self.page.get_by_text("kept the same on every device", exact=False)).to_have_count(0)

    def test_invited_person_can_open_a_separate_copy_of_the_kept_collection(self):
        self.hand_over()
        self.sign_out()
        self.person = OTHER
        self.collections = [collection(Y), collection(X, owner=False)]
        self.sign_in()
        self.page.locator(".people-row").filter(has_text="Kitchen").get_by_role("button", name="Open").click()
        self.page.wait_for_url(WEB + "/")
        self.page.goto(WEB + "/account")
        self.sync()
        self.assertEqual(self.pulled[-1], X)
        self.assertEqual(self.pushed, [])
        self.assertEqual(self.page.evaluate("async () => (await import('/js/db.js')).openDatabaseName()"), "stikling-" + X)

    def test_kept_data_after_an_old_sign_out_needs_a_fresh_choice(self):
        self.sign_in()
        self.add_plant()
        self.sign_out()
        self.forget_new_metadata()
        self.pushed.clear()
        self.pulled.clear()
        self.sign_in()
        self.assertEqual(self.pushed, [])
        self.assertEqual(self.pulled, [])
        self.offline = True
        self.sync()
        expect(self.button("Sync with “Kitchen”")).to_be_visible()
        expect(self.page.get_by_text("kept the same on every device", exact=False)).to_have_count(0)
        for width, scheme in [(412, "dark"), (2000, "light")]:
            self.page.set_viewport_size(dict(width=width, height=907))
            self.page.emulate_media(color_scheme=scheme)
            expect(self.button("Sync with “Kitchen”")).to_be_visible()
            self.assertTrue(self.page.evaluate("document.documentElement.scrollWidth <= innerWidth"))
        self.offline = False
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
