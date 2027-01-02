import test from "node:test";
import assert from "node:assert/strict";

import { install, importFresh } from "./helpers.mjs";

const DB = "../../src/Stikling.Web/wwwroot/js/db.js";

const COLLECTION = "11111111-2222-3333-4444-555555555555";

test("adoption queues a new record and leaves a concurrent edit or deletion alone", async () => {
    install();
    const db = await importFresh(DB, "adoption");
    for (const kind of ["sellers", "pots"]) {
        const made = { id: "one", updatedAt: "1970-01-01T00:00:00+00:00" };
        assert.equal(await db.put(kind, made, true), true);
        assert.equal((await db.getPending([kind], 10)).length, 1);
        const edited = { id: "one", updatedAt: "2026-01-01T00:00:00Z", owned: 7 };
        if (kind === "sellers") edited.deletedAt = edited.updatedAt;
        await db.put(kind, edited);
        const pending = await db.getPending([kind], 10);
        assert.equal(await db.put(kind, made, true), false);
        assert.deepEqual(await db.get(kind, "one"), edited);
        assert.deepEqual(await db.getPending([kind], 10), pending);
    }
});

test("a write over a version is only stored while that version is still the stored one", async () => {
    install();
    const db = await importFresh(DB, "writesOver");
    const stored = { id: "p1", updatedAt: "2026-01-01T10:00:00.1234567+00:00", nickname: "Stored", addedLater: 1 };
    const typed = { id: "p1", updatedAt: "2026-01-02T00:00:00Z", nickname: "Typed" };
    await db.put("plants", stored);

    for (const other of ["2026-01-01T10:00:00.1234566+00:00", "2026-01-01T10:00:00Z", "2026-01-01T09:59:59.1234567Z", "not a date"]) {
        assert.equal(await db.put("plants", typed, false, other), false, other);
        assert.deepEqual(await db.get("plants", "p1"), stored);
    }

    // The same moment, written the way another part of the app or the server writes it
    assert.equal(await db.put("plants", { ...typed }, false, "2026-01-01T10:00:00.1234567Z"), true);
    assert.deepEqual(await db.get("plants", "p1"), { ...typed, addedLater: 1 });
    assert.equal(await db.put("plants", { ...typed }, false, "2026-01-02T01:00:00.0000000+01:00"), true);
});

test("a stored date that can't be read doesn't keep a record from being saved", async () => {
    install();
    const db = await importFresh(DB, "writesOverUnreadable");
    const typed = { id: "p1", updatedAt: "2026-01-02T00:00:00Z", nickname: "Typed" };

    // The pages read the first two as a moment. The rest are dates nothing in the app writes
    for (const updatedAt of ["2026-01-01T10:00Z", "2026-01-01", "not a date", "", null, "2026-99-99T10:00:00Z"]) {
        await db.put("plants", { id: "p1", updatedAt });
        assert.equal(await db.put("plants", { ...typed }, false, "2026-01-01T10:00:00.0000000+00:00"), true, String(updatedAt));
        assert.equal((await db.get("plants", "p1")).nickname, "Typed");
    }
});

test("a write over a version of a record that isn't there is turned down", async () => {
    install();
    const db = await importFresh(DB, "writesOverMissing");

    assert.equal(await db.put("plants", { id: "p1", updatedAt: "2026-01-02T00:00:00Z" }, false, "2026-01-01T00:00:00Z"), false);
    assert.equal(await db.get("plants", "p1") ?? null, null);
    assert.equal((await db.getPending(["plants"], 10)).length, 0);
});

test("a write over a version goes by the date the pages read, in another spelling or missing", async () => {
    install();
    const db = await importFresh(DB, "writesOverSpelling");
    const typed = { id: "p1", updatedAt: "2026-01-03T00:00:00Z", nickname: "Typed" };

    await db.put("plants", { id: "p1", updatedAt: "2026-01-01T00:00:00Z", UpdatedAt: "2026-01-02T00:00:00Z" });
    assert.equal(await db.put("plants", { ...typed }, false, "2026-01-01T00:00:00+00:00"), false);
    assert.equal(await db.put("plants", { ...typed }, false, "2026-01-02T00:00:00+00:00"), true);
    assert.deepEqual(await db.get("plants", "p1"), typed);

    await db.put("plants", { id: "p2" });
    assert.equal(await db.put("plants", { ...typed, id: "p2" }, false, "2026-01-01T00:00:00+00:00"), false);
    assert.equal(await db.put("plants", { ...typed, id: "p2" }, false, "0001-01-01T00:00:00+00:00"), true);
});

test("onversionchange closes the connection, and the next one opens the upgraded database again", async () => {
    const fake = install();
    const db = await importFresh(DB, "versionchange");

    await db.put("plants", { id: "p1", updatedAt: "2026-01-01T00:00:00Z" });
    const handle = fake.indexedDB.dbs.get("stikling");
    const opensBefore = fake.indexedDB.openCount.get("stikling");

    handle.triggerVersionChange();

    assert.equal(handle.closeCount, 1);
    assert.equal(await db.get("plants", "p1") !== null, true);
    assert.equal(fake.indexedDB.openCount.get("stikling"), opensBefore + 1);
});

test("onclose forgets the connection, so the next one opens fresh", async () => {
    const fake = install();
    const db = await importFresh(DB, "onclose");

    await db.put("plants", { id: "p1" });
    const handle = fake.indexedDB.dbs.get("stikling");
    const opensBefore = fake.indexedDB.openCount.get("stikling");

    handle.onclose();

    await db.get("plants", "p1");
    assert.equal(fake.indexedDB.openCount.get("stikling"), opensBefore + 1);
});

test("an upgrade blocked by another tab fails instead of hanging forever", async () => {
    const fake = install();
    fake.seed("stikling", 35, true); // an older database another tab keeps open
    const db = await importFresh(DB, "blocked");

    await assert.rejects(db.get("plants", "x"), /open in another tab/);
});

test("a connection that arrives after the blocked failure is closed and not used", async () => {
    const fake = install();
    const real = fake.indexedDB.open.bind(fake.indexedDB);
    const db = await importFresh(DB, "blockedlate");
    const stray = { closed: 0, close() { this.closed++; } };

    // The block fails the request, and then lifts, so the same request succeeds
    fake.indexedDB.open = () => {
        const request = {};
        queueMicrotask(() => {
            request.onblocked();
            request.result = stray;
            request.onsuccess();
        });
        return request;
    };
    await assert.rejects(db.get("plants", "x"), /open in another tab/);
    assert.equal(stray.closed, 1);

    fake.indexedDB.open = real;
    assert.equal(await db.get("plants", "x"), null);
});

// What a copy looks like to the person who says yes to removing it
const shown = async (db, id = null) => (await db.listCopies()).find(copy => copy.id === id);

async function fill(db, id, destination, entries) {
    await db.openCollection(id);
    if (destination) await db.put("syncState", { id: "destination", ...destination });
    for (const [store, key] of entries) await db.put(store, { id: key });
}

test("listCopies says what each database holds, whose it is and what isn't sent", async () => {
    const fake = install();
    const db = await importFresh(DB, "list");
    await fill(db, null, null, [["plants", "p1"]]);
    await fill(db, COLLECTION, { personId: "a", subject: "anna", name: "Kitchen", personName: "Anna", isOwner: true },
        [["plants", "p2"], ["photoUploads", "photo"], ["fileUploads", "file"]]);
    fake.indexedDB.databases = async () => [...fake.indexedDB.dbs.keys()].map(name => ({ name }));
    fake.indexedDB.dbs.set("stikling-something-else", fake.indexedDB.dbs.get("stikling"));

    const [main, kitchen, ...rest] = await db.listCopies();

    assert.deepEqual(rest, []);
    assert.deepEqual([main.id, main.collectionId, main.subject, main.name, main.pending, main.media], [null, null, null, null, 1, 0]);
    assert.deepEqual(kitchen, {
        id: COLLECTION, collectionId: COLLECTION, personId: "a", subject: "anna", name: "Kitchen", ownerName: null, personName: "Anna",
        isOwner: true, records: 3, pending: 1, media: 2, onlySettings: false
    });
});

test("listCopies finds the copies of everyone where the browser can't list its databases", async () => {
    const fake = install();
    const db = await importFresh(DB, "list-places");
    const [second, never] = [COLLECTION.replace(/^./, "2"), COLLECTION.replace(/^./, "3")];
    await fill(db, COLLECTION, { personId: "a", subject: "anna" }, [["plants", "p1"]]);
    await fill(db, second, null, [["plants", "p2"]]);
    await db.openCollection(null);
    fake.localStorage.setItem("stikling-current-person", "b");
    fake.localStorage.setItem("stikling-collections-a", JSON.stringify({ personId: "a", personName: "Anna", collections: [{ id: COLLECTION, name: "Kitchen" }, { id: never, name: "Never opened" }] }));
    fake.localStorage.setItem("stikling-collections-b", "not json");
    fake.localStorage.setItem(`stikling-last-sync-${second}`, "2026-01-01");

    const copies = await db.listCopies();

    assert.deepEqual(copies.map(c => c.id), [COLLECTION, second]);
    // The database says whose it is, and only its own person's list lends the name
    assert.deepEqual([copies[0].name, copies[0].personName, copies[0].subject], ["Kitchen", "Anna", "anna"]);
    assert.equal(fake.indexedDB.dbs.has(`stikling-${never}`), false);
});

test("a theme chosen before anything was added is only settings", async () => {
    install();
    const db = await importFresh(DB, "only-settings");
    await db.put("settings", { id: "5e7a1c40-3b2d-4f86-9a17-6d0c8e2b4f51" });
    assert.equal((await shown(db)).onlySettings, true);
    await db.put("plants", { id: "p1" });
    assert.equal((await shown(db)).onlySettings, false);
});

test("removeCopy deletes a separate copy but keeps the name in use until openCollection switches back", async () => {
    const fake = install();
    const db = await importFresh(DB, "removekeepsname");
    await fill(db, COLLECTION, null, [["plants", "p1"]]);

    assert.equal(await db.removeCopy(COLLECTION, await shown(db, COLLECTION)), true);

    // The name in use is NOT switched back here, so an in-flight sync can't write into the main database
    assert.equal(db.openDatabaseName(), `stikling-${COLLECTION}`);
    assert.equal(fake.indexedDB.dbs.has(`stikling-${COLLECTION}`), false);

    await db.openCollection(null);
    assert.equal(db.openDatabaseName(), "stikling");
    assert.equal(fake.localStorage.getItem("stikling-open-collection"), null);
});

test("removeCopy empties a copy whose database can't be deleted", async () => {
    const fake = install();
    const db = await importFresh(DB, "deletefails");
    await fill(db, COLLECTION, null, [["plants", "p1"]]);
    fake.indexedDB.failDelete.add(`stikling-${COLLECTION}`);

    assert.equal(await db.removeCopy(COLLECTION, await shown(db, COLLECTION)), true);

    assert.equal(fake.storeData(`stikling-${COLLECTION}`, "plants").size, 0);
});

test("removeCopy takes nothing when the copy isn't the one the person said yes to", async () => {
    const fake = install();
    const db = await importFresh(DB, "removechanged");
    await fill(db, COLLECTION, { subject: "anna" }, [["plants", "p1"]]);
    const before = await shown(db, COLLECTION);

    await db.put("plants", { id: "p2" });
    assert.equal(await db.removeCopy(COLLECTION, before), false);
    assert.equal(await db.removeCopy(COLLECTION, { ...await shown(db, COLLECTION), subject: "bo" }), false);
    assert.equal(fake.storeData(`stikling-${COLLECTION}`, "plants").size, 2);

    // Less that isn't sent is no reason to ask again
    const now = await shown(db, COLLECTION);
    await db.markSent([{ kind: "plants", id: "p2", mark: (await db.get("changes", "plants/p2")).mark }]);
    assert.equal(await db.removeCopy(COLLECTION, now), true);
});

test("removeCopy takes nothing when main has gone over to another collection since it was shown", async () => {
    const fake = install();
    const db = await importFresh(DB, "removeother");
    await fill(db, null, { subject: "anna", collectionId: COLLECTION }, [["plants", "p1"]]);
    const before = await shown(db);
    await db.put("syncState", { id: "destination", subject: "anna", collectionId: "other" });

    assert.equal(await db.removeCopy(null, before), false);
    assert.equal(fake.storeData("stikling", "plants").size, 1);
    assert.equal(await db.removeCopy(null, await shown(db)), true);
});

test("a database that was emptied but couldn't be deleted is no separate copy", async () => {
    const fake = install();
    const db = await importFresh(DB, "emptied");
    await fill(db, COLLECTION, { subject: "anna" }, []);
    await db.openCollection(null);
    fake.indexedDB.databases = async () => [...fake.indexedDB.dbs.keys()].map(name => ({ name }));
    assert.equal(await db.hasSeparateDatabase(COLLECTION), true);
    assert.deepEqual(await db.separateIds(), [COLLECTION]);

    fake.indexedDB.failDelete.add(`stikling-${COLLECTION}`);
    await db.removeCopy(COLLECTION, await shown(db, COLLECTION));

    assert.equal(await db.hasSeparateDatabase(COLLECTION), false);
    assert.deepEqual(await db.separateIds(), []);
});

test("removeCopy ignores what isn't a collection id, and one that isn't here is gone already", async () => {
    const fake = install();
    const db = await importFresh(DB, "removeignore");

    assert.equal(await db.removeCopy("not-a-guid", {}), false);
    assert.equal(await db.removeCopy(COLLECTION, {}), true);
    assert.equal(fake.indexedDB.dbs.size, 0);
});

