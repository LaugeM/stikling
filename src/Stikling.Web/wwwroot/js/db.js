// Thin wrapper around IndexedDB, the browser's built-in database.
// Imported as an ES module from C# (see Services/IndexedDb.cs). Values are plain
// JSON objects with an "id" property as the key.

// The main database. A collection someone is invited into has a database of its own, "stikling-<id>",
// with every store and the same upgrade code below. Which one is open is chosen once, when it is first
// opened, from the id in localStorage (the key DeviceFiles calls "open-collection"). Anything that isn't
// a lower case GUID with dashes means the main one. Switching sets the key and reloads the app.
const MAIN_DB = "stikling";
const OPEN_KEY = "stikling-open-collection";
// Set to the same id while that copy is only open to look at (CollectionsService.LookAtAsync)
const LOOK_KEY = "stikling-looking-at";
const GUID = /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/;
const DB_VERSION = 41;

// The stores the first version created. Later versions add theirs in their own
// upgrade block below, so don't add to this list.
const STORES_V1 = ["plants", "propagations", "timeline", "photos", "photoBlobs"];

// Stores that don't hold records. Every other store is synced, so a write to it also goes on
// the change list, the "changes" store, in the same step.
const NOT_RECORDS = new Set(["photoBlobs", "changes", "syncState", "photoUploads", "photoDownloads", "fileBlobs", "fileUploads"]);

let dbPromise;
let openName;
let looking = false;

// What the other modules keep of a database's contents, like image addresses, is let go when
// another database is opened or the data is removed. They register here
const forgetters = new Set();

export function onForgetData(forget) {
    forgetters.add(forget);
}

function forgetData() {
    for (const forget of forgetters) forget();
}

// The name of the database in use. It stays the same for as long as the app runs.
export function openDatabaseName() {
    if (openName) return openName;
    let id = null;
    try {
        id = localStorage.getItem(OPEN_KEY);
        looking = !!id && localStorage.getItem(LOOK_KEY) === id;
    } catch {
        // Blocked storage means the main database
    }
    openName = id && GUID.test(id) ? `${MAIN_DB}-${id}` : MAIN_DB;
    return openName;
}

// Whether the open copy is only there to look at. Nothing is written to it then, not even what the app does by itself.
function onlyLooking() {
    openDatabaseName();
    return looking;
}

// The copy turned out to be of a collection the person is in, so it goes on as the open one
export function stopLooking() {
    looking = false;
    try {
        localStorage.removeItem(LOOK_KEY);
    } catch {
        // Nothing was remembered
    }
}

function openDb() {
    dbPromise ??= openNamed(openDatabaseName()).catch(error => {
        dbPromise = undefined;
        throw error;
    });
    return dbPromise;
}

function openNamed(name) {
    return new Promise((resolve, reject) => {
        const request = indexedDB.open(name, DB_VERSION);
        let blocked = false;

        // Runs when the database is created or DB_VERSION goes up. Each version's changes
        // go in their own "if (event.oldVersion < N)" block, and the blocks run in order:
        // a new device runs all of them, an existing one only the blocks it hasn't yet.
        // Never change an old block, or devices that already ran it won't get the fix.
        request.onupgradeneeded = event => {
            const db = request.result;
            if (event.oldVersion < 1) {
                for (const name of STORES_V1) {
                    if (name === "photoBlobs") db.createObjectStore(name); // key given on put
                    else db.createObjectStore(name, { keyPath: "id" });
                }
            }
            if (event.oldVersion < 2) {
                db.createObjectStore("careLogs", { keyPath: "id" });
            }
            if (event.oldVersion < 3) {
                db.createObjectStore("pestCases", { keyPath: "id" });
                db.createObjectStore("pestTreatments", { keyPath: "id" });
            }
            if (event.oldVersion < 4) {
                db.createObjectStore("pots", { keyPath: "id" });
            }
            if (event.oldVersion < 5) {
                db.createObjectStore("soilMixes", { keyPath: "id" });
            }
            if (event.oldVersion < 6) {
                db.createObjectStore("products", { keyPath: "id" });
            }
            if (event.oldVersion < 7) {
                db.createObjectStore("feeds", { keyPath: "id" });
            }
            if (event.oldVersion < 8) {
                db.createObjectStore("treatmentRecipes", { keyPath: "id" });
            }
            if (event.oldVersion < 9) {
                db.createObjectStore("places", { keyPath: "id" });
            }
            if (event.oldVersion < 10) {
                db.createObjectStore("settings", { keyPath: "id" });
                db.createObjectStore("putOffs", { keyPath: "id" });
            }
            if (event.oldVersion < 11) {
                // Records changed here that the server hasn't had yet, keyed "kind/id"
                db.createObjectStore("changes", { keyPath: "key" });
                // How far this device has got with syncing, under the id "state"
                db.createObjectStore("syncState", { keyPath: "id" });
            }
            if (event.oldVersion < 12) {
                // Photos whose images may not have reached the server, and photos with no thumbnail here yet
                db.createObjectStore("photoUploads", { keyPath: "id" });
                db.createObjectStore("photoDownloads", { keyPath: "id" });
            }
            if (event.oldVersion < 13) {
                db.createObjectStore("growLights", { keyPath: "id" });
            }
            if (event.oldVersion < 14) {
                // What a plant or cutting was given with: who from and the history it came with
                db.createObjectStore("receivedHistories", { keyPath: "id" });
            }
            if (event.oldVersion < 15) {
                // Stretches away or quiet, and the choices behind the plant-sitter sheet
                db.createObjectStore("awayStretches", { keyPath: "id" });
                db.createObjectStore("sitterSheets", { keyPath: "id" });
            }
            if (event.oldVersion < 16) {
                // Watering, moisture readings and water changes logged on a propagation
                db.createObjectStore("propagationCareLogs", { keyPath: "id" });
            }
            if (event.oldVersion < 17) {
                // When a plant had buds, was in flower and finished, one mark per stage
                db.createObjectStore("floweringMarks", { keyPath: "id" });
            }
            if (event.oldVersion < 18) {
                // Problems on a plant, and the updates added to them as they go
                db.createObjectStore("problems", { keyPath: "id" });
                db.createObjectStore("problemUpdates", { keyPath: "id" });
            }
            if (event.oldVersion < 19) {
                // Plants wanted, and the ones got
                db.createObjectStore("wishes", { keyPath: "id" });
            }
            if (event.oldVersion < 20) {
                // Where plants came from: shops, online sellers, people and swap events
                db.createObjectStore("sellers", { keyPath: "id" });
            }
            if (event.oldVersion < 21) {
                // Kinds of care people added themselves, like misted or bottom watered
                db.createObjectStore("ownCareKinds", { keyPath: "id" });
            }
            if (event.oldVersion < 22) {
                // Care that comes back by itself: fertilise every 2 weeks, repot every 2 years
                db.createObjectStore("careIntervals", { keyPath: "id" });
            }
            if (event.oldVersion < 23) {
                // Treatment plans: the steps to follow on a pest case
                db.createObjectStore("treatmentPlans", { keyPath: "id" });
            }
            if (event.oldVersion < 24) {
                // Fields people added themselves, like clone name or awards, which plants fill in
                db.createObjectStore("ownFields", { keyPath: "id" });
            }
            if (event.oldVersion < 25) {
                // Orders of plants bought online while they are on the way, and the items on them
                db.createObjectStore("orders", { keyPath: "id" });
                db.createObjectStore("orderItems", { keyPath: "id" });
            }
            if (event.oldVersion < 26) {
                // New leaves of variegated plants and cuttings, with how variegated each is
                db.createObjectStore("leaves", { keyPath: "id" });
            }
            if (event.oldVersion < 27) {
                // Dots on shelf photos, one record for each plant marked on a photo of a room or spot
                db.createObjectStore("photoMarks", { keyPath: "id" });
            }
            if (event.oldVersion < 28) {
                // Loose supplies and what happened to their stock, and the lines on the shopping list
                db.createObjectStore("supplies", { keyPath: "id" });
                db.createObjectStore("supplyEntries", { keyPath: "id" });
                db.createObjectStore("shoppingItems", { keyPath: "id" });
            }
            if (event.oldVersion < 29) {
                // Heights, widths, leaf counts and the like written down with a history entry, and the kinds people added themselves
                db.createObjectStore("measurements", { keyPath: "id" });
                db.createObjectStore("ownMeasureKinds", { keyPath: "id" });
            }
            if (event.oldVersion < 30) {
                // Circles and arrows drawn on a photo, one record each. The photo's image is never changed
                db.createObjectStore("photoMarkups", { keyPath: "id" });
            }
            if (event.oldVersion < 31) {
                // Light, temperature and humidity readings typed in for a room or a spot, one record each
                db.createObjectStore("placeReadings", { keyPath: "id" });
            }
            if (event.oldVersion < 32) {
                // The person's own notes on a genus, species or cultivar, one record per name
                db.createObjectStore("nameNotes", { keyPath: "id" });
            }
            if (event.oldVersion < 33) {
                // Receipts, plant tags and care cards attached to a plant, cutting or order. The record is
                // synced. Its bytes are in fileBlobs by the file's id, and the ones that may not have
                // reached the server yet are listed in fileUploads
                db.createObjectStore("files", { keyPath: "id" });
                db.createObjectStore("fileBlobs"); // key given on put
                db.createObjectStore("fileUploads", { keyPath: "id" });
            }
            if (event.oldVersion < 34) {
                // Crosses (a pollination and what came of it) and seed lots (seeds before they are sown), one record each
                db.createObjectStore("crosses", { keyPath: "id" });
                db.createObjectStore("seedLots", { keyPath: "id" });
            }
            if (event.oldVersion < 35) {
                // Pollen kept for crosses, one record each
                db.createObjectStore("pollen", { keyPath: "id" });
            }
            if (event.oldVersion < 36) {
                // Batches of soil mixed from a mix, each mixing and top-up as a record of its own, and
                // the cans of feed that were mixed. Mixing takes supplies off the stock with entries
                db.createObjectStore("soilBatches", { keyPath: "id" });
                db.createObjectStore("batchMixings", { keyPath: "id" });
                db.createObjectStore("feedMixings", { keyPath: "id" });
            }
            if (event.oldVersion < 37) {
                // Saved views of the Plants list: a name, the filters as text, the sort and the columns
                db.createObjectStore("savedViews", { keyPath: "id" });
            }
            if (event.oldVersion < 38) {
                // Stocktake checks: one record each time a plant is marked Here, Can't find it or Label lost
                db.createObjectStore("stocktakeEntries", { keyPath: "id" });
            }
            if (event.oldVersion < 39) {
                // Germination tests of seed lots: one record for each test, so a retest adds a line
                db.createObjectStore("germinationTests", { keyPath: "id" });
            }
            if (event.oldVersion < 40) {
                // Promises: a cutting, a plant, a seed lot or some pollen promised to someone, one record each
                db.createObjectStore("promises", { keyPath: "id" });
            }
            if (event.oldVersion < 41) {
                // Name checks: one record each time a plant's unsure name was checked, with how and the photo kept as evidence
                db.createObjectStore("nameChecks", { keyPath: "id" });
            }
        };

        request.onsuccess = () => {
            const db = request.result;
            // The block lifted after this had already failed: nothing waits for the connection
            if (blocked) {
                db.close();
                return;
            }
            // Another tab upgraded the database: close so it isn't blocked, and forget the
            // connection, so the next one opens the upgraded database
            db.onversionchange = () => {
                db.close();
                dbPromise = undefined;
            };
            // The connection was closed (by the browser or by that handler): forget it, so the
            // next one opens fresh instead of reusing a dead connection
            db.onclose = () => {
                dbPromise = undefined;
            };
            resolve(db);
        };
        request.onerror = () => reject(request.error);
        // Another tab keeps the database open, so the upgrade can't go through. Failing here is
        // better than waiting for the block to lift forever
        request.onblocked = () => {
            blocked = true;
            reject(new Error(`The "${name}" database is open in another tab, so it can't be upgraded`));
        };
    });
}

