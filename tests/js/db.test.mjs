import test from "node:test";
import assert from "node:assert/strict";

import { install, importFresh } from "./helpers.mjs";

const DB = "../../src/Stikling.Web/wwwroot/js/db.js";

const COLLECTION = "11111111-2222-3333-4444-555555555555";

test("the one settings base follows the saved record and survives forgetting the collection cursor", async () => {
    install();
    const db = await importFresh(DB, "settings-base");
    const remote = { id: "older", theme: "Dark", updatedAt: "a" };
    const data = { ...remote, id: "local" };
    await db.saveSyncState({ cursor: 1 });
    await db.saveSettings("one", remote, { data, replaces: null });
    await db.forgetSyncState();
    assert.equal(await db.getSyncState(), null);
    assert.deepEqual(await db.getSettingsBase(), { personId: "one", data: remote });
    assert.equal(await db.countPending(), 0);

    const edited = { ...data, updatedAt: "b", highContrast: true };
    await db.put("settings", edited);
    const other = { ...data, theme: "Light", updatedAt: "c" };
    await db.saveSettings("two", other, { data: other, replaces: "a" });
    assert.deepEqual(await db.getSettingsBase(), { personId: "one", data: remote });
    assert.deepEqual(await db.get("settings", data.id), edited);
    assert.equal(await db.countPending(), 1);
    await db.saveSettings("two", other, { data: other, replaces: "b" });
    assert.deepEqual(await db.getSettingsBase(), { personId: "two", data: other });
    assert.deepEqual(await db.get("settings", data.id), other);
    assert.equal(await db.countPending(), 0);
    await db.clearAll();
    assert.equal(await db.getSettingsBase(), null);
});

test("a settings base can be saved alone, and an edit's owner goes when the edit is sent but not when it is kept", async () => {
    install();
    const db = await importFresh(DB, "settings-owner");
    const data = { id: "local", theme: "Dark", updatedAt: "a" };
    assert.equal(await db.getSettingsBase(), null);
    assert.equal(await db.getSettingsEditOwner(), null);

    await db.saveSettingsBase("one", null);
    assert.deepEqual(await db.getSettingsBase(), { personId: "one", data: null });
    assert.equal(await db.get("settings", "local"), null);
    assert.equal(await db.countPending(), 0);

    await db.put("settings", data);
    await db.saveSettingsEditOwner("one", "mark", data);
    assert.deepEqual(await db.getSettingsEditOwner(), { personId: "one", mark: "mark", data });

    const rebased = { ...data, theme: "Light" };
    await db.saveSettings("two", { id: "server" }, { data: rebased, replaces: "a" }, true);
    assert.deepEqual(await db.getSettingsBase(), { personId: "two", data: { id: "server" } });
    assert.deepEqual(await db.get("settings", "local"), rebased);
    assert.equal(await db.countPending(), 1);
    assert.deepEqual(await db.getSettingsEditOwner(), { personId: "one", mark: "mark", data });

    await db.saveSettings("two", { id: "server" }, { data: rebased, replaces: "a" });
    assert.equal(await db.countPending(), 0);
    assert.equal(await db.getSettingsEditOwner(), null);

    await db.saveSettingsEditOwner("one", "mark", data);
    await db.saveSignedInPerson("one");
    await db.clearAll();
    assert.equal(await db.getSettingsBase(), null);
    assert.equal(await db.getSettingsEditOwner(), null);
    assert.equal(await db.getSignedInPerson(), null);
});

test("the signed in person is kept until it is forgotten", async () => {
    install();
    const db = await importFresh(DB, "signed-in-person");
    assert.equal(await db.getSignedInPerson(), null);
    await db.saveSignedInPerson("one");
    assert.equal(await db.getSignedInPerson(), "one");
    await db.forgetSignedInPerson();
    assert.equal(await db.getSignedInPerson(), null);
});