test("nothing is written to a copy that is only open to look at", async () => {
    const fake = install();
    const first = await importFresh(DB, "look-fill");
    await fill(first, COLLECTION, { subject: "anna" }, [["plants", "p1"]]);
    fake.localStorage.setItem("stikling-looking-at", COLLECTION);
    const db = await importFresh(DB, "look");

    await db.put("settings", { id: "s" });
    await db.freeDeletedPhotoImages("2026-01-01");
    await db.noteSignIn("bo");
    await db.forgetSyncState("attempt");
    await assert.rejects(db.put("plants", { id: "p2" }), /only open to look at/);
    await assert.rejects(db.putMany("plants", [{ id: "p1", deletedAt: "2026-02-01T00:00:00Z" }]), /only open to look at/);
    assert.equal((await db.getAll("plants")).length, 1);
    assert.equal((await db.getAll("settings")).length, 0);
    assert.equal(await db.get("syncState", "differentSignIn"), null);

    // Opened as a collection the person is in, it is written to again
    db.stopLooking();
    await db.put("plants", { id: "p2" });
    assert.equal(fake.localStorage.getItem("stikling-looking-at"), null);
});

test("a sign-in in an earlier version is noticed from who the device asked the server about last", async () => {
    install();
    const db = await importFresh(DB, "earlier-version");
    await db.put("syncState", { id: "destination", personId: "a", subject: "anna", collectionId: COLLECTION });

    await db.noteSignIn("anna", null, "a");
    assert.equal(await db.get("syncState", "differentSignIn"), null);
    await db.noteSignIn("anna", null, null);
    assert.equal(await db.get("syncState", "differentSignIn"), null);
    await db.noteSignIn("anna", null, "b");
    assert.notEqual(await db.get("syncState", "differentSignIn"), null);
});

test("forgetSyncState forgets the open database and nothing else in it", async () => {
    install();
    const db = await importFresh(DB, "forgetmain");

    await db.put("plants", { id: "p1" });
    await db.put("syncState", { id: "state", cursor: 5 });

    await db.forgetSyncState();

    assert.equal(await db.get("syncState", "state"), null);
    assert.equal((await db.getAll("plants")).length, 1);
});

test("forgetSyncState while a collection is open forgets the main database too and closes it again", async () => {
    const fake = install();
    const db = await importFresh(DB, "forgetother");

    await db.put("plants", { id: "p1" });
    await db.put("syncState", { id: "state", cursor: 5 });
    const main = fake.indexedDB.dbs.get("stikling");

    await db.openCollection(COLLECTION);
    await db.put("syncState", { id: "state", cursor: 7 });
    const closesBefore = main.closeCount;
    await db.forgetSyncState();

    assert.equal(await db.get("syncState", "state"), null);
    assert.equal(fake.storeData("stikling", "syncState").size, 0);
    assert.equal(fake.storeData("stikling", "plants").size, 1);
    assert.equal(main.closeCount, closesBefore + 1);
});

test("removeCopy empties every store of the main database, whichever copy is open", async () => {
    const fake = install();
    const db = await importFresh(DB, "clearother");

    await db.put("plants", { id: "p1" });
    await db.put("syncState", { id: "state", cursor: 5 });
    const main = fake.indexedDB.dbs.get("stikling");

    await db.openCollection(COLLECTION);
    const before = await shown(db);
    const closesBefore = main.closeCount;
    assert.equal(await db.removeCopy(null, before), true);

    assert.equal(fake.storeData("stikling", "plants").size, 0);
    assert.equal(fake.storeData("stikling", "syncState").size, 0);
    assert.equal(main.closeCount, closesBefore + 1);
});

test("removeCopy closes the database even when emptying it fails", async () => {
    const fake = install();
    const db = await importFresh(DB, "clearfail");

    await db.put("plants", { id: "p1" });
    const main = fake.indexedDB.dbs.get("stikling");

    await db.openCollection(COLLECTION);
    const before = await shown(db);
    const closesBefore = main.closeCount;
    main.failMode = "abortNull";

    await assert.rejects(db.removeCopy(null, before), /aborted/);
    assert.equal(main.closeCount, closesBefore + 1);
});

test("a transaction aborted without an error says so", async () => {
    const fake = install();
    const db = await importFresh(DB, "abortnull");

    await db.get("plants", "x"); // open the database first
    fake.indexedDB.dbs.get("stikling").failMode = "abortNull";

    await assert.rejects(
        db.put("plants", { id: "p1" }),
        error => error.message === "IndexedDB transaction aborted");
});

test("an edit leaves no other spelling of a field it writes, and keeps what it doesn't know", async () => {
    const fake = install();
    const db = await importFresh(DB, "spellings");
    await db.put("plants", { id: "p1" }); // opens the database
    const store = fake.storeData("stikling", "plants");
    const later = { deleted: null, farve: "red", newField: { a: 1 } };
    // Before and after the exact name, since the pages read the last spelling
    store.set("p1", { DeletedAt: null, id: "p1", deletedAt: null, nickname: "Old", NickName: "Older", DELETEDAT: null, ...later });

    await db.put("plants", { id: "p1", nickname: "New", deletedAt: "2026-02-01T00:00:00Z" });

    assert.deepEqual(await db.get("plants", "p1"), { id: "p1", nickname: "New", deletedAt: "2026-02-01T00:00:00Z", ...later });
    assert.deepEqual((await db.getPending(["plants"], 10))[0].data, await db.get("plants", "p1"));
});

test("only the letters the pages read as the same count as another spelling", async () => {
    const fake = install();
    const db = await importFresh(DB, "letters");
    await db.put("plants", { id: "p1" });
    const store = fake.storeData("stikling", "plants");
    // A dotless i, a long s and the Kelvin sign are other letters to System.Text.Json, also in capitals
    const others = { "l\u0131ght": 1, "\u017Fpecies": 2, "li\u212Aeslight": 3, "stra\u00DFe": 4 };
    store.set("p1", { id: "p1", ...others, "\u00C6ble": 5, LIGHT: 6 });

    const value = { id: "p1", light: "Low", species: "alba", likesLight: "Low", strasse: 7, "\u00E6ble": 8 };
    await db.put("plants", { ...value });

    assert.deepEqual(await db.get("plants", "p1"), { ...value, ...others });
});

test("putMany and a copy from the server replace the stored record with its spellings", async () => {
    const fake = install();
    const db = await importFresh(DB, "spellingsreplaced");
    await db.put("plants", { id: "p1" });
    const store = fake.storeData("stikling", "plants");
    const deleted = { id: "p1", updatedAt: "2026-02-01T00:00:00Z", deletedAt: "2026-02-01T00:00:00Z" };
    const stored = { id: "p1", updatedAt: "2026-01-01T00:00:00Z", deletedAt: null, DeletedAt: null };

    store.set("p1", stored);
    await db.putMany("plants", [deleted]);
    assert.deepEqual(await db.get("plants", "p1"), deleted);

    store.set("p1", stored);
    await db.saveFromServer("plants", [{ data: deleted, replaces: stored.updatedAt }]);
    assert.deepEqual(await db.get("plants", "p1"), deleted);
});

test("putMany keeps local fields missing from the backup without bringing back a cleared field", async () => {
    install();
    const db = await importFresh(DB, "restorefields");
    const extra = { future: { values: [1, 2] }, other: null };
    await db.put("plants", { id: "a", NickName: "Old", ...extra });
    await db.put("plants", { id: "b", future: "Old" });

    await db.putMany("plants", [{ id: "a", nickname: null }, { id: "b", future: "New" }, { id: "c" }]);

    const expected = [{ id: "a", nickname: null, ...extra }, { id: "b", future: "New" }, { id: "c" }];
    assert.deepEqual(await db.getAll("plants"), expected);
    assert.deepEqual((await db.getPending(["plants"], 10)).map(entry => entry.data), expected);
});

test("putMany writes every record and puts each one on the change list", async () => {
    const fake = install();
    const db = await importFresh(DB, "putmany");

    await db.putMany("plants", [{ id: "a" }, { id: "b" }]);

    assert.deepEqual((await db.getAll("plants")).map(p => p.id).sort(), ["a", "b"]);
    assert.equal(await db.countPending(), 2);

    // Stores that aren't records don't go on the change list
    await db.putMany("syncState", [{ id: "state" }]);
    assert.equal(await db.countPending(), 2);

    await db.putMany("plants", []);
    assert.equal((await db.getAll("plants")).length, 2);
});

const androidRow = {
    id: "p1", updatedAt: "2026-01-01T00:00:00Z", createdAt: "2026-01-01T00:00:00.1230000Z",
    tags: null, details: [{ note: "Before" }]
};

for (const [change, current] of [
    ["added", { ...androidRow, nickname: "Now named" }],
    ["removed", Object.fromEntries(Object.entries(androidRow).filter(([name]) => name !== "tags"))],
    ["added inside a list", { ...androidRow, details: [{ note: "Before", flag: false }] }],
    ["removed inside a list", { ...androidRow, details: [{}] }],
    ["edited inside a list", { ...androidRow, details: [{ note: "After" }] }]
]) {
    test("a field " + change + " at the same timestamp stops a restore", async () => {
        const fake = install();
        const db = await importFresh(DB, "restore-" + change);
        await db.put("plants", androidRow);
        const snapshot = await db.restoreSnapshot(["plants"]);
        // Simulate a sync replacing the entire row, including any removed fields.
        fake.storeData("stikling", "plants").set("p1", current);
        const pending = await db.getPending(["plants"], 10);

        await assert.rejects(snapshot.commitRestore({ plants: [{ id: "p1", nickname: "From backup" }] }, [], []),
            /RestoreSourceChanged/);
        assert.deepEqual(await db.get("plants", "p1"), current);
        assert.deepEqual(await db.getPending(["plants"], 10), pending);
    });
}

test("unchanged Android dates and null lists match the raw snapshot on every retry", async () => {
    const fake = install();
    const db = await importFresh(DB, "restore-raw");
    await db.put("plants", androidRow);
    const snapshot = await db.restoreSnapshot(["plants"]);
    assert.deepEqual(snapshot.getAll("plants"), [androidRow]);
    fake.storeData("stikling", "plants").set("p1", structuredClone(androidRow));
    const restored = { ...androidRow, createdAt: "2026-01-01T00:00:00.123Z", tags: [], nickname: "From backup" };

    await snapshot.commitRestore({ plants: [restored] }, [], []);
    assert.deepEqual(await db.get("plants", "p1"), restored);
    assert.equal(await db.countPending(), 1);
});

test("a safety copy cannot drop a file that sync or the pages still see as live", async () => {
    const fake = install();
    const db = await importFresh(DB, "restore-deletion");
    const id = "abcdef01-2222-3333-4444-555555555555";
    const updatedAt = "2026-01-01T00:00:00Z";
    const deletion = { id, updatedAt: "2027-01-01T00:00:00Z", deletedAt: "2027-01-01T00:00:00Z" };
    await db.putFileBytes(id, new Blob(["receipt"]));
    for (const stamps of [
        { deletedAt: null, DeletedAt: updatedAt },
        { DeletedAt: updatedAt },
        { deletedAt: updatedAt, DeletedAt: null },
        { UpdatedAt: deletion.updatedAt },
        { Id: COLLECTION }
    ]) {
        const row = { id, updatedAt, ...stamps };
        fake.storeData("stikling", "files").set(id, row);
        await assert.rejects(async () => {
            const snapshot = await db.restoreSnapshot(["files"], null, true);
            await snapshot.commitRestore({ files: [deletion] }, [], []);
        }, /RestoreConflictingRecords/);
        assert.deepEqual(await db.get("files", id), row);
        assert.equal(await (await db.getFileBlob(id)).text(), "receipt");
        assert.equal(await db.countFileUploads(), 1);
        assert.equal(await db.countPending(), 0);
    }

    // Only the explicit choice to go ahead without a copy allows the deletion.
    const retry = await db.restoreSnapshot(["files"], null, false);
    assert.deepEqual(retry.getAll("files"), [{ id, updatedAt }]);
    await retry.commitRestore({ files: [deletion] }, [], []);
    assert.equal(await db.hasFileBlob(id), false);
    await retry.release();
});

for (const saveFirst of [true, false]) {
    test("a restore replaces an uppercase key and its sync mark atomically, saveFirst " + saveFirst, async () => {
        const fake = install();
        const db = await importFresh(DB, "restore-key-" + saveFirst);
        const id = "abcdef01-2222-3333-4444-555555555555";
        const original = { id: id.toUpperCase(), nickname: "Old", future: { note: "Keep" } };
        await db.put("plants", original);
        const pending = await db.getPending(["plants"], 10);
        const snapshot = await db.restoreSnapshot(["plants"], null, saveFirst);
        const restored = { id, nickname: "Restored" };
        const handle = fake.indexedDB.dbs.get("stikling");
        handle.failPutKey = id;
        await assert.rejects(snapshot.commitRestore({ plants: [restored] }, [], []), { name: "QuotaExceededError" });
        assert.deepEqual(await db.getAll("plants"), [original]);
        assert.deepEqual(await db.getPending(["plants"], 10), pending);
        handle.failPutKey = null;
        await snapshot.commitRestore({ plants: [restored] }, [], []);
        await snapshot.release();
        const next = await db.restoreSnapshot(["plants"], null, true);
        assert.deepEqual(next.getAll("plants"), [{ ...restored, future: original.future }]);
        assert.equal(await db.countPending(), 1);
        assert.equal((await db.getPending(["plants"], 10))[0].id, id);
        await next.release();
    });
}

test("a duplicate GUID cannot be copied but an explicit restore can replace both keys", async () => {
    install();
    const db = await importFresh(DB, "restore-duplicate");
    const id = "abcdef01-2222-3333-4444-555555555555";
    await db.put("plants", { id, nickname: "First" });
    await db.put("plants", { id: id.toUpperCase(), nickname: "Second" });
    await assert.rejects(db.restoreSnapshot(["plants"], null, true), /RestoreConflictingRecords/);
    const retry = await db.restoreSnapshot(["plants"]);
    const restored = { id, nickname: "From backup" };
    await retry.commitRestore({ plants: [restored] }, [], []);
    assert.deepEqual(await db.getAll("plants"), [restored]);
    assert.equal(await db.countPending(), 1);
    await retry.release();
});