// Runs work in one transaction over the stores, and resolves once it has committed. The work
// returns a function that gives the result, since requests only have theirs by then.
async function transact(storeNames, mode, work) {
    if (mode === "readwrite" && onlyLooking()) throw new Error("This copy is only open to look at");
    return transactIn(await openDb(), storeNames, mode, work);
}

function transactIn(db, storeNames, mode, work) {
    return new Promise((resolve, reject) => {
        const tx = db.transaction(storeNames, mode);
        const result = work(tx);
        tx.oncomplete = () => resolve(result?.());
        tx.onerror = () => reject(tx.error ?? new Error("IndexedDB transaction failed"));
        tx.onabort = () => reject(tx.error ?? new Error("IndexedDB transaction aborted"));
    });
}

// Runs one request in its own transaction and resolves with its result
function run(storeName, mode, action) {
    return transact(storeName, mode, tx => {
        const request = action(tx.objectStore(storeName));
        return () => request.result;
    });
}

// Set once any record is saved. The browser is only asked to keep the data after that, not on a
// cold first visit, since Firefox asks the user every time it is called
const HAS_RECORDS_KEY = "has-records";

function hasRecords() {
    try {
        return localStorage.getItem("stikling-" + HAS_RECORDS_KEY) === "1";
    } catch {
        return false; // no storage: the page's own button can still ask
    }
}

// Puts a record on the change list. The mark is new on every change, so a record changed again
// while a sync is sending it stays on the list.
function noteChange(tx, kind, id, before, after, restoring = false) {
    const changes = tx.objectStore("changes");
    const entry = { key: `${kind}/${id}`, kind, id, mark: crypto.randomUUID() };
    if (entry.key === SETTINGS_CHANGE) {
        // A local edit or a fresh pull of the whole collection still needs the unfinished merge.
        const previous = changes.get(entry.key);
        previous.onsuccess = () => {
            const prior = previous.result;
            // Keep the first mark through local edits. A completed merge starts a new change.
            if (prior) entry.firstMark = prior.firstMark ?? prior.mark;
            if (prior?.firstUpload) entry.firstUpload = prior.firstUpload;
            if (prior?.firstSettingsMerge) {
                const fields = new Set(prior.firstSettingsMerge);
                if (before && after) {
                    const old = new Map(Object.entries(before).map(([name, value]) => [webName(name), value]));
                    for (const [name, value] of Object.entries(after)) {
                        const key = webName(name);
                        if (key !== "UPDATEDAT" && old.has(key) && JSON.stringify(old.get(key)) !== JSON.stringify(value))
                            fields.add(name);
                    }
                }
                entry.firstSettingsMerge = [...fields];
            }
            changes.put(entry);
        };
    } else changes.put(entry);
    if (!restoring) rememberRecords();
}

// A restore waits for the entire transaction to commit before updating local storage.
function rememberRecords() {
    try {
        if (localStorage.getItem("stikling-" + HAS_RECORDS_KEY) !== "1") {
            localStorage.setItem("stikling-" + HAS_RECORDS_KEY, "1");
            // The first record is what makes keeping the data worth asking about
            navigator.storage?.persist?.().catch(() => {});
        }
    } catch {
        // No storage: nothing to remember, and asking is left to the page's own button
    }
}

export function getAll(storeName) {
    return run(storeName, "readonly", store => store.getAll());
}

export async function get(storeName, key) {
    // IndexedDB returns undefined for a missing key; null maps cleanly to C# null
    return (await run(storeName, "readonly", store => store.get(key))) ?? null;
}

export function count(storeName) {
    return run(storeName, "readonly", store => store.count());
}

// Two field names are the same one to the pages when these are equal: in capitals one letter at a time, as
// System.Text.Json compares them. A dotless i and a long s are letters of their own there, and so is one
// that takes more than one letter in capitals, like the German sharp s.
function webName(name) {
    return Array.from(name, letter => {
        const capital = letter.toUpperCase();
        return letter === "\u0131" || letter === "\u017F" || capital.length !== letter.length ? letter : capital;
    }).join("");
}

// The same moment written two ways, like Z and +00:00 or with fewer decimals. A Date only holds three
// decimals, so they are compared apart, up to the seven the app reads.
function moment(text) {
    const [, whole, decimals = "", zone] = /^(.+?:\d\d)(?:\.(\d+))?(Z|[+-]\d\d:\d\d)$/.exec(text ?? "") ?? [];
    const seconds = whole ? Date.parse(whole + zone) : NaN;
    return Number.isNaN(seconds) ? null : `${seconds}.${decimals.slice(0, 7).replace(/0+$/, "")}`;
}

// Whether a stored record is still the version the pages read. They read the last spelling of the field, and
// a record without it as the first moment there is. A date that can't be read here is never the same as the
// one the pages read, and refusing it would leave a record nobody can save, so it lets the write through.
function isVersion(record, version) {
    const last = record && Object.keys(record).findLast(name => webName(name) === "UPDATEDAT");
    if (!record)
        return false;
    const stored = moment(last ? record[last] : "0001-01-01T00:00:00Z");
    return stored === null || stored === moment(version);
}

// With writesOver the value is only put while the stored record still has that updatedAt. Answers whether
// it was put when insertOnly or writesOver is given.
export async function put(storeName, value, insertOnly = false, writesOver = null) {
    // How the app looks is saved with the collection. While only looking, a change to it lasts until the app reloads
    if (storeName === "settings" && onlyLooking()) return insertOnly || writesOver ? false : undefined;
    if (NOT_RECORDS.has(storeName)) {
        await run(storeName, "readwrite", store => store.put(value));
        return;
    }

    // A file written deleted frees its bytes in the same step
    const files = storeName === "files";
    const inserted = await transact(files ? [storeName, "changes", "fileBlobs", "fileUploads"] : [storeName, "changes"], "readwrite", tx => {
        const store = tx.objectStore(storeName);
        const request = store.get(value.id);
        let didInsert = false;
        request.onsuccess = () => {
            const stored = request.result;
            // Another tab or a pull may have filled the id since adoption read the list.
            if (insertOnly && stored) return;
            if (writesOver && !isVersion(stored, writesOver)) return;
            writeRecord(tx, storeName, value, stored);
            didInsert = true;
        };
        return () => didInsert;
    });
    return insertOnly || writesOver ? inserted : undefined;
}

// Keep fields added by a newer version, including when restoring a backup. The app writes every
// field it knows, even when empty. The pages read the last spelling of each name, so keeping a
// different spelling of a field we wrote would bring the old value back.
function writeRecord(tx, storeName, value, stored, restoring = false) {
    if (stored) {
        const written = new Set(Object.keys(value).map(webName));
        const extra = Object.entries(stored).filter(([name]) => !written.has(webName(name)));
        if (extra.length) value = { ...value, ...Object.fromEntries(extra) };
    }
    tx.objectStore(storeName).put(value);
    noteChange(tx, storeName, value.id, stored, value, restoring);
    if (storeName === "files" && deletedDay(value)) forgetFile(tx, value.id);
}

// Puts many values in one store in a single transaction. Record stores put each one on the
// change list too, and one for a file written deleted frees its bytes, like put does
export async function putMany(storeName, values) {
    if (!values || values.length === 0) return;

    if (NOT_RECORDS.has(storeName)) {
        await run(storeName, "readwrite", store => {
            let request;
            for (const value of values) request = store.put(value);
            return request;
        });
        return;
    }

    const files = storeName === "files";
    await transact(files ? [storeName, "changes", "fileBlobs", "fileUploads"] : [storeName, "changes"], "readwrite", tx => {
        const store = tx.objectStore(storeName);
        for (const value of values) {
            const request = store.get(value.id);
            request.onsuccess = () => writeRecord(tx, storeName, value, request.result);
        }
    });
}