test("the owner of a waiting settings edit is noted in the main database, open or not", async () => {
    install();
    const db = await importFresh(DB, "owner-in-main");
    await db.noteSettingsEditOwnerIn("stikling", "one");
    assert.equal(await db.getSettingsEditOwner(), null);

    const data = { id: "local", theme: "Dark", updatedAt: "a" };
    await db.put("settings", data);
    await db.put("plants", { id: "p1", updatedAt: "a" });
    await db.noteSettingsEditOwnerIn("stikling", "one");
    const owner = await db.getSettingsEditOwner();
    assert.equal(owner.personId, "one");
    assert.deepEqual(owner.data, data);
    assert.equal(typeof owner.mark, "string");

    const other = await importFresh(DB, "owner-in-main-shared");
    await other.openCollection("11111111-2222-3333-4444-555555555555");
    await other.noteSettingsEditOwnerIn("stikling", "two");
    await other.openCollection(null);
    assert.deepEqual((await db.getSettingsEditOwner()).personId, "two");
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

test("deleteCollectionDatabase keeps the name in use until openCollection switches back", async () => {
    const fake = install();
    const db = await importFresh(DB, "deletekeepsname");

    await db.openCollection(COLLECTION);
    assert.equal(db.openDatabaseName(), `stikling-${COLLECTION}`);

    await db.deleteCollectionDatabase(COLLECTION);

    // The name in use is NOT switched back here, so an in-flight sync can't write into the main database
    assert.equal(db.openDatabaseName(), `stikling-${COLLECTION}`);
    assert.equal(fake.indexedDB.dbs.has(`stikling-${COLLECTION}`), false);

    await db.openCollection(null);
    assert.equal(db.openDatabaseName(), "stikling");
    assert.equal(fake.localStorage.getItem("stikling-open-collection"), null);
});

test("a failed database delete rejects instead of being swallowed", async () => {
    const fake = install();
    const db = await importFresh(DB, "deletefails");

    fake.indexedDB.failDelete.add(`stikling-${COLLECTION}`);
    await assert.rejects(db.deleteCollectionDatabase(COLLECTION), /Could not delete/);
});

test("deleteCollectionDatabase ignores anything that isn't a collection id", async () => {
    const fake = install();
    const db = await importFresh(DB, "deleteignore");

    await db.deleteCollectionDatabase("not-a-guid");
    await db.deleteCollectionDatabase(null);
});

test("clearAll empties every store of the main database", async () => {
    const fake = install();
    const db = await importFresh(DB, "clearmain");

    await db.put("plants", { id: "p1" });
    await db.put("syncState", { id: "state", cursor: 5 });

    await db.clearAll();

    assert.deepEqual(await db.getAll("plants"), []);
    assert.equal(await db.get("syncState", "state"), null);
});

test("clearAll while a collection is open clears the main database and closes it again", async () => {
    const fake = install();
    const db = await importFresh(DB, "clearother");

    await db.put("plants", { id: "p1" });
    const main = fake.indexedDB.dbs.get("stikling");

    await db.openCollection(COLLECTION);
    const closesBefore = main.closeCount;
    await db.clearAll();

    assert.equal(fake.storeData("stikling", "plants").size, 0);
    assert.equal(main.closeCount, closesBefore + 1);
});

test("clearAll closes the other database even when clearing fails", async () => {
    const fake = install();
    const db = await importFresh(DB, "clearfail");

    await db.put("plants", { id: "p1" });
    const main = fake.indexedDB.dbs.get("stikling");

    await db.openCollection(COLLECTION);
    const closesBefore = main.closeCount;
    main.failMode = "abortNull";

    await assert.rejects(db.clearAll(), /aborted/);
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

test("getPending skips what the cursor already passed and reads each record with its entry", async () => {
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

test("a newly queued upload without a record yet is kept", async () => {
    const fake = install();
    const db = await importFresh(DB, "inflight");

    await db.putPhotoImages("photo", new Blob(["full"]), null);
    await db.putFileBytes("file", new Blob(["x"]));

    await db.getPhotoUploads(null, 10);
    await db.getFileUploads(null, 10);

    assert.deepEqual(await db.getPhotoUploads(null, 10), ["photo"]);
    assert.deepEqual(await db.getFileUploads(null, 10), ["file"]);
});

test("an upload whose record has been missing for over 15 minutes is taken off the list", async () => {
    const fake = install();
    const db = await importFresh(DB, "orphan");
    const old = Date.now() - 16 * 60 * 1000;

    await db.put("photos", { id: "keep" });
    await db.put("photoUploads", { id: "keep", queuedAt: old });
    await db.put("photoUploads", { id: "orphan", queuedAt: old });
    await db.put("fileUploads", { id: "gone", queuedAt: old });

    assert.deepEqual(await db.getPhotoUploads(null, 10), ["keep", "orphan"]);
    // The orphan was pruned in the same read
    assert.deepEqual(await db.getPhotoUploads(null, 10), ["keep"]);

    await db.getFileUploads(null, 10);
    assert.deepEqual(await db.getFileUploads(null, 10), []);
});

test("an upload listed before the time was kept gets it, and queueing again keeps it", async () => {
    const fake = install();
    const db = await importFresh(DB, "unstamped");

    await db.put("photoUploads", { id: "old" });
    await db.getPhotoUploads(null, 10);
    const stamped = fake.storeData("stikling", "photoUploads").get("old").queuedAt;
    assert.equal(typeof stamped, "number");

    await db.putPhotoImages("old", new Blob(["full"]), null);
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