test("reordering fields only matters when it changes the value read", async () => {
    const fake = install();
    const db = await importFresh(DB, "restore-order");
    const first = { id: "p", details: [{ note: "Old", Note: "New", flag: true }], a: 1, A: 1 };
    await db.put("plants", first);
    const snapshot = await db.restoreSnapshot(["plants"]);
    const store = fake.storeData("stikling", "plants");
    store.set("p", { A: 1, a: 1, details: [{ flag: true, note: "Old", Note: "New" }], id: "p" });
    await snapshot.commitRestore({}, [], []);
    store.set("p", { ...first, details: [{ Note: "New", flag: true, note: "Old" }] });
    await assert.rejects(snapshot.commitRestore({}, [], []), /RestoreSourceChanged/);
    await snapshot.release();
});

test("a conflicting insert in the last store rolls back the earlier store and its sync mark", async () => {
    install();
    const db = await importFresh(DB, "restore-last");
    const snapshot = await db.restoreSnapshot(["plants", "nameChecks"]);
    await db.put("nameChecks", { id: "check", note: "Other tab" });
    const before = await db.getPending(["plants", "nameChecks"], 10);

    await assert.rejects(snapshot.commitRestore({
        plants: [{ id: "p1" }], nameChecks: [{ id: "check", note: "From backup" }]
    }, [], []), /RestoreSourceChanged/);

    assert.equal(await db.get("plants", "p1"), null);
    assert.equal((await db.get("nameChecks", "check")).note, "Other tab");
    assert.deepEqual(await db.getPending(["plants", "nameChecks"], 10), before);
});

const restoreReader = {
    invokeMethod(method, id, size) {
        assert.equal(method, "Read");
        return { bytes: new TextEncoder().encode(id + size), contentType: size === "file" ? "application/pdf" : "image/webp" };
    }
};

test("a full disk on the last attachment rolls back records, earlier media and all queues", async () => {
    const fake = install();
    const db = await importFresh(DB, "restore-quota");
    const snapshot = await db.restoreSnapshot(["plants", "photos", "files"]);
    const changes = { plants: [{ id: "p" }], photos: [{ id: "photo" }], files: [{ id: "file" }] };
    // Fail on the blob, after its record and both images have been written.
    const reader = {
        invokeMethod(method, id, size) {
            if (size === "file") fake.indexedDB.dbs.get("stikling").failPutKey = id;
            return restoreReader.invokeMethod(method, id, size);
        }
    };
    await assert.rejects(snapshot.commitRestore(changes, ["photo"], ["file"], reader), { name: "QuotaExceededError" });
    assert.equal(fake.localStorage.getItem("stikling-has-records"), null);
    for (const store of ["plants", "photos", "files", "changes", "photoBlobs", "fileBlobs", "photoUploads", "fileUploads"])
        assert.equal(fake.storeData("stikling", store).size, 0, store);

    fake.indexedDB.dbs.get("stikling").failPutKey = null;
    assert.deepEqual(await snapshot.commitRestore(changes, ["photo"], ["file"], restoreReader), { photos: 1, files: 1 });
    assert.equal(fake.localStorage.getItem("stikling-has-records"), "1");
    assert.equal(await (await db.getBlob("photo")).text(), "photofull");
    assert.equal(await (await db.getBlob("photo:thumb")).text(), "photothumbnail");
    assert.equal(await (await db.getFileBlob("file")).text(), "filefile");
    assert.equal(fake.storeData("stikling", "photoUploads").size, 1);
    assert.equal(fake.storeData("stikling", "fileUploads").size, 1);
    assert.equal(await db.countPending(), 3);
});

test("a sync deletion stops a later part from filling a missing image even when no records need writing", async () => {
    const fake = install();
    const db = await importFresh(DB, "restore-media-deletion");
    await db.put("photos", { id: "photo" });
    const snapshot = await db.restoreSnapshot(["photos"]);
    await db.put("photos", { id: "photo", deletedAt: "2027-01-01T00:00:00Z" });
    await assert.rejects(snapshot.commitRestore({}, ["photo"], [], restoreReader), /RestoreSourceChanged/);
    assert.equal(await db.getBlob("photo"), null);
    assert.equal(fake.storeData("stikling", "photoUploads").size, 0);
});

test("later parts fill only missing sizes and a ZIP read failure rolls back the entire part", async () => {
    install();
    const db = await importFresh(DB, "restore-parts");
    const snapshot = await db.restoreSnapshot(["photos"]);
    const changes = { photos: [{ id: "photo" }] };
    const first = { invokeMethod: (method, id, size) => size === "full" ? restoreReader.invokeMethod(method, id, size) : null };
    await snapshot.commitRestore(changes, ["photo"], [], first);
    assert.equal(await db.getBlob("photo:thumb"), null);
    await snapshot.release();
    const second = await db.restoreSnapshot(["photos"]);
    const failed = { invokeMethod() { throw new Error("Broken ZIP"); } };
    await assert.rejects(second.commitRestore({ photos: [{ id: "more" }] }, ["photo"], [], failed), /Broken ZIP/);
    assert.equal(await db.get("photos", "more"), null);
    const read = [];
    assert.deepEqual(await second.commitRestore({}, ["photo"], [], {
        invokeMethod(method, id, size) {
            read.push(size);
            return restoreReader.invokeMethod(method, id, size);
        }
    }), { photos: 1, files: 0 });
    assert.deepEqual(read, ["thumbnail"]);
    assert.equal(await (await db.getBlob("photo")).text(), "photofull");
    assert.equal(await (await db.getBlob("photo:thumb")).text(), "photothumbnail");
});

test("putMany frees the bytes of a file that a restore deletes, and keeps those of the others", async () => {
    const fake = install();
    const db = await importFresh(DB, "putmanyfiles");
    for (const id of ["gone", "kept"]) {
        await db.put("files", { id });
        await db.putFileBytes(id, new Blob([id]));
    }

    await db.putMany("files", [{ id: "gone", deletedAt: "2026-02-01T00:00:00Z" }, { id: "kept", deletedAt: null }]);

    assert.equal(await db.hasFileBlob("gone"), false);
    assert.equal(await db.hasFileBlob("kept"), true);
    assert.deepEqual([...fake.storeData("stikling", "fileUploads").keys()], ["kept"]);
    assert.equal(await db.isPending("files", "gone"), true);
});

test("getPending skips what sync already passed and reads each record with its entry", async () => {
    const fake = install();
    const db = await importFresh(DB, "pending");

    await db.put("plants", { id: "a", nickname: "A" });
    await db.put("plants", { id: "b", nickname: "B" });
    await db.put("plants", { id: "c", nickname: "C" });

    const all = await db.getPending(["plants"], 10);
    assert.deepEqual(all.map(p => p.id), ["a", "b", "c"]);
    assert.equal(all[0].kind, "plants");
    assert.equal(all[0].data.nickname, "A");
    assert.ok(all[0].mark);

    const rest = await db.getPending(["plants"], 10, "plants/b");
    assert.deepEqual(rest.map(p => p.id), ["c"]);

    const capped = await db.getPending(["plants"], 2, "plants/a");
    assert.deepEqual(capped.map(p => p.id), ["b", "c"]);
});

test("getPending fills a page across skipped kinds and keeps missing records in key order", async () => {
    const fake = install();
    const db = await importFresh(DB, "pendingkinds");
    await db.putMany("plants", [{ id: "c" }, { id: "b" }, { id: "a" }]);
    await db.putMany("photos", [{ id: "b" }, { id: "a" }]);
    await db.putMany("files", [{ id: "c" }, { id: "a" }, { id: "b" }]);
    fake.storeData("stikling", "plants").delete("a");

    const kinds = ["plants", "files", "plants"];
    const page = await db.getPending(kinds, 2, "files/b");
    assert.deepEqual(page.map(p => [p.kind, p.id, p.data]), [
        ["files", "c", { id: "c" }], ["plants", "a", null]
    ]);
    assert.equal(page[1].mark, fake.storeData("stikling", "changes").get("plants/a").mark);
    assert.deepEqual((await db.getPending(["plants"], 2)).map(p => p.id), ["a", "b"]);
    assert.deepEqual((await db.getPending(kinds, 1, "plants/aa")).map(p => p.id), ["b"]);
    assert.deepEqual(await db.getPending(kinds, 2, "plants/c"), []);
    assert.deepEqual(await db.getPending(["pots"], 2), []);
    assert.deepEqual(await db.getPending([], 1), []);
    assert.deepEqual(await db.getPending(kinds, 0), []);
    assert.deepEqual(await db.getPending(kinds, -1), []);
});

test("isPending is true until what was sent is marked as sent", async () => {
    install();
    const db = await importFresh(DB, "ispending");

    await db.put("photos", { id: "a" });
    assert.equal(await db.isPending("photos", "a"), true);
    assert.equal(await db.isPending("files", "a"), false);
    assert.equal(await db.isPending("photos", "b"), false);

    await db.markSent(await db.getPending(["photos"], 10));
    assert.equal(await db.isPending("photos", "a"), false);
});

test("a newly queued upload without a record yet is kept", async () => {
    const fake = install();
    const db = await importFresh(DB, "inflight");

    await db.putPhotoImages("photo", new Blob(["full"]), null);
    await db.putFileBytes("file", new Blob(["x"]));

    await db.getPhotoUploads(null, 10);
    await db.getFileUploads(null, 10);

    assert.deepEqual(await db.getPhotoUploads(null, 10), ["photo"]);
    assert.deepEqual(await db.getFileUploads(null, 10), ["file"]);
    assert.equal(await db.hasBlob("photo"), true);
    assert.equal(await db.hasFileBlob("file"), true);
});

test("listing uploads drops expired entries without removing photos, thumbnails or files", async () => {
    install();
    const db = await importFresh(DB, "orphan");
    const old = Date.now() - 16 * 60 * 1000;
    for (const id of ["gone", "kept", "later"]) {
        await db.putPhotoImages(id, new Blob(["full"]), new Blob(["thumb"]));
        await db.putFileBytes(id, new Blob(["file"]));
        await db.put("photoUploads", { id, queuedAt: old });
        await db.put("fileUploads", { id, queuedAt: old });
    }
    await db.put("photos", { id: "kept" });
    await db.put("files", { id: "kept" });

    assert.deepEqual(await db.getPhotoUploads(null, 2), ["gone", "kept"]);
    assert.deepEqual(await db.getFileUploads(null, 2), ["gone", "kept"]);
    assert.deepEqual(await db.getPhotoUploads(null, 2), ["kept", "later"]);
    assert.deepEqual(await db.getFileUploads(null, 2), ["kept", "later"]);
    assert.deepEqual(await db.getPhotoUploads(null, 2), ["kept"]);
    assert.deepEqual(await db.getFileUploads(null, 2), ["kept"]);
    for (const id of ["gone", "kept", "later"]) {
        assert.equal(await db.hasBlob(id), true);
        assert.equal(await db.hasBlob(id + ":thumb"), true);
        assert.equal(await db.hasFileBlob(id), true);
    }
});

test("a draft queued by the first sync still has both images when the form is saved", async t => {
    install();
    const db = await importFresh(DB, "draft");
    let now = Date.now();
    t.mock.method(Date, "now", () => now);
    await db.putPhotoImages("draft", new Blob(["full"]), new Blob(["thumb"]), false);
    assert.equal(await db.countPhotoUploads(), 0);
    await db.queueAll(["photos"]);

    now += 16 * 60 * 1000;
    assert.deepEqual(await db.getPhotoUploads(null, 10), ["draft"]);
    assert.equal(await db.countPhotoUploads(), 0);

    await db.putMany("photos", [{ id: "draft" }]);
    await db.queuePhotoUpload("draft");
    assert.deepEqual(await db.getPhotoUploads(null, 10), ["draft"]);
    assert.equal(await (await db.getBlob("draft")).text(), "full");
    assert.equal(await (await db.getBlob("draft:thumb")).text(), "thumb");
});

test("a slow import keeps the first photo while the rest of the batch is downloading", async t => {
    install();
    const db = await importFresh(DB, "slowimport");
    let now = Date.now();
    t.mock.method(Date, "now", () => now);
    await db.putPhotoImages("first", new Blob(["full"]), new Blob(["thumb"]));

    now += 16 * 60 * 1000;
    assert.deepEqual(await db.getPhotoUploads(null, 10), ["first"]);
    assert.equal(await db.countPhotoUploads(), 0);
    await db.putPhotoImages("last", new Blob(["last"]), null);
    await db.putMany("photos", [{ id: "first" }, { id: "last" }]);

    assert.equal(await (await db.getBlob("first")).text(), "full");
    assert.equal(await (await db.getBlob("first:thumb")).text(), "thumb");
});

test("counting selected photo uploads is read only and counts each id once", async () => {
    const fake = install();
    const first = await importFresh(DB, "count-fill");
    await first.openCollection(COLLECTION);
    await first.putPhotoImages("old", new Blob(["full"]), null);
    await first.put("photoUploads", { id: "old", queuedAt: Date.now() - 16 * 60 * 1000 });
    await first.put("photoUploads", { id: "unstamped" });
    await first.put("photoUploads", { id: "other" });

    fake.localStorage.setItem("stikling-looking-at", COLLECTION);
    const db = await importFresh(DB, "count-look");
    assert.equal(await db.countUploadsAmong(["old", "old", "unstamped", "absent"]), 2);
    assert.equal(await db.countUploadsAmong([]), 0);
    assert.equal(await db.countPhotoUploads(), 3);
    assert.equal(await db.hasBlob("old"), true);
    assert.deepEqual(await db.get("photoUploads", "unstamped"), { id: "unstamped" });
});