// A slow safety copy only excludes another restore in this collection. Sync
// and sign-out share the session lock with the final transaction alone.
export const sessionLock = "stikling-session";

async function withRestoreLock(name, work) {
    if (!navigator.locks?.request) return work();
    return navigator.locks.request(name, { ifAvailable: true }, lock => {
        if (!lock) throw new Error("RestoreBusy");
        return work();
    });
}

// A main database has the same name before and after a sign-in. Bind the
// chosen file to its actual destination, including a sign-in before /me.
// Cursor advances and display names have no bearing on the restore.
function restoreSession(entries) {
    const get = id => entries.find(entry => entry.id === id);
    const destination = get("destination");
    const kept = get("kept");
    const collectionId = get("state")?.collectionId ?? kept?.collectionId ?? destination?.collectionId
        ?? (openName !== MAIN_DB ? openName.slice(MAIN_DB.length + 1) : null);
    let signedIn = false, person = null, registry = null;
    try {
        signedIn = localStorage.getItem("stikling-signed-in") !== null;
        person = localStorage.getItem("stikling-current-person");
        if (person) registry = JSON.parse(localStorage.getItem("stikling-collections-" + person));
    } catch {
        // With storage blocked, only the database can identify the session.
    }
    // /me updates the registry before sync claims the database. Another tab
    // may already know the person has lost access.
    const member = Array.isArray(registry?.collections) ? registry.collections.find(c => c?.id === collectionId) : null;
    const active = signedIn || openName !== MAIN_DB;
    const mayEdit = !active || ((!destination?.role || destination.role === "Editor")
        && (!member || (!member.gone && member.role === "Editor"))
        && !(collectionId && registry && person === destination?.personId && !member));
    return {
        database: openName, signedIn, person, collectionId, mayEdit,
        destinationId: destination?.collectionId, personId: destination?.personId,
        subject: destination?.subject, role: destination?.role,
        isOwner: destination?.isOwner, memberRole: member?.role, gone: member?.gone,
        state: !!get("state"), kept, first: get("firstSignIn"),
        different: get("differentSignIn"), released: get("released")
    };
}

export async function restoreTarget() {
    return JSON.stringify(restoreSession(await getAll("syncState")));
}

// Read the same inputs at planning and at commit. Only the original rows
// survive the comparison. A cursor keeps even a large collection's images
// out of memory. Wait for the last request before issuing any writes.
const restoreQueues = ["photoUploads", "fileUploads", "changes"];
const restoreBlobs = ["photoBlobs", "fileBlobs"];

function readRestoreState(tx, kinds, done) {
    const state = { rows: {}, sizes: {}, queues: {} };
    let remaining = 1 + kinds.length + restoreQueues.length + restoreBlobs.length;
    const session = tx.objectStore("syncState").getAll();
    session.onsuccess = complete;
    function complete() {
        if (--remaining !== 0) return;
        // The registry lives in local storage. Read it as late as possible.
        state.session = restoreSession(session.result);
        state.mediaVersion = session.result.find(row => row.id === "mediaVersion")?.mark;
        done(state);
    }
    for (const kind of kinds) {
        const request = tx.objectStore(kind).getAll();
        request.onsuccess = () => {
            state.rows[kind] = request.result;
            complete();
        };
    }
    for (const name of restoreQueues) {
        const request = tx.objectStore(name).getAll();
        request.onsuccess = () => {
            state.queues[name] = request.result;
            complete();
        };
    }
    for (const name of restoreBlobs) {
        const request = tx.objectStore(name).openCursor();
        request.onsuccess = () => {
            const cursor = request.result;
            if (!cursor) return complete();
            state.sizes[name + "/" + cursor.key] = cursor.value.size;
            cursor.continue();
        };
    }
}

// IndexedDB keys are case sensitive. The merge and the ZIP use one lowercase key per GUID.
function restoreId(id) {
    return typeof id === "string" ? id.toLowerCase() : id;
}

// Sync reads the exact stamps, while the typed copy reads the last spelling.
// A copy cannot protect two versions of one id or a live file it sees as deleted.
function checkRestoreRows(rows) {
    function sameDate(a, b) {
        if (a === b) return true;
        const at = moment(a);
        return at !== null && at === moment(b);
    }

    const ids = new Set();
    for (const row of rows.values()) {
        const id = restoreId(row.id);
        const names = Object.keys(row);
        function last(field) {
            const key = names.findLast(name => name.length === field.length && webName(name) === field);
            return key === undefined ? undefined : row[key];
        }
        if (ids.has(id) || id !== restoreId(last("ID"))
            || !sameDate(row.updatedAt, last("UPDATEDAT"))
            || !sameDate(row.deletedAt ?? null, last("DELETEDAT") ?? null))
            throw new Error("RestoreConflictingRecords");
        ids.add(id);
    }
}

// Even without a safety copy, a second spelling must never redirect the
// merge to another record. Keep the original row for the final comparison.
function rowForMerge(row) {
    const otherIds = Object.keys(row).filter(name => name !== "id" && name.length === 2 && webName(name) === "ID");
    if (!otherIds.length) return row;
    const copy = { ...row };
    for (const name of otherIds) delete copy[name];
    return copy;
}

export async function restoreSnapshot(kinds, collectionId = null, saveFirst = false, chosen = null) {
    const name = collectionId ? MAIN_DB + "-" + collectionId : MAIN_DB;
    if (openDatabaseName() !== name || onlyLooking()) throw new Error("RestoreSourceChanged");
    const connection = openDb();
    const db = await connection;
    let release;
    const held = new Promise(done => { release = done; });
    let finished;
    await new Promise((resolve, reject) => {
        finished = withRestoreLock("stikling-restore-" + name, () => {
            resolve();
            return held;
        }).catch(reject);
    });

    const isOpen = () => !!release && connection === dbPromise && name === openName && !onlyLooking();
    const close = () => {
        release?.();
        release = null;
        return finished;
    };
    try {
        if (!isOpen()) throw new Error("RestoreSourceChanged");
        const stores = [...kinds, "syncState", ...restoreBlobs, ...restoreQueues];
        let before;
        await transactIn(db, stores, "readonly", tx => readRestoreState(tx, kinds, state => before = state));
        if (!isOpen() || !before.session.mayEdit ||
            (chosen !== null && chosen !== JSON.stringify(before.session)))
            throw new Error("RestoreSourceChanged");
        if (saveFirst) for (const store of Object.values(before.rows)) checkRestoreRows(store);
        return {
            async isCurrent() {
                if (!isOpen()) return false;
                return transactIn(db, "syncState", "readonly", tx => {
                    const state = tx.objectStore("syncState").getAll();
                    return () => isOpen() && sameRestoreValue(restoreSession(state.result), before.session);
                });
            },
            release: close,
            mediaSizes: () => before.sizes,
            mediaSource: () => {
                const { signedIn, collectionId, subject, different, released } = before.session;
                return signedIn && collectionId && !different && !released ? { collectionId, subject } : null;
            },
            getAll: kind => saveFirst ? before.rows[kind] : before.rows[kind].map(rowForMerge),
            async commitRestore(changes, photos, files, media) {
                return withRestoreLock(sessionLock, () => {
                    if (!isOpen()) throw new Error("RestoreSourceChanged");
                    return commitRestore(db, stores, kinds, before, isOpen, changes, photos, files, media);
                });
            }
        };
    } catch (error) {
        await close();
        throw error;
    }
}

function sameRestoreValue(actual, expected) {
    if (actual === expected) return true; // also covers a key absent both times
    if (!actual || !expected || typeof actual !== "object" || typeof expected !== "object"
        || Array.isArray(actual) !== Array.isArray(expected)) return false;
    if (Array.isArray(actual) && actual.length !== expected.length) return false;
    const keys = Object.keys(expected);
    const current = Object.keys(actual);
    if (keys.length !== current.length || !keys.every(key =>
        Object.hasOwn(actual, key) && sameRestoreValue(actual[key], expected[key]))) return false;
    if (keys.every((key, index) => key === current[index])) return true;

    // Reordering otherwise identical fields only matters if a different value wins.
    const last = names => new Map(names.map(name => [webName(name), name]));
    const now = last(current);
    for (const [field, key] of last(keys)) {
        const other = now.get(field);
        if (key !== other && !sameRestoreValue(actual[other], expected[key])) return false;
    }
    return true;
}

// Only replace keys for records that won the merge. Remove their old sync
// marks in the same transaction, and pass their unknown fields to writeRecord.
function writeRestoredRows(tx, kind, before, changes) {
    const replacing = new Set(changes.map(row => row.id));
    const previous = new Map();
    for (const row of before) {
        const key = row.id;
        const id = restoreId(key);
        if (!replacing.has(id)) continue;
        previous.set(id, previous.has(id) ? { ...previous.get(id), ...row } : row);
        if (key !== id) {
            tx.objectStore(kind).delete(key);
            tx.objectStore("changes").delete(`${kind}/${key}`);
        }
    }
    for (const row of changes)
        writeRecord(tx, kind, row, previous.get(row.id), true);
}

// Read each store again under the session lock, in the same transaction as
// the writes. A safety copy can have taken long enough for a sync or sign-out.
async function commitRestore(db, stores, kinds, before, isOpen, changes, photos, files, media) {
    let failure;
    try {
        const count = await transactIn(db, stores, "readwrite", tx => {
            const restored = { photos: 0, files: 0 };
            function changed() {
                failure = new Error("RestoreSourceChanged");
                tx.abort();
            }
            readRestoreState(tx, kinds, current => {
                if (!isOpen() || !sameRestoreValue(current, before)) return changed();
                for (const [kind, records] of Object.entries(changes))
                    writeRestoredRows(tx, kind, before.rows[kind], records);
                next();
            });

            // Only one image or file is unpacked at a time. A synchronous WebAssembly call
            // inside a request handler keeps the transaction active until the next request.
            let photo = 0, file = 0;
            function next() {
                if (photo < photos.length) {
                    const id = photos[photo++];
                    restoreBlob("photoBlobs", id, id, "full", full => {
                        restoreBlob("photoBlobs", id, id + ":thumb", "thumbnail", thumb => {
                            if (full || thumb) addUpload(tx, "photoUploads", id);
                            if (full === "added" || thumb === "added") restored.photos++;
                            next();
                        });
                    });
                } else if (file < files.length) {
                    const id = files[file++];
                    restoreBlob("fileBlobs", id, id, "file", result => {
                        if (result) addUpload(tx, "fileUploads", id);
                        if (result === "added") restored.files++;
                        next();
                    });
                } else {
                    // Local storage is outside the transaction. A different tab
                    // can update the registry while a large ZIP is unpacked.
                    const last = tx.objectStore("syncState").getAll();
                    last.onsuccess = () => {
                        if (!isOpen() || !sameRestoreValue(restoreSession(last.result), before.session)) changed();
                    };
                }
            }

            function restoreBlob(storeName, id, key, size, done) {
                const store = tx.objectStore(storeName);
                const request = store.count(key);
                request.onsuccess = () => {
                    if (request.result) return done("kept");
                    try {
                        const entry = media.invokeMethod("Read", id, size);
                        if (!entry) return done(null);
                        if (!(entry.bytes instanceof Uint8Array) || !entry.bytes.length)
                            throw new Error("Missing restore bytes");
                        const blob = new Blob([entry.bytes], { type: entry.contentType });
                        putMedia(tx, storeName, blob, key).onsuccess = () => done("added");
                    } catch (error) {
                        failure = error;
                        tx.abort();
                    }
                };
            }

            return () => restored;
        });
        if (Object.keys(changes).length) rememberRecords();
        return count;
    } catch (error) {
        throw failure ?? error;
    }
}

// Binary data (photos) lives in its own store with the key given explicitly. It is written
// together with the photo lists, in putPhotoImages and putFetchedImage below.
export async function getBlob(key) {
    return (await run("photoBlobs", "readonly", store => store.get(key))) ?? null;
}

export async function hasBlob(key) {
    return (await run("photoBlobs", "readonly", store => store.count(key))) > 0;
}

export async function getPhotoBlobKeys() {
    return new Set(await run("photoBlobs", "readonly", store => store.getAllKeys()));
}

// Blob contents cannot be compared synchronously in a transaction. Mark
// every write, including a server fetch that replaces bytes of the same size.
// The mark is local to this database and never travels in sync or a backup.
function putMedia(tx, store, blob, key) {
    tx.objectStore("syncState").put({ id: "mediaVersion", mark: crypto.randomUUID() });
    return tx.objectStore(store).put(blob, key);
}

// New media and restores get a fresh stamp even within the same millisecond.
// Relisting the whole collection keeps the original orphan timeout.
function addUpload(tx, storeName, id, relisting = false) {
    const store = tx.objectStore(storeName);
    const request = store.get(id);
    request.onsuccess = () => {
        const previous = request.result?.queuedAt;
        if (relisting && Number.isFinite(previous)) return;
        const queuedAt = Number.isFinite(previous) ? Math.max(Date.now(), previous + 1) : Date.now();
        store.put({ id, queuedAt });
    };
}

// A photo's images, stored together with its place on the list to send to the server, unless
// queue is off: then only the images are kept, for a record that isn't written yet. The
// thumbnail is under "<id>:thumb", the key photos.js keeps it by. An image that is null isn't touched.
export async function putPhotoImages(id, full, thumb, queue = true) {
    await transact(queue ? ["photoBlobs", "photoUploads", "syncState"] : ["photoBlobs", "syncState"], "readwrite", tx => {
        if (full) putMedia(tx, "photoBlobs", full, id);
        if (thumb) putMedia(tx, "photoBlobs", thumb, `${id}:thumb`);
        if (queue) addUpload(tx, "photoUploads", id);
    });
}

// An image fetched from the server, kept only if its photo is still here and not deleted, since
// it may have been deleted while the image was on its way
export async function putFetchedImage(id, key, blob) {
    await transact(["photos", "photoBlobs", "syncState"], "readwrite", tx => {
        const request = tx.objectStore("photos").get(id);
        request.onsuccess = () => {
            if (request.result && !request.result.deletedAt) putMedia(tx, "photoBlobs", blob, key);
        };
    });
}

// Frees a photo's images, and takes it off both photo lists
export async function removePhotoImages(id) {
    await transact(["photoBlobs", "photoUploads", "photoDownloads"], "readwrite", tx => forgetPhoto(tx, id));
}

// Puts a photo that was put back on the list to send, when any of its images is still here
export async function queuePhotoUpload(id) {
    await transact(["photoBlobs", "photoUploads"], "readwrite", tx => {
        const images = tx.objectStore("photoBlobs");
        const full = images.count(id);
        full.onsuccess = () => {
            if (full.result > 0) {
                addUpload(tx, "photoUploads", id);
                return;
            }
            const thumb = images.count(`${id}:thumb`);
            thumb.onsuccess = () => {
                if (thumb.result > 0) addUpload(tx, "photoUploads", id);
            };
        };
    });
}

// When a record was deleted, or null when sync, which reads the exact name, or the pages, which read the last
// spelling in any letter case, see it as not deleted or have a day that can't be read. Only what both call deleted
// loses its images or bytes, and of two days it is the later.
function deletedDay(record) {
    const last = Object.keys(record).findLast(name => name.toLowerCase() === "deletedat");
    const sync = record.deletedAt, pages = record[last];
    if (Number.isNaN(Date.parse(sync)) || Number.isNaN(Date.parse(pages))) return null;
    return Date.parse(pages) > Date.parse(sync) ? pages : sync;
}

// A deleted photo keeps its images for 30 days so it can be put back. This frees the images of the ones
// deleted before the cutoff, and takes them off both photo lists. The photo records stay.
export async function freeDeletedPhotoImages(cutoff) {
    if (onlyLooking()) return;
    const before = Date.parse(cutoff);
    await transact(["photos", "photoBlobs", "photoUploads", "photoDownloads"], "readwrite", tx => {
        const request = tx.objectStore("photos").getAll();
        request.onsuccess = () => {
            for (const photo of request.result)
                if (Date.parse(deletedDay(photo)) < before) forgetPhoto(tx, photo.id);
        };
    });
}

function forgetPhoto(tx, id) {
    tx.objectStore("photoBlobs").delete(id);
    tx.objectStore("photoBlobs").delete(`${id}:thumb`);
    tx.objectStore("photoUploads").delete(id);
    tx.objectStore("photoDownloads").delete(id);
}

// Attached files. The bytes are in fileBlobs by the file's id, and a file added or restored here is listed in
// fileUploads in the same transaction, until the server has it. There is no list to download: a file from
// another device is fetched when it is opened.
export async function getFileBlob(id) {
    return (await run("fileBlobs", "readonly", store => store.get(id))) ?? null;
}

export async function hasFileBlob(id) {
    return (await run("fileBlobs", "readonly", store => store.count(id))) > 0;
}

export async function putFileBytes(id, blob) {
    await transact(["fileBlobs", "fileUploads", "syncState"], "readwrite", tx => {
        putMedia(tx, "fileBlobs", blob, id);
        addUpload(tx, "fileUploads", id);
    });
}

// Bytes fetched from the server, kept only if the file's record is still here and not deleted, since it may
// have been deleted while they were on their way. They aren't listed to send back.
export async function putFetchedFile(id, blob) {
    await transact(["files", "fileBlobs", "syncState"], "readwrite", tx => {
        const request = tx.objectStore("files").get(id);
        request.onsuccess = () => {
            if (request.result && !request.result.deletedAt) putMedia(tx, "fileBlobs", blob, id);
        };
    });
}

// Puts a file on the list to send when its bytes are here
export async function queueFileUpload(id) {
    await transact(["fileBlobs", "fileUploads"], "readwrite", tx => {
        const bytes = tx.objectStore("fileBlobs").count(id);
        bytes.onsuccess = () => {
            if (bytes.result > 0) addUpload(tx, "fileUploads", id);
        };
    });
}

export async function removeFileBytes(id) {
    await transact(["fileBlobs", "fileUploads"], "readwrite", tx => forgetFile(tx, id));
}

function forgetFile(tx, id) {
    tx.objectStore("fileBlobs").delete(id);
    tx.objectStore("fileUploads").delete(id);
}

// Asks the browser not to clear our data when the device is low on space.
// Installed PWAs usually get this automatically. Returns true when granted. Without force, it
// doesn't ask until a record has been saved, so a cold first visit isn't prompted.
export async function requestPersistence(force = false) {
    if (!navigator.storage?.persist) return false;
    if (await navigator.storage.persisted()) return true;
    if (!force && !hasRecords()) return false;
    return navigator.storage.persist();
}

// Storage use in bytes, for the Settings page
export async function estimate() {
    if (!navigator.storage?.estimate) return null;
    const { usage, quota } = await navigator.storage.estimate();
    return { usage: usage ?? 0, quota: quota ?? 0, persisted: (await navigator.storage.persisted?.()) ?? false };
}

// What sync needs from the device. IndexedDbSyncStore in C# is the only caller.