test("an unreadable queue time cannot expire an upload and free its bytes", async () => {
    install();
    const db = await importFresh(DB, "badtime");
    await db.putFileBytes("file", new Blob(["file"]));
    await db.put("fileUploads", { id: "file", queuedAt: null });

    const before = Date.now();
    await db.getFileUploads(null, 10);
    assert.ok((await db.get("fileUploads", "file")).queuedAt >= before);
    assert.equal(await db.hasFileBlob("file"), true);
});

test("a legacy upload gets a time and relisting the whole collection keeps its orphan timeout", async () => {
    const fake = install();
    const db = await importFresh(DB, "unstamped");

    await db.put("photoUploads", { id: "old" });
    await db.getPhotoUploads(null, 10);
    const stamped = fake.storeData("stikling", "photoUploads").get("old").queuedAt;
    assert.equal(typeof stamped, "number");

    await db.putPhotoImages("old", new Blob(["full"]), null, false);
    await db.queueAll(["photos"]);
    assert.equal(fake.storeData("stikling", "photoUploads").get("old").queuedAt, stamped);
});

test("putPhotoImages with queue off keeps the images without listing them to send", async () => {
    const fake = install();
    const db = await importFresh(DB, "queueoff");

    await db.putPhotoImages("id1", new Blob(["full"]), new Blob(["thumb"]), false);
    assert.equal(await db.hasBlob("id1"), true);
    assert.equal(await db.hasBlob("id1:thumb"), true);
    assert.equal(await db.countPhotoUploads(), 0);

    await db.putPhotoImages("id2", new Blob(["full"]), null, true);
    assert.equal(await db.countPhotoUploads(), 1);
});

test("images and bytes are freed only when sync and the pages both read the record as deleted", async () => {
    const fake = install();
    const db = await importFresh(DB, "halfdeleted");
    const at = "2026-10-01T10:00:00Z";
    // Deleted to sync alone, to the pages alone, to both in either order, and to both on two days.
    const records = [
        { deletedAt: at, DeletedAt: null },
        { deletedAt: null, DeletedAt: at },
        { deletedAt: at, DeletedAt: at },
        { DeletedAt: at, deletedAt: at },
        { deletedAt: at, DeletedAt: "2026-12-01T10:00:00Z" },
    ].map((deleted, i) => ({ id: `r${i}`, ...deleted }));
    const images = () => Promise.all(records.map(record => db.hasBlob(record.id)));
    const files = () => Promise.all(records.map(record => db.hasFileBlob(record.id)));
    const fill = async () => {
        for (const { id } of records) {
            await db.putPhotoImages(id, new Blob(["full"]), null, false);
            await db.putFileBytes(id, new Blob(["x"]));
        }
    };

    await fill();
    for (const record of records) {
        await db.put("photos", record);
        await db.put("files", record);
    }
    await db.freeDeletedPhotoImages("2026-11-01T10:00:00Z");

    assert.deepEqual(await files(), [true, true, false, false, false]);
    // The last one was deleted after the cutoff by one of its two days, so its images wait.
    assert.deepEqual(await images(), [true, true, false, false, true]);

    await fill();
    const copies = records.map(data => ({ data, replaces: null }));
    fake.storeData("stikling", "photos").clear();
    fake.storeData("stikling", "files").clear();
    await db.saveFromServer("photos", copies);
    await db.saveFromServer("files", copies);

    assert.deepEqual(await files(), [true, true, false, false, false]);
    assert.deepEqual(await images(), [true, true, false, false, false]);
});

test("images and bytes are kept while the day sync or the pages read can't be read", async () => {
    const fake = install();
    const db = await importFresh(DB, "unreadabledays");
    const at = "2026-10-01T10:00:00Z";
    const records = [
        { deletedAt: at, DeletedAt: "not a day" },
        { deletedAt: "not a day", DeletedAt: at },
    ].map((deleted, i) => ({ id: `r${i}`, ...deleted }));
    const here = () => Promise.all(records.flatMap(({ id }) => [db.hasBlob(id), db.hasFileBlob(id)]));
    const fill = async () => {
        for (const { id } of records) {
            await db.putPhotoImages(id, new Blob(["full"]), null, false);
            await db.putFileBytes(id, new Blob(["x"]));
        }
    };

    await fill();
    for (const record of records) {
        await db.put("photos", record);
        await db.put("files", record);
    }
    await db.freeDeletedPhotoImages("2026-11-01T10:00:00Z");
    assert.deepEqual(await here(), [true, true, true, true]);

    fake.storeData("stikling", "photos").clear();
    fake.storeData("stikling", "files").clear();
    const copies = records.map(data => ({ data, replaces: null }));
    await db.saveFromServer("photos", copies);
    await db.saveFromServer("files", copies);
    assert.deepEqual(await here(), [true, true, true, true]);
});

test("starting over lists every photo with an image here to send, also one with only its thumbnail", async () => {
    install();
    const db = await importFresh(DB, "startover");
    await db.putPhotoImages("both", new Blob(["f"]), new Blob(["t"]), false);
    await db.putPhotoImages("small", null, new Blob(["t"]), false);

    await db.queueAll(["photos"]);

    assert.deepEqual(await db.getPhotoUploads(null, 10), ["both", "small"]);
});

test("persistence isn't asked for before the first record is saved", async () => {
    const fake = install();
    const db = await importFresh(DB, "persist");

    assert.equal(await db.requestPersistence(), false);
    assert.equal(fake.storage.persistCalls, 0);

    await db.put("plants", { id: "p1" });
    assert.equal(fake.storage.persistCalls, 1); // the first record asked

    assert.equal(await db.requestPersistence(), true); // already persisted now
    assert.equal(fake.storage.persistCalls, 1);
});

test("persistence can be asked for directly", async () => {
    const fake = install();
    const db = await importFresh(DB, "persistforce");

    assert.equal(await db.requestPersistence(true), true);
    assert.equal(fake.storage.persistCalls, 1);
});