export async function getSyncState() {
    return (await run("syncState", "readonly", store => store.get("state"))) ?? null;
}

export async function saveSyncState(state) {
    // A pull can finish after another tab signed out, especially without Web Locks.
    // Only prepareSync may put a kept cursor back into use.
    const saved = await transact("syncState", "readwrite", tx => {
        const store = tx.objectStore("syncState");
        const kept = store.get("kept");
        const released = store.get("released");
        let allowed = false;
        let keptRead = false;
        let releasedRead = false;
        function saveIfAllowed() {
            if (!keptRead || !releasedRead) return;
            allowed = !kept.result && !released.result;
            if (allowed) store.put({ ...state, id: "state" });
        };
        kept.onsuccess = () => {
            keptRead = true;
            saveIfAllowed();
        };
        released.onsuccess = () => {
            releasedRead = true;
            saveIfAllowed();
        };
        return () => allowed;
    });
    if (!saved) throw new Error("The session ended during sync");
}

// Even a database with empty queues can hold the only copy after an older sign out.
function collectionStores(names) {
    return names.filter(name => !["syncState", "settings", "changes"].includes(name));
}

export async function hasUnconfirmedData(currentId) {
    const names = collectionStores(Array.from((await openDb()).objectStoreNames));
    return transact(["syncState", ...names], "readonly", tx => {
        const store = tx.objectStore("syncState");
        const destination = store.get("destination");
        const different = store.get("differentSignIn");
        const state = store.get("state");
        const kept = store.get("kept");
        const counts = names.map(name => tx.objectStore(name).count());
        return () => {
            // A failed /me alone doesn't put an established owner's copies in doubt.
            const known = currentId && !different.result && destination.result?.collectionId === currentId
                && (state.result ?? kept.result)?.collectionId === currentId;
            return !known && counts.some(request => request.result !== 0);
        };
    });
}

// A different person can open their own copy of an invited collection separately.
export async function mainCollectionId(personId = null) {
    let state, kept, destination;
    await changeMain(["syncState"], store => {
        state = store.get("state");
        kept = store.get("kept");
        destination = store.get("destination");
    }, "readonly");
    if (personId && destination.result && destination.result.personId !== personId) return null;
    return state.result?.collectionId ?? kept.result?.collectionId ?? destination.result?.collectionId ?? null;
}

// A different sign-in may make changes even if /me never answers. Keep that doubt until
// someone agrees to sync. Signing back in as the first person doesn't clear it.
const signOutAtLoad = new Map();
// This tab's own sign outs that failed. The session never ended, so they don't stop it from syncing
const failedSignOuts = new Set();

// lastSynced is the owner and collection of the main database's last sync, when an earlier version made
// it in the session that is still going (AccountService checks that). Only what is known on the first load
// after the update counts, and it is dropped for good once a later load can't say the same.
// lastPerson is who this device last asked the server about. An earlier version never wrote a sign-in down here, so
// when that is somebody else than the main database's own, they have been signed in with it since.
export async function noteSignIn(subject, lastSynced = null, lastPerson = null) {
    function note(store, name) {
        const kept = store.get("kept");
        kept.onsuccess = () => signOutAtLoad.set(name, kept.result?.attempt);
        const destination = store.get("destination");
        const first = store.get("firstSignIn");
        first.onsuccess = () => {
            const previous = destination.result ?? first.result;
            const synced = name === MAIN_DB ? lastSynced : null;
            if (!previous) store.put({ ...synced, id: "firstSignIn", subject });
            else if (previous.subject !== subject || (name === MAIN_DB && lastPerson
                && destination.result?.personId && destination.result.personId !== lastPerson))
                store.put({ id: "differentSignIn", subject });
            if (first.result?.personId && (first.result.subject !== subject
                || first.result.personId !== synced?.personId || first.result.collectionId !== synced.collectionId))
                store.put({ id: "firstSignIn", subject: first.result.subject });
        };
    }
    await changeMain(["syncState"], store => note(store, MAIN_DB));
    const name = openDatabaseName();
    if (name !== MAIN_DB && !looking)
        await transact("syncState", "readwrite", tx => note(tx.objectStore("syncState"), name));
}

// Check and claim the database in one transaction before even the first pull. Older
// versions kept the collection id while signed in, but erased it on sign out.
export async function prepareSync(openId, target, confirmed) {
    const db = await openDb();
    if (db.name !== (openId ? MAIN_DB + "-" + openId : MAIN_DB) || (openId && openId !== target.collectionId))
        throw new Error("The open database changed before sync");

    const names = Array.from(db.objectStoreNames);
    return transact(names, "readwrite", tx => {
        const store = tx.objectStore("syncState");
        const state = store.get("state");
        const kept = store.get("kept");
        const destination = store.get("destination");
        const first = store.get("firstSignIn");
        const different = store.get("differentSignIn");
        const released = store.get("released");
        let allowed = false;

        let differentRead = false;
        let releasedRead = false;
        function prepareIfRead() {
            if (!differentRead || !releasedRead) return;
            if (released.result && !confirmed) return;

            // This tab loaded the session before a different tab started signing out.
            if (kept.result?.attempt && signOutAtLoad.has(db.name) && !failedSignOuts.has(kept.result.attempt)
                && kept.result.attempt !== signOutAtLoad.get(db.name)) return;

            const previous = destination.result;
            const cursor = state.result ?? kept.result;
            const sameCollection = cursor?.collectionId === target.collectionId;
            const samePerson = target.subject && previous?.subject === target.subject &&
                previous.personId === target.personId && previous.collectionId === target.collectionId && !different.result;

            // Whose the settings here are, sent or not: the person this database last synced for. Before that nobody has
            // claimed them, and who signed in first says nothing about who made them, so they follow whoever syncs
            const before = previous?.subject;
            const someoneElses = !!before && !!target.subject && before !== target.subject;

            function allow() {
                allowed = true;
                if (someoneElses) {
                    tx.objectStore("settings").clear();
                    tx.objectStore("changes").delete(SETTINGS_CHANGE);
                    store.delete("inheritedSettings");
                } else if (released.result?.deleted) {
                    forgetFirstSettingsMerge(tx.objectStore("changes"));
                    // Nobody can come back for them, so they follow, but never over the settings the person already has
                    const settings = tx.objectStore("settings").count();
                    settings.onsuccess = () => {
                        if (settings.result > 0) store.put({ id: "inheritedSettings" });
                    };
                }
                store.put({ ...target, id: "destination" });
                store.delete("differentSignIn");
                store.delete("firstSignIn");
                // Returning to the same collection only needs a fresh pull. Requeuing every
                // record would count even unchanged server copies as unsent for a viewer.
                if (!sameCollection) store.delete("state");
                else if (!state.result) {
                    const { attempt, ...rest } = cursor;
                    store.put({ ...rest, id: "state" });
                }
                store.delete("kept");
                store.delete("released");
            }

            if (confirmed || (samePerson && sameCollection && (openId || !kept.result || target.isOwner))) {
                allow();
                return;
            }

            // A matching old cursor identifies the collection but not who made pending
            // changes. Settings belong to the person and never go to the collection.
            const legacy = !previous && !different.result && state.result && sameCollection;

            // Unless the owner has been signed in since that cursor was last used, so the changes are theirs.
            if (legacy && !openId && target.isOwner && target.subject && first.result?.subject === target.subject
                && first.result.personId === target.personId && first.result.collectionId === target.collectionId) {
                allow();
                return;
            }

            const check = legacy || (openId && sameCollection) || (samePerson && sameCollection)
                ? ["photoUploads", "fileUploads"]
                : collectionStores(names);
            const counts = check.map(name => tx.objectStore(name).count());
            const changes = tx.objectStore("changes").openCursor();
            changes.onsuccess = () => {
                if (counts.some(request => request.result !== 0)) return;
                const cursor = changes.result;
                if (!cursor) allow();
                // Taking over deletes the settings of the person before, and these are nowhere else
                else if (cursor.value.kind === "settings" && !someoneElses) cursor.continue();
            };
        }
        different.onsuccess = () => {
            differentRead = true;
            prepareIfRead();
        };
        released.onsuccess = () => {
            releasedRead = true;
            prepareIfRead();
        };
        return () => allowed;
    });
}

// Whose the settings in the open database are, seen from the person signed in, for the question before
// they take it over: "inherited" from an account that is deleted, "theirs" when another person made them,
// "unsent" when some of those were never sent, or null when they are the person's own or nobody's.
export function whoseSettings(subject) {
    return transact(["syncState", "settings", "changes"], "readonly", tx => {
        const destination = tx.objectStore("syncState").get("destination");
        const released = tx.objectStore("syncState").get("released");
        const settings = tx.objectStore("settings").count();
        const unsent = tx.objectStore("changes").count(SETTINGS_CHANGE);
        return () => {
            if (released.result?.deleted) return settings.result > 0 ? "inherited" : null;
            const before = destination.result?.subject;
            if (!before || !subject || before === subject) return null;
            return unsent.result > 0 ? "unsent" : "theirs";
        };
    });
}

// A tab can lose the database while waiting for the server. Check inside the same
// transaction and stop the run, since false would let sync try an ordinary save instead.
async function settingsTransaction(personId, stores, mode, work, ordinarySave = false) {
    if (!personId && !ordinarySave) return transact(stores, mode, work);
    let allowed = false;
    const result = await transact([...new Set(["syncState", ...stores])], mode, tx => {
        const owner = tx.objectStore("syncState").get("destination");
        const pending = ordinarySave && tx.objectStore("changes").get(SETTINGS_CHANGE);
        let read;
        (pending || owner).onsuccess = () => {
            if (personId && owner.result?.personId !== personId) return;
            if (pending && (uploadActive(pending.result) || confirmedMerge(pending.result))) return;
            allowed = true;
            read = work(tx);
        };
        return () => read?.();
    });
    if (!allowed) throw new Error("stikling-settings-changed");
    return result;
}

function settingsChange(personId) {
    return settingsTransaction(personId, ["changes"], "readonly", tx => {
        const request = tx.objectStore("changes").get(SETTINGS_CHANGE);
        return () => request.result;
    });
}

export async function getFirstSettingsMark(personId) {
    const entry = await settingsChange(personId);
    // A GET started while another request is in flight cannot authorise a retry.
    return uploadActive(entry) ? null : entry?.firstMark ?? entry?.mark ?? null;
}

function uploadActive(entry) {
    return !!entry?.firstUpload && Math.abs(Date.now() - entry.firstUpload.started) < 120_000;
}

export async function firstSettingsInFlight(personId) {
    return uploadActive(await settingsChange(personId));
}

// A lost reply can also mean the upload succeeded. Only a 412 confirms a conflict.
function confirmedMerge(entry) {
    return entry?.firstUpload ? null : entry?.firstSettingsMerge ?? null;
}

// A 412 tells us to merge the next settings we fetch, even if the connection drops before we get them.
export async function getFirstSettingsMerge(personId) {
    return confirmedMerge(await settingsChange(personId));
}

// Reserve the conditional PUT before sending it. A tab can close without releasing
// the reservation. After two minutes an empty pull can try again with a new token.
export function beginFirstSettings(changed, personId, mark, attempt, firstMark = mark) {
    return settingsTransaction(personId, ["syncState", "changes"], "readwrite", tx => {
        const inherited = tx.objectStore("syncState").get("inheritedSettings");
        const changes = tx.objectStore("changes");
        const request = changes.get(SETTINGS_CHANGE);
        let started = false;
        request.onsuccess = () => {
            const entry = request.result;
            if (!entry || entry.mark !== mark || (entry.firstMark ?? entry.mark) !== firstMark) return;
            if (uploadActive(entry)) return;
            if (confirmedMerge(entry)) return;
            // Invalidate every earlier empty GET, even if this reply never arrives.
            entry.firstMark = attempt;
            entry.firstUpload = { attempt, started: Date.now() };
            if (!inherited.result)
                entry.firstSettingsMerge = [...new Set([...(entry.firstSettingsMerge ?? []), ...changed])];
            changes.put(entry);
            started = true;
        };
        return () => started;
    });
}

export function endFirstSettings(personId, attempt, merge) {
    return settingsTransaction(personId, ["changes"], "readwrite", tx => {
        const changes = tx.objectStore("changes");
        const request = changes.get(SETTINGS_CHANGE);
        request.onsuccess = () => {
            const entry = request.result;
            if (entry?.firstUpload?.attempt !== attempt) return;
            delete entry.firstUpload;
            if (!merge) delete entry.firstSettingsMerge;
            changes.put(entry);
        };
    });
}

// A deleted account can leave its settings, but never a decision to merge them with another person's.
function forgetFirstSettingsMerge(changes) {
    const request = changes.get(SETTINGS_CHANGE);
    request.onsuccess = () => {
        if (!request.result) return;
        const { firstSettingsMerge, firstUpload, firstMark, ...entry } = request.result;
        changes.put(entry);
    };
}

// Finish the merge and queue its result together. A local edit, even one made at the same time, makes us try again.
export function replacePendingSettings(expected, merged, personId) {
    return settingsTransaction(personId, ["syncState", "settings", "changes"], "readwrite", tx => {
        const changes = tx.objectStore("changes");
        const settings = tx.objectStore("settings");
        const pending = changes.get(SETTINGS_CHANGE);
        const current = settings.get(expected.id);
        let saved = false;
        current.onsuccess = () => {
            if (!confirmedMerge(pending.result)
                || pending.result.id !== expected.id || merged.id !== expected.id
                || JSON.stringify(current.result) !== JSON.stringify(expected)) return;
            settings.put(merged);
            changes.put({ key: SETTINGS_CHANGE, kind: "settings", id: merged.id, mark: crypto.randomUUID() });
            saved = true;
        };
        return () => saved;
    });
}

// The settings the server has for the person take the place of those a deleted account left, whichever is newest,
// since a change made here meanwhile was made on top of the deleted person's. False when they are the person's own.
export async function replaceInheritedSettings(settings, personId) {
    return settingsTransaction(personId, ["syncState", "settings", "changes"], "readwrite", tx => {
        const store = tx.objectStore("syncState");
        const inherited = store.get("inheritedSettings");
        let replaced = false;
        inherited.onsuccess = () => {
            if (!inherited.result) return;
            store.delete("inheritedSettings");
            // Our own first upload came back. A newer edit here belongs to this person too.
            if (inherited.result.sent?.includes(JSON.stringify(settings))) return;
            tx.objectStore("settings").put(settings);
            tx.objectStore("changes").delete(SETTINGS_CHANGE);
            replaced = true;
        };
        return () => replaced;
    });
}

// Signed out the main database opens, even when a shared collection was open. Leave the
// destination in place and put the reset cursor out of reach of signed out code and old apps.
export async function forgetSyncState(attempt = null) {
    function forget(store) {
        const state = store.get("state");
        state.onsuccess = () => {
            if (state.result?.collectionId)
                store.put({ ...state.result, cursor: 0, id: "kept", attempt });
            store.delete("state");
        };
    }
    // Signed out edits always go to main, even if resetting the second database fails.
    await changeMain(["syncState"], forget);
    if (openDatabaseName() === MAIN_DB || looking) return;
    try {
        await transact("syncState", "readwrite", tx => forget(tx.objectStore("syncState")));
    } catch (error) {
        // The sign out stops here, so main goes on where it was
        await resumeAfterFailedSignOut(attempt).catch(() => { });
        throw error;
    }
}

// Only undo the move made by this failed attempt. A previous sign out, or one in
// another tab, must still require consent for work done while signed out.
export async function resumeAfterFailedSignOut(attempt) {
    // Noted first, in case the cursor can't be put back
    if (attempt) failedSignOuts.add(attempt);

    function resume(store) {
        const state = store.get("state");
        const kept = store.get("kept");
        kept.onsuccess = () => {
            if (!attempt || state.result || kept.result?.attempt !== attempt) return;
            const { attempt: discarded, ...cursor } = kept.result;
            store.put({ ...cursor, id: "state" });
            store.delete("kept");
        };
    }
    try {
        await changeMain(["syncState"], resume);
    } finally {
        if (openDatabaseName() !== MAIN_DB && !looking)
            await transact("syncState", "readwrite", tx => resume(tx.objectStore("syncState")));
    }
}

// Whether what the app makes by itself may be added to the main database while nobody is signed in. Someone
// who can't edit the kept collection could never send it.
export async function canAdoptSignedOut() {
    let entries;
    await changeMain(["syncState"], store => {
        entries = ["destination", "state", "kept"].map(id => store.get(id));
    }, "readonly");
    const [destination, state, kept] = entries.map(request => request.result);
    return destination ? destination.isOwner === true : !state && !kept;
}

export async function mainReleased() {
    let released = false;
    await changeMain(["syncState"], store => {
        const request = store.get("released");
        request.onsuccess = () => released = !!request.result;
    }, "readonly");
    return released;
}

// Choosing to keep unclaimed local records apart makes their database available again later.
export async function releaseUnclaimedMain() {
    let released = false;
    await changeMain(["syncState"], store => {
        const destination = store.get("destination");
        const before = store.get("released");
        before.onsuccess = () => {
            if (destination.result) return;
            for (const id of ["state", "kept", "firstSignIn", "differentSignIn"]) store.delete(id);
            // The settings of a deleted account are still that
            store.put({ ...before.result, id: "released" });
            released = true;
        };
    });
    return released;
}

// The signed-in account is deleted, here or on another device (a 410 from /me). The records kept here then
// belong to no collection until someone is asked. The destination says whose they are, and another person's
// is never released. listedAsOwner is what the saved list of collections says. It can be missing or somebody
// else's, so it only counts for older data without a destination, or a collection handed over since.
export async function releaseMainForSubject(subject, listedAsOwner = false) {
    let released = false;
    await changeMain(["syncState", "changes"], (store, changes) => {
        const destination = store.get("destination");
        destination.onsuccess = () => {
            const known = destination.result;
            if (known ? known.subject !== subject || !(known.isOwner || listedAsOwner) : !listedAsOwner) return;
            for (const id of ["destination", "state", "kept", "firstSignIn", "differentSignIn", "inheritedSettings"]) store.delete(id);
            forgetFirstSettingsMerge(changes);
            store.put({ id: "released", deleted: true });
            released = true;
        };
    });
    return released;
}