// The upgrade blocks in db.js, read from its source: the version each one is for and the stores it makes
async function upgradeBlocks() {
    const { readFile } = await import("node:fs/promises");
    const source = await readFile(new URL(DB, import.meta.url), "utf8");
    const version = Number(source.match(/const DB_VERSION = (\d+);/)[1]);
    const firstStores = JSON.parse(source.match(/const STORES_V1 = (\[[^\]]*\]);/)[1]);
    const parts = source.split(/if \(event\.oldVersion < (\d+)\) \{/);
    const blocks = [];
    for (let i = 1; i < parts.length; i += 2) {
        const number = Number(parts[i]);
        const stores = number === 1
            ? firstStores
            : [...parts[i + 1].matchAll(/createObjectStore\("(\w+)"/g)].map(m => m[1]);
        blocks.push({ number, stores });
    }
    return { version, blocks };
}

test("there is one upgrade block for each version, in order, up to DB_VERSION", async () => {
    const { version, blocks } = await upgradeBlocks();

    assert.deepEqual(blocks.map(b => b.number), Array.from({ length: version }, (_, i) => i + 1));
});

test("a new device gets every store", async () => {
    const { blocks } = await upgradeBlocks();
    const fake = install();
    const db = await importFresh(DB, "fresh");

    await db.get("plants", "x");

    const made = fake.indexedDB.dbs.get("stikling").objectStoreNames;
    assert.deepEqual([...made].sort(), blocks.flatMap(b => b.stores).sort());
});

test("a database from every older version upgrades without losing a store or a record", async () => {
    const { version, blocks } = await upgradeBlocks();
    const every = blocks.flatMap(b => b.stores).sort();

    for (let old = 1; old < version; old++) {
        const fake = install();
        const seeded = fake.seed("stikling", old);
        const before = blocks.filter(b => b.number <= old).flatMap(b => b.stores);
        for (const name of before) {
            seeded.createObjectStore(name, name.endsWith("Blobs") ? undefined : { keyPath: "id" });
            fake.storeData("stikling", name).set("kept", { id: "kept" });
        }
        const db = await importFresh(DB, `upgrade-from-${old}`);

        await db.get("plants", "x");

        const upgraded = fake.indexedDB.dbs.get("stikling");
        assert.equal(upgraded.version, version, `from version ${old}`);
        assert.deepEqual([...upgraded.objectStoreNames].sort(), every, `from version ${old}`);
        for (const name of before)
            assert.deepEqual(fake.storeData("stikling", name).get("kept"), { id: "kept" }, `${name} from version ${old}`);
    }
});

test("a database from version 37 gets the stocktakeEntries store and keeps its saved views", async () => {
    const fake = install();
    const seeded = fake.seed("stikling", 37);
    seeded.createObjectStore("plants", { keyPath: "id" });
    seeded.createObjectStore("savedViews", { keyPath: "id" });
    fake.storeData("stikling", "savedViews").set("kept", { id: "kept", name: "Frost tender" });
    const db = await importFresh(DB, "upgrade-37-to-38");

    await db.get("plants", "x");

    const upgraded = fake.indexedDB.dbs.get("stikling");
    assert.equal(upgraded.version, 41);
    assert.ok([...upgraded.objectStoreNames].includes("stocktakeEntries"));
    assert.deepEqual(fake.storeData("stikling", "savedViews").get("kept"), { id: "kept", name: "Frost tender" });
});

test("a database from version 38 gets the germinationTests store and keeps its seed lots", async () => {
    const fake = install();
    const seeded = fake.seed("stikling", 38);
    seeded.createObjectStore("plants", { keyPath: "id" });
    seeded.createObjectStore("seedLots", { keyPath: "id" });
    seeded.createObjectStore("stocktakeEntries", { keyPath: "id" });
    fake.storeData("stikling", "seedLots").set("kept", { id: "kept", genus: "Hoya", sowBy: "2027-03-01" });
    const db = await importFresh(DB, "upgrade-38-to-39");

    await db.get("plants", "x");

    const upgraded = fake.indexedDB.dbs.get("stikling");
    assert.equal(upgraded.version, 41);
    assert.ok([...upgraded.objectStoreNames].includes("germinationTests"));
    assert.ok([...upgraded.objectStoreNames].includes("stocktakeEntries"));
    assert.deepEqual(fake.storeData("stikling", "seedLots").get("kept"), { id: "kept", genus: "Hoya", sowBy: "2027-03-01" });
});

test("a database from version 39 gets the promises store and keeps its germination tests", async () => {
    const fake = install();
    const seeded = fake.seed("stikling", 39);
    seeded.createObjectStore("plants", { keyPath: "id" });
    seeded.createObjectStore("germinationTests", { keyPath: "id" });
    fake.storeData("stikling", "germinationTests").set("kept", { id: "kept", seedLotId: "lot", sown: 10, cameUp: 6 });
    const db = await importFresh(DB, "upgrade-39-to-40");

    await db.get("plants", "x");

    const upgraded = fake.indexedDB.dbs.get("stikling");
    assert.equal(upgraded.version, 41);
    assert.ok([...upgraded.objectStoreNames].includes("promises"));
    assert.ok([...upgraded.objectStoreNames].includes("germinationTests"));
    assert.deepEqual(fake.storeData("stikling", "germinationTests").get("kept"), { id: "kept", seedLotId: "lot", sown: 10, cameUp: 6 });
});

test("a database from version 40 gets the nameChecks store and keeps its promises", async () => {
    const fake = install();
    const seeded = fake.seed("stikling", 40);
    seeded.createObjectStore("plants", { keyPath: "id" });
    seeded.createObjectStore("promises", { keyPath: "id" });
    fake.storeData("stikling", "promises").set("kept", { id: "kept", of: "Propagation", madeOn: "2026-11-01", to: "Anna" });
    const db = await importFresh(DB, "upgrade-40-to-41");

    await db.get("plants", "x");

    const upgraded = fake.indexedDB.dbs.get("stikling");
    assert.equal(upgraded.version, 41);
    assert.ok([...upgraded.objectStoreNames].includes("nameChecks"));
    assert.ok([...upgraded.objectStoreNames].includes("promises"));
    assert.deepEqual(fake.storeData("stikling", "promises").get("kept"), { id: "kept", of: "Propagation", madeOn: "2026-11-01", to: "Anna" });
});

test("signing out from a second database keeps the main destination and resets both cursors", async () => {
    install();
    const db = await importFresh(DB, "keep-destination");
    const target = { personId: "person", subject: "first", collectionId: "main", isOwner: true };
    assert.equal(await db.prepareSync(null, target, false), true);
    await db.saveSyncState({ collectionId: "main", cursor: 9, kinds: "plants" });
    await db.openCollection(COLLECTION);
    await db.saveSyncState({ collectionId: COLLECTION, cursor: 5, kinds: "plants" });
    await db.forgetSyncState();
    assert.equal(await db.getSyncState(), null);
    assert.equal(await db.mainCollectionId(), "main");

    await db.openCollection(null);
    await db.put("plants", { id: "p1" });
    assert.equal(await db.getSyncState(), null);
    assert.equal(await db.prepareSync(null, { ...target, collectionId: COLLECTION }, false), false);
    assert.equal(await db.prepareSync(null, target, false), true);
    assert.equal((await db.getSyncState()).cursor, 0);
    assert.equal(await db.countPending(), 1);
});

test("records kept by an older app need consent even with no change list", async () => {
    install();
    const db = await importFresh(DB, "before-destination");
    await db.saveFromServer("plants", [{ data: { id: "old" }, replaces: null }]);
    await db.saveSyncState({ collectionId: COLLECTION, cursor: 2, kinds: "plants" });
    await db.forgetSyncState();
    assert.equal(await db.countPending(), 0);

    const target = { personId: "person", subject: "first", collectionId: "elsewhere", isOwner: true };
    assert.equal(await db.prepareSync(null, target, false), false);
    assert.equal(await db.mainCollectionId(), COLLECTION);
    assert.equal(await db.prepareSync(null, target, true), true);
    assert.equal(await db.mainCollectionId(), "elsewhere");
    assert.equal(await db.getSyncState(), null);
    assert.ok(await db.get("plants", "old"));
});

test("a failed destination check cannot start a sync or change the stored collection", async () => {
    const fake = install();
    const db = await importFresh(DB, "failed-prepare");
    const target = { personId: "person", subject: "first", collectionId: COLLECTION, isOwner: true };
    await db.prepareSync(null, target, false);
    await db.saveSyncState({ collectionId: COLLECTION, cursor: 2, kinds: "plants" });
    await db.put("plants", { id: "p1" });
    fake.indexedDB.dbs.get("stikling").failMode = "quota";
    await assert.rejects(db.prepareSync(null, { ...target, collectionId: "other" }, true));
    assert.equal(await db.mainCollectionId(), COLLECTION);
    assert.equal(await db.countPending(), 1);
});

test("returning to the previous sign-in cannot clear an intervening sign-in before sync", async () => {
    install();
    const db = await importFresh(DB, "different-sign-in");
    const target = { personId: "person", subject: "first", collectionId: COLLECTION, isOwner: true };
    await db.prepareSync(null, target, false);
    await db.saveSyncState({ collectionId: COLLECTION, cursor: 9, kinds: "plants" });
    await db.forgetSyncState();

    await db.noteSignIn("second");
    await db.put("plants", { id: "p1" });
    await db.forgetSyncState();
    await db.noteSignIn("first");

    assert.equal(await db.prepareSync(null, target, false), false);
    assert.equal(await db.prepareSync(null, target, false), false);
    assert.equal(await db.prepareSync(null, target, true), true);
    assert.equal(await db.prepareSync(null, target, false), true);
    assert.equal(await db.countPending(), 1);
});

test("an intervening sign-in before the first sync after an update still matters", async () => {
    install();
    const db = await importFresh(DB, "legacy-sign-in");
    await db.saveSyncState({ collectionId: COLLECTION, cursor: 9, kinds: "plants" });
    await db.saveFromServer("plants", [{ data: { id: "old" }, replaces: null }]);
    await db.noteSignIn("second");
    await db.noteSignIn("first");
    const target = { personId: "person", subject: "first", collectionId: COLLECTION, isOwner: true };
    assert.equal(await db.prepareSync(null, target, false), false);
});

test("a failed sign out resumes a non-owner but cannot undo an earlier sign out", async () => {
    install();
    const db = await importFresh(DB, "failed-sign-out");
    const target = { personId: "person", subject: "first", collectionId: COLLECTION, isOwner: false };
    await db.prepareSync(null, target, false);
    await db.saveSyncState({ collectionId: COLLECTION, cursor: 9, kinds: "plants" });
    await db.put("plants", { id: "pending" });
    await db.forgetSyncState("failed");
    await db.resumeAfterFailedSignOut("failed");
    assert.equal(await db.prepareSync(null, target, false), true);
    assert.equal(await db.countPending(), 1);
    await db.forgetSyncState("finished");
    await db.forgetSyncState("retry");
    await db.resumeAfterFailedSignOut("retry");
    assert.equal(await db.prepareSync(null, target, false), false);
});

test("an older cursor cannot authorize pending records from an unknown sign-in", async () => {
    install();
    const db = await importFresh(DB, "legacy-pending");
    await db.saveSyncState({ collectionId: COLLECTION, cursor: 9, kinds: "plants" });
    await db.put("plants", { id: "local" });
    await db.noteSignIn("first");
    const target = { personId: "person", subject: "first", collectionId: COLLECTION, isOwner: true };
    assert.equal(await db.prepareSync(null, target, false), false);
    assert.equal(await db.countPending(), 1);
});

async function updated(name) {
    install();
    const db = await importFresh(DB, name);
    await db.saveSyncState({ collectionId: COLLECTION, cursor: 9, kinds: "plants" });
    await db.put("plants", { id: "local" });
    return db;
}
const owner = { personId: "person", subject: "first", collectionId: COLLECTION, isOwner: true };
const lastSynced = { personId: "person", collectionId: COLLECTION };

test("an owner signed in since the last sync of an older app continues with unsent changes", async () => {
    const db = await updated("legacy-owner");
    await db.noteSignIn("first", lastSynced);
    await db.noteSignIn("first", lastSynced);
    assert.equal(await db.prepareSync(null, owner, false), true);
    assert.equal((await db.getSyncState()).cursor, 9);
    assert.equal(await db.countPending(), 1);
});

test("an older app's unsent changes need consent when anything about the owner is in doubt", async () => {
    const doubts = {
        "nothing known": [db => db.noteSignIn("first"), owner],
        "another person": [db => db.noteSignIn("first", lastSynced), { ...owner, personId: "other" }],
        "another sign-in": [db => db.noteSignIn("first", lastSynced), { ...owner, subject: "second" }],
        "a shared collection": [db => db.noteSignIn("first", lastSynced), { ...owner, isOwner: false }],
        "another collection last time": [db => db.noteSignIn("first", { ...lastSynced, collectionId: "other" }), owner],
        "someone else in between": [async db => {
            await db.noteSignIn("first", lastSynced);
            await db.noteSignIn("second", lastSynced);
            await db.noteSignIn("first", lastSynced);
        }, owner],
        "a new session": [async db => {
            await db.noteSignIn("first", lastSynced);
            await db.noteSignIn("first");
            await db.noteSignIn("first", lastSynced);
        }, owner],
        "signed out": [async db => {
            await db.noteSignIn("first", lastSynced);
            await db.forgetSyncState();
            await db.noteSignIn("first", lastSynced);
        }, owner],
    };
    for (const [name, [signIn, target]] of Object.entries(doubts)) {
        const db = await updated("legacy-" + name.replaceAll(" ", "-"));
        await signIn(db);
        assert.equal(await db.prepareSync(null, target, false), false, name);
        assert.equal(await db.countPending(), 1, name);
    }
});

test("only an unclaimed database or an owner's own gets records made while signed out", async () => {
    install();
    const db = await importFresh(DB, "adopt-signed-out");
    assert.equal(await db.canAdoptSignedOut(), true);
    await db.prepareSync(null, owner, false);
    await db.saveSyncState({ collectionId: COLLECTION, cursor: 9 });
    await db.put("plants", { id: "local" });
    await db.forgetSyncState();
    assert.equal(await db.canAdoptSignedOut(), true);
    await db.prepareSync(null, { ...owner, isOwner: false }, true);
    assert.equal(await db.canAdoptSignedOut(), false);
    await db.releaseMainForSubject(owner.subject, true);
    assert.equal(await db.mainCollectionId(), null);
    assert.equal(await db.canAdoptSignedOut(), true);
    assert.equal(await db.prepareSync(null, owner, false), false);
    assert.ok(await db.get("plants", "local"));
});

test("a kept cursor without a known owner gets no records made while signed out", async () => {
    const db = await updated("adopt-legacy");
    await db.forgetSyncState();
    assert.equal(await db.canAdoptSignedOut(), false);
});

test("a tab whose own sign out failed can still sync when the cursor can't be put back", async () => {
    const fake = install();
    const db = await importFresh(DB, "failed-resume");
    const target = { ...owner, isOwner: false };
    await db.noteSignIn("first");
    await db.prepareSync(null, target, false);
    await db.saveSyncState({ collectionId: COLLECTION, cursor: 9 });
    await db.put("plants", { id: "pending" });
    await db.forgetSyncState("failed");
    fake.indexedDB.dbs.get("stikling").failMode = "quota";
    await assert.rejects(db.resumeAfterFailedSignOut("failed"));
    assert.equal(await db.prepareSync(null, target, false), false);
    assert.equal(await db.prepareSync(null, target, true), true);
});

test("a failed sign out while an earlier one waits for an answer still lets the person answer", async () => {
    install();
    const db = await importFresh(DB, "failed-while-asking");
    const target = { ...owner, isOwner: false };
    await db.prepareSync(null, target, false);
    await db.saveSyncState({ collectionId: COLLECTION, cursor: 9 });
    await db.forgetSyncState("earlier");
    await db.put("plants", { id: "pending" });
    await db.noteSignIn("first");
    await db.forgetSyncState("failed");
    await db.resumeAfterFailedSignOut("failed");
    assert.equal(await db.prepareSync(null, target, false), false);
    assert.equal(await db.prepareSync(null, target, true), true);
});

test("acknowledging a pulled copy leaves a concurrent edit with the same time pending", async () => {
    install();
    const db = await importFresh(DB, "acknowledge-equal");
    const data = { id: "plant", updatedAt: "2026-01-01T00:00:00Z", nickname: "Hoya" };
    await db.put("plants", data);
    const copy = { data, replaces: data.updatedAt, acknowledged: true };
    await db.saveFromServer("plants", [copy]);
    assert.equal(await db.countPending(), 0);
    await db.put("plants", { ...data, nickname: "Fern" });
    await db.saveFromServer("plants", [copy]);
    assert.equal(await db.countPending(), 1);
    assert.equal((await db.get("plants", data.id)).nickname, "Fern");
});

test("a failed shared reset puts the main cursor back", async () => {
    const fake = install();
    const db = await importFresh(DB, "shared-reset-failure");
    const target = { personId: "person", subject: "first", collectionId: "main", isOwner: false };
    await db.prepareSync(null, target, false);
    await db.saveSyncState({ collectionId: "main", cursor: 9 });
    await db.openCollection(COLLECTION);
    await db.saveSyncState({ collectionId: COLLECTION, cursor: 1 });
    fake.indexedDB.dbs.get("stikling-" + COLLECTION).failMode = "quota";
    await assert.rejects(db.forgetSyncState("attempt"));
    await db.openCollection(null);
    assert.equal((await db.getSyncState()).collectionId, "main");
    await db.put("plants", { id: "pending" });
    assert.equal(await db.prepareSync(null, target, false), true);
});

test("a separate database waits for consent before sending a previous viewer's work", async () => {
    install();
    const db = await importFresh(DB, "shared-person");
    const target = { personId: "person", subject: "first", collectionId: COLLECTION, isOwner: false };
    await db.openCollection(COLLECTION);
    assert.equal(await db.prepareSync(COLLECTION, target, false), true);
    await db.saveSyncState({ collectionId: COLLECTION, cursor: 3 });
    await db.put("plants", { id: "local" });
    const next = { ...target, subject: "second", personId: "other" };
    assert.equal(await db.prepareSync(COLLECTION, next, false), false);
    assert.equal(await db.countPending(), 1);
    assert.equal(await db.prepareSync(COLLECTION, next, true), true);
    assert.equal(await db.prepareSync(COLLECTION, next, false), true);
});

test("settings stay with the person who made them when somebody else takes the database over", async () => {
    install();
    const db = await importFresh(DB, "settings-person");
    const id = "5e7a1c40-3b2d-4f86-9a17-6d0c8e2b4f51";
    const target = { personId: "person", subject: "first", collectionId: COLLECTION, isOwner: true };
    // Chosen before anyone signed in, they follow the first person
    await db.put("settings", { id });
    assert.equal(await db.prepareSync(null, target, false), true);
    assert.equal(await db.isPending("settings", id), true);
    await db.put("plants", { id: "p1" });
    assert.equal(await db.prepareSync(null, target, true), true);
    assert.equal(await db.isPending("settings", id), true);

    const next = { ...target, subject: "second", personId: "other", collectionId: "other" };
    assert.equal(await db.prepareSync(null, next, false), false);
    assert.ok(await db.get("settings", id));
    assert.equal(await db.prepareSync(null, next, true), true);
    assert.equal(await db.isPending("settings", id), false);
    assert.equal(await db.get("settings", id), null);
    assert.equal(await db.isPending("plants", "p1"), true);
});

const SETTINGS = "5e7a1c40-3b2d-4f86-9a17-6d0c8e2b4f51";

test("settings made signed out survive somebody signing in with the wrong account first", async () => {
    install();
    const db = await importFresh(DB, "settings-wrong-account");
    const target = { personId: "person", subject: "right", collectionId: COLLECTION, isOwner: true };
    await db.put("plants", { id: "p1" });
    await db.put("settings", { id: SETTINGS, theme: 2 });
    // They never agreed to sync, so nothing here became theirs
    await db.noteSignIn("wrong");
    assert.equal(await db.whoseSettings("wrong"), null);
    assert.equal(await db.prepareSync(null, { ...target, subject: "wrong", personId: "other", collectionId: "other" }, false), false);
    await db.forgetSyncState();

    await db.noteSignIn("right");
    assert.equal(await db.whoseSettings("right"), null);
    assert.equal(await db.prepareSync(null, target, true), true);
    assert.equal((await db.get("settings", SETTINGS)).theme, 2);
    assert.equal(await db.isPending("settings", SETTINGS), true);
});

test("the question can say whose settings go when somebody else takes the database over", async () => {
    install();
    const db = await importFresh(DB, "settings-whose");
    const target = { personId: "person", subject: "first", collectionId: COLLECTION, isOwner: true };
    await db.prepareSync(null, target, false);
    assert.equal(await db.whoseSettings("first"), null);
    assert.equal(await db.whoseSettings("second"), "theirs");
    await db.put("settings", { id: SETTINGS });
    assert.equal(await db.whoseSettings("first"), null);
    assert.equal(await db.whoseSettings("second"), "unsent");
});

test("settings somebody else never sent are asked about when they are all there is", async () => {
    install();
    const db = await importFresh(DB, "settings-only");
    const target = { personId: "person", subject: "first", collectionId: COLLECTION, isOwner: true };
    const next = { ...target, subject: "second", personId: "other", collectionId: "other" };
    await db.prepareSync(null, target, false);
    await db.put("settings", { id: SETTINGS, theme: 2 });
    await db.forgetSyncState();

    await db.noteSignIn("second");
    assert.equal(await db.prepareSync(null, next, false), false);
    assert.equal((await db.get("settings", SETTINGS)).theme, 2);
    assert.equal(await db.isPending("settings", SETTINGS), true);

    // The one who made them is let in without a question
    await db.noteSignIn("first");
    assert.equal(await db.prepareSync(null, target, false), true);
    assert.equal(await db.isPending("settings", SETTINGS), true);

    // Sent, they are on the server too, so nothing is lost
    await db.markSent(await db.getPending(["settings"], 10));
    await db.forgetSyncState();
    await db.noteSignIn("second");
    assert.equal(await db.prepareSync(null, next, false), true);
    assert.equal(await db.get("settings", SETTINGS) ?? null, null);
});

async function recordConflict(db, fields, person, mark) {
    const [pending] = await db.getPending(["settings"], 1);
    if (await db.beginFirstSettings(fields, person, mark ?? pending?.mark, "attempt"))
        await db.endFirstSettings(person, "attempt", true);
}

test("a first settings merge follows the pending change through edits and a reload", async () => {
    install();
    const db = await importFresh(DB, "settings-merge");
    const target = { personId: "person", subject: "first", collectionId: COLLECTION, isOwner: true };
    await db.prepareSync(null, target, false);
    const merge = ["theme"];
    await db.put("settings", { id: SETTINGS, theme: "Dark", updatedAt: "one" });
    const first = await db.getPending(["settings"], 1);
    assert.equal(await db.getFirstSettingsMerge(), null);
    await recordConflict(db, merge, target.personId);
    await db.put("settings", { id: SETTINGS, theme: "System", updatedAt: "two" });
    await db.markSent(first, target.personId);

    const reopened = await importFresh(DB, "settings-merge-reloaded");
    assert.deepEqual(await reopened.getFirstSettingsMerge(), merge);
    await reopened.queueAll(["settings"]);
    assert.deepEqual(await reopened.getFirstSettingsMerge(), merge);
    const kept = { id: SETTINGS, theme: "System", highContrast: true, updatedAt: "three" };
    await assert.rejects(reopened.saveFromServer("settings", [{ data: kept, replaces: "two" }], target.personId));
    assert.deepEqual(await reopened.getFirstSettingsMerge(), merge);
    const [current] = await reopened.getPending(["settings"], 1);
    assert.equal(await reopened.replacePendingSettings(current.data, kept, target.personId), true);
    await reopened.saveFromServer("settings", [{ data: kept, replaces: "three" }], target.personId);
    assert.equal(await reopened.getFirstSettingsMerge(), null);
    await recordConflict(reopened, merge, target.personId);
    assert.equal(await reopened.isPending("settings", SETTINGS), false);
    assert.deepEqual(await reopened.get("settings", SETTINGS), kept);
});

test("the merged settings replace only the expected copy and get a new pending mark", async () => {
    install();
    const db = await importFresh(DB, "settings-merge-replace");
    const target = { personId: "person", subject: "first", collectionId: COLLECTION, isOwner: true };
    await db.prepareSync(null, target, false);
    const first = { id: SETTINGS, theme: "Dark", updatedAt: "one" };
    await db.put("settings", first);
    await recordConflict(db, ["theme"], target.personId);
    const edited = { ...first, theme: "System" };
    await db.put("settings", edited);
    const previous = await db.getPending(["settings"], 1);

    const merged = { ...edited, highContrast: true, updatedAt: "two" };
    assert.equal(await db.replacePendingSettings(first, merged, target.personId), false);
    assert.deepEqual(await db.get("settings", SETTINGS), edited);
    assert.deepEqual(await db.getFirstSettingsMerge(), ["theme"]);
    await assert.rejects(db.replacePendingSettings(edited, merged, "other"));
    assert.equal(await db.replacePendingSettings(edited, merged, target.personId), true);
    assert.equal(await db.getFirstSettingsMerge(), null);

    await db.markSent(previous, target.personId);
    const pending = await db.getPending(["settings"], 1);
    assert.deepEqual(pending[0].data, merged);
    assert.notEqual(pending[0].mark, previous[0].mark);
    assert.equal(await db.replacePendingSettings(merged, first, target.personId), false);
    await db.markSent(pending, target.personId);
    assert.equal(await db.isPending("settings", SETTINGS), false);
});

test("the first settings merge ends when a deleted account gives up the database", async () => {
    install();
    const db = await importFresh(DB, "settings-merge-handover");
    const target = { personId: "person", subject: "first", collectionId: COLLECTION, isOwner: true };
    await db.prepareSync(null, target, false);
    await db.put("settings", { id: SETTINGS, theme: "Dark" });
    await recordConflict(db, ["theme"], target.personId);
    assert.deepEqual(await db.getFirstSettingsMerge(), ["theme"]);
    const sent = await db.getPending(["settings"], 1);
    await db.releaseMainForSubject("first");
    assert.equal(await db.getFirstSettingsMerge(), null);
    assert.equal(await db.isPending("settings", SETTINGS), true);

    await db.prepareSync(null, { ...target, subject: "second", personId: "other" }, true);
    assert.equal(await db.getFirstSettingsMerge(), null);
    await assert.rejects(recordConflict(db, ["theme"], target.personId));
    assert.equal(await db.getFirstSettingsMerge(), null);
    assert.equal((await db.get("settings", SETTINGS)).theme, "Dark");

    // A reply from the old account cannot claim these as the new person's settings.
    await assert.rejects(db.markSent(sent, target.personId));
    assert.equal(await db.isPending("settings", SETTINGS), true);
    assert.equal(await db.replaceInheritedSettings({ id: SETTINGS, theme: "Light" }), true);
});

test("settings from a deleted account give way to those the next person has on the server", async () => {
    install();
    const db = await importFresh(DB, "settings-inherited");
    const target = { personId: "person", subject: "first", collectionId: COLLECTION, isOwner: true };
    const next = { ...target, subject: "second", personId: "other", collectionId: "other" };
    await db.prepareSync(null, target, false);
    await db.put("plants", { id: "p1" });
    await db.put("settings", { id: SETTINGS, theme: 2 });
    await db.releaseMainForSubject("first");
    assert.equal(await db.whoseSettings("second"), "inherited");

    // Keeping the plants apart first doesn't make anyone forget where the settings came from
    assert.equal(await db.releaseUnclaimedMain(), true);
    assert.equal(await db.whoseSettings("second"), "inherited");

    assert.equal(await db.prepareSync(null, next, true), true);
    assert.equal((await db.get("settings", SETTINGS)).theme, 2);
    // Changed again before the server answered, which still builds on the deleted person's
    await db.put("settings", { id: SETTINGS, theme: 2, large: true });
    assert.equal(await db.replaceInheritedSettings({ id: SETTINGS, theme: 1 }), true);
    assert.deepEqual(await db.get("settings", SETTINGS), { id: SETTINGS, theme: 1 });
    assert.equal(await db.isPending("settings", SETTINGS), false);

    // Only once. From here on they are the person's own
    assert.equal(await db.replaceInheritedSettings({ id: SETTINGS, theme: 0 }), false);
    assert.equal((await db.get("settings", SETTINGS)).theme, 1);
});

test("settings from a deleted account become the next person's once they are sent", async () => {
    install();
    const db = await importFresh(DB, "settings-inherited-sent");
    const target = { personId: "person", subject: "first", collectionId: COLLECTION, isOwner: true };
    await db.prepareSync(null, target, false);
    await db.put("settings", { id: SETTINGS, theme: 2 });
    await db.releaseMainForSubject("first");
    await db.prepareSync(null, { ...target, subject: "second", personId: "other" }, true);
    await db.markSent(await db.getPending(["settings"], 10));
    assert.equal(await db.isPending("settings", SETTINGS), false);
    assert.equal(await db.replaceInheritedSettings({ id: SETTINGS, theme: 0 }), false);
});

test("an edit while the new person sends inherited settings stays theirs and pending", async () => {
    install();
    const db = await importFresh(DB, "settings-inherited-edited");
    const target = { personId: "person", subject: "first", collectionId: COLLECTION, isOwner: true };
    await db.prepareSync(null, target, false);
    await db.put("settings", { id: SETTINGS, theme: "Dark" });
    await recordConflict(db, ["theme"], target.personId);
    await db.releaseMainForSubject("first");
    await db.prepareSync(null, { ...target, subject: "second", personId: "other" }, true);
    const sent = await db.getPending(["settings"], 1);
    await db.put("settings", { id: SETTINGS, theme: "Light" });
    await db.markSent(sent, "other");

    assert.equal(await db.getFirstSettingsMerge(), null);
    assert.equal(await db.replaceInheritedSettings(sent[0].data), false);
    assert.equal((await db.getPending(["settings"], 1))[0].data.theme, "Light");
});

test("a deletion that leaves no settings leaves nothing to give way", async () => {
    install();
    const db = await importFresh(DB, "settings-none-inherited");
    const target = { personId: "person", subject: "first", collectionId: COLLECTION, isOwner: true };
    await db.prepareSync(null, target, false);
    await db.put("plants", { id: "p1" });
    await db.releaseMainForSubject("first");
    assert.equal(await db.whoseSettings("second"), null);
    await db.prepareSync(null, { ...target, subject: "second", personId: "other" }, true);
    // Chosen by the person themselves
    await db.put("settings", { id: SETTINGS, theme: 2 });
    assert.equal(await db.replaceInheritedSettings({ id: SETTINGS, theme: 0 }), false);
});

test("a server author cannot overwrite a concurrent edit with the same timestamp", async () => {
    install();
    const db = await importFresh(DB, "author-race");
    const compared = { id: "p1", updatedAt: "2026-01-01", createdBy: null };
    await db.put("photos", { ...compared, caption: "added" });
    await db.saveFromServer("photos", [{ data: { ...compared, createdBy: "person" }, replaces: compared.updatedAt, compared }]);
    assert.equal((await db.get("photos", "p1")).caption, "added");
    assert.equal(await db.countPending(), 1);
});

test("a stale tab cannot reclaim or write the cursor while sign out is in progress", async () => {
    install();
    const first = await importFresh(DB, "leaving");
    const second = await importFresh(DB, "late-pull");
    const target = { personId: "person", subject: "first", collectionId: COLLECTION, isOwner: true };
    const state = { collectionId: COLLECTION, cursor: 9 };
    await first.noteSignIn(target.subject);
    await first.prepareSync(null, target, false);
    await first.saveSyncState(state);
    await second.noteSignIn(target.subject);
    await first.forgetSyncState("leaving");
    assert.equal(await second.prepareSync(null, target, false), false);
    await assert.rejects(second.saveSyncState(state));
    assert.equal(await first.getSyncState(), null);
    await second.noteSignIn(target.subject);
    assert.equal(await second.prepareSync(null, target, false), true);
    assert.equal((await second.getSyncState()).cursor, 0);
});

test("a late pull cannot restore the main cursor after the account is deleted", async () => {
    install();
    const first = await importFresh(DB, "account-deleted");
    const second = await importFresh(DB, "account-deleted-late-pull");
    const target = { personId: "person", subject: "first", collectionId: COLLECTION, isOwner: true };
    const state = { collectionId: COLLECTION, cursor: 9 };
    await first.prepareSync(null, target, false);
    await first.saveSyncState(state);
    await second.noteSignIn(target.subject);

    await first.releaseMainForSubject(target.subject);

    assert.equal(await first.mainCollectionId(), null);
    await assert.rejects(second.saveSyncState(state), /session ended during sync/);
    assert.equal(await first.getSyncState(), null);
});

test("only a deleted session that owned the main collection releases its destination", async () => {
    install();
    const db = await importFresh(DB, "release-deleted-owner");
    const owner = { personId: "person", subject: "owner", collectionId: COLLECTION, isOwner: true };
    await db.prepareSync(null, owner, false);
    await db.saveSyncState({ collectionId: COLLECTION, cursor: 9 });

    assert.equal(await db.releaseMainForSubject("other"), false);
    assert.equal(await db.mainCollectionId(), COLLECTION);
    assert.equal(await db.releaseMainForSubject("owner"), true);
    assert.equal(await db.mainCollectionId(), null);
    assert.equal(await db.prepareSync(null, owner, false), false);
});

test("the list of collections never releases another person's main collection", async () => {
    install();
    const db = await importFresh(DB, "release-by-list");
    const member = { personId: "person", subject: "member", collectionId: COLLECTION, isOwner: false };
    await db.prepareSync(null, member, false);
    await db.saveSyncState({ collectionId: COLLECTION, cursor: 9 });

    assert.equal(await db.releaseMainForSubject("other", true), false);
    assert.equal(await db.releaseMainForSubject(null, true), false);
    assert.equal(await db.releaseMainForSubject("member"), false);
    assert.equal(await db.mainCollectionId(), COLLECTION);
    // Handed over to them since the last sync
    assert.equal(await db.releaseMainForSubject("member", true), true);
    assert.equal(await db.mainCollectionId(), null);
});

test("older data that never said whose it is follows the list of collections", async () => {
    install();
    const db = await importFresh(DB, "release-legacy");
    await db.saveSyncState({ collectionId: COLLECTION, cursor: 9 });
    assert.equal(await db.releaseMainForSubject("owner"), false);
    assert.equal(await db.mainCollectionId(), COLLECTION);
    assert.equal(await db.releaseMainForSubject("owner", true), true);
    assert.equal(await db.mainCollectionId(), null);
});

test("choosing a separate collection keeps an unclaimed main database available for its next question", async () => {
    install();
    const db = await importFresh(DB, "unclaimed-main-separate");
    const plant = { id: "local" };
    await db.put("plants", plant);
    await db.saveSyncState({ collectionId: COLLECTION, cursor: 9 });

    assert.equal(await db.mainReleased(), false);
    assert.equal(await db.releaseUnclaimedMain(), true);
    assert.equal(await db.mainReleased(), true);
    assert.equal(await db.mainCollectionId(), null);
    assert.equal(await db.getSyncState(), null);
    assert.deepEqual(await db.get("plants", plant.id), plant);
    assert.equal(await db.prepareSync(null, { personId: "new", subject: "new", collectionId: COLLECTION, isOwner: true }, false), false);
});

test("keeping an already claimed main database apart does not release its owner", async () => {
    install();
    const db = await importFresh(DB, "claimed-main-separate");
    const target = { personId: "owner", subject: "owner", collectionId: COLLECTION, isOwner: true };
    await db.prepareSync(null, target, true);

    assert.equal(await db.releaseUnclaimedMain(), false);
    assert.equal(await db.mainReleased(), false);
    assert.equal(await db.mainCollectionId(), COLLECTION);
});

test("the settings of the main database are read without leaving the shared one that is open", async () => {
    const fake = install();
    const db = await importFresh(DB, "main-settings");
    assert.equal(await db.mainSettings(), null);
    await db.put("settings", { id: "s1", theme: "Dark" });
    await db.openCollection(COLLECTION);
    await db.put("settings", { id: "s1", theme: "Light" });

    // The app is about to open the main database, and a page saves something meanwhile
    fake.localStorage.removeItem("stikling-open-collection");
    const [settings] = await Promise.all([db.mainSettings(), db.put("plants", { id: "late" })]);
    assert.equal(settings.theme, "Dark");
    assert.equal((await db.getPending(["plants"], 10)).length, 1);

    await db.openCollection(null);
    assert.equal(await db.get("plants", "late"), null);
    assert.equal((await db.getPending(["plants"], 10)).length, 0);
});

test("a file is listed to be sent only when its bytes are here", async () => {
    install();
    const db = await importFresh(DB, "queue-file");
    await db.putFileBytes("f1", new Blob(["%PDF-1.7"]));
    await db.removeFileUploads(await db.getFileUploads(null, 10));
    assert.deepEqual(await db.getFileUploads(null, 10), []);

    await db.queueFileUpload("f1");
    await db.queueFileUpload("f2");
    const listed = await db.getFileUploads(null, 10);
    assert.deepEqual(listed.map(u => u.id ?? u), ["f1"]);
});

test("a late 412 from another tab cannot reopen a finished settings merge", async () => {
    install();
    const db = await importFresh(DB, "settings-late-412");
    const target = { personId: "person", subject: "first", collectionId: COLLECTION, isOwner: true };
    await db.prepareSync(null, target, false);
    const local = { id: SETTINGS, theme: "Dark", updatedAt: "one" };
    await db.put("settings", local);
    const firstMark = await db.getFirstSettingsMark(target.personId);
    const [sent] = await db.getPending(["settings"], 1);
    assert.equal(firstMark, sent.mark);
    await recordConflict(db, ["theme"], target.personId, sent.mark);
    const merged = { ...local, highContrast: true, updatedAt: "two" };
    assert.equal(await db.replacePendingSettings(local, merged, target.personId), true);

    assert.notEqual(await db.getFirstSettingsMark(target.personId), firstMark);
    // The first tab lost the reply to its upload. The second gets its original 412 only now.
    await recordConflict(db, ["theme"], target.personId, sent.mark);
    assert.equal(await db.getFirstSettingsMerge(), null);
    assert.deepEqual((await db.getPending(["settings"], 1))[0].data, merged);
});

test("a lost reply to the first inherited upload cannot erase a later edit", async () => {
    install();
    const db = await importFresh(DB, "settings-inherited-lost-reply");
    const target = { personId: "person", subject: "first", collectionId: COLLECTION, isOwner: true };
    await db.prepareSync(null, target, false);
    await db.put("settings", { id: SETTINGS, theme: "Dark", updatedAt: "2026-12-01T10:00:00Z" });
    await db.releaseMainForSubject("first");
    await db.prepareSync(null, { ...target, subject: "second", personId: "other" }, true);
    const [sent] = await db.getPending(["settings"], 1);
    const edited = { ...sent.data, theme: "Light", updatedAt: "2026-12-01T11:00:00Z" };
    await db.put("settings", edited);

    // The next pull returns the upload that succeeded without a reply.
    assert.equal(await db.replaceInheritedSettings(sent.data), false);
    assert.deepEqual((await db.getPending(["settings"], 1))[0].data, edited);
});

test("edits while waiting for a 412 and its retry include resets to defaults", async () => {
    install();
    const db = await importFresh(DB, "settings-edits-before-412");
    const target = { personId: "person", subject: "first", collectionId: COLLECTION, isOwner: true };
    await db.prepareSync(null, target, false);
    await db.put("settings", { id: SETTINGS, theme: "Dark", largeButtons: false });
    const [sent] = await db.getPending(["settings"], 1);
    assert.equal(await db.beginFirstSettings(["theme"], target.personId, sent.mark, "first"), true);
    await db.put("settings", { id: SETTINGS, theme: "System", largeButtons: false });
    await db.endFirstSettings(target.personId, "first", true);
    assert.deepEqual(await db.getFirstSettingsMerge(), ["theme"]);
    await db.put("settings", { id: SETTINGS, theme: "System", largeButtons: true });
    await db.put("settings", { id: SETTINGS, theme: "System", largeButtons: false });
    assert.deepEqual(await db.getFirstSettingsMerge(), ["theme", "largeButtons"]);
});

test("an inherited upload only gives way to a different server copy, even with the same date", async () => {
    install();
    const db = await importFresh(DB, "settings-inherited-different");
    const target = { personId: "person", subject: "first", collectionId: COLLECTION, isOwner: true };
    await db.prepareSync(null, target, false);
    await db.put("settings", { id: SETTINGS, theme: "Dark", updatedAt: "one" });
    await db.releaseMainForSubject("first");
    await db.prepareSync(null, { ...target, subject: "second", personId: "other" }, true);
    const [sent] = await db.getPending(["settings"], 1);
    await db.put("settings", { ...sent.data, theme: "Light", updatedAt: "two" });
    const theirs = { ...sent.data, theme: "System" };
    assert.equal(await db.replaceInheritedSettings(theirs), true);
    assert.deepEqual(await db.get("settings", SETTINGS), theirs);
});

test("two tabs can send different inherited copies before the first reply arrives", async () => {
    install();
    const db = await importFresh(DB, "settings-inherited-tabs");
    const target = { personId: "person", subject: "first", collectionId: COLLECTION, isOwner: true };
    await db.prepareSync(null, target, false);
    await db.put("settings", { id: SETTINGS, theme: "Dark", updatedAt: "one" });
    await db.releaseMainForSubject("first");
    await db.prepareSync(null, { ...target, subject: "second", personId: "other" }, true);
    const [first] = await db.getPending(["settings"], 1);
    await db.put("settings", { ...first.data, theme: "Light", updatedAt: "two" });
    const [second] = await db.getPending(["settings"], 1);
    await recordConflict(db, ["theme"], "other", second.firstMark ?? second.mark);
    assert.equal(await db.getFirstSettingsMerge(), null);
    assert.equal(await db.replaceInheritedSettings(first.data), false);
    assert.deepEqual(await db.get("settings", SETTINGS), second.data);
});

test("an ordinary pull cannot erase a first merge recorded after the comparison", async () => {
    install();
    const db = await importFresh(DB, "settings-pull-race");
    const target = { personId: "person", subject: "first", collectionId: COLLECTION, isOwner: true };
    await db.prepareSync(null, target, false);
    const local = { id: SETTINGS, theme: "Dark", updatedAt: "one" };
    await db.put("settings", local);
    assert.equal(await db.getFirstSettingsMerge(target.personId), null);
    await recordConflict(db, ["theme"], target.personId);
    const remote = { id: SETTINGS, highContrast: true, updatedAt: "two" };
    await assert.rejects(db.saveFromServer("settings", [{ data: remote, replaces: "one" }], target.personId), /stikling-settings-changed/);
    assert.deepEqual(await db.get("settings", SETTINGS), local);
    assert.deepEqual(await db.getFirstSettingsMerge(target.personId), ["theme"]);
});

for (const [operation, run] of Object.entries({
    inherited: (db, data) => db.replaceInheritedSettings(data, "first"),
    pull: (db, data) => db.saveFromServer("settings", [{ data, replaces: "one" }], "first"),
    pending: db => db.getPending(["plants", "settings"], 10, null, "first"),
    compare: db => db.getMany("settings", [SETTINGS], "first"),
    mark: db => db.getFirstSettingsMark("first"),
    merge: db => db.getFirstSettingsMerge("first")
})) test(`a late settings ${operation} stops when another account has claimed the database`, async () => {
    install();
    const db = await importFresh(DB, "settings-owner-" + operation);
    const target = { personId: "first", subject: "a", collectionId: COLLECTION, isOwner: true };
    await db.prepareSync(null, target, false);
    const local = { id: SETTINGS, theme: "Dark", updatedAt: "one" };
    await db.put("settings", local);
    await db.releaseMainForSubject("a");
    await db.prepareSync(null, { ...target, subject: "b", personId: "second" }, true);
    await assert.rejects(run(db, { ...local, theme: "Light", updatedAt: "two" }));
    assert.deepEqual(await db.get("settings", SETTINGS), local);
    assert.equal(await db.isPending("settings", SETTINGS), true);
    assert.equal(await db.replaceInheritedSettings({ ...local, theme: "System" }, "second"), true);
});

test("a successful first upload retires its mark even when a reset is pending", async () => {
    install();
    const db = await importFresh(DB, "settings-first-success");
    const target = { personId: "person", subject: "first", collectionId: COLLECTION, isOwner: true };
    await db.prepareSync(null, target, false);
    await db.put("settings", { id: SETTINGS, theme: "Dark" });
    const [sent] = await db.getPending(["settings"], 1);
    await db.put("settings", { id: SETTINGS, theme: "System" });
    await db.markSent([sent], target.personId);
    const [reset] = await db.getPending(["settings"], 1);
    assert.equal(await db.getFirstSettingsMark(), reset.mark);
    await recordConflict(db, ["theme"], target.personId, sent.mark);
    assert.equal(await db.getFirstSettingsMerge(), null);
    assert.equal(reset.data.theme, "System");
});

test("only the tab that reserved the first upload can finish it", async () => {
    install();
    const db = await importFresh(DB, "settings-first-reservation");
    const target = { personId: "person", subject: "first", collectionId: COLLECTION, isOwner: true };
    await db.prepareSync(null, target, false);
    const local = { id: SETTINGS, theme: "Dark", updatedAt: "one" };
    await db.put("settings", local);
    const [sent] = await db.getPending(["settings"], 1);
    assert.equal(await db.beginFirstSettings(["theme"], "person", sent.mark, "a"), true);
    await assert.rejects(db.saveFromServer("settings", [{ data: { ...local, theme: "Light" }, replaces: "one" }], "person"));
    await db.put("settings", { ...local, theme: "System", updatedAt: "two" });
    const [reset] = await db.getPending(["settings"], 1);
    assert.equal(await db.beginFirstSettings([], "person", reset.mark, "b", sent.mark), false);
    await db.endFirstSettings("person", "b", false);
    assert.equal(await db.firstSettingsInFlight(), true);
    assert.equal(await db.getFirstSettingsMerge(), null);
    assert.equal(await db.replacePendingSettings(reset.data, local, "person"), false);
    await db.markSent([sent], "person", "a");
    assert.equal(await db.getFirstSettingsMerge(), null);
    assert.equal(await db.getFirstSettingsMark(), reset.mark);
    assert.equal(await db.beginFirstSettings([], "person", reset.mark, "b", sent.mark), false);
    assert.equal((await db.get("settings", SETTINGS)).theme, "System");
});

test("an empty pull cannot be reused after a lost reply or an expired reservation", async () => {
    install();
    const db = await importFresh(DB, "settings-first-expiry");
    const target = { personId: "person", subject: "first", collectionId: COLLECTION, isOwner: true };
    await db.prepareSync(null, target, false);
    await db.put("settings", { id: SETTINGS, theme: "Dark" });
    const [sent] = await db.getPending(["settings"], 1);
    assert.equal(await db.beginFirstSettings(["theme"], "person", sent.mark, "a"), true);
    assert.equal(await db.getFirstSettingsMark(), null);
    await db.endFirstSettings("person", "a", false);
    assert.equal(await db.beginFirstSettings(["theme"], "person", sent.mark, "b", sent.mark), false);
    const fresh = await db.getFirstSettingsMark();
    assert.equal(await db.beginFirstSettings(["theme"], "person", sent.mark, "c", fresh), true);
    const now = Date.now;
    try {
        Date.now = () => now() + 121_000;
        assert.equal(await db.firstSettingsInFlight(), false);
        assert.equal(await db.getFirstSettingsMerge(), null);
        assert.equal(await db.beginFirstSettings(["theme"], "person", sent.mark, "d", fresh), false);
        const retry = await db.getFirstSettingsMark();
        assert.equal(await db.beginFirstSettings(["theme"], "person", sent.mark, "e", retry), true);
        await db.endFirstSettings("person", "c", true);
        assert.equal(await db.firstSettingsInFlight(), true);
    } finally {
        Date.now = now;
    }
});

test("switching collections invalidates both the safety copy and the restore, even after switching back", async () => {
    install();
    const db = await importFresh(DB, "restore-switch");
    await db.openCollection(COLLECTION);
    const snapshot = await db.restoreSnapshot(["plants"], COLLECTION);
    await db.openCollection(null);
    const change = { plants: [{ id: "absent-in-both" }] };
    await assert.rejects(snapshot.commitRestore(change, [], []), /RestoreSourceChanged/);
    assert.equal(await snapshot.isCurrent(), false);
    assert.equal(await db.count("plants"), 0);
    await db.openCollection(COLLECTION);
    await assert.rejects(snapshot.commitRestore(change, [], []), /RestoreSourceChanged/);
    await snapshot.release();
    await assert.rejects(db.restoreSnapshot(["plants"], null), /RestoreSourceChanged/);
});

test("without Web Locks a restore still checks the database and rows and can restore into an empty collection", async () => {
    install();
    Object.defineProperty(navigator, "locks", { value: undefined, configurable: true });
    const db = await importFresh(DB, "restore-no-locks");
    const empty = await db.restoreSnapshot(["plants"]);
    await empty.commitRestore({ plants: [{ id: "p" }] }, [], []);
    await empty.release();
    assert.deepEqual(await db.get("plants", "p"), { id: "p" });

    const existing = await db.restoreSnapshot(["plants"], null, true);
    await db.put("plants", { id: "p", nickname: "Updated" });
    await assert.rejects(existing.commitRestore({ plants: [{ id: "p" }] }, [], []), /RestoreSourceChanged/);
    await db.openCollection(COLLECTION);
    assert.equal(await existing.isCurrent(), false);
    await assert.rejects(existing.commitRestore({ plants: [{ id: "new" }] }, [], []), /RestoreSourceChanged/);
    await existing.release();
    assert.equal(await db.count("plants"), 0);
});

test("sync can run during a safety copy, but the commit must wait for a retry and check what changed", async () => {
    install();
    const db = await importFresh(DB, "restore-sync");
    const sync = await importFresh("../../src/Stikling.Web/wwwroot/js/sync.js", "restore-sync");
    const snapshot = await db.restoreSnapshot(["plants"], null, true);
    const change = { plants: [{ id: "from-backup" }] };
    try {
        await sync.runLocked({ async invokeMethodAsync() {
            await assert.rejects(snapshot.commitRestore(change, [], []), /RestoreBusy/);
            await db.put("plants", { id: "synced" });
        } }, "RunAsync");
        await assert.rejects(snapshot.commitRestore(change, [], []), /RestoreSourceChanged/);
        assert.equal(await db.get("plants", "from-backup"), null);
    } finally {
        sync.forget();
        await snapshot.release();
    }
    const retry = await db.restoreSnapshot(["plants"], null, true);
    await retry.commitRestore(change, [], []);
    await retry.release();
    assert.equal(await db.count("plants"), 2);
});

test("a sign-out can finish during a stalled safety copy and invalidates it even if no record changed", async () => {
    install();
    const db = await importFresh(DB, "restore-sign-out");
    await db.saveSyncState({ collectionId: COLLECTION, cursor: 9 });
    const snapshot = await db.restoreSnapshot(["plants"], null, true);
    await navigator.locks.request("stikling-session", { ifAvailable: true }, async lock => {
        assert.ok(lock);
        await db.forgetSyncState("sign-out");
    });
    assert.equal(await snapshot.isCurrent(), false);
    await assert.rejects(snapshot.commitRestore({ plants: [{ id: "p" }] }, [], []), /RestoreSourceChanged/);
    await snapshot.release();
    assert.equal(await db.count("plants"), 0);
});

test("a ZIP chosen for an empty signed-out database cannot follow it into a new account", async () => {
    install();
    const db = await importFresh(DB, "restore-chosen");
    const other = await importFresh(DB, "restore-claim");
    const chosen = await db.restoreTarget();
    await other.noteSignIn("new");
    assert.equal(await other.prepareSync(null, {
        personId: "person", subject: "new", collectionId: COLLECTION, role: "Editor"
    }, true), true);
    await assert.rejects(db.restoreSnapshot(["plants"], null, true, chosen), /RestoreSourceChanged/);
    assert.equal(await db.countPending(), 0);
    const retry = await db.restoreSnapshot(["plants"], null, true, await db.restoreTarget());
    await retry.release();
});

test("a first sign-in invalidates a chosen file even before the first sync", async () => {
    install();
    const db = await importFresh(DB, "restore-first-sign-in");
    const chosen = await db.restoreTarget();
    await db.noteSignIn("new");
    await assert.rejects(db.restoreSnapshot(["plants"], null, false, chosen), /RestoreSourceChanged/);
});

test("a role change during the safety copy stops the restore and a viewer cannot retry", async () => {
    const fake = install();
    const db = await importFresh(DB, "restore-access");
    fake.localStorage.setItem("stikling-signed-in", "yes");
    const target = { personId: "person", subject: "subject", collectionId: COLLECTION, role: "Editor" };
    await db.prepareSync(null, target, true);
    const snapshot = await db.restoreSnapshot(["plants"], null, true);
    await db.prepareSync(null, { ...target, role: "Viewer" }, true);
    await assert.rejects(snapshot.commitRestore({ plants: [{ id: "p" }] }, [], []), /RestoreSourceChanged/);
    await snapshot.release();
    await assert.rejects(db.restoreSnapshot(["plants"], null, false), /RestoreSourceChanged/);
    assert.equal(await db.countPending(), 0);
});

test("the other tab can learn about a demotion before it updates the destination", async () => {
    const fake = install();
    const db = await importFresh(DB, "restore-registry");
    fake.localStorage.setItem("stikling-current-person", "person");
    fake.localStorage.setItem("stikling-signed-in", "yes");
    const role = role => fake.localStorage.setItem("stikling-collections-person", JSON.stringify({
        personId: "person", collections: [{ id: COLLECTION, role }]
    }));
    role("Editor");
    await db.prepareSync(null, { personId: "person", subject: "subject", collectionId: COLLECTION }, true);
    const snapshot = await db.restoreSnapshot(["plants"], null, true);
    role("Helper");
    await assert.rejects(snapshot.commitRestore({ plants: [{ id: "p" }] }, [], []), /RestoreSourceChanged/);
    await snapshot.release();
    assert.equal(await db.countPending(), 0);
});

test("a demotion during ZIP extraction rolls back the rows, bytes and queues", async () => {
    const fake = install();
    const db = await importFresh(DB, "restore-while-unpacking");
    fake.localStorage.setItem("stikling-current-person", "person");
    fake.localStorage.setItem("stikling-signed-in", "yes");
    const role = role => fake.localStorage.setItem("stikling-collections-person", JSON.stringify({
        personId: "person", collections: [{ id: COLLECTION, role }]
    }));
    role("Editor");
    await db.prepareSync(null, { personId: "person", subject: "subject", collectionId: COLLECTION }, true);
    const snapshot = await db.restoreSnapshot(["files"], null, true);
    assert.deepEqual(snapshot.mediaSource(), { collectionId: COLLECTION, subject: "subject" });
    const reader = { invokeMethod(...args) {
        role("Viewer");
        return restoreReader.invokeMethod(...args);
    } };
    await assert.rejects(snapshot.commitRestore({ files: [{ id: "f" }] }, [], ["f"], reader), /RestoreSourceChanged/);
    await snapshot.release();
    assert.equal(await db.countPending(), 0);
    assert.equal(await db.countFileUploads(), 0);
    assert.equal(await db.hasFileBlob("f"), false);
    assert.equal(await db.count("files"), 0);
});

for (const change of ["fill", "replace", "acknowledge", "fetch", "photo"]) {
    test("without Web Locks, a stale restore protects media and its queues after " + change, async () => {
        const fake = install();
        Object.defineProperty(navigator, "locks", { value: undefined, configurable: true });
        const first = await importFresh(DB, "restore-old-" + change);
        const other = await importFresh(DB, "restore-new-" + change);
        await first.put("files", { id: "f" });
        await first.put("photos", { id: "p" });
        if (change !== "fill") await first.putFileBytes("f", new Blob(["old"]));
        const stale = await first.restoreSnapshot(["files", "photos"], null, false);
        if (change === "fill") {
            const part = await other.restoreSnapshot(["files"]);
            await part.commitRestore({}, [], ["f"], restoreReader);
            await part.release();
        } else if (change === "replace") await other.putFileBytes("f", new Blob(["new"]));
        else if (change === "acknowledge") await other.removeFileUploads(await other.getFileUploads(null, 10));
        else if (change === "fetch") await other.putFetchedFile("f", new Blob(["new"]));
        else await other.putPhotoImages("p", null, new Blob(["thumb"]));
        const before = await first.getFileBlob("f");
        const queues = ["changes", "photoUploads", "fileUploads"].map(name => new Map(fake.storeData("stikling", name)));
        await assert.rejects(stale.commitRestore({ files: [{ id: "f", deletedAt: "2027-01-01" }] }, [], []),
            /RestoreSourceChanged/);
        assert.equal(await (await first.getFileBlob("f")).text(), await before.text());
        assert.deepEqual(await first.get("files", "f"), { id: "f" });
        assert.deepEqual(["changes", "photoUploads", "fileUploads"].map(name => fake.storeData("stikling", name)), queues);
        await stale.release();
    });
}

test("two restores cannot race a file deletion against a later part bringing back just the bytes", async () => {
    install();
    const first = await importFresh(DB, "restore-delete");
    const other = await importFresh(DB, "restore-fill");
    await first.put("files", { id: "f" });
    const before = await first.restoreSnapshot(["files"]);
    await assert.rejects(other.restoreSnapshot(["files"]), /RestoreBusy/);
    await before.release();
    const part = await other.restoreSnapshot(["files"]);
    assert.deepEqual(await part.commitRestore({}, [], ["f"], restoreReader), { photos: 0, files: 1 });
    await part.release();
    await assert.rejects(before.commitRestore({ files: [{ id: "f", deletedAt: "2027-01-01" }] }, [], []),
        /RestoreSourceChanged/);
    assert.equal(await first.hasFileBlob("f"), true);
});

test("a stale acknowledgement cannot take a restored photo or file off the upload list", async t => {
    install();
    t.mock.method(Date, "now", () => 12345);
    const syncing = await importFresh(DB, "restore-ack");
    const restoring = await importFresh(DB, "restore-requeue");
    await syncing.put("photos", { id: "p" });
    await syncing.put("files", { id: "f" });
    await syncing.putPhotoImages("p", null, new Blob(["small"]));
    await syncing.putFileBytes("f", new Blob(["receipt"]));
    const photos = await syncing.getPhotoUploads(null, 10);
    const files = await syncing.getFileUploads(null, 10);
    const snapshot = await restoring.restoreSnapshot(["photos", "files"]);
    await snapshot.commitRestore({}, ["p"], ["f"], restoreReader);
    await snapshot.release();
    await syncing.removePhotoUploads(photos);
    await syncing.removeFileUploads(files);
    assert.equal(await syncing.countPhotoUploads(), 1);
    assert.equal(await syncing.countFileUploads(), 1);
    await syncing.removePhotoUploads(await syncing.getPhotoUploads(null, 10));
    await syncing.removeFileUploads(await syncing.getFileUploads(null, 10));
    assert.equal(await syncing.countPhotoUploads(), 0);
    assert.equal(await syncing.countFileUploads(), 0);
});

test("the safety copy plans with the actual blob sizes and releases its lock if reading fails", async () => {
    const fake = install();
    const db = await importFresh(DB, "restore-sizes");
    await db.putPhotoImages("p", new Blob(["full"]), new Blob(["thumb"]));
    await db.putFileBytes("f", new Blob(["receipt"]));
    fake.indexedDB.dbs.get("stikling").failMode = "abortNull";
    await assert.rejects(db.restoreSnapshot(["photos", "files"], null, true));
    const retry = await db.restoreSnapshot(["photos", "files"], null, true);
    assert.deepEqual(retry.mediaSizes(), { "photoBlobs/p": 4, "photoBlobs/p:thumb": 5, "fileBlobs/f": 7 });
    await retry.release();
});

test("a new image or file queued during upload survives the old acknowledgement in the same millisecond", async t => {
    install();
    t.mock.method(Date, "now", () => 12345);
    const db = await importFresh(DB, "upload-again");
    await db.put("photos", { id: "p" });
    await db.put("files", { id: "f" });
    await db.putPhotoImages("p", null, new Blob(["small"]));
    await db.putFileBytes("f", new Blob(["first"]));
    const photos = await db.getPhotoUploads(null, 10);
    const files = await db.getFileUploads(null, 10);
    await db.putPhotoImages("p", new Blob(["full"]), null);
    await db.putFileBytes("f", new Blob(["second"]));
    await db.removePhotoUploads(photos);
    await db.removeFileUploads(files);
    assert.deepEqual(await db.getPhotoUploads(null, 10), ["p"]);
    assert.deepEqual(await db.getFileUploads(null, 10), ["f"]);
});

test("late safety copy downloads cannot put another collection's media in the main database after sign-out", async t => {
    install();
    const db = await import(DB);
    const photos = await import("../../src/Stikling.Web/wwwroot/js/photos.js");
    const attachments = await import("../../src/Stikling.Web/wwwroot/js/attachments.js");
    await db.openCollection(COLLECTION);
    let finish;
    const pending = new Promise(resolve => { finish = resolve; });
    t.mock.method(globalThis, "fetch", async () => {
        await pending;
        return new Response(new Uint8Array([1, 2, 3]));
    });
    const photo = photos.download("photo", "token", "p", false);
    const file = attachments.download("file", "token", "f");
    await db.openCollection(null);
    await db.put("photos", { id: "p" });
    await db.put("files", { id: "f" });
    finish();
    await Promise.all([photo, file]);
    assert.equal(await db.hasBlob("p"), false);
    assert.equal(await db.hasFileBlob("f"), false);
});