// Up to max entries from the change list, of the given kinds, each with the record as it is now,
// or null when it is no longer here. Entries up to and including "after" (a "kind/id" key) are
// skipped, so a sync can walk past records that were refused without starting over each time
export async function getPending(kinds, max, after, personId) {
    const wanted = new Set(kinds);
    if (max <= 0 || !wanted.size) return [];
    const stores = ["changes", ...wanted];
    if (wanted.has("settings")) stores.push("syncState");
    let inheritedSettings = false;
    const batch = await settingsTransaction(wanted.has("settings") ? personId : null, stores, "readonly", tx => {
        const found = [];
        const changes = tx.objectStore("changes");
        function readPage(key) {
            const range = key ? IDBKeyRange.lowerBound(key, true) : null;
            const page = changes.getAll(range, max);
            page.onsuccess = () => {
                for (const { kind, id, mark, firstMark } of page.result) {
                    if (!wanted.has(kind)) continue;
                    const pending = { kind, id, data: null, mark };
                    if (firstMark) pending.firstMark = firstMark;
                    if (kind === "settings") {
                        const inherited = tx.objectStore("syncState").get("inheritedSettings");
                        inherited.onsuccess = () => inheritedSettings = !!inherited.result;
                    }
                    found.push(pending);
                    const request = tx.objectStore(kind).get(id);
                    request.onsuccess = () => pending.data = request.result ?? null;
                    if (found.length >= max) return;
                }
                // A page can consist entirely of kinds this version doesn't sync.
                if (page.result.length === max) readPage(page.result.at(-1).key);
            };
        }
        readPage(after);
        return () => found;
    });

    // Two tabs may send different copies before either gets a reply. Remember them until
    // we know which settings the person has, without locking all the record stores for writing.
    const settings = inheritedSettings && batch.find(p => p.kind === "settings" && p.data);
    if (settings) {
        await settingsTransaction(personId, ["syncState"], "readwrite", tx => {
            const store = tx.objectStore("syncState");
            const inherited = store.get("inheritedSettings");
            inherited.onsuccess = () => {
                if (!inherited.result) return;
                const sent = inherited.result.sent ?? [];
                const copy = JSON.stringify(settings.data);
                if (!sent.includes(copy)) store.put({ id: "inheritedSettings", sent: [...sent, copy] });
            };
        });
    }
    return batch;
}

export async function countPending() {
    return await run("changes", "readonly", store => store.count());
}

// Whether this record has a change the server hasn't taken yet, also one it refused
export async function isPending(kind, id) {
    return await run("changes", "readonly", store => store.count(`${kind}/${id}`)) > 0;
}

// Takes sent records off the change list, unless they changed again since they were read
export async function markSent(sent, personId, attempt = null) {
    const settings = sent.some(({ kind }) => kind === "settings");
    await settingsTransaction(settings ? personId : null, settings ? ["changes", "syncState"] : ["changes"], "readwrite", tx => {
        const changes = tx.objectStore("changes");
        for (const { kind, id, mark, firstMark } of sent) {
            const key = `${kind}/${id}`;
            const request = changes.get(key);
            request.onsuccess = () => {
                if (kind === "settings") {
                    // A late reply cannot claim another person's settings. For this person the server
                    // now has them, even if an edit made meanwhile must stay on the change list.
                    const entry = request.result;
                    if (!entry || (attempt ? entry.firstUpload?.attempt !== attempt : uploadActive(entry) || confirmedMerge(entry))) return;
                    if (!attempt && (entry.firstMark ?? entry.mark) !== (firstMark ?? mark)) return;
                    tx.objectStore("syncState").delete("inheritedSettings");
                    if (entry.mark !== mark) {
                        delete entry.firstMark;
                        delete entry.firstSettingsMerge;
                        delete entry.firstUpload;
                        changes.put(entry);
                    }
                }
                if (request.result?.mark === mark) changes.delete(key);
            };
        }
    });
}

// Puts every record of these kinds on the change list, and the photos on their lists
export async function queueAll(kinds) {
    const photos = kinds.includes("photos");
    const files = kinds.includes("files");
    const stores = ["changes", ...kinds];
    if (photos) stores.push("photoBlobs", "photoUploads", "photoDownloads");
    if (files) stores.push("fileBlobs", "fileUploads");
    await transact(stores, "readwrite", tx => {
        for (const kind of kinds) {
            const request = tx.objectStore(kind).getAllKeys();
            request.onsuccess = () => {
                for (const id of request.result) noteChange(tx, kind, id);
            };
        }
        if (photos) queuePhotos(tx);
        if (files) queueFiles(tx);
    });
}

export function getMany(kind, ids, personId) {
    return settingsTransaction(kind === "settings" ? personId : null, [kind], "readonly", tx => {
        const found = [];
        for (const id of ids) {
            const request = tx.objectStore(kind).get(id);
            request.onsuccess = () => {
                if (request.result) found.push(request.result);
            };
        }
        return () => found;
    });
}

// Saves records from the server, each only if the copy here still has the updatedAt it was
// compared with (or is still missing, when replaces is null). They don't go on the change list,
// and a change here that lost to them comes off it. A photo or a file deleted on another device frees its
// images or bytes here too, and a photo with no thumbnail here goes on the list to fetch.
export async function saveFromServer(kind, copies, personId) {
    const photos = kind === "photos";
    const files = kind === "files";
    const stores = photos ? [kind, "changes", "photoBlobs", "photoUploads", "photoDownloads"]
        : files ? [kind, "changes", "fileBlobs", "fileUploads"]
        : [kind, "changes"];
    await settingsTransaction(kind === "settings" ? personId : null, stores, "readwrite", tx => {
        const store = tx.objectStore(kind);
        for (const { data, replaces, acknowledged, compared } of copies) {
            const request = store.get(data.id);
            request.onsuccess = () => {
                if ((request.result?.updatedAt ?? null) !== replaces) return;
                if ((acknowledged || compared) && JSON.stringify(request.result) !== JSON.stringify(compared ?? data)) return;

                tx.objectStore("changes").delete(`${kind}/${data.id}`);
                if (acknowledged) return;
                store.put(data);
                if (photos && deletedDay(data)) forgetPhoto(tx, data.id);
                else if (photos && !data.deletedAt) queueDownloadIfMissing(tx, data.id);
                else if (files && deletedDay(data)) forgetFile(tx, data.id);
            };
        }
    }, kind === "settings");
}

function queueDownloadIfMissing(tx, id) {
    const request = tx.objectStore("photoBlobs").count(`${id}:thumb`);
    request.onsuccess = () => {
        if (request.result === 0) tx.objectStore("photoDownloads").put({ id });
    };
}

// Puts every photo with images here on the list to send, and every one without a thumbnail on
// the list to fetch, for when the device starts over with a collection
function queuePhotos(tx) {
    const keys = tx.objectStore("photoBlobs").getAllKeys();
    keys.onsuccess = () => {
        // A photo from another device, or from a small backup, may only have its thumbnail here
        const ids = new Set(keys.result.map(key => String(key).replace(/:thumb$/, "")));
        for (const id of ids) addUpload(tx, "photoUploads", id, true);
    };

    const photos = tx.objectStore("photos").getAll();
    photos.onsuccess = () => {
        for (const photo of photos.result)
            if (!photo.deletedAt) queueDownloadIfMissing(tx, photo.id);
    };
}

// Puts every file with bytes here on the list to send, for when the device starts over with a collection
function queueFiles(tx) {
    const keys = tx.objectStore("fileBlobs").getAllKeys();
    keys.onsuccess = () => {
        for (const key of keys.result) addUpload(tx, "fileUploads", key, true);
    };
}

// Up to max ids from one of the photo lists, in key order, after the given id
function listPhotos(storeName, after, max) {
    return transact(storeName, "readonly", tx => {
        const range = after ? IDBKeyRange.lowerBound(after, true) : null;
        const request = tx.objectStore(storeName).getAllKeys(range, max);
        return () => request.result;
    });
}

async function unlistPhotos(storeName, ids) {
    if (ids.length === 0) return;
    await transact(storeName, "readwrite", tx => {
        for (const id of ids) tx.objectStore(storeName).delete(id);
    });
}

// A slow import or an open form can still need the bytes after this wait.
// Only the queue entry expires while its record is missing.
const ORPHAN_AFTER = 15 * 60 * 1000;

// Sync handles one page per queue at a time. Remember what it saw in this tab
// so a late reply cannot acknowledge a replacement entry with the same id.
const listedUploads = new Map();

async function acknowledgeUploads(storeName, ids) {
    const page = listedUploads.get(storeName);
    if (!page || !ids.length) return;
    await transact(storeName, "readwrite", tx => {
        if (tx.db !== page.db) return;
        const store = tx.objectStore(storeName);
        for (const id of ids) {
            if (!page.stamps.has(id)) continue;
            const request = store.get(id);
            request.onsuccess = () => {
                if (request.result && request.result.queuedAt === page.stamps.get(id)) store.delete(id);
            };
        }
    });
}

// Return the original page so sync can advance past an entire page of expired uploads.
function listUploads(uploadStore, recordStore, after, max) {
    return transact([uploadStore, recordStore], "readwrite", tx => {
        const uploads = tx.objectStore(uploadStore);
        const range = after ? IDBKeyRange.lowerBound(after, true) : null;
        const request = uploads.getAll(range, max);
        request.onsuccess = () => {
            for (const { id, queuedAt } of request.result) {
                const check = tx.objectStore(recordStore).count(id);
                check.onsuccess = () => {
                    if (check.result > 0) return;
                    // Give entries without a readable time the full wait.
                    if (!Number.isFinite(queuedAt)) uploads.put({ id, queuedAt: Date.now() });
                    else if (Date.now() - queuedAt > ORPHAN_AFTER) uploads.delete(id);
                };
            }
        };
        return () => {
            const stamps = new Map(request.result.map(entry => [entry.id, entry.queuedAt]));
            listedUploads.set(uploadStore, { db: tx.db, stamps });
            return [...stamps.keys()];
        };
    });
}

export const getPhotoUploads = (after, max) => listUploads("photoUploads", "photos", after, max);
export const removePhotoUploads = ids => acknowledgeUploads("photoUploads", ids);
export const getPhotoDownloads = (after, max) => listPhotos("photoDownloads", after, max);
export const removePhotoDownloads = ids => unlistPhotos("photoDownloads", ids);

export const getFileUploads = (after, max) => listUploads("fileUploads", "files", after, max);
export const removeFileUploads = ids => acknowledgeUploads("fileUploads", ids);

// How many photos taken or restored here haven't reached the server yet
export async function countPhotoUploads() {
    return await run("photoUploads", "readonly", store => store.count());
}

export async function countUploadsAmong(ids) {
    const wanted = new Set(ids);
    const queued = await run("photoUploads", "readonly", store => store.getAllKeys());
    return queued.filter(id => wanted.has(id)).length;
}

// How many attached files taken or restored here haven't reached the server yet
export async function countFileUploads() {
    return await run("fileUploads", "readonly", store => store.count());
}

// Passes the named stores of the main database to the callback in one transaction, whichever database is open
async function changeMain(names, change, mode = "readwrite") {
    const inUse = openDatabaseName() === MAIN_DB;
    const db = inUse ? await openDb() : await openNamed(MAIN_DB);
    try {
        await new Promise((resolve, reject) => {
            const tx = db.transaction(names, mode);
            change(...names.map(name => tx.objectStore(name)));
            tx.oncomplete = () => resolve();
            tx.onerror = () => reject(tx.error ?? new Error("IndexedDB transaction failed"));
            tx.onabort = () => reject(tx.error ?? new Error("IndexedDB transaction aborted"));
        });
    } finally {
        // A database that isn't the one in use is closed again, also when the change failed
        if (!inUse) db.close();
    }
}

// The settings in the main database, for what is shown once it opens in place of a shared collection
export async function mainSettings() {
    let settings;
    await changeMain(["settings"], store => { settings = store.getAll(); }, "readonly");
    return settings.result[0] ?? null;
}

// Opening an absent database would create it. Abort that upgrade so an invitation
// alone never makes a separate database or prevents the first sync of the main one.
async function openExisting(name) {
    return new Promise((resolve, reject) => {
        const request = indexedDB.open(name);
        request.onupgradeneeded = () => request.transaction.abort();
        request.onerror = () => request.error.name === "AbortError" ? resolve(null) : reject(request.error);
        request.onsuccess = () => resolve(request.result);
    });
}

const SETTINGS_CHANGE = "settings/5e7a1c40-3b2d-4f86-9a17-6d0c8e2b4f51";
export const nameOf = id => id ? `${MAIN_DB}-${id}` : MAIN_DB;

// One that was emptied but couldn't be deleted holds nothing at all, not even whose it was, and doesn't count
export async function hasSeparateDatabase(id) {
    const db = await openExisting(nameOf(id));
    if (!db) return false;
    try {
        const names = Array.from(db.objectStoreNames);
        if (names.length === 0) return false;
        return await transactIn(db, names, "readonly", tx => {
            const counts = names.map(name => tx.objectStore(name).count());
            return () => counts.some(request => request.result > 0);
        });
    } finally {
        db.close();
    }
}

// Every list of collections kept on this device, whoever's it is, as CollectionRegistry writes them
function savedLists() {
    const lists = [];
    for (const key of storedKeys("stikling-collections-")) {
        try {
            const list = JSON.parse(localStorage.getItem(key));
            if (Array.isArray(list?.collections)) lists.push(list);
        } catch {
            // One that can't be read has nothing to say
        }
    }
    return lists;
}

function storedKeys(prefix) {
    const keys = [];
    try {
        for (let i = 0; i < localStorage.length; i++) {
            const key = localStorage.key(i);
            if (key?.startsWith(prefix)) keys.push(key);
        }
    } catch {
        // Blocked storage holds nothing
    }
    return keys;
}

// The ids of the collections that have a database of their own here. Where the browser can't list its databases,
// every id anyone's list or the kept times name is a place to look, and each is looked for.
export async function separateIds() {
    const ids = [];
    for (const id of await possibleIds())
        if (await hasSeparateDatabase(id)) ids.push(id);
    return ids;
}

async function possibleIds() {
    if (indexedDB.databases) {
        const found = (await indexedDB.databases()).map(d => d.name ?? "");
        return found.filter(name => name.startsWith(MAIN_DB + "-")).map(name => name.slice(MAIN_DB.length + 1)).filter(id => GUID.test(id));
    }

    const places = new Set(savedLists().flatMap(list => list.collections.map(c => c?.id)));
    for (const prefix of ["stikling-last-sync-", "stikling-last-backup-"])
        for (const key of storedKeys(prefix)) places.add(key.slice(prefix.length));
    for (const key of storedKeys(OPEN_KEY)) places.add(localStorage.getItem(key));
    return [...places].filter(id => GUID.test(id));
}

// Every copy on this device, main first, as each describes itself. DeviceCopy in C# is the same record, and
// DeviceCopies decides what may be done with them.
export async function listCopies() {
    const lists = savedLists();
    const copies = [];
    for (const id of [null, ...await possibleIds()]) {
        const copy = await describe(id, lists);
        if (copy) copies.push(copy);
    }
    return copies;
}

async function describe(id, lists) {
    const db = await openExisting(nameOf(id));
    if (!db) return null;
    try {
        const names = Array.from(db.objectStoreNames);
        // Made by something else than the app, or never filled
        if (!names.includes("syncState")) return null;

        return await transactIn(db, names, "readonly", tx => {
            const [destination, state, kept] = ["destination", "state", "kept"].map(key => tx.objectStore("syncState").get(key));
            const records = collectionStores(names).map(name => tx.objectStore(name).count());
            const counted = countUnsent(tx, names);
            const settings = tx.objectStore("changes").count(SETTINGS_CHANGE);
            return () => {
                const unsent = counted();
                const held = records.reduce((sum, request) => sum + request.result, 0);
                const known = destination.result;
                const collectionId = collectionIn(id, state, kept, destination);
                return {
                    id, collectionId, ...unsent, records: held,
                    personId: known?.personId ?? null,
                    subject: known?.subject ?? null,
                    ...nameFor(collectionId, known, lists),
                    // A theme chosen before anything was added is nothing to ask about
                    onlySettings: held === 0 && unsent.media === 0 && unsent.pending === settings.result,
                };
            };
        });
    } finally {
        db.close();
    }
}

// The collection a copy holds, from what its syncState says
function collectionIn(id, ...entries) {
    return id ?? entries.map(request => request.result?.collectionId).find(held => held) ?? null;
}

// What an older version synced has no name in it, so any list that mentions the collection lends one
function nameFor(collectionId, known, lists) {
    if (known?.name) return { name: known.name, ownerName: known.ownerName ?? null, personName: known.personName ?? null, isOwner: !!known.isOwner };
    const mentions = lists.flatMap(list => list.collections.filter(c => c?.id === collectionId).map(entry => ({ list, entry })));
    const { list, entry } = mentions.find(m => m.list.personId === known?.personId) ?? mentions[0] ?? {};
    const same = !!list && !!known && list.personId === known.personId;
    return {
        name: entry?.name ?? null,
        ownerName: entry?.ownerName ?? null,
        personName: same ? list.personName ?? null : null,
        isOwner: !!known?.isOwner,
    };
}

function countUnsent(tx, names) {
    const [pending, photos, files] = ["changes", "photoUploads", "fileUploads"]
        .map(name => names.includes(name) ? tx.objectStore(name).count() : { result: 0 });
    return () => ({ pending: pending.result, media: photos.result + files.result });
}

// Takes one copy off the device: the main database is emptied, and any other one is deleted. "shown" is the copy
// as the person saw it before saying yes. When it has since become somebody else's or another collection's, or holds more that isn't sent,
// nothing is removed and the answer is false. The caller keeps other tabs from syncing meanwhile.
//
// The name in use is NOT switched back when the open copy goes: the caller does that with openCollection, once any
// sync on it has been stopped, so one that is still running can never write into the main database by mistake.
export async function removeCopy(id, shown) {
    if (id && !GUID.test(id)) return false;
    const name = nameOf(id);
    const db = await openExisting(name);
    if (!db) return true;

    let same = false;
    try {
        const names = Array.from(db.objectStoreNames);
        await transactIn(db, names, "readwrite", tx => {
            const unsent = countUnsent(tx, names);
            const [state, kept, destination] = ["state", "kept", "destination"].map(key => tx.objectStore("syncState").get(key));
            destination.onsuccess = () => {
                const { pending, media } = unsent();
                same = (destination.result?.subject ?? null) === (shown.subject ?? null)
                    && collectionIn(id, state, kept, destination) === (shown.collectionId ?? null)
                    && pending <= shown.pending && media <= shown.media;
                if (same) for (const store of names) tx.objectStore(store).clear();
            };
        });
    } finally {
        db.close();
    }
    if (!same) return false;

    if (id) await deleteEmptied(name);
    if (openDatabaseName() === name) forgetData();
    return true;
}

// The data is gone by now, so a database that can't be deleted, or that another tab holds on to for a moment, is no
// failure. An empty one is never listed.
async function deleteEmptied(name) {
    if (openName === name) {
        const db = await dbPromise?.catch(() => null);
        db?.close();
        dbPromise = undefined;
    }

    await new Promise(resolve => {
        const request = indexedDB.deleteDatabase(name);
        request.onsuccess = request.onblocked = () => resolve();
        request.onerror = () => {
            console.warn(`Could not delete the emptied "${name}" database`, request.error);
            resolve();
        };
    });
}

// Switches the database in use: the id goes in localStorage for the next load, the open
// connection is closed and the next one opens under the new name. Until the app reloads,
// this is what openDatabaseName() reports.
export async function openCollection(collectionId) {
    const id = typeof collectionId === "string" && GUID.test(collectionId) ? collectionId : null;
    const name = id ? `${MAIN_DB}-${id}` : MAIN_DB;
    try {
        if (id) localStorage.setItem(OPEN_KEY, id);
        else localStorage.removeItem(OPEN_KEY);
        localStorage.removeItem(LOOK_KEY);
    } catch {
        // Blocked storage means the choice only lasts until the reload
    }
    looking = false;
    if (openName === name) return;
    const db = await dbPromise?.catch(() => null);
    db?.close();
    dbPromise = undefined;
    openName = name;
    forgetData();
}
